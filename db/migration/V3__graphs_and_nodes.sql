-- V3: graphs, nodes, assignments, consult links, charters, bindings,
-- integrations (LLM providers, MCP servers) and projects.

------------------------------------------------------------------------------
-- Graphs
------------------------------------------------------------------------------

create table graphs (
    id               uuid primary key,
    tenant_id        uuid not null references tenants (id),
    kind             text not null check (kind in ('canonical', 'private')),
    name             text not null,
    owner_user_id    uuid,                 -- private only
    anchor_node_id   uuid,                 -- private only: canonical node the owner holds
    status           text not null default 'active' check (status in ('active', 'archived')),
    archived_at      timestamptz,
    retention_until  timestamptz,          -- archived private graphs are purged after this
    created_at       timestamptz not null default now(),
    unique (tenant_id, id),
    foreign key (tenant_id, owner_user_id) references users (tenant_id, id),
    -- I4: canonical graphs have no owner/anchor and are never archived
    check (kind = 'private' or (owner_user_id is null and anchor_node_id is null and status = 'active')),
    check (kind = 'canonical' or (owner_user_id is not null and anchor_node_id is not null)),
    check ((status = 'archived') = (archived_at is not null and retention_until is not null))
);

create unique index graphs_one_canonical_per_tenant on graphs (tenant_id) where kind = 'canonical';
create index graphs_anchor_idx on graphs (anchor_node_id) where kind = 'private';

