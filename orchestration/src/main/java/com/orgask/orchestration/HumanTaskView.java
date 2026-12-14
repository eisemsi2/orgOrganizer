package com.orgask.orchestration;

import java.time.Instant;
import java.util.UUID;

/**
 * An open request waiting for a person, as shown in their inbox.
 *
 * @param kind {@code answer} (a question for them) or {@code review} (a held answer for them to decide, ADR-0022)
 */
public record HumanTaskView(
        UUID requestId,
        String kind,
        UUID caseId,
        UUID taskId,
        String nodeTitle,
        String question,
        String status,
        Instant dueAt,
        Instant createdAt) {}
