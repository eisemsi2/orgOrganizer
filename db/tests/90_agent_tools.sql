-- Agents with tools (ADR-0025): credentials, node tools, tool calls, tool-data holds and 'withheld' gaps.
begin;
set constraints all immediate;
select test.seed_acme();

insert into mcp_servers (id, tenant_id, name, transport, endpoint, auth_kind, config)
values (test.id('github'), test.id('acme'), 'GitHub', 'streamable_http', 'https://api.githubcopilot.com/mcp/',
        'user_token', '{"headers": {"X-MCP-Readonly": "true"}}');
insert into mcp_servers (id, tenant_id, name, transport, endpoint, auth_kind)
values (test.id('jira'), test.id('acme'), 'Jira', 'streamable_http', 'https://jira.example/mcp', 'user_token');

------------------------------------------------------------------------------
-- Credentials: a token reference belongs to one user (ADR-0025 §1)
------------------------------------------------------------------------------

insert into user_credentials (tenant_id, user_id, mcp_server_id, secret_ref)
values (test.id('acme'), test.id('carol'), test.id('github'), 'env:CAROL_GITHUB_TOKEN');
insert into user_credentials (tenant_id, user_id, mcp_server_id, secret_ref)
values (test.id('acme'), test.id('carol'), test.id('jira'), 'env:CAROL_GITHUB_TOKEN');
select test.assert(true, 'one user may use the same reference for two servers');

select test.assert_fails(format($q$
    insert into user_credentials (tenant_id, user_id, mcp_server_id, secret_ref)
    values (%L, %L, %L, 'env:CAROL_GITHUB_TOKEN')$q$, test.id('acme'), test.id('bob'), test.id('github')),
    '23P01', 'two users can''t share a token reference');
select test.assert_fails(format($q$
    insert into user_credentials (tenant_id, user_id, mcp_server_id, secret_ref)
    values (%L, %L, %L, 'env:CAROL_GITHUB_TOKEN')$q$, test.id('acme'), test.id('bob'), test.id('jira')),
    '23P01', 'not even for another server');

------------------------------------------------------------------------------
-- Node tools: explicit tools, well-formed scopes, a label, who granted them
------------------------------------------------------------------------------

insert into node_tools (tenant_id, node_id, mcp_server_id, allowed_tools, allowed_scopes, label, granted_by)
values (test.id('acme'), test.id('backend_lead'), test.id('github'), '{list_issues,issue_read}',
        '[{"owner": "acme", "repo": "payments-api"}, {"owner": "acme", "repo": "web"}]', 'confidential',
        test.id('carol'));
insert into node_tools (tenant_id, node_id, mcp_server_id, allowed_tools, granted_by)
values (test.id('acme'), test.id('backend_lead'), test.id('jira'), '{get_issue}', test.id('carol'));
select test.assert((select label = 'confidential' and allowed_scopes = '[]'::jsonb from node_tools
                    where mcp_server_id = test.id('jira')),
                   'tool data is confidential unless set otherwise; no scopes means no resource arguments');

-- Inserts a node_tools row for eng_mgr_2 with the given tools, scopes and label.
create function pg_temp.tools(p_tools text[], p_scopes jsonb, p_label text, p_granted_by uuid) returns void
    language sql
as $$
    insert into node_tools (tenant_id, node_id, mcp_server_id, allowed_tools, allowed_scopes, label, granted_by)
    values (test.id('acme'), test.id('eng_mgr_2'), test.id('github'), p_tools, p_scopes, p_label, p_granted_by)
$$;

select test.assert_fails(format($q$select pg_temp.tools(%L, %L, %L, %L)$q$, bad.tools, bad.scopes, bad.label, bad.granted),
                         bad.state, 'rejects node tools: ' || bad.label_text)
