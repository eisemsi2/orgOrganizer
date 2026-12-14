package com.orgask.orchestration;

import java.time.Instant;
import java.util.UUID;

/**
 * An open request waiting for a person, as shown in their inbox.
 *
 * @param kind               {@code answer} (a question for them), {@code approve_draft} (their node's agent drafted
 *                           the answer, ADR-0023) or {@code review} (a held answer for them to decide, ADR-0022)
 * @param hasNotes           a question that comes with the agent's draft as notes (L1, ADR-0023)
 * @param agentCouldNotDraft why their node's agent couldn't draft the answer, when it tried; null otherwise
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
        Instant createdAt,
        boolean hasNotes,
        String agentCouldNotDraft) {}
