package com.orgask.orchestration.workflow;

import com.orgask.authz.Authorizer;
import com.orgask.authz.Consistency;
import com.orgask.authz.ObjectRef;
import com.orgask.authz.SubjectRef;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Which claims of a held answer its reviewer may see (ADR-0022 §3, AC10). A claim is seen only if the reviewer may
 * {@code view} every response it derives from. A child's answer stays as private as it was, even from the person
 * deciding what goes up. Today a node's holder manages its children and sees them all. A reorg, or category
 * restrictions later (FR-D7), narrow it.
 *
 * <p>The inbox uses it to show the claims, and the {@code decideHold} activity uses it again, so a decision covers
 * what the reviewer may see when it is recorded.
 */
public final class ReviewVisibility {

    private final Authorizer authorizer;

    public ReviewVisibility(Authorizer authorizer) {
        this.authorizer = Objects.requireNonNull(authorizer);
    }

    /**
     * Each claim of the draft, mapped to the responses of the child claims it derives from. A claim that derives from
     * nothing (a note the node wrote) maps to no response and is always seen.
     */
    public static Map<UUID, Set<UUID>> sources(JdbcClient tx, UUID draftResponseId) {
        Map<UUID, Set<UUID>> sources = new LinkedHashMap<>();
        tx.sql("""
                        select c.id, src.response_id
                        from claims c
                        left join lateral unnest(c.derived_from_claim_ids) d(claim_id) on true
                        left join claims src on src.id = d.claim_id
                        where c.response_id = ?
                        order by c.ordinal""")
                .param(draftResponseId)
                .query((rs, row) -> {
                    Set<UUID> responses = sources.computeIfAbsent(rs.getObject("id", UUID.class),
                            id -> new LinkedHashSet<>());
                    UUID response = rs.getObject("response_id", UUID.class);
                    if (response != null) {
                        responses.add(response);
                    }
                    return 0;
                })
                .list();
        return sources;
    }

    /**
     * The claims {@code user} may not see. Asks SpiceDB once per source response, fully consistent, so a reorg that
     * took access away counts at once. Call it outside any database transaction.
     */
    public Set<UUID> unseen(Map<UUID, Set<UUID>> sources, UUID user) {
        Map<UUID, Boolean> viewable = new HashMap<>();
        return sources.entrySet().stream()
                .filter(claim -> !claim.getValue().stream().allMatch(response -> viewable.computeIfAbsent(response,
                        id -> authorizer.check(ObjectRef.of("response", id), "view", SubjectRef.user(user),
                                Consistency.fullyConsistent()))))
                .map(Map.Entry::getKey)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