from (values
    ('no tool list (null no longer means every tool)', null, '[]', 'confidential', test.id('dan')::text, '23502'),
    ('an empty tool list', '{}', '[]', 'confidential', test.id('dan')::text, '23514'),
    ('a blank tool name', '{" "}', '[]', 'confidential', test.id('dan')::text, '23514'),
    ('scopes not an array', '{list_issues}', '{"owner": "acme"}', 'confidential', test.id('dan')::text, '23514'),
    ('a scope that is not an object', '{list_issues}', '["acme/web"]', 'confidential', test.id('dan')::text, '23514'),
    ('an empty scope', '{list_issues}', '[{}]', 'confidential', test.id('dan')::text, '23514'),
    ('a non-string scope value', '{list_issues}', '[{"owner": 7}]', 'confidential', test.id('dan')::text, '23514'),
    ('a blank scope value', '{list_issues}', '[{"owner": " "}]', 'confidential', test.id('dan')::text, '23514'),
    ('scopes with different arguments', '{list_issues}', '[{"owner": "acme", "repo": "web"}, {"owner": "acme"}]',
        'confidential', test.id('dan')::text, '23514'),
    ('an unknown label', '{list_issues}', '[]', 'secret', test.id('dan')::text, '23514'),
    ('nobody granted them', '{list_issues}', '[]', 'confidential', null, '23502')
) as bad (label_text, tools, scopes, label, granted, state);

------------------------------------------------------------------------------
-- Tool calls: the evidence (ADR-0025 §3)
------------------------------------------------------------------------------

insert into cases (id, tenant_id, graph_id, origin_node_id, asker_user_id, question)
values (test.id('c1'), test.id('acme'), test.id('acme_org'), test.id('backend_lead'), test.id('alice'),
        'Is the payment API ready?');
insert into tasks (id, tenant_id, graph_id, case_id, assignee_node_id, question, depth)
values (test.id('t_bl'), test.id('acme'), test.id('acme_org'), test.id('c1'), test.id('backend_lead'),
        'Is the payment API ready?', 0);

-- Inserts tool call number p_ordinal of Backend Lead's task.
create function pg_temp.call(p_ordinal int, p_outcome text, p_fetched_as uuid, p_output text, p_chars int,
                             p_truncated boolean, p_arguments jsonb default '{"owner": "acme", "repo": "payments-api"}')
    returns void
    language sql
as $$
    insert into tool_calls (id, tenant_id, task_id, ordinal, mcp_server_id, tool, arguments, outcome,
                            fetched_as_user_id, output, output_chars, truncated, label)
    values (test.id('call' || p_ordinal), test.id('acme'), test.id('t_bl'), p_ordinal, test.id('github'),
            'list_issues', p_arguments, p_outcome, p_fetched_as, p_output, p_chars, p_truncated, 'confidential')
$$;

select pg_temp.call(1, 'ok', test.id('carol'), '[{"number": 42, "title": "card numbers in debug logs"}]', 55, false);
select pg_temp.call(2, 'error', test.id('carol'), 'repository not found', 20, false);
select pg_temp.call(3, 'refused', null, '', 0, false, '{"owner": "acme", "repo": "other"}');
select pg_temp.call(4, 'ok', test.id('carol'), repeat('x', 16000), 62482, true);
select test.assert((select count(*) = 4 from tool_calls where task_id = test.id('t_bl')),
                   'ok, error, refused and truncated calls are all recorded');

select test.assert_fails(format($q$select pg_temp.call(%s, %L, %L, %L, %s, %L, %L)$q$,
                                bad.ordinal, bad.outcome, bad.fetched_as, bad.output, bad.chars, bad.truncated, bad.args),
                         '23514', 'rejects a tool call: ' || bad.label)
