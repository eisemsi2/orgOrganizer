package com.orgask.orchestration;

import java.time.Instant;
import java.util.UUID;

/** An open question waiting for a person, as shown in their inbox. */
public record HumanTaskView(
        UUID requestId,
        UUID caseId,
        UUID taskId,
        String nodeTitle,
        String question,
        String status,
        Instant dueAt,
        Instant createdAt) {}
