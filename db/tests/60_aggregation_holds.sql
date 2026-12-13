-- Aggregation holds (ADR-0022): policies, the hold state machine, review requests, tenant timeout.
begin;
select test.seed_acme();

------------------------------------------------------------------------------
-- Policies: one per node, one tenant default, only conditions the code knows
------------------------------------------------------------------------------

insert into hold_policies (id, tenant_id, node_id, updated_by)
values (test.id('default_policy'), test.id('acme'), null, test.id('ada'));
select test.assert((select hold_when = '{conflict}' and on_timeout is null and reserve = interval '4 hours'
                    from hold_policies where id = test.id('default_policy')),
                   'a policy defaults to: hold on conflict, each condition''s timeout, 4 hours');

select test.assert_fails(
    format($q$insert into hold_policies (id, tenant_id, node_id, updated_by) values (%L, %L, null, %L)$q$,
           test.id('default_policy_2'), test.id('acme'), test.id('ada')),
    '23505', 'a tenant has at most one default policy');

insert into hold_policies (id, tenant_id, node_id, on_timeout, reserve, updated_by)
values (test.id('vp_eng_policy'), test.id('acme'), test.id('vp_eng'), 'withhold_held', interval '1 day', test.id('priya'));
select test.assert_fails(
    format($q$insert into hold_policies (id, tenant_id, node_id, updated_by) values (%L, %L, %L, %L)$q$,
           test.id('vp_eng_policy_2'), test.id('acme'), test.id('vp_eng'), test.id('priya')),
    '23505', 'a node has at most one policy');

select test.assert_fails(
    format($q$insert into hold_policies (id, tenant_id, node_id, hold_when, updated_by) values (%L, %L, %L, '{conflict,always}', %L)$q$,
           test.id('p_always'), test.id('acme'), test.id('vp_sales'), test.id('sam')),
    '23514', 'conditions that aren''t built yet are refused');
select test.assert_fails(
    format($q$insert into hold_policies (id, tenant_id, node_id, on_timeout, updated_by) values (%L, %L, %L, 'escalate', %L)$q$,
           test.id('p_bad_timeout'), test.id('acme'), test.id('vp_sales'), test.id('sam')),
    '23514', 'an unknown timeout action is refused');
select test.assert_fails(
    format($q$insert into hold_policies (id, tenant_id, node_id, reserve, updated_by) values (%L, %L, %L, '30 seconds', %L)$q$,
           test.id('p_short'), test.id('acme'), test.id('vp_sales'), test.id('sam')),
    '23514', 'a reserve shorter than 1 minute is refused');
select test.assert_fails(
    format($q$insert into hold_policies (id, tenant_id, node_id, reserve, updated_by) values (%L, %L, %L, '31 days', %L)$q$,
           test.id('p_long'), test.id('acme'), test.id('vp_sales'), test.id('sam')),
    '23514', 'a reserve longer than 30 days is refused');

-- An empty condition list is a valid "never hold".
insert into hold_policies (id, tenant_id, node_id, hold_when, updated_by)
values (test.id('vp_sales_policy'), test.id('acme'), test.id('vp_sales'), '{}', test.id('sam'));

------------------------------------------------------------------------------
-- A held task at VP Engineering
------------------------------------------------------------------------------

insert into cases (id, tenant_id, graph_id, origin_node_id, asker_user_id, question)
values (test.id('c1'), test.id('acme'), test.id('acme_org'), test.id('ceo'), test.id('maya'), 'Launch on track?');
insert into tasks (id, tenant_id, graph_id, case_id, assignee_node_id, question, depth)
values (test.id('t_ceo'), test.id('acme'), test.id('acme_org'), test.id('c1'), test.id('ceo'), 'Launch on track?', 0);
insert into tasks (id, tenant_id, graph_id, case_id, parent_task_id, caller_node_id, assignee_node_id, question, depth,
                   hold_policy)
values (test.id('t_vp'), test.id('acme'), test.id('acme_org'), test.id('c1'), test.id('t_ceo'), test.id('ceo'),
        test.id('vp_eng'), 'Launch on track?', 1,
        '{"hold_when": ["conflict"], "on_timeout": "withhold_held", "reserve": "PT24H"}');
select test.assert_fails(
    format($q$update tasks set hold_policy = '[]' where id = %L$q$, test.id('t_vp')),
    '23514', 'a policy snapshot is a JSON object');

insert into responses (id, tenant_id, graph_id, task_id, author_node_id, answer, produced_by)
values (test.id('r_vp_draft'), test.id('acme'), test.id('acme_org'), test.id('t_vp'), test.id('vp_eng'),
        'merged answer', 'system');
insert into responses (id, tenant_id, graph_id, task_id, author_node_id, answer, produced_by)
values (test.id('r_ceo_draft'), test.id('acme'), test.id('acme_org'), test.id('t_ceo'), test.id('ceo'), 'x', 'system');

select test.assert_fails(
    format($q$insert into holds (id, tenant_id, task_id, draft_response_id, triggered, on_timeout, window_ends_at)
              values (%L, %L, %L, %L, '{conflict}', 'release_marked', now() + interval '1 day')$q$,
           test.id('h_wrong_draft'), test.id('acme'), test.id('t_vp'), test.id('r_ceo_draft')),
    '23503', 'a hold''s draft is a response of the same task');
