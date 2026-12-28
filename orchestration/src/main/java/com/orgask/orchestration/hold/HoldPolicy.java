package com.orgask.orchestration.hold;

import com.orgask.graph.BindingKind;
import java.time.Duration;
import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * When a node's aggregated answer waits for review (ADR-0022 §1). A value object: copied onto the task when the node
 * routes, so the reserved time and the hold decision use the same policy.
 *
 * @param holdWhen  conditions, any of which holds the answer; empty means never hold
 * @param onTimeout overrides every condition's default when set
 * @param reserve   time kept back for the review
 */
public record HoldPolicy(Set<HoldCondition> holdWhen, Optional<TimeoutAction> onTimeout, Duration reserve) {

    /** The tenant default when none is configured: hold on conflict, each condition's own timeout, 4 hours. */
    public static final HoldPolicy DEFAULT = new HoldPolicy(Set.of(HoldCondition.CONFLICT), Optional.empty(),
            Duration.ofHours(4));

    public HoldPolicy {
        holdWhen = Set.copyOf(holdWhen);
        Objects.requireNonNull(onTimeout, "onTimeout");
        Objects.requireNonNull(reserve, "reserve");
        if (reserve.compareTo(Duration.ofMinutes(1)) < 0 || reserve.compareTo(Duration.ofDays(30)) > 0) {
            throw new IllegalArgumentException("reserve must be between 1 minute and 30 days");
        }
    }

    /**
     * Whether this answer is held, and how. Triggered conditions are those that match. Held claims are the union of
     * theirs. The timeout action is {@code onTimeout} if set, else the strictest default of the triggered conditions.
     */
    public Optional<Hold> check(HoldInput input) {
        Objects.requireNonNull(input, "input");
        Set<HoldCondition> triggered = holdWhen.stream()
                .filter(condition -> condition.matches(input))
                .collect(Collectors.toUnmodifiableSet());
        if (triggered.isEmpty()) {
            return Optional.empty(); // no condition matched (or the policy never holds): the answer goes up
        }

        Set<Integer> held = new HashSet<>();
        triggered.forEach(condition -> held.addAll(condition.heldClaims(input)));

        // The policy's own choice wins; otherwise the strictest default among what
        // triggered (ADR-0022 §5).
        TimeoutAction timeout = onTimeout.orElseGet(() -> TimeoutAction.strictest(
                triggered.stream().map(HoldCondition::defaultOnTimeout).toList()));

        return Optional.of(new Hold(triggered, held, timeout));
    }

    /**
     * Time the node keeps back from its children's deadline: 0 if the node can't hold or this policy never holds, else
     * {@code min(reserve, remainingMillis / 4)}.
     *
     * @param nodeCanHold     human or hybrid binding with a holder, and not the node the question was asked at
     * @param remainingMillis time until the node's own deadline (never negative)
     */
    public long reserveMillis(boolean nodeCanHold, long remainingMillis) {
        if (remainingMillis < 0) {
            throw new IllegalArgumentException("remainingMillis must not be negative");
        }
        if (!nodeCanHold || holdWhen.isEmpty()) {
            return 0;
        }
        return Math.min(reserve.toMillis(), remainingMillis / 4);
    }

    /**
     * Whether a node can hold at all (ADR-0022 §4): a person must be there to review, so only a human or hybrid node
     * with a holder, and never the node the question was asked at, whose answer goes straight to the asker. Nor a node
     * the asker holds (#28): they would review their own question's answer, and see its conflicts in it anyway.
     */
    public static boolean nodeCanHold(BindingKind binding, boolean hasHolder, boolean holderIsAsker, boolean origin) {
        boolean personBound = binding == BindingKind.HUMAN || binding == BindingKind.HYBRID;
        return personBound && hasHolder && !holderIsAsker && !origin;
    }
}
