package com.orgask.orchestration.notify;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A closed case, for the person who asked (FR-B13).
 *
 * @param status     the case's final status: answered, partially_answered, cancelled or failed
 * @param answer     the final answer's text, if there is one
 * @param channelRef where the question was asked ({@code cases.channel_ref}), e.g. provider, team, channel, ts
 */
public record CaseResultNotice(
        UUID tenantId,
        UUID caseId,
        UUID askerUserId,
        String status,
        Optional<String> answer,
        Map<String, String> channelRef) {

    public CaseResultNotice {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(caseId, "caseId");
        Objects.requireNonNull(askerUserId, "askerUserId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(answer, "answer");
        channelRef = Map.copyOf(channelRef);
    }
}
