package io.github.eisemsi2.orgorganizer.authz.sync;

import io.github.eisemsi2.orgorganizer.authz.ObjectRef;
import io.github.eisemsi2.orgorganizer.authz.Relationship;
import io.github.eisemsi2.orgorganizer.authz.RelationshipStore;
import io.github.eisemsi2.orgorganizer.authz.SubjectRef;
import io.github.eisemsi2.orgorganizer.authz.ZedToken;
import io.github.eisemsi2.orgorganizer.core.TenantId;
import io.github.eisemsi2.orgorganizer.persistence.TenantTransactions;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Applies pending {@code authz_outbox} rows of one tenant to SpiceDB.
 *
 * <p>For every object named by a pending row, reads the desired relationships from the
 * {@code authz_relationships} view and the current ones from SpiceDB, and writes the difference.
 * It syncs state rather than replaying events, so duplicate or out-of-order rows are harmless and a
 * crash between the SpiceDB write and the commit is repaired by the next run.
 *
 * <p>Rows are claimed with {@code FOR UPDATE SKIP LOCKED}, so several relay instances can run at once.
 * Retries and backoff will move to a Temporal workflow; until then a failure rolls back and the rows
 * stay pending for the next run.
 */
public final class AuthzOutboxRelay {

    /** SpiceDB's default limit on updates per WriteRelationships call. */
    static final int MAX_UPDATES_PER_WRITE = 1000;

    public record Result(int outboxRows, int objects, int touched, int deleted, Optional<ZedToken> zedToken) {
        static final Result NOTHING = new Result(0, 0, 0, 0, Optional.empty());
    }

    private record OutboxRow(long id, ObjectRef object) {}

    private final TenantTransactions transactions;
    private final RelationshipStore store;

    public AuthzOutboxRelay(TenantTransactions transactions, RelationshipStore store) {
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.store = Objects.requireNonNull(store, "store");
    }

    public Result processPending(TenantId tenant, int batchSize) {
        return transactions.inTenant(tenant, jdbc -> {
            List<OutboxRow> rows = jdbc.sql("""
                            select id, object_type, object_id
                            from authz_outbox
                            where processed_at is null and not_before <= now()
                            order by id
                            limit ?
                            for update skip locked""")
                    .param(batchSize)
                    .query((rs, n) -> new OutboxRow(rs.getLong("id"),
                            ObjectRef.of(rs.getString("object_type"), rs.getObject("object_id", UUID.class))))
                    .list();
            if (rows.isEmpty()) {
                return Result.NOTHING;
            }

            Set<ObjectRef> objects = new LinkedHashSet<>();
            rows.forEach(row -> objects.add(row.object()));

            List<Relationship> touch = new ArrayList<>();
            List<Relationship> delete = new ArrayList<>();
            for (ObjectRef object : objects) {
                RelationshipDiff diff = RelationshipDiff.between(desired(jdbc, object), store.read(object));
                touch.addAll(diff.touch());
                delete.addAll(diff.delete());
            }

            Optional<ZedToken> token = writeInChunks(touch, delete);

            jdbc.sql("""
                            update authz_outbox
                            set processed_at = now(), attempts = attempts + 1, last_error = null, zed_token = :token
                            where id in (:ids)""")
                    .param("token", token.map(ZedToken::value).orElse(null))
                    .param("ids", rows.stream().map(OutboxRow::id).toList())
                    .update();
            return new Result(rows.size(), objects.size(), touch.size(), delete.size(), token);
        });
    }

    private static List<Relationship> desired(JdbcClient jdbc, ObjectRef object) {
        return jdbc.sql("""
                        select resource_type, resource_id, relation, subject_type, subject_id, subject_relation, expires_at
                        from authz_relationships
                        where resource_type = ? and resource_id = ?""")
                .params(object.type(), UUID.fromString(object.id()))
                .query(AuthzOutboxRelay::mapRelationship)
                .list();
    }

    private static Relationship mapRelationship(ResultSet rs, int rowNum) throws SQLException {
        OffsetDateTime expiresAt = rs.getObject("expires_at", OffsetDateTime.class);
        return new Relationship(
                ObjectRef.of(rs.getString("resource_type"), rs.getObject("resource_id", UUID.class)),
                rs.getString("relation"),
                new SubjectRef(ObjectRef.of(rs.getString("subject_type"), rs.getObject("subject_id", UUID.class)),
                        rs.getString("subject_relation")),
                expiresAt == null ? null : expiresAt.toInstant());
    }

    private Optional<ZedToken> writeInChunks(List<Relationship> touch, List<Relationship> delete) {
        Optional<ZedToken> last = Optional.empty();
        int total = touch.size() + delete.size();
        for (int start = 0; start < total; start += MAX_UPDATES_PER_WRITE) {
            int end = Math.min(start + MAX_UPDATES_PER_WRITE, total);
            List<Relationship> touchChunk = slice(touch, start, end, 0);
            List<Relationship> deleteChunk = slice(delete, start, end, touch.size());
            Optional<ZedToken> token = store.write(touchChunk, deleteChunk);
            if (token.isPresent()) {
                last = token;
            }
        }
        return last;
    }

    /** The part of {@code list}, placed at {@code offset} in the combined sequence, that falls in [start, end). */
    private static List<Relationship> slice(List<Relationship> list, int start, int end, int offset) {
        int from = Math.max(start - offset, 0);
        int to = Math.min(end - offset, list.size());
        return from >= to ? List.of() : list.subList(from, to);
    }
}
