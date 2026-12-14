-- V10: aggregation holds (ADR-0022, FR-B14) and a tenant default case timeout (FR-B6).
--
-- A node's aggregated answer can wait for its owner's review before it goes up.
--   hold_policies  when a node holds: per node, or the tenant default (node_id null)
--   tasks.hold_policy  the policy copied onto the task when it routed (snapshot)
--   holds          one per held task: its state, what is held, and how it ended
--   hitl_requests  new kind 'review'
--   tenants.default_case_timeout  used for cases asked without an explicit timeout
--
-- Only the 'conflict' condition is built. The other conditions in ADR-0022 widen the
-- CHECKs on hold_policies.hold_when and holds.triggered in the migration that builds them,
-- so the database never accepts a condition the code can't evaluate.
--
-- Reverse (loses every policy and hold):
--   drop table holds; drop function holds_check_transition();
--   drop table hold_policies;
--   alter table tasks drop column hold_policy;
--   alter table responses drop constraint responses_tenant_task_id_key;
--   delete from hitl_requests where kind = 'review';
--   alter table hitl_requests drop constraint hitl_requests_review_has_draft;
--   alter table hitl_requests drop constraint hitl_requests_kind_check;
--   alter table hitl_requests add constraint hitl_requests_kind_check
--       check (kind in ('answer', 'approve_draft', 'confirm_estimate', 'declassify'));
--   alter table tenants drop column default_case_timeout;

alter table tenants
    add column default_case_timeout interval
        check (default_case_timeout between interval '1 minute' and interval '30 days');

comment on column tenants.default_case_timeout is
    'Timeout of a case asked without one (FR-B6). Null means 3 days.';

------------------------------------------------------------------------------
-- Hold policies
------------------------------------------------------------------------------

create table hold_policies (
    id          uuid primary key,
    tenant_id   uuid not null,
    node_id     uuid,                       -- null: the tenant default
    hold_when   text[] not null default '{conflict}' check (hold_when <@ array['conflict']),
    on_timeout  text check (on_timeout in ('release_marked', 'withhold_held', 'withhold_all')),
    reserve     interval not null default interval '4 hours'
                check (reserve between interval '1 minute' and interval '30 days'),
    updated_by  uuid not null,
    updated_at  timestamptz not null default now(),
    unique (tenant_id, id),
    foreign key (tenant_id, node_id) references nodes (tenant_id, id) on delete cascade,
    foreign key (tenant_id, updated_by) references users (tenant_id, id)
);

create unique index hold_policies_one_per_node on hold_policies (tenant_id, node_id) where node_id is not null;
create unique index hold_policies_one_default on hold_policies (tenant_id) where node_id is null;

comment on column hold_policies.on_timeout is
    'Null: the strictest default of the conditions that triggered (ADR-0022 §5).';

alter table tasks
    add column hold_policy jsonb check (jsonb_typeof(hold_policy) = 'object');

comment on column tasks.hold_policy is
    'Policy snapshot taken when the task routed; null when its node can''t hold (not human-owned, or the origin). '
    'The reserved time and the hold decision both use it (ADR-0022 §1).';

------------------------------------------------------------------------------
-- Holds
------------------------------------------------------------------------------

-- A hold's draft and final responses must belong to the hold's task.
alter table responses add constraint responses_tenant_task_id_key unique (tenant_id, task_id, id);

create table holds (
    id                 uuid primary key,
    tenant_id          uuid not null,
    task_id            uuid not null,
    draft_response_id  uuid not null,       -- the aggregated answer, kept as a draft while held
    state              text not null default 'held'
                       check (state in ('held', 'awaiting_review', 'escalated', 'resolved', 'released')),
    triggered          text[] not null check (cardinality(triggered) > 0 and triggered <@ array['conflict']),
    held_claim_ids     uuid[] not null default '{}',
    conflicts          jsonb not null default '[]' check (jsonb_typeof(conflicts) = 'array'),
    on_timeout         text not null check (on_timeout in ('release_marked', 'withhold_held', 'withhold_all')),
    window_ends_at     timestamptz not null,
    decision           text check (decision in ('approve', 'rewrite')),
    decided_by         uuid,
    final_response_id  uuid,                -- what went up; for withhold_all, a 'declined' response with the note
    created_at         timestamptz not null default now(),
    closed_at          timestamptz,
    unique (tenant_id, id),
    unique (task_id),
    foreign key (tenant_id, task_id, draft_response_id) references responses (tenant_id, task_id, id) on delete cascade,
    foreign key (tenant_id, task_id, final_response_id) references responses (tenant_id, task_id, id),
    foreign key (tenant_id, decided_by) references users (tenant_id, id),
    check ((state in ('resolved', 'released')) = (closed_at is not null)),
    check ((state = 'resolved') = (decision is not null)),
    check ((decision is null) = (decided_by is null))
);

comment on column holds.conflicts is
    'The conflicts shown to the reviewer: [{"claim_id": uuid, "confidence": 0..1}]. Confidence never decides whether to hold.';

-- The same transition table as HoldMachine (ADR-0022 §7). A hold starts 'held', ends exactly
-- once, and never changes what it holds.
create function holds_check_transition() returns trigger
    language plpgsql
as $$
begin
    if tg_op = 'INSERT' then
        if new.state <> 'held' then
            perform raise_check_violation('a hold starts in state held');
        end if;
        return new;
    end if;

    if old.state in ('resolved', 'released') then
        perform raise_check_violation(format('hold %s is already %s', old.id, old.state));
    end if;
    if not ((old.state = 'held' and new.state = 'awaiting_review')
            or (old.state in ('awaiting_review', 'escalated') and new.state in ('escalated', 'resolved', 'released'))) then
        perform raise_check_violation(format('a hold can''t go from %s to %s', old.state, new.state));
    end if;
    if (new.tenant_id, new.task_id, new.draft_response_id, new.triggered, new.held_claim_ids, new.conflicts,
        new.on_timeout, new.window_ends_at, new.created_at)
       is distinct from
       (old.tenant_id, old.task_id, old.draft_response_id, old.triggered, old.held_claim_ids, old.conflicts,
        old.on_timeout, old.window_ends_at, old.created_at) then
        perform raise_check_violation('what a hold holds can''t change');
    end if;
    return new;
end
$$;

create trigger holds_check_transition
    before insert or update on holds
    for each row execute function holds_check_transition();

------------------------------------------------------------------------------
-- Review requests
------------------------------------------------------------------------------

alter table hitl_requests drop constraint hitl_requests_kind_check;
alter table hitl_requests add constraint hitl_requests_kind_check
    check (kind in ('answer', 'approve_draft', 'confirm_estimate', 'declassify', 'review'));
alter table hitl_requests add constraint hitl_requests_review_has_draft
    check (kind <> 'review' or draft_response_id is not null);

------------------------------------------------------------------------------
-- Row-level security (pattern of V7)
------------------------------------------------------------------------------

do $$
declare
    t text;
begin
    foreach t in array array['hold_policies', 'holds']
    loop
        execute format('alter table %I enable row level security', t);
        execute format('alter table %I force row level security', t);
        execute format(
            'create policy tenant_isolation on %I using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant())',
            t);
    end loop;
end
$$;
