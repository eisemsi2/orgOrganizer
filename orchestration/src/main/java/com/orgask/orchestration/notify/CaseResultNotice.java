package com.orgask.orchestration.notify;

import com.orgask.orchestration.Gap;
import com.orgask.orchestration.Gaps;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A closed case, for the person who asked (FR-B13).
 *
 * @param status     the case's final status: answered, partially_answered, unanswered, cancelled or failed
 * @param answer     the final answer's text, if there is one
 * @param channelRef where the question was asked ({@code cases.channel_ref}), e.g. provider, team, channel, ts
 * @param gaps       what the final answer doesn't cover (ADR-0024)
 */
public record CaseResultNotice(
        UUID tenantId,
        UUID caseId,
        UUID askerUserId,
        String status,
        Optional<String> answer,
        Map<String, String> channelRef,
        List<Gap> gaps) {

    public CaseResultNotice {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(caseId, "caseId");
        Objects.requireNonNull(askerUserId, "askerUserId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(answer, "answer");
        channelRef = Map.copyOf(channelRef);
        gaps = List.copyOf(gaps);
    }

    /** A closed case whose answer covers everything asked. */
    public CaseResultNotice(UUID tenantId, UUID caseId, UUID askerUserId, String status, Optional<String> answer,
            Map<String, String> channelRef) {
        this(tenantId, caseId, askerUserId, status, answer, channelRef, List.of());
    }

    /** The answer as people read it: its text, then the "Not covered:" section when something is missing. */
    public Optional<String> readableAnswer() {
        Optional<String> section = Gaps.render(gaps);
        if (answer.isEmpty()) {
            return section;
        }
        return Optional.of(section.map(gaps -> answer.get() + "\n\n" + gaps).orElse(answer.get()));
    }
}
