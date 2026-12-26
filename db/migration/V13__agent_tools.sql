-- V13: agents with tools over MCP; tool data held for its holder (ADR-0025, FR-E3/E4/E8).
--
--   mcp_servers.auth_kind  new 'user_token': each holder's own token, in user_credentials
--   user_credentials       a token reference belongs to exactly one user, across tenants
--   node_tools             explicit tool list, resource scopes, a label, and who granted them
--   tool_calls             every call an agent made or was refused: the evidence for review, and the audit record
--   claim_evidence         the quote each tool-based claim cites, kept apart from the claim so it never goes up
--   holds                  new trigger 'tool_data', resolved by decisions per claim
--   hold_claim_decisions   the holder's action on each held claim: approve, rewrite or withhold
--   responses.gaps         new reason 'withheld'
--
-- node_tools rows from before V13 never did anything: no code read the table. They have no granted_by, and V13
-- requires one, because tools act with the granting holder's credentials (ADR-0025 §1). They are deleted rather
-- than given a holder who never consented.
--
-- Reverse (loses every tool call, claim decision and tool grant):
--   drop table hold_claim_decisions; drop function hold_claim_decisions_check();
--   drop table claim_evidence; drop function claim_evidence_check();
--   drop table tool_calls;
--   delete from holds where 'tool_data' = any (triggered) or decision = 'per_claim';
--   alter table holds drop constraint holds_triggered_check, drop constraint holds_decision_check;
--   alter table holds add constraint holds_triggered_check
--       check (cardinality(triggered) > 0 and triggered <@ array['conflict']);
--   alter table holds add constraint holds_decision_check check (decision in ('approve', 'rewrite'));
--   alter table node_tools drop constraint node_tools_scopes_valid, drop constraint node_tools_tools_named,
--       drop column allowed_scopes, drop column label, drop column granted_by, drop column granted_at,
--       alter column allowed_tools drop not null;
--   drop function node_tool_scopes_valid(jsonb); drop function node_tool_names_valid(text[]);
--   alter table user_credentials drop constraint user_credentials_one_user_per_secret;
--   delete from mcp_servers where auth_kind = 'user_token';  (cascades to user_credentials and node_tools)
--   alter table mcp_servers drop constraint mcp_servers_auth_kind_check;
--   alter table mcp_servers add constraint mcp_servers_auth_kind_check
--       check (auth_kind in ('none', 'static_secret', 'oauth_on_behalf_of'));
--   then restore response_gaps_valid from V12 (rows with a 'withheld' gap must be changed first).

------------------------------------------------------------------------------
-- Servers and credentials
------------------------------------------------------------------------------

alter table mcp_servers drop constraint mcp_servers_auth_kind_check;
alter table mcp_servers add constraint mcp_servers_auth_kind_check
    check (auth_kind in ('none', 'static_secret', 'oauth_on_behalf_of', 'user_token'));

comment on column mcp_servers.auth_kind is
    'user_token: each node holder''s own token, from user_credentials (ADR-0025). static_secret is refused for agent tools.';

-- env:NAME names one environment variable of the OrgAsk server, the same for every tenant, so a reference may
-- belong to one user only, anywhere. Otherwise registering someone else's reference would act as them.
alter table user_credentials add constraint user_credentials_one_user_per_secret
    exclude using gist (secret_ref with =, user_id with <>);

------------------------------------------------------------------------------
-- Node tools
------------------------------------------------------------------------------

-- A scope list is an array of objects, each naming the same arguments with non-blank string values:
-- [{"owner": "acme", "repo": "payments-api"}, {"owner": "acme", "repo": "web"}]. Empty: no resource arguments.
create function node_tool_scopes_valid(p_scopes jsonb) returns boolean
    language sql immutable
