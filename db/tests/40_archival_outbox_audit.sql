-- Private-graph archival and purge (ADR-0016), outbox enqueueing, audit immutability.
begin;
set constraints all immediate;
select test.seed_acme();

-- Outbox: structural changes enqueue resyncs
select test.assert(exists (select 1 from authz_outbox where object_type = 'node' and object_id = test.id('eng_mgr_1')),
                   'creating a node and its holder enqueues the node');
insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at, ends_at)
values (test.id('future_delegate'), test.id('acme'), test.id('vp_sales'), test.id('bob'), 'delegate',
        now() + interval '3 days', now() + interval '10 days');
select test.assert(exists (select 1 from authz_outbox where object_id = test.id('vp_sales') and not_before = now() + interval '3 days'),
                   'a future assignment schedules a resync at its start');
select test.assert(not exists (select 1 from authz_relationships where resource_id = test.id('vp_sales') and subject_id = test.id('bob')),
                   'a future delegate has no relationship yet');

-- A private case + declassified copy, to check what survives the purge
insert into cases (id, tenant_id, graph_id, origin_node_id, asker_user_id, question)
values (test.id('c3'), test.id('acme'), test.id('alice_team'), test.id('p_root'), test.id('alice'), 'q');
insert into tasks (id, tenant_id, graph_id, case_id, assignee_node_id, question, depth)
values (test.id('t3'), test.id('acme'), test.id('alice_team'), test.id('c3'), test.id('p_root'), 'q', 0);
insert into responses (id, tenant_id, graph_id, task_id, author_node_id, status, answer, produced_by, submitted_at)
values (test.id('r3'), test.id('acme'), test.id('alice_team'), test.id('t3'), test.id('p_root'), 'submitted', 'private', 'agent', now());
insert into cases (id, tenant_id, graph_id, origin_node_id, asker_user_id, question)
values (test.id('c1'), test.id('acme'), test.id('acme_org'), test.id('vp_eng'), test.id('priya'), 'q');
insert into tasks (id, tenant_id, graph_id, case_id, assignee_node_id, question, depth)
values (test.id('t1'), test.id('acme'), test.id('acme_org'), test.id('c1'), test.id('vp_eng'), 'q', 0);
insert into tasks (id, tenant_id, graph_id, case_id, parent_task_id, caller_node_id, assignee_node_id, question, depth)
values (test.id('t1a'), test.id('acme'), test.id('acme_org'), test.id('c1'), test.id('t1'), test.id('vp_eng'), test.id('eng_mgr_1'), 'q', 1);
insert into responses (id, tenant_id, graph_id, task_id, author_node_id, status, answer, produced_by, submitted_at)
values (test.id('r1a_pub'), test.id('acme'), test.id('acme_org'), test.id('t1a'), test.id('eng_mgr_1'), 'submitted', 'public copy', 'human', now());
insert into declassifications (id, tenant_id, source_graph_id, source_response_id, target_response_id, approved_by_user_id)
values (test.id('d1'), test.id('acme'), test.id('alice_team'), test.id('r3'), test.id('r1a_pub'), test.id('alice'));

-- Archival: alice hands eng_mgr_1 over to zoe
update node_assignments set ends_at = now() where id = test.id('holder:eng_mgr_1:alice');
select test.assert((select status from graphs where id = test.id('alice_team')) = 'archived',
                   'ending the owner''s holding archives the private graph');
select test.assert((select retention_until from graphs where id = test.id('alice_team')) = now() + interval '30 days',
                   'default retention is 30 days');
insert into node_assignments (id, tenant_id, node_id, user_id, kind)
values (test.id('holder:eng_mgr_1:zoe'), test.id('acme'), test.id('eng_mgr_1'), test.id('zoe'), 'holder');

select test.assert(not exists (select 1 from authz_relationships where resource_id = test.id('alice_team') and relation = 'owner'),
                   'an archived graph has no owner relationship');
select test.assert(exists (select 1 from authz_relationships where resource_id = test.id('alice_team') and relation = 'member'
                           and subject_id = test.id('alice') and expires_at = now() + interval '30 days'),
                   'the former owner becomes an expiring member');
select test.assert(not exists (select 1 from authz_relationships where resource_id = test.id('alice_team') and subject_id = test.id('zoe')),
                   'the new holder of the anchor node gets nothing');

select test.assert_fails(
    format($q$update graphs set status = 'active', archived_at = null, retention_until = null where id = %L$q$, test.id('alice_team')),
    '23514', 'archived graphs cannot be reactivated');

-- Deactivating a user archives their private graphs
insert into graphs (id, tenant_id, kind, name, owner_user_id, anchor_node_id)
values (test.id('dan_team'), test.id('acme'), 'private', 'Dan team', test.id('dan'), test.id('eng_mgr_2'));
update users set status = 'deactivated', deactivated_at = now() where id = test.id('dan');
select test.assert((select status from graphs where id = test.id('dan_team')) = 'archived',
                   'deactivating the owner archives their private graphs');

-- Purge after retention: private data is gone, the declassified copy remains
update graphs set retention_until = now() - interval '1 second' where id = test.id('alice_team');
select test.assert(purge_expired_private_graphs() = 1, 'one expired private graph purged');
select test.assert(not exists (select 1 from nodes where graph_id = test.id('alice_team')), 'private nodes are deleted');
select test.assert(not exists (select 1 from responses where id = test.id('r3')), 'private responses are deleted');
select test.assert(exists (select 1 from responses where id = test.id('r1a_pub')), 'the declassified copy survives');
select test.assert((select source_response_id is null and source_graph_id = test.id('alice_team')
                    from declassifications where id = test.id('d1')),
                   'the declassification record survives without its source');

-- Audit log is append-only
insert into audit_events (tenant_id, actor_kind, actor_user_id, action, object_type, object_id)
values (test.id('acme'), 'user', test.id('alice'), 'response.declassified', 'response', test.id('r1a_pub'));
select test.assert_fails($q$update audit_events set action = 'case.created'$q$, '42501', 'audit events cannot be updated');
select test.assert_fails($q$delete from audit_events$q$, '42501', 'audit events cannot be deleted');
select test.assert_fails(
    format($q$insert into audit_events (tenant_id, actor_kind, action, object_type, object_id) values (%L, 'user', 'x.y', 'case', %L)$q$,
           test.id('acme'), test.id('c1')),
    '23514', 'user actions record the acting user');

rollback;