select test.assert_fails(
    format($q$insert into holds (id, tenant_id, task_id, draft_response_id, state, triggered, on_timeout, window_ends_at)
              values (%L, %L, %L, %L, 'awaiting_review', '{conflict}', 'release_marked', now() + interval '1 day')$q$,
           test.id('h_skips'), test.id('acme'), test.id('t_vp'), test.id('r_vp_draft')),
    '23514', 'a hold starts in state held');
select test.assert_fails(
    format($q$insert into holds (id, tenant_id, task_id, draft_response_id, triggered, on_timeout, window_ends_at)
              values (%L, %L, %L, %L, '{}', 'release_marked', now() + interval '1 day')$q$,
           test.id('h_no_reason'), test.id('acme'), test.id('t_vp'), test.id('r_vp_draft')),
    '23514', 'a hold has at least one triggered condition');

insert into holds (id, tenant_id, task_id, draft_response_id, triggered, held_claim_ids, conflicts, on_timeout,
                   window_ends_at)
values (test.id('h_vp'), test.id('acme'), test.id('t_vp'), test.id('r_vp_draft'), '{conflict}',
        array[test.id('claim_conflict')],
        jsonb_build_array(jsonb_build_object('claim_id', test.id('claim_conflict'), 'confidence', 0.9)),
        'release_marked', now() + interval '1 day');
select test.assert_fails(
    format($q$insert into holds (id, tenant_id, task_id, draft_response_id, triggered, on_timeout, window_ends_at)
              values (%L, %L, %L, %L, '{conflict}', 'release_marked', now() + interval '1 day')$q$,
           test.id('h_vp_2'), test.id('acme'), test.id('t_vp'), test.id('r_vp_draft')),
    '23505', 'a task has at most one hold');

------------------------------------------------------------------------------
-- Transitions follow HoldMachine's table
------------------------------------------------------------------------------

select test.assert_fails(
    format($q$update holds set state = 'escalated' where id = %L$q$, test.id('h_vp')),
    '23514', 'held can only move to awaiting_review');
select test.assert_fails(
    format($q$update holds set state = 'resolved', decision = 'approve', decided_by = %L, closed_at = now() where id = %L$q$,
           test.id('priya'), test.id('h_vp')),
    '23514', 'a hold is not decided before the reviewer was told');

update holds set state = 'awaiting_review' where id = test.id('h_vp');
update holds set state = 'escalated' where id = test.id('h_vp');
update holds set state = 'escalated' where id = test.id('h_vp');
select test.assert((select state from holds where id = test.id('h_vp')) = 'escalated',
                   'held -> awaiting_review -> escalated -> escalated is allowed');

select test.assert_fails(
    format($q$update holds set on_timeout = 'release_marked', window_ends_at = window_ends_at + interval '1 day' where id = %L$q$,
           test.id('h_vp')),
    '23514', 'the window of a hold can''t be moved');
select test.assert_fails(
    format($q$update holds set held_claim_ids = '{}' where id = %L$q$, test.id('h_vp')),
    '23514', 'the held claims can''t change');
select test.assert_fails(
    format($q$update holds set state = 'resolved', closed_at = now() where id = %L$q$, test.id('h_vp')),
    '23514', 'a resolved hold has a decision');
select test.assert_fails(
    format($q$update holds set state = 'released', decision = 'approve', decided_by = %L, closed_at = now() where id = %L$q$,
           test.id('priya'), test.id('h_vp')),
    '23514', 'a released hold has no decision');

update holds set state = 'resolved', decision = 'approve', decided_by = test.id('priya'),
                 final_response_id = test.id('r_vp_draft'), closed_at = now()
where id = test.id('h_vp');

select test.assert_fails(
    format($q$update holds set state = 'released' where id = %L$q$, test.id('h_vp')),
    '23514', 'a resolved hold is never released afterwards');
select test.assert_fails(
    format($q$update holds set decision = 'rewrite' where id = %L$q$, test.id('h_vp')),
    '23514', 'a decision can''t be changed after the hold ended');

------------------------------------------------------------------------------
-- Review requests carry the draft they review
------------------------------------------------------------------------------

insert into hitl_requests (id, tenant_id, task_id, recipient_user_id, kind, draft_response_id, channel)
values (test.id('review_1'), test.id('acme'), test.id('t_vp'), test.id('priya'), 'review', test.id('r_vp_draft'), 'slack');
select test.assert_fails(
    format($q$insert into hitl_requests (id, tenant_id, task_id, recipient_user_id, kind, channel)
              values (%L, %L, %L, %L, 'review', 'slack')$q$,
           test.id('review_no_draft'), test.id('acme'), test.id('t_vp'), test.id('priya')),
    '23514', 'a review request names the draft it reviews');

------------------------------------------------------------------------------
-- Tenant default case timeout
------------------------------------------------------------------------------

update tenants set default_case_timeout = interval '7 days' where id = test.id('acme');
select test.assert_fails(
    format($q$update tenants set default_case_timeout = '31 days' where id = %L$q$, test.id('acme')),
    '23514', 'a default case timeout longer than 30 days is refused');
select test.assert_fails(
    format($q$update tenants set default_case_timeout = '10 seconds' where id = %L$q$, test.id('acme')),
    '23514', 'a default case timeout shorter than 1 minute is refused');

------------------------------------------------------------------------------
-- Tenant isolation
------------------------------------------------------------------------------

insert into tenants (id, slug, name) values (test.id('globex'), 'globex', 'Globex');
select set_config('app.tenant_id', test.id('globex')::text, true);
select test.assert((select count(*) from hold_policies) = 0, 'globex sees no acme policies (RLS)');
select test.assert((select count(*) from holds) = 0, 'globex sees no acme holds (RLS)');

rollback;
