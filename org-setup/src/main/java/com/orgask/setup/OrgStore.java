package com.orgask.setup;

import com.orgask.core.Charter;
import com.orgask.core.TenantId;
import com.orgask.core.Uuid7;
import com.orgask.setup.OrgFile.AnsweredBy;
import com.orgask.setup.OrgFile.Model;
import com.orgask.setup.OrgFile.Position;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Reads the org from the database and applies changes to it, within one tenant's transaction. */
final class OrgStore {

    private final JdbcClient tx;
    private final TenantId tenant;
    private final CharterHistory history;

    /** @param history where the charters come from that it stores */
    OrgStore(JdbcClient tx, TenantId tenant, CharterHistory history) {
        this.tx = tx;
        this.tenant = tenant;
        this.history = history;
    }

    CurrentOrg read() {
        return new CurrentOrg(
                tx.sql("select name from tenants where id = ?").param(tenant.value()).query(String.class).optional(),
                tx.sql("select id, display_name, email, is_admin, status = 'active' as active from users order by created_at, id")
                        .query((rs, row) -> new CurrentOrg.Person(rs.getObject("id", UUID.class), rs.getString("display_name"),
                                rs.getString("email"), rs.getBoolean("is_admin"), rs.getBoolean("active"))).list(),
                tx.sql("select id, base_url, secret_ref, default_model, router_model, api_style from llm_providers order by created_at, id")
                        .query((rs, row) -> new CurrentOrg.Model(rs.getObject("id", UUID.class),
                                new Model(rs.getString("base_url"), rs.getString("secret_ref"),
                                        Optional.ofNullable(rs.getString("default_model")),
                                        Optional.ofNullable(rs.getString("router_model"))), rs.getString("api_style"))).list(),
                // Never a private graph: nobody but its owner may learn that it exists (ADR-0010).
                tx.sql("""
                                select n.id, n.parent_id, n.title, u.email as holder, c.summary,
                                       coalesce(b.kind, 'human') as kind, coalesce(b.autonomy_level, 0) as level,
                                       array(select p.email || ' on ' || to_char(a.starts_at, 'YYYY-MM-DD')
                                             from node_assignments a join users p on p.id = a.user_id
                                             where a.node_id = n.id and a.kind = 'holder' and a.starts_at > now()
                                             order by a.starts_at) as planned,
                                       array(select distinct p.email from node_assignments a join users p on p.id = a.user_id
                                             where a.node_id = n.id and a.kind = 'delegate' and a.ends_at > now()
                                             order by p.email) as delegates
                                from nodes n
                                join graphs g on g.id = n.graph_id and g.kind = 'canonical'
                                left join node_assignments a on a.node_id = n.id and a.kind = 'holder'
                                     and a.starts_at <= now() and (a.ends_at is null or a.ends_at > now())
                                left join users u on u.id = a.user_id
                                left join node_bindings b on b.node_id = n.id
                                left join lateral (select summary from charter_versions where node_id = n.id
                                                   order by version desc limit 1) c on true
                                where n.status = 'active'
                                order by n.created_at, n.id""")
                        .query((rs, row) -> new CurrentOrg.Position(rs.getObject("id", UUID.class),
                                Optional.ofNullable(rs.getObject("parent_id", UUID.class)), rs.getString("title"),
                                Optional.ofNullable(rs.getString("holder")), answeredBy(rs.getString("kind"), rs.getInt("level")),
                                Optional.ofNullable(rs.getString("summary")),
                                List.of((String[]) rs.getArray("planned").getArray()),
                                List.of((String[]) rs.getArray("delegates").getArray()))).list());
    }

