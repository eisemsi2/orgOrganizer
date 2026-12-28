package com.orgask.orchestration.hold;

import com.orgask.core.SensitivityLabel;
import com.orgask.orchestration.ClaimDraft;
import com.orgask.orchestration.Gap;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

/**
 * What goes up when a hold ends without being approved as is (ADR-0022 §3 and §5). Pure: the activity stores what
 * this returns as a new version of the node's response, and the draft becomes superseded.
 *
 * <ul>
 *   <li>Kept claims go up exactly as the aggregator made them, with their sources and derivation.</li>
 *   <li>The reviewer's statement derives from every child claim the held claims cite, so it keeps their strictest
 *       label and all their categories, and the database re-checks it ({@code claims_check_derivation}).</li>
 *   <li>A note is a claim as well as text: the next aggregation up works on claims and must cite every one, so the
 *       note can't be lost on the way to the asker. Notes come from {@link TimeoutAction} and never quote a held
 *       claim.</li>
 * </ul>
 *
 * @param kind   {@code answer} or {@code partial} as aggregated; {@code declined} when nothing goes up (a gap)
 * @param text   the readable answer
 * @param claims the claims that go up, in order
 * @param gaps   the held answer's gaps, which go up with it whatever the decision (ADR-0024 §5); none when nothing
 *               goes up, because the node itself is then the gap
 */
public record FinalAnswer(String kind, String text, List<ClaimDraft> claims, List<Gap> gaps) {

    public FinalAnswer {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(text, "text");
        claims = List.copyOf(claims);
        gaps = List.copyOf(gaps);
    }

    /** The reviewer wrote the answer: their statement replaces the held claims, and the rest stay. */
    public static FinalAnswer rewrite(HeldDraft draft, String reviewerText, UUID reviewer) {
        return rewrite(draft, reviewerText, reviewer, Set.of());
    }

    /**
     * The reviewer wrote the answer for the held claims they could see (AC10).
     *
     * @param unseen held claims (indexes) whose sources the reviewer may not view
     */
    public static FinalAnswer rewrite(HeldDraft draft, String reviewerText, UUID reviewer, Set<Integer> unseen) {
        Objects.requireNonNull(reviewer, "reviewer");
        if (draft.heldClaims().isEmpty()) {
            throw new IllegalArgumentException("nothing is held, so there is nothing to rewrite");
        }
        checkUnseen(draft, unseen);
        List<Integer> replaced = draft.heldClaims().stream().filter(i -> !unseen.contains(i)).sorted().toList();
        if (replaced.isEmpty()) {
            throw new IllegalArgumentException("the reviewer can't see any held claim, so there is nothing to rewrite");
        }
        List<ClaimDraft> held = replaced.stream().map(draft.claims()::get).toList();
        Set<UUID> derivedFrom = new LinkedHashSet<>();
        Set<String> categories = new LinkedHashSet<>();
        held.forEach(claim -> {
            derivedFrom.addAll(claim.derivedFrom());
            categories.addAll(claim.categories());
        });
        ClaimDraft reviewed = new ClaimDraft(reviewerText.strip(),
                SensitivityLabel.strictest(held.stream().map(ClaimDraft::label).toList()),
                ClaimDraft.CATEGORIES.stream().filter(categories::contains).toList(),
                List.of(Map.of("type", "human", "userId", reviewer.toString()), node(draft.nodeTitle())),
                // It answers the question if anything it replaces did; replacing only asides keeps it aside (#29).
                List.copyOf(derivedFrom), held.stream().anyMatch(ClaimDraft::answersQuestion));

        // Unseen held claims stay where they were: nobody reviewed them, and the note says so.
        Set<Integer> keptIndexes = new LinkedHashSet<>(notHeld(draft));
        keptIndexes.addAll(unseen);
        List<ClaimDraft> claims = new ArrayList<>(kept(draft, keptIndexes));
        claims.add(reviewed);
        if (unseen.isEmpty()) {
            return new FinalAnswer(draft.kind(), render(claims, draft, null), claims, draft.gaps());
        }
        String note = unseenNote(unseen.size(), draft.nodeTitle());
        String text = render(claims, draft, note);
        claims.add(note(note, draft.nodeTitle()));
        return new FinalAnswer(draft.kind(), text, claims, draft.gaps());
    }

