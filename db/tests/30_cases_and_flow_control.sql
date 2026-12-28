-- Case scope, task chains, responses, claim derivation and declassification.
begin;
set constraints all immediate;
select test.seed_acme();

-- Public case c1: priya asks at vp_eng; root task at vp_eng, child task to eng_mgr_1.
insert into cases (id, tenant_id, graph_id, origin_node_id, asker_user_id, question)
values (test.id('c1'), test.id('acme'), test.id('acme_org'), test.id('vp_eng'), test.id('priya'), 'Who works on project X?');

select test.assert_fails(
    format($q$insert into tasks (id, tenant_id, graph_id, case_id, assignee_node_id, question, depth)
              values (%L, %L, %L, %L, %L, 'q', 0)$q$,
           test.id('t_bad_root'), test.id('acme'), test.id('acme_org'), test.id('c1'), test.id('eng_mgr_1')),
    '23514', 'the root task is assigned to the origin node');

insert into tasks (id, tenant_id, graph_id, case_id, assignee_node_id, question, depth)
values (test.id('t1'), test.id('acme'), test.id('acme_org'), test.id('c1'), test.id('vp_eng'), 'Who works on project X?', 0);
insert into tasks (id, tenant_id, graph_id, case_id, parent_task_id, caller_node_id, assignee_node_id, question, depth)
values (test.id('t1a'), test.id('acme'), test.id('acme_org'), test.id('c1'), test.id('t1'), test.id('vp_eng'),
        test.id('eng_mgr_1'), 'Who on your team works on project X?', 1);

-- Scope: a public case can never create work inside a private graph
select test.assert_fails(
    format($q$insert into tasks (id, tenant_id, graph_id, case_id, parent_task_id, caller_node_id, assignee_node_id, question, depth)
              values (%L, %L, %L, %L, %L, %L, %L, 'q', 2)$q$,
           test.id('t_leak1'), test.id('acme'), test.id('acme_org'), test.id('c1'), test.id('t1a'), test.id('eng_mgr_1'), test.id('p_root')),
    '23503', 'a canonical case cannot assign a task to a private node');
select test.assert_fails(
    format($q$insert into tasks (id, tenant_id, graph_id, case_id, parent_task_id, caller_node_id, assignee_node_id, question, depth)
              values (%L, %L, %L, %L, %L, %L, %L, 'q', 2)$q$,
           test.id('t_leak2'), test.id('acme'), test.id('alice_team'), test.id('c1'), test.id('t1a'), test.id('eng_mgr_1'), test.id('p_root')),
    '23503', 'a task cannot claim a different scope than its case');
select test.assert_fails(
    format($q$insert into tasks (id, tenant_id, graph_id, case_id, parent_task_id, caller_node_id, assignee_node_id, question, depth)
              values (%L, %L, %L, %L, %L, %L, %L, 'q', 2)$q$,
           test.id('t_bad_caller'), test.id('acme'), test.id('acme_org'), test.id('c1'), test.id('t1a'), test.id('eng_mgr_2'), test.id('backend_lead')),
    '23503', 'the caller of a task is the assignee of its parent task');

-- Responses
insert into responses (id, tenant_id, graph_id, task_id, author_node_id, status, answer, produced_by, submitted_at)
values (test.id('r1a'), test.id('acme'), test.id('acme_org'), test.id('t1a'), test.id('eng_mgr_1'), 'submitted',
        'Carol and Bob.', 'hybrid', now());
select test.assert_fails(
    format($q$insert into responses (id, tenant_id, graph_id, task_id, author_node_id, version, answer, produced_by)
              values (%L, %L, %L, %L, %L, 99, 'x', 'agent')$q$,
           test.id('r_bad_author'), test.id('acme'), test.id('acme_org'), test.id('t1a'), test.id('eng_mgr_2')),
    '23503', 'a response is authored by its task''s assignee');
select test.assert_fails(
    format($q$insert into responses (id, tenant_id, graph_id, task_id, author_node_id, version, status, answer, produced_by, submitted_at)
              values (%L, %L, %L, %L, %L, 2, 'submitted', 'x', 'agent', now())$q$,
           test.id('r1a_v2'), test.id('acme'), test.id('acme_org'), test.id('t1a'), test.id('eng_mgr_1')),
    '23505', 'only one submitted response per task');