    void apply(Change change) {
        switch (change) {
            case Change.NewCompany c -> {
                tx.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
                        .params(tenant.value(), slug(c.name()), c.name()).update();
                audit("company.created", "tenant", tenant.value(), Map.of());
            }
            case Change.CompanyRenamed c -> {
                tx.sql("update tenants set name = ? where id = ?").params(c.to(), tenant.value()).update();
                audit("company.renamed", "tenant", tenant.value(), Map.of("from", c.from(), "to", c.to()));
            }
            case Change.NewPerson c -> {
                UUID id = Uuid7.generate();
                tx.sql("insert into users (id, tenant_id, email, display_name, is_admin) values (?, ?, ?, ?, ?)")
                        .params(id, tenant.value(), c.person().email(), c.person().name(), c.person().admin()).update();
                audit("user.created", "user", id, Map.of());
            }
            case Change.PersonChanged c -> {
                tx.sql("""
                                update users set email = ?, display_name = ?, is_admin = ?, status = 'active', deactivated_at = null
                                where id = ?""")
                        .params(c.to().email(), c.to().name(), c.to().admin(), c.from().id()).update();
                audit("user.changed", "user", c.from().id(), Map.of("admin", Boolean.toString(c.to().admin()),
                        "wasActive", Boolean.toString(c.from().active())));
            }
            case Change.PersonLeaves c -> {
                tx.sql("update users set status = 'deactivated', deactivated_at = now() where id = ?").param(c.person().id())
                        .update();
                audit("user.deactivated", "user", c.person().id(), Map.of());
            }
            case Change.NewModel c -> {
                UUID id = Uuid7.generate();
                tx.sql("""
                                insert into llm_providers (id, tenant_id, name, api_style, base_url, secret_ref, default_model,
                                                           router_model)
                                values (?, ?, 'main', ?, ?, ?, ?, ?)""")
                        .params(id, tenant.value(), CurrentOrg.Model.API_STYLE, c.model().url(), c.model().key(), c.model().agents().orElse(null),
                                c.model().routing().orElse(null)).update();
                audit("model.changed", "llm_provider", id, Map.of("url", c.model().url(), "key", c.model().key()));
            }
            case Change.ModelChanged c -> {
                tx.sql("""
                                update llm_providers set base_url = ?, secret_ref = ?, default_model = ?, router_model = ?,
                                       api_style = ? where id = ?""")
                        .params(c.to().url(), c.to().key(), c.to().agents().orElse(null), c.to().routing().orElse(null),
                                CurrentOrg.Model.API_STYLE, c.from().id()).update();
                audit("model.changed", "llm_provider", c.from().id(), Map.of("url", c.to().url(), "key", c.to().key()));
            }
            case Change.NewPosition c -> create(c.position(), c.under());
            case Change.PositionRenamed c -> {
                tx.sql("update nodes set title = ? where id = ?").params(c.to(), c.id()).update();
                audit("node.renamed", "node", c.id(), Map.of("from", c.from(), "to", c.to()));
            }
            case Change.PositionMoved c -> {
                tx.sql("update nodes set parent_id = ? where id = ?").params(node(c.to()), c.id()).update();
                audit("node.moved", "node", c.id(), Map.of("from", c.from(), "to", c.to()));
            }
            case Change.HolderChanged c -> {
                end(c.id(), "holder");
                c.to().ifPresent(email -> startHolder(c.id(), email));
                audit("holder.changed", "node", c.id(), Map.of("plansCancelled", Integer.toString(c.planned().size())));
            }
            case Change.AnsweredByChanged c -> answeredBy(c.id(), c.from(), c.to());
            case Change.CharterChanged c -> charter(c.id(), c.title(), c.to());
            case Change.PositionRemoved c -> {
                end(c.id(), "holder");
                end(c.id(), "delegate");
                tx.sql("update nodes set status = 'archived', archived_at = now() where id = ?").param(c.id()).update();
                audit("node.archived", "node", c.id(), Map.of("title", c.title(),
                        "delegatesEnded", Integer.toString(c.delegates().size()),
                        "plansCancelled", Integer.toString(c.planned().size())));
            }
        }
    }

    private void create(Position position, Optional<String> under) {
        UUID id = Uuid7.generate();
        tx.sql("insert into nodes (id, tenant_id, graph_id, parent_id, title) values (?, ?, ?, ?, ?)")
                .params(id, tenant.value(), graph(), under.map(this::node).orElse(null), position.title()).update();
        audit("node.created", "node", id, Map.of("title", position.title()));
        position.holder().ifPresent(email -> {
            startHolder(id, email);
            audit("holder.changed", "node", id, Map.of());
        });
        if (position.answeredBy() != AnsweredBy.PERSON) {
            answeredBy(id, AnsweredBy.PERSON.toString(), position.answeredBy());
        }
        charter(id, position.title(), position.charter());
    }

    /** The company's own graph. It gets one with its first position. */
    private UUID graph() {
        return tx.sql("select id from graphs where kind = 'canonical'").query(UUID.class).optional().orElseGet(() -> {
            UUID id = Uuid7.generate();
            tx.sql("insert into graphs (id, tenant_id, kind, name) select ?, id, 'canonical', name from tenants where id = ?")
                    .params(id, tenant.value()).update();
            return id;
        });
    }

    /** Renames come before whatever refers to the new title, and titles are unique, so this finds the right one. */
    private UUID node(String title) {
        return tx.sql("select id from nodes where graph_id = ? and status = 'active' and lower(title) = lower(?)")
                .params(graph(), title).query(UUID.class).single();
    }

    /** Ends what is current, and takes back what hasn't begun: nobody ever had that, so there is no history to keep. */
    private void end(UUID node, String kind) {
        tx.sql("delete from node_assignments where node_id = ? and kind = ? and starts_at > now()").params(node, kind).update();
        tx.sql("""
                        update node_assignments set ends_at = now()
                        where node_id = ? and kind = ? and starts_at < now() and (ends_at is null or ends_at > now())""")
                .params(node, kind).update();
    }

    private void startHolder(UUID node, String email) {
        tx.sql("""
                        insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at)
                        select ?, tenant_id, ?, id, 'holder', now() from users where lower(email) = ?""")
                .params(Uuid7.generate(), node, email).update();
    }

