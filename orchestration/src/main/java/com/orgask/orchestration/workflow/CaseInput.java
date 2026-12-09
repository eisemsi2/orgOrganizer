package com.orgask.orchestration.workflow;

import java.util.UUID;

public record CaseInput(UUID tenantId, UUID caseId, UUID rootTaskId, CaseLimits limits, long deadlineEpochMillis) {}