-- Read-only, expiring shares of a private graph (graph#member in SpiceDB).
create table graph_shares (
    tenant_id   uuid not null,
    graph_id    uuid not null,
    user_id     uuid not null,
    expires_at  timestamptz not null,
    created_by  uuid,
    created_at  timestamptz not null default now(),
    primary key (graph_id, user_id),
    foreign key (tenant_id, graph_id) references graphs (tenant_id, id) on delete cascade,
    foreign key (tenant_id, user_id) references users (tenant_id, id),
    foreign key (tenant_id, created_by) references users (tenant_id, id)
);

------------------------------------------------------------------------------
-- Nodes
------------------------------------------------------------------------------

create table nodes (
    id           uuid primary key,
    tenant_id    uuid not null,
    graph_id     uuid not null,
    parent_id    uuid,
    title        text not null,
    status       text not null default 'active' check (status in ('active', 'archived')),
    created_at   timestamptz not null default now(),
    archived_at  timestamptz,
    unique (tenant_id, id),
    unique (tenant_id, graph_id, id),
    foreign key (tenant_id, graph_id) references graphs (tenant_id, id) on delete cascade,
    -- I1: the parent is in the same tenant AND the same graph
    foreign key (tenant_id, graph_id, parent_id) references nodes (tenant_id, graph_id, id),
    check (parent_id <> id),
    check ((status = 'archived') = (archived_at is not null))
);

create unique index nodes_one_root_per_graph on nodes (graph_id) where parent_id is null;
create index nodes_parent_idx on nodes (parent_id);

-- Private graphs anchor to a node; added after `nodes` exists.
alter table graphs
    add foreign key (tenant_id, anchor_node_id) references nodes (tenant_id, id);

-- I2: no cycles, bounded depth. Serialized per graph with an advisory lock so
-- two concurrent moves can't create a cycle together.
create function nodes_check_hierarchy() returns trigger
    language plpgsql
as $$
declare
    v_cycle boolean;
    v_depth int;
begin
    if new.parent_id is null then
        return new;
    end if;

    perform pg_advisory_xact_lock(hashtextextended(new.graph_id::text, 0));

    with recursive ancestors (id, depth) as (
        select new.parent_id, 1
        union all
        select n.parent_id, a.depth + 1
        from nodes n
        join ancestors a on n.id = a.id
        where n.parent_id is not null and a.depth <= 64
    )
    select bool_or(id = new.id), max(depth) into v_cycle, v_depth from ancestors;

    if v_cycle then
        perform raise_check_violation(format('node %s: parent change would create a cycle', new.id));
    end if;
    if v_depth > 64 then
        perform raise_check_violation(format('node %s: hierarchy deeper than 64 levels', new.id));
    end if;
    return new;
end
$$;

create trigger nodes_check_hierarchy
    before insert or update of parent_id on nodes
    for each row execute function nodes_check_hierarchy();

create function node_graph_kind(p_node uuid) returns text
    language sql stable
as $$
    select g.kind from nodes n join graphs g on g.id = n.graph_id where n.id = p_node
$$;

------------------------------------------------------------------------------
-- Holders and delegates (with history)
------------------------------------------------------------------------------

create table node_assignments (
    id          uuid primary key,
    tenant_id   uuid not null,
    node_id     uuid not null,
    user_id     uuid not null,
    kind        text not null check (kind in ('holder', 'delegate')),
    starts_at   timestamptz not null default now(),
    ends_at     timestamptz,
    created_by  uuid,
    created_at  timestamptz not null default now(),
    foreign key (tenant_id, node_id) references nodes (tenant_id, id) on delete cascade,
    foreign key (tenant_id, user_id) references users (tenant_id, id),
    foreign key (tenant_id, created_by) references users (tenant_id, id),
    check (ends_at is null or ends_at > starts_at),
    check (kind = 'holder' or ends_at is not null),             -- delegation always expires
    -- at most one holder of a node at any point in time
    exclude using gist (node_id with =, tstzrange(starts_at, ends_at) with &&) where (kind = 'holder')
);

create index node_assignments_user_idx on node_assignments (user_id);

------------------------------------------------------------------------------
-- Consult links (node:target#consultable_by@node:source)
------------------------------------------------------------------------------

create table consult_links (
    tenant_id       uuid not null,
    graph_id        uuid not null,
    target_node_id  uuid not null,
    source_node_id  uuid not null,
    created_by      uuid,
    created_at      timestamptz not null default now(),
    primary key (target_node_id, source_node_id),
    -- I3: both ends in the same graph
    foreign key (tenant_id, graph_id, target_node_id) references nodes (tenant_id, graph_id, id) on delete cascade,
    foreign key (tenant_id, graph_id, source_node_id) references nodes (tenant_id, graph_id, id) on delete cascade,
    foreign key (tenant_id, created_by) references users (tenant_id, id),
    check (target_node_id <> source_node_id)
);

------------------------------------------------------------------------------
-- Charters (charter-as-code, versioned)
------------------------------------------------------------------------------

create table charter_versions (
    id               uuid primary key,
    tenant_id        uuid not null,
    node_id          uuid not null,
    version          int not null check (version > 0),
    spec             jsonb not null check (jsonb_typeof(spec) = 'object'),
    source_text      text,
    summary          text not null,
    embedding        vector,
    embedding_model  text,
    created_by       uuid,
    created_at       timestamptz not null default now(),
    unique (tenant_id, id),
    unique (node_id, version),
    foreign key (tenant_id, node_id) references nodes (tenant_id, id) on delete cascade,
    foreign key (tenant_id, created_by) references users (tenant_id, id),
    check ((embedding is null) = (embedding_model is null))
);

comment on column charter_versions.spec is 'Structured charter, validated by the app against the charter JSON Schema.';
comment on column charter_versions.source_text is 'Original YAML for charter-as-code round trips (Git sync).';
comment on column charter_versions.embedding is
    'Dimension depends on the tenant''s embedding model (BYO keys), so the column is untyped. Charter search is an exact scan per tenant (<= 5k nodes); add per-model expression HNSW indexes if needed.';

alter table nodes
    add column current_charter_version int,
    add foreign key (id, current_charter_version) references charter_versions (node_id, version)
        deferrable initially deferred;

------------------------------------------------------------------------------
-- Integrations: LLM providers (BYO keys), MCP servers, per-user credentials
------------------------------------------------------------------------------

create table llm_providers (
    id             uuid primary key,
    tenant_id      uuid not null references tenants (id),
    name           text not null,
    api_style      text not null check (api_style in ('openai_compatible', 'anthropic', 'other')),
    base_url       text,
    secret_ref     text not null,
    default_model  text,
    created_at     timestamptz not null default now(),
    unique (tenant_id, id),
    unique (tenant_id, name)
);

comment on column llm_providers.secret_ref is 'Reference into the secret store (Vault path, k8s secret, envelope id). Never the key itself.';

create table mcp_servers (
    id          uuid primary key,
    tenant_id   uuid not null references tenants (id),
    name        text not null,
    transport   text not null check (transport in ('streamable_http', 'stdio')),
    endpoint    text not null,
    auth_kind   text not null check (auth_kind in ('none', 'static_secret', 'oauth_on_behalf_of')),
    secret_ref  text,
    config      jsonb not null default '{}',
    created_at  timestamptz not null default now(),
    unique (tenant_id, id),
    unique (tenant_id, name),
    check ((auth_kind = 'static_secret') = (secret_ref is not null))
);

-- OAuth grants per user, so a node's agent acts with its holder's scopes (NFR-18).
create table user_credentials (
    tenant_id      uuid not null,
    user_id        uuid not null,
    mcp_server_id  uuid not null,
    secret_ref     text not null,
    scopes         text[] not null default '{}',
    expires_at     timestamptz,
    created_at     timestamptz not null default now(),
    primary key (user_id, mcp_server_id),
    foreign key (tenant_id, user_id) references users (tenant_id, id) on delete cascade,
    foreign key (tenant_id, mcp_server_id) references mcp_servers (tenant_id, id) on delete cascade
);

------------------------------------------------------------------------------
-- Bindings and tools
------------------------------------------------------------------------------

create table node_bindings (
    node_id          uuid primary key,
    tenant_id        uuid not null,
    kind             text not null check (kind in ('human', 'agent', 'hybrid', 'integration', 'external_agent', 'vacant')),
    autonomy_level   smallint not null default 0 check (autonomy_level between 0 and 4),
    shadow_mode      boolean not null default false,
    llm_provider_id  uuid,
    model            text,
    agent_config     jsonb not null default '{}' check (jsonb_typeof(agent_config) = 'object'),
    external_agent   jsonb,
    sla              interval,
    updated_by       uuid,
    updated_at       timestamptz not null default now(),
    foreign key (tenant_id, node_id) references nodes (tenant_id, id) on delete cascade,
    foreign key (tenant_id, llm_provider_id) references llm_providers (tenant_id, id),
    foreign key (tenant_id, updated_by) references users (tenant_id, id),
    check (kind not in ('human', 'vacant') or autonomy_level = 0),
    check (kind not in ('agent', 'hybrid') or llm_provider_id is not null),
    check ((kind = 'external_agent') = (external_agent is not null))
);

create table node_tools (
    tenant_id      uuid not null,
    node_id        uuid not null,
    mcp_server_id  uuid not null,
    allowed_tools  text[],              -- NULL = every tool the server exposes
    primary key (node_id, mcp_server_id),
    foreign key (tenant_id, node_id) references nodes (tenant_id, id) on delete cascade,
    foreign key (tenant_id, mcp_server_id) references mcp_servers (tenant_id, id) on delete cascade
);

------------------------------------------------------------------------------
-- Projects
------------------------------------------------------------------------------

create table projects (
    id             uuid primary key,
    tenant_id      uuid not null references tenants (id),
    name           text not null,
    status         text not null default 'active' check (status in ('active', 'done', 'archived')),
    lead_user_id   uuid,
    external_refs  jsonb not null default '[]' check (jsonb_typeof(external_refs) = 'array'),
    created_at     timestamptz not null default now(),
    unique (tenant_id, id),
    foreign key (tenant_id, lead_user_id) references users (tenant_id, id)
);

comment on column projects.external_refs is 'Links to tool sources, e.g. [{"mcp_server": "...", "ref": "JIRA-PROJ"}].';

create table project_nodes (
    tenant_id   uuid not null,
    project_id  uuid not null,
    node_id     uuid not null,
    primary key (project_id, node_id),
    foreign key (tenant_id, project_id) references projects (tenant_id, id) on delete cascade,
    foreign key (tenant_id, node_id) references nodes (tenant_id, id) on delete cascade
);

------------------------------------------------------------------------------
-- Cross-table rules that foreign keys can't express
------------------------------------------------------------------------------

create function graphs_check_private() returns trigger
    language plpgsql
as $$
begin
    if new.kind <> 'private' then
        return new;
    end if;
    if node_graph_kind(new.anchor_node_id) is distinct from 'canonical' then
        perform raise_check_violation('a private graph must be anchored at a canonical node');
    end if;
    -- On creation the owner must currently hold the anchor node.
    if tg_op = 'INSERT' and not exists (
        select 1 from node_assignments a
        where a.node_id = new.anchor_node_id and a.user_id = new.owner_user_id and a.kind = 'holder'
          and a.starts_at <= now() and (a.ends_at is null or a.ends_at > now())
    ) then
        perform raise_check_violation('the owner of a private graph must hold its anchor node');
    end if;
    if tg_op = 'UPDATE' and (new.anchor_node_id, new.owner_user_id, new.kind)
                             is distinct from (old.anchor_node_id, old.owner_user_id, old.kind) then
        perform raise_check_violation('owner, anchor and kind of a graph are immutable');
    end if;
    if tg_op = 'UPDATE' and old.status = 'archived' and new.status = 'active' then
        perform raise_check_violation('archived private graphs cannot be reactivated');
    end if;
    return new;
end
$$;

create trigger graphs_check_private
    before insert or update on graphs
    for each row execute function graphs_check_private();

create function graph_shares_check() returns trigger
    language plpgsql
as $$
begin
    if (select kind from graphs where id = new.graph_id) <> 'private' then
        perform raise_check_violation('only private graphs can be shared');
    end if;
    return new;
end
$$;

create trigger graph_shares_check
    before insert or update on graph_shares
    for each row execute function graph_shares_check();

-- Delegates (OOO cover) exist only on canonical nodes: they never get private graphs (D8).
create function node_assignments_check() returns trigger
    language plpgsql
as $$
begin
    if new.kind = 'delegate' and node_graph_kind(new.node_id) <> 'canonical' then
        perform raise_check_violation('delegates can only be assigned to canonical nodes');
    end if;
    return new;
end
$$;

create trigger node_assignments_check
    before insert or update on node_assignments
    for each row execute function node_assignments_check();

create function project_nodes_check() returns trigger
    language plpgsql
as $$
begin
    if node_graph_kind(new.node_id) <> 'canonical' then
        perform raise_check_violation('only canonical nodes can be project members');
    end if;
    return new;
end
$$;

create trigger project_nodes_check
    before insert or update on project_nodes
    for each row execute function project_nodes_check();

------------------------------------------------------------------------------
-- Private-graph archival (ADR-0016)
------------------------------------------------------------------------------

-- Archives active private graphs whose owner no longer holds the anchor node
-- (or is deactivated). Idempotent. Called by triggers below for immediate
-- changes, and periodically by a scheduled workflow for scheduled hand-overs.
create function archive_orphaned_private_graphs(p_anchor_node uuid default null) returns int
    language plpgsql
as $$
declare
    v_count int;
begin
    update graphs g
    set status = 'archived',
        archived_at = now(),
        retention_until = now() + make_interval(days => coalesce((t.settings ->> 'private_graph_retention_days')::int, 30))
    from tenants t
    where t.id = g.tenant_id
      and g.kind = 'private'
      and g.status = 'active'
      and (p_anchor_node is null or g.anchor_node_id = p_anchor_node)
      and not exists (
          select 1
          from node_assignments a
          join users u on u.id = a.user_id and u.status = 'active'
          where a.node_id = g.anchor_node_id and a.user_id = g.owner_user_id and a.kind = 'holder'
            and a.starts_at <= now() and (a.ends_at is null or a.ends_at > now())
      );
    get diagnostics v_count = row_count;
    return v_count;
end
$$;

create function archive_on_holder_change() returns trigger
    language plpgsql
as $$
declare
    v_row node_assignments := case when tg_op = 'DELETE' then old else new end;
begin
    if v_row.kind = 'holder' then
        perform archive_orphaned_private_graphs(v_row.node_id);
    end if;
    return null;
end
$$;

create trigger node_assignments_archive
    after insert or update or delete on node_assignments
    for each row execute function archive_on_holder_change();

create function archive_on_user_deactivation() returns trigger
    language plpgsql
as $$
begin
    perform archive_orphaned_private_graphs(null);
    return null;
end
$$;

create trigger users_archive
    after update of status on users
    for each row when (new.status = 'deactivated' and old.status = 'active')
    execute function archive_on_user_deactivation();

-- Hard-deletes archived private graphs past retention. Declassified copies
-- survive (they live in the canonical graph). Cases are deleted first so the
-- cascade never has to delete nodes that tasks still reference; the `cases`
-- table is created in V4, which is fine because plpgsql resolves names at run time.
create function purge_expired_private_graphs() returns int
    language plpgsql
as $$
declare
    v_ids uuid[];
begin
    select coalesce(array_agg(id), '{}') into v_ids
    from graphs
    where kind = 'private' and status = 'archived' and retention_until < now();

    delete from cases where graph_id = any (v_ids);
    delete from graphs where id = any (v_ids);
    return cardinality(v_ids);
end
$$;
