package com.orgask.orchestration;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Reads {@code responses.gaps} (V12, ADR-0024) back as {@link Gap}s, in stored order. The database has already checked
 * their shape, so they are built with the plain constructor. Callers must already be allowed to read the response.
 */
public final class GapQueries {

    private GapQueries() {}

    /** The gaps of one response; none if it has none or doesn't exist. */
    public static List<Gap> of(JdbcClient tx, UUID responseId) {
        return of(tx, List.of(responseId)).getOrDefault(responseId, List.of());
    }

    /** The gaps of each response that has any. */
    public static Map<UUID, List<Gap>> of(JdbcClient tx, Collection<UUID> responseIds) {
        if (responseIds.isEmpty()) {
            return Map.of();
        }
        record Row(UUID responseId, Gap gap) {}
        return tx.sql("""
                        select r.id, g.gap ->> 'node' as node, g.gap ->> 'reason' as reason, g.gap ->> 'text' as text
                        from responses r cross join lateral jsonb_array_elements(r.gaps) with ordinality as g (gap, ord)
                        where r.id = any (?::uuid[])
                        order by r.id, g.ord
                        """)
                .param(responseIds.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}")))
                .query((rs, row) -> new Row(rs.getObject("id", UUID.class), new Gap(rs.getString("node"),
                        Gap.Reason.valueOf(rs.getString("reason").toUpperCase(Locale.ROOT)), rs.getString("text"))))
                .list().stream()
                .collect(Collectors.groupingBy(Row::responseId, LinkedHashMap::new,
                        Collectors.mapping(Row::gap, Collectors.toList())));
    }
}