-- Claims and derivation
insert into claims (id, tenant_id, graph_id, response_id, ordinal, text, label, categories)
values (test.id('k1a'), test.id('acme'), test.id('acme_org'), test.id('r1a'), 0, 'Bob is on leave next month', 'internal', '{hr}');
select test.assert((select answers_question from claims where id = test.id('k1a')),
                   'a claim answers its question unless the merge put it under "Also said" (#29)');
select test.assert_fails(
    format($q$update claims set answers_question = null where id = %L$q$, test.id('k1a')),
    '23502', 'whether a claim answers its question is always known');

insert into responses (id, tenant_id, graph_id, task_id, author_node_id, answer, produced_by)
values (test.id('r1'), test.id('acme'), test.id('acme_org'), test.id('t1'), test.id('vp_eng'), 'Draft summary', 'agent');

select test.assert_fails(
    format($q$insert into claims (id, tenant_id, graph_id, response_id, ordinal, text, label, categories)
              values (%L, %L, %L, %L, 51, 'x', 'internal', '{}')$q$,
           test.id('k_bad_scope'), test.id('acme'), test.id('alice_team'), test.id('r1a')),
    '23503', 'a claim has the scope of its response');
select test.assert_fails(
    format($q$insert into claims (id, tenant_id, graph_id, response_id, ordinal, text, label, categories, derived_from_claim_ids)
              values (%L, %L, %L, %L, 52, 'x', 'public', '{hr}', array[%L]::uuid[])$q$,
           test.id('k_bad_label'), test.id('acme'), test.id('acme_org'), test.id('r1'), test.id('k1a')),
    '23514', 'aggregation cannot lower a label');
select test.assert_fails(
    format($q$insert into claims (id, tenant_id, graph_id, response_id, ordinal, text, label, categories, derived_from_claim_ids)
              values (%L, %L, %L, %L, 53, 'x', 'internal', '{}', array[%L]::uuid[])$q$,
           test.id('k_bad_cat'), test.id('acme'), test.id('acme_org'), test.id('r1'), test.id('k1a')),
    '23514', 'aggregation cannot drop a sensitivity category');
insert into claims (id, tenant_id, graph_id, response_id, ordinal, text, label, categories, derived_from_claim_ids)
values (test.id('k1'), test.id('acme'), test.id('acme_org'), test.id('r1'), 0, 'Team capacity is reduced next month',
        'confidential', '{hr}', array[test.id('k1a')]);

-- Private case c3 in alice_team
insert into cases (id, tenant_id, graph_id, origin_node_id, asker_user_id, question)
values (test.id('c3'), test.id('acme'), test.id('alice_team'), test.id('p_root'), test.id('alice'), 'How is Carol doing?');
insert into tasks (id, tenant_id, graph_id, case_id, assignee_node_id, question, depth)
values (test.id('t3'), test.id('acme'), test.id('alice_team'), test.id('c3'), test.id('p_root'), 'How is Carol doing?', 0);
insert into responses (id, tenant_id, graph_id, task_id, author_node_id, status, answer, produced_by, submitted_at)
values (test.id('r3'), test.id('acme'), test.id('alice_team'), test.id('t3'), test.id('p_root'), 'submitted',
        'Carol is overloaded; consider rebalancing.', 'agent', now());
insert into claims (id, tenant_id, graph_id, response_id, ordinal, text, label, categories)
values (test.id('k3'), test.id('acme'), test.id('alice_team'), test.id('r3'), 0, 'Carol is overloaded', 'confidential', '{hr}');

select test.assert_fails(
    format($q$insert into claims (id, tenant_id, graph_id, response_id, ordinal, text, label, categories, derived_from_claim_ids)
              values (%L, %L, %L, %L, 54, 'x', 'restricted', '{hr}', array[%L]::uuid[])$q$,
           test.id('k_cross'), test.id('acme'), test.id('acme_org'), test.id('r1'), test.id('k3')),
    '23514', 'a public claim cannot derive from a private claim');
