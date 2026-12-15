-- Hybrid nodes (ADR-0023): a request's draft belongs to the request's own task (AC11).
begin;
set constraints all immediate;
select test.seed_acme();

insert into cases (id, tenant_id, graph_id, origin_node_id, asker_user_id, question)
values (test.id('c1'), test.id('acme'), test.id('acme_org'), test.id('vp_eng'), test.id('priya'), 'Is the API ready?');
insert into tasks (id, tenant_id, graph_id, case_id, assignee_node_id, question, depth)
values (test.id('t_vp'), test.id('acme'), test.id('acme_org'), test.id('c1'), test.id('vp_eng'), 'Is the API ready?', 0);
insert into tasks (id, tenant_id, graph_id, case_id, parent_task_id, caller_node_id, assignee_node_id, question, depth)
values (test.id('t_backend'), test.id('acme'), test.id('acme_org'), test.id('c1'), test.id('t_vp'), test.id('vp_eng'),
        test.id('backend_lead'), 'Did the API pass load testing?', 1);

-- The backend lead's agent drafted an answer; VP Engineering has a draft of its own.
insert into responses (id, tenant_id, graph_id, task_id, author_node_id, answer, produced_by, autonomy_level)
values (test.id('r_backend_draft'), test.id('acme'), test.id('acme_org'), test.id('t_backend'),
        test.id('backend_lead'), 'It passed on 9 Dec.', 'hybrid', 2);
insert into responses (id, tenant_id, graph_id, task_id, author_node_id, answer, produced_by)
values (test.id('r_vp_draft'), test.id('acme'), test.id('acme_org'), test.id('t_vp'), test.id('vp_eng'), 'x', 'system');

------------------------------------------------------------------------------
-- A request may name only a draft of its own task
------------------------------------------------------------------------------

-- L2: approve the task's own draft.
insert into hitl_requests (id, tenant_id, task_id, recipient_user_id, kind, draft_response_id, channel)
values (test.id('approve_1'), test.id('acme'), test.id('t_backend'), test.id('carol'), 'approve_draft',
        test.id('r_backend_draft'), 'web');
-- L1: answer, with the task's own draft as notes.
insert into hitl_requests (id, tenant_id, task_id, recipient_user_id, kind, draft_response_id, channel)
values (test.id('notes_1'), test.id('acme'), test.id('t_backend'), test.id('carol'), 'answer',
        test.id('r_backend_draft'), 'web');
-- A plain question has no draft at all.
insert into hitl_requests (id, tenant_id, task_id, recipient_user_id, kind, channel)
values (test.id('plain_1'), test.id('acme'), test.id('t_backend'), test.id('carol'), 'answer', 'web');

select test.assert_fails(
    format($q$insert into hitl_requests (id, tenant_id, task_id, recipient_user_id, kind, draft_response_id, channel)
              values (%L, %L, %L, %L, 'approve_draft', %L, 'web')$q$,
           test.id('approve_other'), test.id('acme'), test.id('t_backend'), test.id('carol'), test.id('r_vp_draft')),
    '23503', 'a draft to approve is a response of the request''s own task');
select test.assert_fails(
    format($q$insert into hitl_requests (id, tenant_id, task_id, recipient_user_id, kind, draft_response_id, channel)
              values (%L, %L, %L, %L, 'answer', %L, 'web')$q$,
           test.id('notes_other'), test.id('acme'), test.id('t_backend'), test.id('carol'), test.id('r_vp_draft')),
    '23503', 'notes are a draft of the request''s own task');
select test.assert_fails(
    format($q$insert into hitl_requests (id, tenant_id, task_id, recipient_user_id, kind, draft_response_id, channel)
              values (%L, %L, %L, %L, 'review', %L, 'web')$q$,
           test.id('review_other'), test.id('acme'), test.id('t_vp'), test.id('priya'), test.id('r_backend_draft')),
    '23503', 'a review reviews a draft of its own task');
select test.assert_fails(
    format($q$update hitl_requests set task_id = %L where id = %L$q$, test.id('t_vp'), test.id('notes_1')),
    '23503', 'a request can''t be moved to another task away from its draft');

------------------------------------------------------------------------------
-- Deleting a draft clears only the link, never the request's task
------------------------------------------------------------------------------

delete from hitl_requests where id = test.id('approve_1');   -- approve_draft must name a draft (V4)
delete from responses where id = test.id('r_backend_draft');
select test.assert((select task_id = test.id('t_backend') and draft_response_id is null
                    from hitl_requests where id = test.id('notes_1')),
                   'deleting the notes keeps the question, on the same task');

rollback;
