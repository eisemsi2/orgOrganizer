package com.orgask.orchestration.draft;

import com.orgask.core.SensitivityLabel;
import com.orgask.orchestration.ClaimDraft;
import com.orgask.orchestration.StoredClaim;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * What goes up from a hybrid node when it isn't the draft itself (ADR-0023 §2 and §3). Pure: the activity stores
 * what this returns as a new version of the node's response; the draft stays as the feedback record (FR-C5).
 *
 * @param text   the readable answer
 * @param claims the claims that go up, in order
 */
public record DraftAnswer(String text, List<ClaimDraft> claims) {

    public DraftAnswer {
        Objects.requireNonNull(text, "text");
        claims = List.copyOf(claims);
    }

    /**
     * The person wrote the answer with the draft (L2) or notes (L1) in front of them: one claim in their words that
     * derives from every draft claim, so it can never be less sensitive than what they were shown.
     */
    public static DraftAnswer written(Draft draft, String personText, UUID person) {
        Objects.requireNonNull(person, "person");
        if (personText == null || personText.isBlank()) {
            throw new IllegalArgumentException("the answer is empty");
        }
        requireClaims(draft);
        Set<String> categories = new LinkedHashSet<>();
        draft.claims().forEach(claim -> categories.addAll(claim.categories()));
        String text = personText.strip();
        ClaimDraft written = new ClaimDraft(text,
                SensitivityLabel.strictest(draft.claims().stream().map(StoredClaim::label).toList()),
                ClaimDraft.CATEGORIES.stream().filter(categories::contains).toList(),
                List.of(Map.of("type", "human", "userId", person.toString()), node(draft.nodeTitle())),
                draft.claims().stream().map(StoredClaim::id).toList());
        return new DraftAnswer(text, List.of(written));
    }

    /** Nobody approved the L2 draft before the deadline: it goes up as it is, marked as not reviewed. */
    public static DraftAnswer released(Draft draft) {
        requireClaims(draft);
        List<ClaimDraft> claims = new ArrayList<>();
        for (StoredClaim claim : draft.claims()) {
            claims.add(new ClaimDraft(claim.text(), claim.label(), claim.categories(), List.of(node(draft.nodeTitle())),
                    List.of(claim.id())));
        }
        // The note quotes nothing from the draft, so it needs no stricter label than internal.
        String note = notReviewedNote(draft);
        claims.add(new ClaimDraft(note, SensitivityLabel.INTERNAL, List.of(), List.of(node(draft.nodeTitle())),
                List.of()));
        return new DraftAnswer(draft.text() + "\n\n" + note, claims);
    }

    /**
     * Nobody approved the L2 draft before the deadline, and some of its claims must stay behind (ADR-0025 §4; since Q18
     * all of them once a tool returned data, so nothing goes up): those
     * never go up unreviewed. The rest goes up marked, with the text rebuilt from it, because the agent's own text may
     * repeat what was left behind. The caller counts the left-out claims in a {@code withheld} gap. With every claim
     * left out, nothing goes up (no claims).
     *
     * @param toolClaims indexes of the draft's claims that stay behind
     */
    public static DraftAnswer released(Draft draft, Set<Integer> toolClaims) {
        if (toolClaims.isEmpty()) {
            return released(draft);
        }
        requireClaims(draft);
        if (toolClaims.stream().anyMatch(i -> i < 0 || i >= draft.claims().size())) {
            throw new IllegalArgumentException("tool claim index outside the draft");
        }
        List<ClaimDraft> claims = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < draft.claims().size(); i++) {
            if (toolClaims.contains(i)) {
                continue;
            }
            StoredClaim claim = draft.claims().get(i);
            claims.add(new ClaimDraft(claim.text(), claim.label(), claim.categories(), List.of(node(draft.nodeTitle())),
                    List.of(claim.id())));
            text.append("- ").append(claim.text()).append(" (").append(draft.nodeTitle()).append(")\n");
        }
        if (claims.isEmpty()) {
            return new DraftAnswer("", List.of());
        }
        String note = notReviewedNote(draft);
        claims.add(new ClaimDraft(note, SensitivityLabel.INTERNAL, List.of(), List.of(node(draft.nodeTitle())),
                List.of()));
        return new DraftAnswer(text + "\n" + note, claims);
    }

    private static String notReviewedNote(Draft draft) {
        return "Not reviewed: drafted by the agent at " + draft.nodeTitle() + "; nobody approved it before the deadline.";
    }

    /** With no claims, nothing would carry the draft's labels: {@code strictest} of none is public. */
    private static void requireClaims(Draft draft) {
        if (draft.claims().isEmpty()) {
            throw new IllegalArgumentException("a draft without claims");
        }
    }

    private static Map<String, String> node(String title) {
        return Map.of("type", "node", "title", title);
    }
}
