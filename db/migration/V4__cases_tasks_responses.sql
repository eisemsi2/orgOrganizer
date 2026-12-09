-- V4: cases, tasks, human-in-the-loop requests, responses, claims, declassifications.
--
-- Scope rule: a case lives in exactly one graph (its "scope"). Every task,
-- response and claim of the case carries the same graph_id, enforced by
-- composite foreign keys on (tenant_id, graph_id, ...). Content therefore
-- cannot move between a private graph and the canonical graph except through
-- an explicit declassification, which creates new rows in the target scope.

------------------------------------------------------------------------------
-- Cases
------------------------------------------------------------------------------

create table cases (
    id                 uuid primary key,
    tenant_id          uuid not null,
    graph_id           uuid not null,
    origin_node_id     uuid not null,
    asker_user_id      uuid not null,
    question           text not null,
    status             text not null default 'open'
                       check (status in ('open', 'answered', 'partially_answered', 'cancelled', 'failed')),
    limits             jsonb not null default '{}' check (jsonb_typeof(limits) = 'object'),
    channel_ref        jsonb,
    workflow_id        text unique,
    final_response_id  uuid,
    created_at         timestamptz not null default now(),
    closed_at          timestamptz,
    unique (tenant_id, id),
    unique (tenant_id, graph_id, id),
    foreign key (tenant_id, graph_id, origin_node_id) references nodes (tenant_id, graph_id, id) on delete cascade,
    foreign key (tenant_id, asker_user_id) references users (tenant_id, id),
    check ((status = 'open') = (closed_at is null))
);

create index cases_asker_idx on cases (tenant_id, asker_user_id, created_at desc);
create index cases_origin_idx on cases (origin_node_id);

comment on column cases.limits is 'Per-case limits: {"max_depth", "max_fan_out", "deadline", "budget_usd"}.';
comment on column cases.channel_ref is 'Where the conversation lives, e.g. {"provider": "slack", "team": "...", "channel": "...", "thread_ts": "..."}.';

create table case_shares (
    tenant_id   uuid not null,
    case_id     uuid not null,
    user_id     uuid not null,
    expires_at  timestamptz not null,
    created_by  uuid,
    created_at  timestamptz not null default now(),
    primary key (case_id, user_id),
    foreign key (tenant_id, case_id) references cases (tenant_id, id) on delete cascade,
    foreign key (tenant_id, user_id) references users (tenant_id, id),
    foreign key (tenant_id, created_by) references users (tenant_id, id)
);

