package com.orgask.orchestration.routing;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** What a node does with a question (FR-B2). Every decision carries a human-readable reason (NFR-14). */
public sealed interface RoutingDecision {

    /** Longest question (or tailored sub-question) a task may carry. */
    int MAX_QUESTION_LENGTH = 4000;

    String reason();

    /** Ask other nodes, then aggregate their answers. */
    record Delegate(List<Target> targets, String reason) implements RoutingDecision {
        public Delegate {
            if (targets.isEmpty()) {
                throw new IllegalArgumentException("a delegation needs at least one target");
            }
            targets = List.copyOf(targets);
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