    /**
     * The reviewer approved what they could see; some held claims they couldn't (AC10). Everything goes up with a
     * note. With nothing unseen, the draft itself goes up instead, so there is no new version.
     */
    public static FinalAnswer approve(HeldDraft draft, Set<Integer> unseen) {
        checkUnseen(draft, unseen);
        if (unseen.isEmpty()) {
            throw new IllegalArgumentException("the reviewer saw every held claim: the draft itself goes up");
        }
        String note = unseenNote(unseen.size(), draft.nodeTitle());
        List<ClaimDraft> claims = new ArrayList<>(draft.claims());
        claims.add(note(note, draft.nodeTitle()));
        return new FinalAnswer(draft.kind(), draft.text() + "\n\n" + note, claims, draft.gaps());
    }

    private static void checkUnseen(HeldDraft draft, Set<Integer> unseen) {
        if (!draft.heldClaims().containsAll(unseen)) {
            throw new IllegalArgumentException("only held claims can be unseen");
        }
    }

    /** Counts, never quotes: the note goes where the unseen claims' readers may not be. */
    private static String unseenNote(int count, String nodeTitle) {
        return (count == 1 ? "1 statement" : count + " statements")
                + " went up unreviewed: the reviewer at " + nodeTitle + " can't see where "
                + (count == 1 ? "it comes" : "they come") + " from.";
    }

    private static ClaimDraft note(String text, String nodeTitle) {
        return new ClaimDraft(text, SensitivityLabel.INTERNAL, List.of(), List.of(node(nodeTitle)), List.of());
    }

    /** Nobody decided before the window ended: the timeout action decides what goes up. */
    public static FinalAnswer release(HeldDraft draft, TimeoutAction action) {
        TimeoutAction.Release release = action.apply(draft.claims().size(), draft.heldClaims(), draft.nodeTitle());
        if (!release.releasesAnswer()) {
            return new FinalAnswer("declined", release.note(), List.of(), List.of());
        }
        ClaimDraft note = note(release.note(), draft.nodeTitle());
        List<ClaimDraft> claims = new ArrayList<>(kept(draft, release.keptClaims()));
        if (release.keptClaims().size() == draft.claims().size()) {
            // Everything goes up: the text the aggregator wrote, conflicts included, then the note.
            claims.add(note);
            return new FinalAnswer(draft.kind(), draft.text() + "\n\n" + release.note(), claims, draft.gaps());
        }
        String text = render(claims, draft, release.note());
        claims.add(note);
        return new FinalAnswer(draft.kind(), text, claims, draft.gaps());
    }

    /**
     * The holder decided on tool-based claims, claim by claim, or nobody did before the deadline (ADR-0025 §4).
     * Claims that weren't held go up unchanged. An approved claim goes up as written and a rewritten one as the
     * holder's text, deriving from the original so it keeps its label and categories (the database re-checks this);
     * both record the holder. A withheld or undecided claim doesn't go up and is counted, never quoted, in a
     * {@code withheld} gap.
     *
     * <p>The text is always rebuilt from the claims that go up: the agent's own text may repeat what was held.
     *
     * @param claimIds the draft's claim ids, in order, so a rewrite can derive from its original
     * @param choices  by claim index; only held claims; a held claim without one is withheld. Empty at the deadline
     * @param reviewer the holder who decided; null when nobody did
     */
    public static FinalAnswer perClaim(HeldDraft draft, List<UUID> claimIds, Map<Integer, ClaimChoice> choices,
            UUID reviewer) {
        return perClaim(draft, claimIds, choices, reviewer, " withheld by their reviewer");
    }

    /** Why held claims went up undecided (#16): the gap says so, rather than "withheld by their reviewer". */
    public enum Unreviewed {
        /** The review was open and nobody decided before the deadline. */
        DEADLINE(" not reviewed before the deadline, so withheld"),
        /** Nobody could review them: no holder, or not the one whose access fetched the data. */
        NO_REVIEWER(" withheld: nobody could review them");

        private final String text;

        Unreviewed(String text) {
            this.text = text;
        }
    }

    /** Every held claim withheld, nobody having decided; the claims that weren't held go up. */
    public static FinalAnswer unreviewed(HeldDraft draft, List<UUID> claimIds, Unreviewed why) {
        return perClaim(draft, claimIds, Map.of(), null, why.text);
    }