as $$
    select case
        when jsonb_typeof(p_scopes) <> 'array' then false
        when exists (select 1 from jsonb_array_elements(p_scopes) s where jsonb_typeof(s) <> 'object') then false
        else not exists (
                select 1
                from jsonb_array_elements(p_scopes) s, jsonb_each(s) kv
                where jsonb_typeof(kv.value) <> 'string' or btrim(kv.value #>> '{}') = '')
            and not exists (select 1 from jsonb_array_elements(p_scopes) s where s = '{}'::jsonb)
            and (select count(distinct (select array_agg(k order by k) from jsonb_object_keys(s) k))
                 from jsonb_array_elements(p_scopes) s) <= 1
    end
$$;

-- At least one tool, every name non-blank.
create function node_tool_names_valid(p_tools text[]) returns boolean
    language sql immutable
as $$
    select cardinality(p_tools) > 0
        and not exists (select 1 from unnest(p_tools) t where t is null or btrim(t) = '')
$$;

delete from node_tools;

alter table node_tools
    alter column allowed_tools set not null,
    add constraint node_tools_tools_named check (node_tool_names_valid(allowed_tools)),
    add column allowed_scopes jsonb not null default '[]',
    add constraint node_tools_scopes_valid check (node_tool_scopes_valid(allowed_scopes)),
    add column label text not null default 'confidential'
        check (label in ('public', 'internal', 'confidential', 'restricted')),
    add column granted_by uuid not null,
    add column granted_at timestamptz not null default now(),
    add foreign key (tenant_id, granted_by) references users (tenant_id, id);

comment on column node_tools.allowed_tools is 'The tools the node''s agent may call. Required: there is no "every tool".';
comment on column node_tools.allowed_scopes is
    'Argument values every call must match one of (ADR-0025 §2). A tool lacking any scoped argument is never offered.';
comment on column node_tools.granted_by is
    'The holder who switched the tools on. They work only while this user still holds the node (ADR-0025 §1).';

------------------------------------------------------------------------------
-- Tool calls: the evidence
------------------------------------------------------------------------------

create table tool_calls (
    id                  uuid primary key,
    tenant_id           uuid not null,
    task_id             uuid not null,
    ordinal             smallint not null check (ordinal > 0),    -- the call's number in the answer, cited by claims
    mcp_server_id       uuid not null,
    tool                text not null check (btrim(tool) <> ''),
    arguments           jsonb not null check (jsonb_typeof(arguments) = 'object'),
    outcome             text not null check (outcome in ('ok', 'error', 'refused', 'timed_out')),
    fetched_as_user_id  uuid,                                     -- whose credentials made the call
    output              text not null default '' check (char_length(output) <= 16000),
    output_chars        int not null check (output_chars >= 0),    -- the full size, before the cut
    truncated           boolean not null default false,
    label               text not null check (label in ('public', 'internal', 'confidential', 'restricted')),
    created_at          timestamptz not null default now(),
    unique (tenant_id, id),
    unique (task_id, ordinal),
    foreign key (tenant_id, task_id) references tasks (tenant_id, id) on delete cascade,
    foreign key (tenant_id, mcp_server_id) references mcp_servers (tenant_id, id),
    foreign key (tenant_id, fetched_as_user_id) references users (tenant_id, id),
    -- a refused call reached no server: nobody's credentials, no output
    check ((outcome = 'refused') = (fetched_as_user_id is null)),
    check (outcome <> 'refused' or (output = '' and output_chars = 0)),
    check (truncated = (output_chars > char_length(output)))
);

create index tool_calls_task_idx on tool_calls (task_id);

comment on table tool_calls is
    'Every tool call of an agent answer (ADR-0025 §3), written once after the agent loop. Output is capped and may '
    'hold confidential data: only the holder who fetched it sees it in a review.';

------------------------------------------------------------------------------
-- Evidence: what each tool-based claim quotes
------------------------------------------------------------------------------

-- Not in claims.sources: sources go up with an approved or rewritten claim, and a rewrite exists to leave details
-- behind. Evidence is shown only in the review, to the holder whose token fetched it.
create table claim_evidence (
    tenant_id     uuid not null,
    claim_id      uuid not null,
    ordinal       smallint not null check (ordinal > 0),
    tool_call_id  uuid not null,
    quote         text not null check (btrim(quote) <> '' and char_length(quote) <= 300),
    primary key (claim_id, ordinal),
    foreign key (tenant_id, claim_id) references claims (tenant_id, id) on delete cascade,
    foreign key (tenant_id, tool_call_id) references tool_calls (tenant_id, id) on delete cascade
);

-- A quote comes from a call that ran for the claim's own task, and appears in its output (whitespace normalised,
-- as the agent's check does).
create function claim_evidence_check() returns trigger
    language plpgsql
as $$
begin
    if not exists (
        select 1
        from claims c
        join responses r on r.id = c.response_id
        join tool_calls tc on tc.id = new.tool_call_id
        where c.id = new.claim_id
          and tc.task_id = r.task_id
          and tc.outcome in ('ok', 'error')
          and position(regexp_replace(btrim(new.quote), '\s+', ' ', 'g')
                       in regexp_replace(tc.output, '\s+', ' ', 'g')) > 0
    ) then
        perform raise_check_violation('evidence must quote the output of a call that ran for the claim''s task');
    end if;
    return new;
end
$$;

create trigger claim_evidence_check
    before insert or update on claim_evidence
    for each row execute function claim_evidence_check();

------------------------------------------------------------------------------
-- Tool-data holds, decided per claim
------------------------------------------------------------------------------

alter table holds drop constraint holds_triggered_check;
alter table holds add constraint holds_triggered_check
    check (cardinality(triggered) > 0 and triggered <@ array['conflict', 'tool_data']);
alter table holds drop constraint holds_decision_check;
alter table holds add constraint holds_decision_check check (decision in ('approve', 'rewrite', 'per_claim'));

create table hold_claim_decisions (
    tenant_id   uuid not null,
    hold_id     uuid not null,
    claim_id    uuid not null,
    action      text not null check (action in ('approve', 'rewrite', 'withhold')),
    text        text,
    primary key (hold_id, claim_id),
    foreign key (tenant_id, hold_id) references holds (tenant_id, id) on delete cascade,
    foreign key (tenant_id, claim_id) references claims (tenant_id, id) on delete cascade,
    check ((action = 'rewrite') = (text is not null)),
    check (text is null or btrim(text) <> '')
);

-- Only a claim the hold holds can be decided, and decisions are final once the hold has closed: they are written
-- in the same transaction that resolves it.
create function hold_claim_decisions_check() returns trigger
    language plpgsql
as $$
declare
    v_hold  uuid := case when tg_op = 'DELETE' then old.hold_id else new.hold_id end;
begin
    if exists (select 1 from holds h where h.id = v_hold and h.state in ('resolved', 'released')) then
        perform raise_check_violation(format('hold %s is closed: its claim decisions are final', v_hold));
    end if;
    if tg_op = 'DELETE' then
        return old;
    end if;
    if not exists (select 1 from holds h where h.id = new.hold_id and new.claim_id = any (h.held_claim_ids)) then
        perform raise_check_violation(format('claim %s is not held by hold %s', new.claim_id, new.hold_id));
    end if;
    return new;
end
$$;

create trigger hold_claim_decisions_check
    before insert or update or delete on hold_claim_decisions
    for each row execute function hold_claim_decisions_check();

------------------------------------------------------------------------------
-- 'withheld' gaps
------------------------------------------------------------------------------

create or replace function response_gaps_valid(p_gaps jsonb) returns boolean
    language sql immutable
as $$
    select case
        when jsonb_typeof(p_gaps) <> 'array' then false
        else not exists (
            select 1
            from jsonb_array_elements(p_gaps) as gap
            where case
                when jsonb_typeof(gap) <> 'object' then true
                else (select count(*) from jsonb_object_keys(gap)) <> 3
                    or jsonb_typeof(gap -> 'node') is distinct from 'string'
                    or jsonb_typeof(gap -> 'reason') is distinct from 'string'
                    or jsonb_typeof(gap -> 'text') is distinct from 'string'
                    or btrim(gap ->> 'node') = ''
                    or gap ->> 'reason' not in ('not_covered', 'declined', 'timed_out', 'failed', 'withheld')
                    or char_length(gap ->> 'text') > 300
            end)
    end
$$;

------------------------------------------------------------------------------
-- Row-level security (pattern of V7)
------------------------------------------------------------------------------

do $$
declare
    t text;
begin
    foreach t in array array['tool_calls', 'claim_evidence', 'hold_claim_decisions']
    loop
        execute format('alter table %I enable row level security', t);
        execute format('alter table %I force row level security', t);
        execute format(
            'create policy tenant_isolation on %I using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant())',
            t);
    end loop;
end
$$;
