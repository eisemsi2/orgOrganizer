package com.orgask.authz.sync;

import com.orgask.authz.ObjectRef;
import com.orgask.authz.Relationship;
import com.orgask.authz.RelationshipStore;
import com.orgask.core.TenantId;
import com.orgask.persistence.TenantTransactions;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Whether SpiceDB knows the same about a company's org as the database: who is in it, its graphs and its positions. Not its cases and
 * answers, because those only grow (ADR-0038). It changes nothing: {@link AuthzOutboxRelay} does that.
 */
public final class OrgPermissions {

    /** @param different the objects of which SpiceDB knows less, more or something else */
    public record Comparison(int objects, int different) {}

    private final TenantTransactions transactions;
    private final RelationshipStore store;

    public OrgPermissions(TenantTransactions transactions, RelationshipStore store) {
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.store = Objects.requireNonNull(store, "store");
    }

    public Comparison compare(TenantId tenant) {
        Map<ObjectRef, List<Relationship>> wanted = transactions.inTenant(tenant, jdbc -> {
            // Also those without any relationship: SpiceDB may still know one
            List<ObjectRef> objects = jdbc.sql("""
                            select 'tenant' as type, id from tenants where id = ?
                            union all select 'graph', id from graphs
                            union all select 'node', id from nodes""")
                    .param(tenant.value())
                    .query((rs, row) -> ObjectRef.of(rs.getString("type"), rs.getObject("id", UUID.class))).list();
            Map<ObjectRef, List<Relationship>> known = jdbc.sql("select " + AuthzOutboxRelay.COLUMNS
                            + " from authz_relationships where resource_type in ('tenant', 'graph', 'node')")
                    .query(AuthzOutboxRelay::mapRelationship).list().stream().collect(Collectors.groupingBy(Relationship::resource));
            return objects.stream().collect(Collectors.toMap(object -> object, object -> known.getOrDefault(object, List.of())));
        });
        int different = 0;
        for (Map.Entry<ObjectRef, List<Relationship>> object : wanted.entrySet()) {
            if (!RelationshipDiff.between(object.getValue(), store.read(object.getKey())).isEmpty()) {
                different++;
            }
        }
        return new Comparison(wanted.size(), different);
    }
}
