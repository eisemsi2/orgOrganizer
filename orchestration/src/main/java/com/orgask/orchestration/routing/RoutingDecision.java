package com.orgask.orchestration.routing;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** What a node does with a question (FR-B2). Every decision carries a human-readable reason (NFR-14). */
public sealed interface RoutingDecision {

    /** Longest question (or tailored sub-question) a task may carry. */
    int MAX_QUESTION_LENGTH = 4000;

    String reason();

    /**
     * Ask other nodes, then aggregate their answers.
     *
     * @param notAsked parts of the question no target is asked about, copied from the question; blank for a part that
     *                 couldn't be quoted (ADR-0024 §3a)
     */
    record Delegate(List<Target> targets, List<String> notAsked, String reason) implements RoutingDecision {
        /** Every part of the question goes to some target. */
        public Delegate(List<Target> targets, String reason) {
            this(targets, List.of(), reason);
        }

        public Delegate {
            if (targets.isEmpty()) {
                throw new IllegalArgumentException("a delegation needs at least one target");
            }
            targets = List.copyOf(targets);
            notAsked = List.copyOf(notAsked);
            Objects.requireNonNull(reason, "reason");
        }
    }

    /** Ask the human at this node. */
    record AskHuman(UUID userId, String reason) implements RoutingDecision {
        public AskHuman {
            Objects.requireNonNull(userId, "userId");
            Objects.requireNonNull(reason, "reason");
        }
    }

    /** The node's agent answers from its charter and tools. */
    record AnswerWithAgent(String reason) implements RoutingDecision {
        public AnswerWithAgent {
            Objects.requireNonNull(reason, "reason");
        }
    }

    /** Nobody here can answer. */
    record Decline(String reason) implements RoutingDecision {
        public Decline {
            Objects.requireNonNull(reason, "reason");
        }
    }

    /** One delegation target with the question tailored for it (FR-B3). */
    record Target(UUID nodeId, String question) {
        public Target {
            Objects.requireNonNull(nodeId, "nodeId");
            Objects.requireNonNull(question, "question");
        }
    }
}