    private static String kind(AnsweredBy answeredBy) {
        return switch (answeredBy) {
            case PERSON -> "human";
            case AGENT -> "agent";
            case AGENT_AND_PERSON -> "hybrid";
        };
    }

    /** An agent alone answers at once (L4); together with a person it drafts, and the person approves (L2, ADR-0023). */
    private static int level(AnsweredBy answeredBy) {
        return switch (answeredBy) {
            case PERSON -> 0;
            case AGENT -> 4;
            case AGENT_AND_PERSON -> 2;
        };
    }

    /** The file's words, if they say what the database has. */
    private static String answeredBy(String kind, int level) {
        return Stream.of(AnsweredBy.values()).filter(words -> kind(words).equals(kind)).findFirst()
                .map(words -> level(words) == level ? words.toString() : words + " at autonomy level " + level).orElse(kind);
    }

    private void answeredBy(UUID node, String from, AnsweredBy to) {
        tx.sql("""
                        insert into node_bindings (node_id, tenant_id, kind, autonomy_level, llm_provider_id)
                        values (:node, :tenant, :kind, :level, (select id from llm_providers where default_model is not null
                                                                order by router_model is null, created_at, id limit 1))
                        on conflict (node_id) do update
                            set kind = excluded.kind, autonomy_level = excluded.autonomy_level, external_agent = null,
                                llm_provider_id = coalesce(node_bindings.llm_provider_id, excluded.llm_provider_id),
                                updated_at = now()""")
                .param("node", node).param("tenant", tenant.value()).param("kind", kind(to)).param("level", level(to)).update();
        audit("node.answered_by", "node", node, Map.of("from", from, "to", to.toString()));
    }

    private void charter(UUID node, String title, Charter charter) {
        Optional<CharterChange> origin = history.origin(title, charter);
        int version = tx.sql("""
                        insert into charter_versions (id, tenant_id, node_id, version, spec, summary, change_id)
                        values (:id, :tenant, :node,
                                (select coalesce(max(version), 0) + 1 from charter_versions where node_id = :node),
                                jsonb_strip_nulls(jsonb_build_object('answers', :answers::text,
                                                                     'leavesToOthers', :leaves::text, 'knows', :knows::text)),
                                :summary, :change)
                        returning version""")
                .param("id", Uuid7.generate()).param("tenant", tenant.value()).param("node", node)
                .param("answers", charter.answers()).param("leaves", charter.leavesToOthers().orElse(null))
                .param("knows", charter.knows().orElse(null)).param("summary", charter.summary())
                .param("change", origin.map(this::stored).orElse(null)).query(Integer.class).single();
        Map<String, String> details = new HashMap<>(Map.of("version", Integer.toString(version)));
        origin.ifPresent(change -> details.putAll(Map.of("change", Integer.toString(change.number()), "how", how(change))));
        audit("charter.changed", "node", node, details);
    }

    /**
     * The change is there once for all charters that it made, also those loaded later. If its run of charters.sh went on in between, it
     * has further reasons now, unless they were erased: this history can be older than that.
     */
    private UUID stored(CharterChange change) {
        tx.sql("""
                        insert into charter_changes (id, tenant_id, graph_id, number, made_at, made_by, how, reasons)
                        values (?, ?, ?, ?, ?, ?, ?, ?::text[])
                        on conflict (graph_id, number, made_at) do update set reasons = excluded.reasons
                            where charter_changes.reasons_erased_at is null and excluded.reasons <> charter_changes.reasons
                            and excluded.reasons[1:cardinality(charter_changes.reasons)] = charter_changes.reasons""")
                .params(Uuid7.generate(), tenant.value(), graph(), change.number(), change.at(), change.who().isBlank() ? null : change.who(), how(change),
                        change.why().toArray(String[]::new)).update();
        return tx.sql("select id from charter_changes where graph_id = ? and number = ? and made_at = ?")
                .params(graph(), change.number(), change.at()).query(UUID.class).single();
    }

    private static String how(CharterChange change) {
        return change.how().name().toLowerCase(Locale.ROOT);
    }

    /** @param details never a person's name or email: people can ask to be erased, and the audit log can't change */
    void audit(String action, String objectType, UUID object, Map<String, String> details) {
        List<String> keys = details.keySet().stream().sorted().toList();
        tx.sql("""
                        insert into audit_events (tenant_id, actor_kind, action, object_type, object_id, details)
                        values (?, 'system', ?, ?, ?,
                                jsonb_object(?::text[], ?::text[]) || jsonb_build_object('source', 'org_file'))""")
                .params(tenant.value(), action, objectType, object, keys.toArray(String[]::new),
                        keys.stream().map(details::get).toArray(String[]::new)).update();
    }

    /** The company's name as the database wants it for its short name: letters, digits and hyphens. */
    private static String slug(String company) {
        String slug = company.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        return slug.length() < 2 ? "company" : slug.substring(0, Math.min(slug.length(), 63));
    }
}