    private static FinalAnswer perClaim(HeldDraft draft, List<UUID> claimIds, Map<Integer, ClaimChoice> choices,
            UUID reviewer, String withheldSuffix) {
        if (claimIds.size() != draft.claims().size()) {
            throw new IllegalArgumentException("one id per claim");
        }
        if (!draft.heldClaims().containsAll(choices.keySet())) {
            throw new IllegalArgumentException("only held claims can be decided");
        }
        if (!choices.isEmpty() && reviewer == null) {
            throw new IllegalArgumentException("a decision has a reviewer");
        }
        List<ClaimDraft> claims = new ArrayList<>();
        int withheld = 0;
        for (int i = 0; i < draft.claims().size(); i++) {
            ClaimDraft claim = draft.claims().get(i);
            if (!draft.heldClaims().contains(i)) {
                claims.add(claim);
                continue;
            }
            ClaimChoice choice = choices.getOrDefault(i, ClaimChoice.withhold());
            switch (choice.action()) {
                case APPROVE -> claims.add(new ClaimDraft(claim.text(), claim.label(), claim.categories(),
                        reviewed(claim, reviewer), claim.derivedFrom(), claim.answersQuestion()));
                case REWRITE -> claims.add(new ClaimDraft(choice.text(), claim.label(), claim.categories(),
                        reviewed(claim, reviewer), List.of(claimIds.get(i)), claim.answersQuestion()));
                case WITHHOLD -> withheld++;
            }
        }
        List<Gap> gaps = new ArrayList<>(draft.gaps());
        if (withheld > 0) {
            gaps.add(Gap.of(draft.nodeTitle(), Gap.Reason.WITHHELD, withheldText(withheld, withheldSuffix)));
        }
        if (claims.isEmpty()) {
            return new FinalAnswer("declined", withheldText(withheld, withheldSuffix) + ".", List.of(), gaps);
        }
        StringBuilder text = new StringBuilder();
        for (ClaimDraft claim : claims) {
            text.append("\n- ").append(claim.text()).append(" (").append(draft.nodeTitle());
            servers(claim).forEach(server -> text.append(", via ").append(server));
            text.append(')');
        }
        return new FinalAnswer(gaps.isEmpty() ? "answer" : "partial", text.toString().stripLeading(), claims, gaps);
    }

    private static List<Map<String, String>> reviewed(ClaimDraft claim, UUID reviewer) {
        List<Map<String, String>> sources = new ArrayList<>(claim.sources());
        sources.add(Map.of("type", "human", "userId", reviewer.toString()));
        return sources;
    }

    /** The tool servers a claim cites, by name only: never the repository, the item or a link (ADR-0025 §4). */
    private static List<String> servers(ClaimDraft claim) {
        return claim.sources().stream()
                .filter(source -> "tool".equals(source.get("type")))
                .map(source -> source.get("server"))
                .filter(Objects::nonNull)
                .distinct()
                .toList();
    }

    private static String withheldText(int count, String suffix) {
        return (count == 1 ? "1 statement" : count + " statements") + suffix;
    }

    private static Set<Integer> notHeld(HeldDraft draft) {
        Set<Integer> indexes = new LinkedHashSet<>();
        IntStream.range(0, draft.claims().size()).filter(i -> !draft.heldClaims().contains(i)).forEach(indexes::add);
        return indexes;
    }

    private static List<ClaimDraft> kept(HeldDraft draft, Set<Integer> indexes) {
        return IntStream.range(0, draft.claims().size()).filter(indexes::contains).mapToObj(draft.claims()::get)
                .toList();
    }

    /** One line per claim, as the aggregator writes them, then the note as a paragraph. */
    private static String render(List<ClaimDraft> claims, HeldDraft draft, String note) {
        // As the aggregator shows it (#29): what answers the question, then the rest under "Also said".
        StringBuilder text = new StringBuilder();
        List<ClaimDraft> answering = claims.stream().filter(ClaimDraft::answersQuestion).toList();
        List<ClaimDraft> aside = answering.isEmpty() ? List.of()
                : claims.stream().filter(claim -> !claim.answersQuestion()).toList();
        for (ClaimDraft claim : answering.isEmpty() ? claims : answering) {
            line(text, claim, draft.nodeTitle());
        }
        if (!aside.isEmpty()) {
            text.append("\n\nAlso said (").append(aside.size()).append("):");
            aside.forEach(claim -> line(text, claim, draft.nodeTitle()));
        }
        if (note != null) {
            text.append("\n\n").append(note);
        }
        return text.toString().stripLeading();
    }

    private static void line(StringBuilder text, ClaimDraft claim, String nodeTitle) {
        text.append("\n- ").append(claim.text()).append(" (").append(attribution(claim, nodeTitle)).append(')');
    }

    private static String attribution(ClaimDraft claim, String nodeTitle) {
        if (claim.sources().stream().anyMatch(source -> "human".equals(source.get("type")))) {
            return "reviewed at " + nodeTitle;
        }
        return String.join("; ", claim.sources().stream()
                .filter(source -> "node".equals(source.get("type")))
                .map(source -> source.get("title"))
                .toList());
    }

    private static Map<String, String> node(String title) {
        return Map.of("type", "node", "title", title);
    }
}