from (values
    ('an unknown outcome', 10, 'maybe', test.id('carol')::text, '', 0, false, '{}'),
    ('a call made as nobody', 11, 'ok', null, '', 0, false, '{}'),
    ('a refused call made as someone', 12, 'refused', test.id('carol')::text, '', 0, false, '{}'),
    ('a refused call with output', 13, 'refused', null, 'x', 1, false, '{}'),
    ('output over 16,000 characters', 14, 'ok', test.id('carol')::text, repeat('x', 16001), 16001, true, '{}'),
    ('a cut not marked as truncated', 15, 'ok', test.id('carol')::text, repeat('x', 100), 500, false, '{}'),
    ('truncated but complete', 16, 'ok', test.id('carol')::text, 'abc', 3, true, '{}'),
    ('arguments not an object', 17, 'ok', test.id('carol')::text, '', 0, false, '[]')
) as bad (label, ordinal, outcome, fetched_as, output, chars, truncated, args);

select test.assert_fails($q$select pg_temp.call(1, 'ok', test.id('carol'), '', 0, false)$q$,
                         '23505', 'call numbers are unique within a task');

------------------------------------------------------------------------------
-- Tool-data holds and per-claim decisions (ADR-0025 §4)
------------------------------------------------------------------------------

insert into responses (id, tenant_id, graph_id, task_id, author_node_id, kind, answer, produced_by)
values (test.id('r_bl'), test.id('acme'), test.id('acme_org'), test.id('t_bl'), test.id('backend_lead'),
        'answer', 'x', 'agent');
insert into claims (id, tenant_id, graph_id, response_id, ordinal, text, label, sources) values
    (test.id('k_charter'), test.id('acme'), test.id('acme_org'), test.id('r_bl'), 0, 'Alice is on call.', 'internal',
     '[{"type": "agent"}]'),
    (test.id('k_tool1'), test.id('acme'), test.id('acme_org'), test.id('r_bl'), 1, 'A security issue is open (#42).',
     'confidential', jsonb_build_array(jsonb_build_object('type', 'tool', 'toolCallId', test.id('call1'), 'server', 'GitHub'))),
    (test.id('k_tool2'), test.id('acme'), test.id('acme_org'), test.id('r_bl'), 2, 'Load testing passed.',
     'confidential', jsonb_build_array(jsonb_build_object('type', 'tool', 'toolCallId', test.id('call4'), 'server', 'GitHub')));

insert into holds (id, tenant_id, task_id, draft_response_id, triggered, held_claim_ids, on_timeout, window_ends_at)
values (test.id('h_bl'), test.id('acme'), test.id('t_bl'), test.id('r_bl'), '{tool_data}',
        array[test.id('k_tool1'), test.id('k_tool2')], 'withhold_held', now() + interval '1 hour');
select test.assert(true, 'a hold can be triggered by tool data');

update holds set state = 'awaiting_review' where id = test.id('h_bl');

-- Records the holder's action on one held claim.
create function pg_temp.decide(p_claim text, p_action text, p_text text) returns void
    language sql
as $$
    insert into hold_claim_decisions (tenant_id, hold_id, claim_id, action, text)
    values (test.id('acme'), test.id('h_bl'), test.id(p_claim), p_action, p_text)
$$;

select test.assert_fails(format($q$select pg_temp.decide(%L, %L, %L)$q$, bad.claim, bad.action, bad.text),
                         '23514', 'rejects a claim decision: ' || bad.label)
from (values
    ('a claim the hold doesn''t hold', 'k_charter', 'approve', null),
    ('an unknown action', 'k_tool2', 'publish', null),
    ('a rewrite without text', 'k_tool1', 'rewrite', null),
    ('a blank rewrite', 'k_tool1', 'rewrite', '  '),
    ('text on an approval', 'k_tool1', 'approve', 'extra')
) as bad (label, claim, action, text);

select pg_temp.decide('k_tool1', 'rewrite', 'Not ready: one security fix open.');
select pg_temp.decide('k_tool2', 'approve', null);
select test.assert_fails($q$select pg_temp.decide('k_tool2', 'withhold', null)$q$, '23505',
                         'one decision per claim');
