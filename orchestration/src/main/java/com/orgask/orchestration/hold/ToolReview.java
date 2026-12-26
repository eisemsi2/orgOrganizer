package com.orgask.orchestration.hold;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * A tool-data review made quick (ADR-0025 §8a): held claims grouped by where their data came from, and decisions
 * per group, overridable per claim, resolved into the per-claim actions the hold accepts (approve, rewrite,
 * withhold). Nothing here decides for the holder: a claim with neither its own action nor its group's is left out,
 * and the hold withholds it.
 *
 * <p>Groups are computed from stored evidence, which never changes, so the review and the decision agree on them.
 */
public final class ToolReview {

    /** Group actions. A rewrite is per claim: one text can't stand in for several statements. */
    private static final Set<String> GROUP_ACTIONS = Set.of("approve", "summary", "withhold");

    private final List<HeldClaim> claims;
    private final List<Group> groups;

    /**
     * The label of the group of claims that cite nothing: held because a tool returned data (Q18), with no evidence to
     * show. The reviewer judges them from their text alone.
     */
    public static final String NO_SOURCE = "No source cited";

    /** @param claims the held claims, in the answer's order */
    public ToolReview(List<HeldClaim> claims) {
        this.claims = List.copyOf(claims);
        Map<Set<Source>, List<HeldClaim>> bySources = new LinkedHashMap<>();
        for (HeldClaim claim : this.claims) {
            bySources.computeIfAbsent(new TreeSet<>(claim.sources()), k -> new ArrayList<>()).add(claim);
        }
        List<Group> grouped = new ArrayList<>();
        for (Map.Entry<Set<Source>, List<HeldClaim>> entry : bySources.entrySet()) {
            List<Source> sources = List.copyOf(entry.getKey());
            grouped.add(new Group("g" + (grouped.size() + 1), sources.isEmpty() ? NO_SOURCE
                    : sources.stream().map(Source::label).collect(Collectors.joining(" + ")), sources,
                    entry.getValue().stream().map(HeldClaim::claimId).toList(),
                    (int) entry.getValue().stream().filter(c -> c.summary().isPresent()).count()));
        }
        this.groups = List.copyOf(grouped);
    }

    public List<Group> groups() {
        return groups;
    }

    /**
     * The per-claim actions a decision comes to.
     *
     * @param groupActions by group id: {@code approve}, {@code summary} or {@code withhold}
     * @param claimActions per claim: {@code approve}, {@code summary}, {@code rewrite} (with text) or {@code withhold};
     *                     overrides its group's
     * @return {@code approve}, {@code rewrite} (with text) or {@code withhold} per decided claim; a {@code summary}
     *         becomes a rewrite with the claim's summary, and a group's {@code summary} withholds a claim without one
     * @throws IllegalArgumentException when nothing is decided, or a group or claim isn't in this review, or an action
     *                                  doesn't apply
     */
    public List<Choice> resolve(Map<String, String> groupActions, List<Choice> claimActions) {
        Objects.requireNonNull(groupActions, "groupActions");
        Objects.requireNonNull(claimActions, "claimActions");
        if (groupActions.isEmpty() && claimActions.isEmpty()) {
            throw new IllegalArgumentException("decide at least one statement or group; the rest are withheld");
        }
        Map<UUID, HeldClaim> held = new LinkedHashMap<>();
        claims.forEach(claim -> held.put(claim.claimId(), claim));

        Map<UUID, Choice> own = new LinkedHashMap<>();
        for (Choice choice : claimActions) {
            if (choice == null || choice.claimId() == null || !held.containsKey(choice.claimId())) {
                throw new IllegalArgumentException("only the held statements can be decided");
            }
            if (own.put(choice.claimId(), choice) != null) {
                throw new IllegalArgumentException("statement " + choice.claimId() + " is decided twice");
            }
        }
        Map<String, Group> byId = new LinkedHashMap<>();
        groups.forEach(group -> byId.put(group.id(), group));
        Map<UUID, String> fromGroups = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : groupActions.entrySet()) {
            Group group = byId.get(entry.getKey());
            if (group == null) {
                throw new IllegalArgumentException("no group " + entry.getKey() + " in this review");
            }
            if (!GROUP_ACTIONS.contains(entry.getValue())) {
                throw new IllegalArgumentException("a group is approved, sent as summaries or withheld; rewrite "
                        + "statements one by one");
            }
            group.claimIds().forEach(id -> fromGroups.put(id, entry.getValue()));
        }

        List<Choice> resolved = new ArrayList<>();
        for (HeldClaim claim : held.values()) {
            Choice choice = own.get(claim.claimId());
            if (choice != null) {
                resolved.add(ownChoice(claim, choice));
            } else if (fromGroups.containsKey(claim.claimId())) {
                String action = fromGroups.get(claim.claimId());
                resolved.add(action.equals("summary")
                        ? claim.summary().map(text -> new Choice(claim.claimId(), "rewrite", text))
                                .orElseGet(() -> new Choice(claim.claimId(), "withhold", null))
                        : new Choice(claim.claimId(), action, null));
            }
        }
        return resolved;
    }

    /** A claim's own action; a summary becomes a rewrite with its text. Other checks are the hold's. */
    private static Choice ownChoice(HeldClaim claim, Choice choice) {
        if (!"summary".equals(choice.action())) {
            return choice;
        }
        if (choice.text() != null && !choice.text().isBlank()) {
            throw new IllegalArgumentException("a summary is sent as suggested; to change it, rewrite the statement");
        }
        return claim.summary().map(text -> new Choice(claim.claimId(), "rewrite", text))
                .orElseThrow(() -> new IllegalArgumentException("statement " + claim.claimId()
                        + " has no suggested summary"));
    }

    /**
     * Where tool data came from: a server, and the grant scope the call ran under (empty when the grant has none).
     * Ordered so a set of sources has one order, whatever order the claim cited them in.
     */
    public record Source(String server, Map<String, String> scope) implements Comparable<Source> {

        public Source {
            Objects.requireNonNull(server, "server");
            scope = Map.copyOf(scope);
        }

        /** {@code GitHub · acme/payments-api}: the scope's values in key order; the server alone without a scope. */
        public String label() {
            return scope.isEmpty() ? server : server + " · " + String.join("/", new TreeMap<>(scope).values());
        }

        @Override
        public int compareTo(Source other) {
            return label().compareTo(other.label()) != 0 ? label().compareTo(other.label())
                    : new TreeMap<>(scope).toString().compareTo(new TreeMap<>(other.scope).toString());
        }
    }

    /**
     * One held claim.
     *
     * @param sources the sources of the calls its evidence cites
     * @param summary the agent's suggested safe version, if one was kept (ADR-0025 §8b)
     */
    public record HeldClaim(UUID claimId, List<Source> sources, Optional<String> summary) {

        public HeldClaim {
            Objects.requireNonNull(claimId, "claimId");
            sources = List.copyOf(new HashSet<>(sources));
            Objects.requireNonNull(summary, "summary");
        }
    }

    /**
     * Claims whose data came from the same sources.
     *
     * @param id          {@code g1}, {@code g2}, … in the order of each group's first claim
     * @param withSummary how many of its claims have a suggested summary
     */
    public record Group(String id, String label, List<Source> sources, List<UUID> claimIds, int withSummary) {

        public Group {
            sources = List.copyOf(sources);
            claimIds = List.copyOf(claimIds);
        }
    }

    /**
     * An action on one claim.
     *
     * @param text a rewrite's text; null otherwise
     */
    public record Choice(UUID claimId, String action, String text) {}
}
