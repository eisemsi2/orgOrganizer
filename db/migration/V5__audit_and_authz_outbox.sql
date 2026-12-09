-- V5: append-only audit log and the authorization outbox.

------------------------------------------------------------------------------
-- Audit log
------------------------------------------------------------------------------

create table audit_events (
    id             bigint generated always as identity primary key,
    tenant_id      uuid not null references tenants (id),
    occurred_at    timestamptz not null default now(),
    actor_kind     text not null check (actor_kind in ('user', 'agent', 'system')),
    actor_user_id  uuid,
    actor_node_id  uuid,
    action         text not null check (action ~ '^[a-z_]+(\.[a-z_]+)+$'),
    object_type    text not null,
    object_id      uuid not null,
    details        jsonb not null default '{}' check (jsonb_typeof(details) = 'object'),
    check (actor_kind <> 'user' or actor_user_id is not null)
);

create index audit_events_time_idx on audit_events (tenant_id, occurred_at desc);
create index audit_events_object_idx on audit_events (tenant_id, object_type, object_id);

comment on table audit_events is
    'Append-only. Object references are plain ids (no FKs) so purging a private graph never breaks the log. details must hold ids, reasons and decisions only, never private content.';
comment on column audit_events.action is 'Dotted verb, e.g. case.created, response.declassified, flow_guard.blocked.';

create function audit_events_append_only() returns trigger
    language plpgsql
as $$
begin
    raise exception using errcode = '42501', message = 'audit_events is append-only';
end
$$;

create trigger audit_events_no_update_delete
    before update or delete on audit_events
    for each row execute function audit_events_append_only();

create trigger audit_events_no_truncate
    before truncate on audit_events
    for each statement execute function audit_events_append_only();

------------------------------------------------------------------------------
-- Authorization outbox
--
-- Rows say "this object changed, resync it". The relay reads the desired
-- relationships for the object from the authz_relationships view (V6), reads
-- the current ones from SpiceDB, and applies the difference in one write.
-- Because it syncs *state* rather than replaying events, ordering and
-- duplicates don't matter, and a full rebuild is just a scan of the view.
------------------------------------------------------------------------------

create table authz_outbox (
    id            bigint generated always as identity primary key,
    tenant_id     uuid not null references tenants (id),
    object_type   text not null
                  check (object_type in ('tenant', 'graph', 'node', 'project', 'case', 'task', 'response')),
    object_id     uuid not null,
    not_before    timestamptz not null default now(),
    enqueued_at   timestamptz not null default now(),
    processed_at  timestamptz,
    attempts      int not null default 0,
    last_error    text,
    zed_token     text
);

create index authz_outbox_pending_idx on authz_outbox (tenant_id, not_before, id) where processed_at is null;

comment on column authz_outbox.not_before is
    'Earliest time to process. Used for assignments that start in the future (SpiceDB has expiration but no "valid from").';
comment on column authz_outbox.zed_token is 'ZedToken returned by SpiceDB; used for at_least_as_fresh checks after sensitive changes.';

-- Generic trigger: TG_ARGV[0] = object type, TG_ARGV[1] = column holding the object id.
create function authz_enqueue() returns trigger
    language plpgsql
as $$
declare
    v_type  text := tg_argv[0];
    v_col   text := tg_argv[1];
    v_new   jsonb := case when tg_op <> 'DELETE' then to_jsonb(new) end;
    v_old   jsonb := case when tg_op <> 'INSERT' then to_jsonb(old) end;
begin
    if v_new is not null then
        insert into authz_outbox (tenant_id, object_type, object_id)
        values ((v_new ->> 'tenant_id')::uuid, v_type, (v_new ->> v_col)::uuid);

        -- Assignments that start later need a resync when they start.
        if tg_table_name = 'node_assignments' and (v_new ->> 'starts_at')::timestamptz > now() then
            insert into authz_outbox (tenant_id, object_type, object_id, not_before)
            values ((v_new ->> 'tenant_id')::uuid, v_type, (v_new ->> v_col)::uuid, (v_new ->> 'starts_at')::timestamptz);
        end if;
    end if;

    if v_old is not null and (v_new is null or (v_old ->> v_col) is distinct from (v_new ->> v_col)) then
        insert into authz_outbox (tenant_id, object_type, object_id)
        values ((v_old ->> 'tenant_id')::uuid, v_type, (v_old ->> v_col)::uuid);
    end if;
    return null;
end
$$;

create trigger authz_enqueue after insert or delete or update of status, is_admin on users
    for each row execute function authz_enqueue('tenant', 'tenant_id');
create trigger authz_enqueue after insert or update or delete on graphs
    for each row execute function authz_enqueue('graph', 'id');
create trigger authz_enqueue after insert or update or delete on graph_shares
    for each row execute function authz_enqueue('graph', 'graph_id');
create trigger authz_enqueue after insert or delete or update of parent_id, graph_id on nodes
    for each row execute function authz_enqueue('node', 'id');
create trigger authz_enqueue after insert or update or delete on node_assignments
    for each row execute function authz_enqueue('node', 'node_id');
create trigger authz_enqueue after insert or update or delete on consult_links
    for each row execute function authz_enqueue('node', 'target_node_id');
create trigger authz_enqueue after insert or delete or update of lead_user_id on projects
    for each row execute function authz_enqueue('project', 'id');
create trigger authz_enqueue after insert or update or delete on project_nodes
    for each row execute function authz_enqueue('project', 'project_id');
create trigger authz_enqueue after insert or delete or update of origin_node_id, asker_user_id on cases
    for each row execute function authz_enqueue('case', 'id');
create trigger authz_enqueue after insert or update or delete on case_shares
    for each row execute function authz_enqueue('case', 'case_id');
create trigger authz_enqueue after insert or delete or update of case_id, assignee_node_id on tasks
    for each row execute function authz_enqueue('task', 'id');
create trigger authz_enqueue after insert or delete or update of status, author_node_id, task_id on responses
    for each row execute function authz_enqueue('response', 'id');
create trigger authz_enqueue after insert or update or delete on response_shares
    for each row execute function authz_enqueue('response', 'response_id');
