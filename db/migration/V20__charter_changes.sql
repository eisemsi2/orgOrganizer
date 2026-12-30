-- V20: every stored charter knows the change it came from, and never changes (ADR-0035, FR-A5, #51).
--
--   charter_changes             one change of an org file's history (ADR-0034): number, time, author, how, and why
--   charter_versions.change_id  the change that made this version; null for versions from before V20 and for charters
--                               that were stored without a history
--   charter_versions            can't be changed or deleted any more, except its embedding, and together with its node
--
-- tasks.routing_decision gets a new field without a change here: "charters", {"<node id>": <version>}, what the router saw.
--
-- Reverse (loses who changed what and why; the texts stay):
--   drop trigger charter_versions_no_truncate on charter_versions; drop trigger charter_versions_same_graph on charter_versions;
--   drop trigger charter_versions_immutable on charter_versions;
--   alter table charter_versions drop column change_id;
--   drop table charter_changes;
--   drop function charter_versions_check_graph(); drop function charter_versions_immutable();
--   drop function charter_changes_immutable(); drop function charter_history_no_truncate();

create table charter_changes (
    id          uuid primary key,
    tenant_id   uuid not null,
    graph_id    uuid not null,
    number      int not null check (number > 0),
    made_at     timestamptz not null,
    made_by     text check (btrim(made_by) <> ''),
    how         text not null check (how in ('assistant', 'hand', 'restore')),
    reasons     text[] not null,
    created_at  timestamptz not null default now(),
    unique (tenant_id, id),
    -- A history can be started anew, and then there is another change 1.
    unique (graph_id, number, made_at),
    foreign key (tenant_id, graph_id) references graphs (tenant_id, id) on delete cascade
);

comment on table charter_changes is
    'Changes from the history next to an org file that made at least one stored charter. Changes that were never loaded are only in the file.';
comment on column charter_changes.reasons is
    'A run of charters.sh that goes on after its first charters were loaded is still the same change, and adds its reasons at the end.';
comment on column charter_changes.made_by is
    'The name from Git or as typed, not a user. It''s here and not in charter_versions, so that it can be erased.';

alter table charter_changes enable row level security;
alter table charter_changes force row level security;
create policy tenant_isolation on charter_changes
    using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());

alter table charter_versions
    add column change_id uuid,
    -- Deferred, because a purged graph takes both along, and in a restored backup its changes go first.
    add foreign key (tenant_id, change_id) references charter_changes (tenant_id, id) deferrable initially deferred;

create index charter_versions_change_idx on charter_versions (change_id) where change_id is not null;

-- FR-D2: nothing about a private graph shows up in the company's history, or the other way round.
create function charter_versions_check_graph() returns trigger
    language plpgsql
as $$
begin
    if not exists (select 1 from charter_changes c join nodes n on n.graph_id = c.graph_id
                   where c.id = new.change_id and n.id = new.node_id) then
        raise exception using errcode = '23514', message = 'a charter version can only come from a change of its own graph';
    end if;
    return new;
end
$$;

create trigger charter_versions_same_graph
    before insert on charter_versions
    for each row when (new.change_id is not null)
    execute function charter_versions_check_graph();

create function charter_versions_immutable() returns trigger
    language plpgsql
as $$
begin
    if tg_op = 'DELETE' then
        -- When a node is deleted, this cascades, and the node is gone already.
        if exists (select 1 from nodes where id = old.node_id) then
            raise exception using errcode = '42501', message = 'a charter version is deleted only together with its node';
        end if;
        return old;
    end if;
    if to_jsonb(new) - 'embedding' - 'embedding_model' is distinct from to_jsonb(old) - 'embedding' - 'embedding_model' then
        raise exception using errcode = '42501', message = 'a stored charter version never changes: add a new one';
    end if;
    return new;
end
$$;

create trigger charter_versions_immutable
    before update or delete on charter_versions
    for each row execute function charter_versions_immutable();

create function charter_changes_immutable() returns trigger
    language plpgsql
as $$
begin
    if tg_op = 'DELETE' then
        if exists (select 1 from graphs where id = old.graph_id) then
            raise exception using errcode = '42501', message = 'a change is deleted only together with its graph';
        end if;
        return old;
    end if;
    if new.made_by is distinct from old.made_by and new.made_by is not null
       or new.reasons[1:cardinality(old.reasons)] is distinct from old.reasons
       or to_jsonb(new) - 'made_by' - 'reasons' is distinct from to_jsonb(old) - 'made_by' - 'reasons' then
        raise exception using errcode = '42501', message = 'a change only gets further reasons, and its author can be erased';
    end if;
    return new;
end
$$;

create trigger charter_changes_immutable
    before update or delete on charter_changes
    for each row execute function charter_changes_immutable();

create function charter_history_no_truncate() returns trigger
    language plpgsql
as $$
begin
    raise exception using errcode = '42501', message = 'charter versions and changes are never deleted all at once';
end
$$;

create trigger charter_versions_no_truncate
    before truncate on charter_versions
    for each statement execute function charter_history_no_truncate();

create trigger charter_changes_no_truncate
    before truncate on charter_changes
    for each statement execute function charter_history_no_truncate();