------------------------------------------------------------------------------
-- Tasks (one node's work inside a case)
------------------------------------------------------------------------------

create table tasks (
    id                uuid primary key,
    tenant_id         uuid not null,
    graph_id          uuid not null,
    case_id           uuid not null,
    parent_task_id    uuid,
    caller_node_id    uuid,           -- assignee of the parent task; NULL for the root task
    assignee_node_id  uuid not null,
    question          text not null,
    state             text not null default 'created' check (state in (
                          'created', 'routing', 'answering_local', 'delegated', 'awaiting_human',
                          'aggregating', 'guard', 'awaiting_approval', 'escalated',
                          'submitted', 'declined', 'timed_out', 'cancelled')),
    depth             smallint not null check (depth between 0 and 32),
    routing_decision  jsonb,
    deadline          timestamptz,
    created_at        timestamptz not null default now(),
    updated_at        timestamptz not null default now(),
    unique (tenant_id, id),
    unique (tenant_id, graph_id, id),
    unique (tenant_id, id, assignee_node_id),
    unique (tenant_id, case_id, id, assignee_node_id),
    foreign key (tenant_id, graph_id, case_id) references cases (tenant_id, graph_id, id) on delete cascade,
    foreign key (tenant_id, graph_id, assignee_node_id) references nodes (tenant_id, graph_id, id),
    -- parent task is in the same case, and the caller IS the parent's assignee
    foreign key (tenant_id, case_id, parent_task_id, caller_node_id)
        references tasks (tenant_id, case_id, id, assignee_node_id) on delete cascade,
    check ((parent_task_id is null) = (caller_node_id is null)),
    check ((parent_task_id is null) = (depth = 0))
);

create unique index tasks_one_root_per_case on tasks (case_id) where parent_task_id is null;
create index tasks_assignee_open_idx on tasks (assignee_node_id)
    where state not in ('submitted', 'declined', 'timed_out', 'cancelled');

comment on column tasks.routing_decision is 'Router output with a human-readable reason (NFR-14).';

create function tasks_check_root() returns trigger
    language plpgsql
as $$
begin
    if new.parent_task_id is null
       and new.assignee_node_id <> (select origin_node_id from cases where id = new.case_id) then
        perform raise_check_violation('the root task must be assigned to the case''s origin node');
    end if;
    return new;
end
$$;

create trigger tasks_check_root
    before insert or update of assignee_node_id, parent_task_id on tasks
    for each row execute function tasks_check_root();

------------------------------------------------------------------------------
-- Responses
------------------------------------------------------------------------------

create table responses (
    id                   uuid primary key,
    tenant_id            uuid not null,
    graph_id             uuid not null,
    task_id              uuid not null,
    author_node_id       uuid not null,
    version              int not null default 1 check (version > 0),
    status               text not null default 'draft'
                         check (status in ('draft', 'submitted', 'superseded', 'retracted')),
    kind                 text not null default 'answer' check (kind in ('answer', 'partial', 'declined')),
    answer               text not null,
    confidence           numeric(3, 2) check (confidence between 0 and 1),
    produced_by          text not null
                         check (produced_by in ('human', 'agent', 'hybrid', 'integration', 'external_agent')),
    approved_by_user_id  uuid,
    autonomy_level       smallint check (autonomy_level between 0 and 4),
    model                text,
    cost                 jsonb,
    created_at           timestamptz not null default now(),
    submitted_at         timestamptz,
    unique (tenant_id, id),
    unique (tenant_id, graph_id, id),
    unique (task_id, version),
    foreign key (tenant_id, graph_id, task_id) references tasks (tenant_id, graph_id, id) on delete cascade,
    -- the author is the task's assignee
    foreign key (tenant_id, task_id, author_node_id) references tasks (tenant_id, id, assignee_node_id) on delete cascade,
    foreign key (tenant_id, approved_by_user_id) references users (tenant_id, id),
    check ((status = 'draft') = (submitted_at is null))
);

create unique index responses_one_current_per_task on responses (task_id) where status = 'submitted';

alter table cases
    add foreign key (tenant_id, graph_id, final_response_id)
        references responses (tenant_id, graph_id, id)
        on delete set null (final_response_id)
        deferrable initially deferred;

create table response_shares (
    tenant_id    uuid not null,
    response_id  uuid not null,
    user_id      uuid not null,
    expires_at   timestamptz not null,
    created_by   uuid,
    created_at   timestamptz not null default now(),
    primary key (response_id, user_id),
    foreign key (tenant_id, response_id) references responses (tenant_id, id) on delete cascade,
    foreign key (tenant_id, user_id) references users (tenant_id, id),
    foreign key (tenant_id, created_by) references users (tenant_id, id)
);

------------------------------------------------------------------------------
-- Claims: the unit of labelling and information-flow control
------------------------------------------------------------------------------

create table claims (
    id                      uuid primary key,
    tenant_id               uuid not null,
    graph_id                uuid not null,      -- the claim's scope, always the response's graph
    response_id             uuid not null,
    ordinal                 smallint not null check (ordinal >= 0),
    text                    text not null,
    label                   text not null check (label in ('public', 'internal', 'confidential', 'restricted')),
    categories              text[] not null default '{}'
                            check (categories <@ array['pii', 'hr', 'compensation', 'health', 'financial', 'legal']),
    sources                 jsonb not null default '[]' check (jsonb_typeof(sources) = 'array'),
    derived_from_claim_ids  uuid[] not null default '{}',
    unique (tenant_id, id),
    unique (response_id, ordinal),
    foreign key (tenant_id, graph_id, response_id) references responses (tenant_id, graph_id, id) on delete cascade
);

comment on column claims.derived_from_claim_ids is
    'Provenance: child claims this claim was aggregated from. Must be in the same scope; label and categories can only become stricter.';

-- Data-level flow control: aggregation can never lower a label, drop a
-- category, or pull a claim across scopes.
create function claims_check_derivation() returns trigger
    language plpgsql
as $$
declare
    v_expected  int;
    v_found     int;
    v_foreign   int;
    v_max_rank  int;
begin
    if cardinality(new.derived_from_claim_ids) = 0 then
        return new;
    end if;

    select count(distinct x) into v_expected from unnest(new.derived_from_claim_ids) x;

    select count(*), count(*) filter (where c.graph_id <> new.graph_id), max(label_rank(c.label))
    into v_found, v_foreign, v_max_rank
    from claims c
    where c.id = any (new.derived_from_claim_ids);

    if v_found <> v_expected then
        perform raise_check_violation('claim derives from unknown claims');
    end if;
    if v_foreign > 0 then
        perform raise_check_violation('claim derives from a claim in another scope; use declassification');
    end if;
    if label_rank(new.label) < v_max_rank then
        perform raise_check_violation(format('claim label "%s" is less restrictive than its sources', new.label));
    end if;
    if exists (
        select 1
        from claims c, unnest(c.categories) cat
        where c.id = any (new.derived_from_claim_ids) and not (cat = any (new.categories))
    ) then
        perform raise_check_violation('claim drops sensitivity categories of its sources');
    end if;
    return new;
end
$$;

create trigger claims_check_derivation
    before insert or update on claims
    for each row execute function claims_check_derivation();

------------------------------------------------------------------------------
-- Declassification (ADR-0010)
------------------------------------------------------------------------------

create table declassifications (
    id                   uuid primary key,
    tenant_id            uuid not null,
    source_graph_id      uuid not null,      -- recorded, no FK: survives purge of the private graph
    source_response_id   uuid,               -- NULL once the private graph is purged
    target_response_id   uuid not null unique,
    approved_by_user_id  uuid not null,
    note                 text,
    created_at           timestamptz not null default now(),
    foreign key (tenant_id, source_response_id) references responses (tenant_id, id)
        on delete set null (source_response_id),
    foreign key (tenant_id, target_response_id) references responses (tenant_id, id) on delete cascade,
    foreign key (tenant_id, approved_by_user_id) references users (tenant_id, id)
);

create function declassifications_check() returns trigger
    language plpgsql
as $$
declare
    v_src record;
    v_tgt record;
begin
    if tg_op = 'UPDATE' then
        -- Only the ON DELETE SET NULL of the source is allowed after creation.
        if (new.id, new.tenant_id, new.source_graph_id, new.target_response_id, new.approved_by_user_id, new.note, new.created_at)
           is distinct from
           (old.id, old.tenant_id, old.source_graph_id, old.target_response_id, old.approved_by_user_id, old.note, old.created_at)
           or new.source_response_id is not null then
            perform raise_check_violation('declassifications are immutable');
        end if;
        return new;
    end if;

    select r.graph_id, g.kind, g.status, g.owner_user_id, g.anchor_node_id
    into v_src
    from responses r join graphs g on g.id = r.graph_id
    where r.id = new.source_response_id;

    if not found then
        perform raise_check_violation('declassification source response not found');
    end if;
    if v_src.kind <> 'private' then
        perform raise_check_violation('only private-graph responses can be declassified');
    end if;
    if v_src.status <> 'active' then
        perform raise_check_violation('archived private graphs are read-only');
    end if;
    if new.approved_by_user_id <> v_src.owner_user_id then
        perform raise_check_violation('only the owner of the private graph can declassify');
    end if;

    select r.graph_id, r.author_node_id, g.kind
    into v_tgt
    from responses r join graphs g on g.id = r.graph_id
    where r.id = new.target_response_id;

    if v_tgt.kind <> 'canonical' then
        perform raise_check_violation('declassified copies must be published into the canonical graph');
    end if;
    if v_tgt.author_node_id <> v_src.anchor_node_id then
        perform raise_check_violation('a declassified copy must be authored by the private graph''s anchor node');
    end if;

    new.source_graph_id := v_src.graph_id;
    return new;
end
$$;

create trigger declassifications_check
    before insert or update on declassifications
    for each row execute function declassifications_check();

------------------------------------------------------------------------------
-- Human-in-the-loop requests (chat DMs, approvals, estimate confirmations)
------------------------------------------------------------------------------

create table hitl_requests (
    id                 uuid primary key,
    tenant_id          uuid not null,
    task_id            uuid not null,
    recipient_user_id  uuid not null,
    kind               text not null check (kind in ('answer', 'approve_draft', 'confirm_estimate', 'declassify')),
    draft_response_id  uuid,
    status             text not null default 'pending'
                       check (status in ('pending', 'completed', 'escalated', 'expired', 'cancelled')),
    channel            text not null check (channel in ('slack', 'teams', 'email', 'web')),
    channel_ref        jsonb,
    due_at             timestamptz,
    created_at         timestamptz not null default now(),
    completed_at       timestamptz,
    foreign key (tenant_id, task_id) references tasks (tenant_id, id) on delete cascade,
    foreign key (tenant_id, recipient_user_id) references users (tenant_id, id),
    foreign key (tenant_id, draft_response_id) references responses (tenant_id, id)
        on delete set null (draft_response_id),
    check ((status = 'completed') = (completed_at is not null)),
    check (kind not in ('approve_draft', 'confirm_estimate') or draft_response_id is not null)
);

create index hitl_requests_inbox_idx on hitl_requests (tenant_id, recipient_user_id) where status = 'pending';
create index hitl_requests_due_idx on hitl_requests (due_at) where status = 'pending';