update holds set state = 'resolved', decision = 'per_claim', decided_by = test.id('carol'), closed_at = now()
where id = test.id('h_bl');
select test.assert((select decision = 'per_claim' from holds where id = test.id('h_bl')),
                   'a tool-data hold is resolved by decisions per claim');

select test.assert_fails(format($q$update hold_claim_decisions set action = 'withhold', text = null where claim_id = %L$q$,
                                test.id('k_tool1')), '23514', 'a decision can''t change once the hold has closed');
select test.assert_fails(format($q$delete from hold_claim_decisions where claim_id = %L$q$, test.id('k_tool2')),
                         '23514', 'nor be removed');

select test.assert_fails(format($q$
    insert into holds (id, tenant_id, task_id, draft_response_id, triggered, on_timeout, window_ends_at)
    values (%L, %L, %L, %L, '{sensitive}', 'withhold_held', now())$q$,
    test.id('h_other'), test.id('acme'), test.id('t_bl'), test.id('r_bl')),
    '23514', 'conditions that aren''t built still can''t trigger a hold');

------------------------------------------------------------------------------
-- Evidence: the quotes a review shows (ADR-0025 §3)
------------------------------------------------------------------------------

-- Records quote number p_ordinal of a claim.
create function pg_temp.evidence(p_claim text, p_ordinal int, p_call text, p_quote text) returns void
    language sql
as $$
    insert into claim_evidence (tenant_id, claim_id, ordinal, tool_call_id, quote)
    values (test.id('acme'), test.id(p_claim), p_ordinal, test.id(p_call), p_quote)
$$;

select pg_temp.evidence('k_tool1', 1, 'call1', 'card numbers in debug logs');
select pg_temp.evidence('k_tool1', 2, 'call1', E'"number":\n   42');
select pg_temp.evidence('k_tool2', 1, 'call2', 'repository not found');
select test.assert((select count(*) = 3 from claim_evidence), 'quotes from calls that ran are kept, whitespace aside');

select test.assert_fails(format($q$select pg_temp.evidence(%L, %s, %L, %L)$q$, bad.claim, bad.ordinal, bad.call, bad.quote),
                         '23514', 'rejects evidence: ' || bad.label)
from (values
    ('a quote not in the output', 'k_tool2', 2, 'call1', 'the payment API passed load testing'),
    ('a quote from a refused call', 'k_tool2', 3, 'call3', ''),
    ('a blank quote', 'k_tool2', 4, 'call1', '   '),
    ('a quote over 300 characters', 'k_tool2', 5, 'call4', repeat('x', 301))
) as bad (label, claim, ordinal, call, quote);

insert into tasks (id, tenant_id, graph_id, case_id, parent_task_id, caller_node_id, assignee_node_id, question, depth)
values (test.id('t_other'), test.id('acme'), test.id('acme_org'), test.id('c1'), test.id('t_bl'),
        test.id('backend_lead'), test.id('backend_lead'), 'Is the payment API ready?', 1);
insert into tool_calls (id, tenant_id, task_id, ordinal, mcp_server_id, tool, arguments, outcome, fetched_as_user_id,
                        output, output_chars, label)
values (test.id('call_other'), test.id('acme'), test.id('t_other'), 1, test.id('github'), 'list_issues', '{}', 'ok',
        test.id('carol'), 'card numbers in debug logs', 26, 'confidential');
select test.assert_fails($q$select pg_temp.evidence('k_tool2', 6, 'call_other', 'card numbers')$q$, '23514',
                         'rejects evidence from another task''s call');

------------------------------------------------------------------------------
-- 'withheld' gaps (ADR-0025 §4)
------------------------------------------------------------------------------

insert into responses (id, tenant_id, graph_id, task_id, author_node_id, version, kind, answer, produced_by, gaps)
values (test.id('r_bl2'), test.id('acme'), test.id('acme_org'), test.id('t_bl'), test.id('backend_lead'), 2,
        'partial', 'Alice is on call.', 'agent',
        '[{"node": "Backend Lead", "reason": "withheld", "text": "2 statements withheld by their reviewer"}]');
