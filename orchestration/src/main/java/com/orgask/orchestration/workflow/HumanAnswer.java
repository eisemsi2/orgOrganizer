package com.orgask.orchestration.workflow;

import java.util.UUID;

/** A person's reply to a human request, delivered to the task workflow as a signal. */
public record HumanAnswer(UUID requestId, UUID userId, String text, boolean declined) {}