select test.assert_fails(
    format($q$update cases set final_response_id = %L where id = %L$q$, test.id('r3'), test.id('c1')),
    '23503', 'a case''s final answer must come from its own scope');

-- Declassification: alice publishes an edited copy via her public node (eng_mgr_1)
insert into responses (id, tenant_id, graph_id, task_id, author_node_id, version, answer, produced_by)
values (test.id('r1a_pub'), test.id('acme'), test.id('acme_org'), test.id('t1a'), test.id('eng_mgr_1'), 2,
        'Capacity on the backend is tight next month.', 'human');
insert into responses (id, tenant_id, graph_id, task_id, author_node_id, version, answer, produced_by)
values (test.id('r1_other'), test.id('acme'), test.id('acme_org'), test.id('t1'), test.id('vp_eng'), 2, 'x', 'human');

select test.assert_fails(
    format($q$insert into declassifications (id, tenant_id, source_graph_id, source_response_id, target_response_id, approved_by_user_id)
              values (%L, %L, %L, %L, %L, %L)$q$,
           test.id('d_bad1'), test.id('acme'), test.id('alice_team'), test.id('r3'), test.id('r1a_pub'), test.id('priya')),
    '23514', 'only the private graph owner can declassify');
select test.assert_fails(
    format($q$insert into declassifications (id, tenant_id, source_graph_id, source_response_id, target_response_id, approved_by_user_id)
              values (%L, %L, %L, %L, %L, %L)$q$,
           test.id('d_bad2'), test.id('acme'), test.id('acme_org'), test.id('r1a'), test.id('r1a_pub'), test.id('alice')),
    '23514', 'only private responses can be declassified');
select test.assert_fails(
    format($q$insert into declassifications (id, tenant_id, source_graph_id, source_response_id, target_response_id, approved_by_user_id)
              values (%L, %L, %L, %L, %L, %L)$q$,
           test.id('d_bad3'), test.id('acme'), test.id('alice_team'), test.id('r3'), test.id('r1_other'), test.id('alice')),
    '23514', 'the copy must be authored by the anchor node');

insert into declassifications (id, tenant_id, source_graph_id, source_response_id, target_response_id, approved_by_user_id, note)
values (test.id('d1'), test.id('acme'), test.id('acme_org'), test.id('r3'), test.id('r1a_pub'), test.id('alice'), 'Removed names');
select test.assert((select source_graph_id from declassifications where id = test.id('d1')) = test.id('alice_team'),
                   'source graph is recorded from the source response, not trusted from input');
select test.assert_fails(
    format($q$update declassifications set note = 'changed' where id = %L$q$, test.id('d1')),
    '23514', 'declassifications are immutable');

-- HITL
select test.assert_fails(
    format($q$insert into hitl_requests (id, tenant_id, task_id, recipient_user_id, kind, channel) values (%L, %L, %L, %L, 'approve_draft', 'slack')$q$,
           test.id('h_bad'), test.id('acme'), test.id('t1a'), test.id('alice')),
    '23514', 'approval requests reference the draft being approved');

-- Drafts never reach SpiceDB; submitted responses do
select test.assert(not exists (select 1 from authz_relationships where resource_type = 'response' and resource_id = test.id('r1')),
                   'draft responses are not exposed to SpiceDB');
select test.assert(exists (select 1 from authz_relationships where resource_type = 'response' and resource_id = test.id('r1a') and relation = 'author'),
                   'submitted responses are exposed to SpiceDB');

-- #16: a case nobody could answer (every node declined, withheld or ran out of time) is 'unanswered', not 'failed'
insert into cases (id, tenant_id, graph_id, origin_node_id, asker_user_id, question)
values (test.id('c_unanswered'), test.id('acme'), test.id('acme_org'), test.id('vp_eng'), test.id('priya'), 'Q?');
update cases set status = 'unanswered', closed_at = now() where id = test.id('c_unanswered');
select test.assert((select status from cases where id = test.id('c_unanswered')) = 'unanswered',
                   'a case can end unanswered');
select test.assert_fails(
    format($q$update cases set status = 'mystery' where id = %L$q$, test.id('c_unanswered')),
    '23514', 'an unknown case status is refused');

rollback;