select test.assert(true, 'a withheld gap is valid');

------------------------------------------------------------------------------
-- V14: the scope a call ran under, and suggested safe summaries (ADR-0025 §8)
------------------------------------------------------------------------------

update tool_calls set scope = '{"owner": "acme", "repo": "payments-api"}' where id = test.id('call1');
select test.assert((select scope ->> 'repo' = 'payments-api' from tool_calls where id = test.id('call1')),
                   'a call records the grant scope it ran under');
select test.assert((select scope is null from tool_calls where id = test.id('call2')),
                   'a call under a grant without scopes has none');

select test.assert_fails(format($q$update tool_calls set scope = %L where id = %L$q$, bad.scope, test.id(bad.call)),
                         '23514', 'rejects a scope: ' || bad.label)
from (values
    ('not an object', '["acme/web"]', 'call1'),
    ('empty', '{}', 'call1'),
    ('a value that is not text', '{"owner": "acme", "repo": 7}', 'call1'),
    ('on a refused call, which ran under nothing', '{"owner": "acme", "repo": "other"}', 'call3')
) as bad (label, scope, call);

update claims set safe_summary = 'Load testing finished.' where id = test.id('k_tool2');
select test.assert((select safe_summary is not null from claims where id = test.id('k_tool2')),
                   'a tool-based claim may carry a suggested summary');

select test.assert_fails(format($q$update claims set safe_summary = %L where id = %L$q$, bad.summary, test.id(bad.claim)),
                         '23514', 'rejects a summary: ' || bad.label)
from (values
    ('blank', '   ', 'k_tool2'),
    ('over 300 characters', repeat('y', 301), 'k_tool2'),
    ('quoting its evidence, case and spacing aside', E'CARD numbers in\n debug logs remain', 'k_tool1'),
    ('quoting another quote of the same claim', 'It says "number": 42 somewhere', 'k_tool1')
) as bad (label, summary, claim);

update claims set safe_summary = 'The output was xxxxxxxx long.' where id = test.id('k_tool2');
select test.assert_fails($q$select pg_temp.evidence('k_tool2', 7, 'call4', 'xxxxxxxx')$q$, '23514',
                         'evidence added later can''t be quoted by the summary either');

------------------------------------------------------------------------------
-- Tenant isolation
------------------------------------------------------------------------------

insert into tenants (id, slug, name) values (test.id('globex'), 'globex', 'Globex');
select set_config('app.tenant_id', test.id('globex')::text, true);
select test.assert((select count(*) from tool_calls) = 0, 'globex sees no acme tool calls (RLS)');
select test.assert((select count(*) from hold_claim_decisions) = 0, 'globex sees no acme claim decisions (RLS)');
select test.assert((select count(*) from claim_evidence) = 0, 'globex sees no acme evidence (RLS)');
select test.assert((select count(*) from user_credentials) = 0, 'globex sees no acme credentials (RLS)');
insert into users (id, tenant_id, email, display_name) values (test.id('gus'), test.id('globex'), 'gus@globex.test', 'Gus');
insert into mcp_servers (id, tenant_id, name, transport, endpoint, auth_kind)
values (test.id('g_github'), test.id('globex'), 'GitHub', 'streamable_http', 'https://api.githubcopilot.com/mcp/', 'user_token');
select test.assert_fails(format($q$
    insert into user_credentials (tenant_id, user_id, mcp_server_id, secret_ref)
    values (%L, %L, %L, 'env:CAROL_GITHUB_TOKEN')$q$, test.id('globex'), test.id('gus'), test.id('g_github')),
    '23P01', 'another tenant can''t reuse a token reference either: env:NAME is the same variable for every tenant');

rollback;
