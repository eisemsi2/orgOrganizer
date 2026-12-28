-- Graph structure invariants (authz/README.md I1-I5) and binding rules.
begin;
select test.seed_acme();

-- I4 and one canonical graph per tenant
select test.assert_fails(
    format($q$insert into graphs (id, tenant_id, kind, name) values (%L, %L, 'canonical', 'Second')$q$,
           test.id('second_org'), test.id('acme')),
    '23505', 'one canonical graph per tenant');
select test.assert_fails(
    format($q$update graphs set owner_user_id = %L where id = %L$q$, test.id('maya'), test.id('acme_org')),
    '23514', 'canonical graph cannot have an owner (I4)');

-- I1: parent in the same graph; one root per graph
select test.assert_fails(
    format($q$insert into nodes (id, tenant_id, graph_id, parent_id, title) values (%L, %L, %L, %L, 'X')$q$,
           test.id('p_x'), test.id('acme'), test.id('alice_team'), test.id('eng_mgr_1')),
    '23503', 'a private node cannot have a canonical parent (I1)');
select test.assert_fails(
    format($q$insert into nodes (id, tenant_id, graph_id, title) values (%L, %L, %L, 'Second root')$q$,
           test.id('root2'), test.id('acme'), test.id('acme_org')),
    '23505', 'one root per graph');

-- I2: no cycles; legitimate reorg works
select test.assert_fails(
    format($q$update nodes set parent_id = %L where id = %L$q$, test.id('backend_lead'), test.id('vp_eng')),
    '23514', 'moving a node under its own descendant is rejected (I2)');
select test.assert_fails(
    format($q$update nodes set parent_id = id where id = %L$q$, test.id('vp_eng')),
    '23514', 'a node cannot be its own parent');
update nodes set parent_id = test.id('eng_mgr_2') where id = test.id('backend_lead');
select test.assert((select parent_id from nodes where id = test.id('backend_lead')) = test.id('eng_mgr_2'),
                   'moving a subtree succeeds');

-- Holders and delegates
select test.assert_fails(
    format($q$insert into node_assignments (id, tenant_id, node_id, user_id, kind) values (%L, %L, %L, %L, 'holder')$q$,
           test.id('a1'), test.id('acme'), test.id('vp_eng'), test.id('dan')),
    '23P01', 'a node has at most one holder at a time');
select test.assert_fails(
    format($q$insert into node_assignments (id, tenant_id, node_id, user_id, kind) values (%L, %L, %L, %L, 'delegate')$q$,
           test.id('a2'), test.id('acme'), test.id('vp_eng'), test.id('bob')),
    '23514', 'delegation must have an end date');
select test.assert_fails(
    format($q$insert into node_assignments (id, tenant_id, node_id, user_id, kind, ends_at)
              values (%L, %L, %L, %L, 'delegate', now() + interval '7 days')$q$,
           test.id('a3'), test.id('acme'), test.id('p_root'), test.id('bob')),
    '23514', 'delegates cannot be assigned inside private graphs (D8)');
insert into node_assignments (id, tenant_id, node_id, user_id, kind, ends_at)
values (test.id('a4'), test.id('acme'), test.id('vp_eng'), test.id('bob'), 'delegate', now() + interval '7 days');

-- I3: consult links stay inside one graph
select test.assert_fails(
    format($q$insert into consult_links (tenant_id, graph_id, target_node_id, source_node_id) values (%L, %L, %L, %L)$q$,
           test.id('acme'), test.id('acme_org'), test.id('p_root'), test.id('eng_mgr_1')),
    '23503', 'consult links cannot cross graphs (I3)');

-- Private graphs
select test.assert_fails(
    format($q$insert into graphs (id, tenant_id, kind, name, owner_user_id, anchor_node_id)
              values (%L, %L, 'private', 'Not mine', %L, %L)$q$,
           test.id('g_bad1'), test.id('acme'), test.id('alice'), test.id('eng_mgr_2')),
    '23514', 'the owner must hold the anchor node');
select test.assert_fails(
    format($q$insert into graphs (id, tenant_id, kind, name, owner_user_id, anchor_node_id)
              values (%L, %L, 'private', 'Nested', %L, %L)$q$,
           test.id('g_bad2'), test.id('acme'), test.id('alice'), test.id('p_root')),
    '23514', 'private graphs are anchored at canonical nodes');
select test.assert_fails(
    format($q$update graphs set owner_user_id = %L where id = %L$q$, test.id('priya'), test.id('alice_team')),
    '23514', 'private graph owner is immutable');
select test.assert_fails(
    format($q$insert into graph_shares (tenant_id, graph_id, user_id, expires_at) values (%L, %L, %L, now() + interval '1 day')$q$,
           test.id('acme'), test.id('acme_org'), test.id('bob')),
    '23514', 'only private graphs can be shared');

-- Projects
insert into projects (id, tenant_id, name, lead_user_id) values (test.id('proj_x'), test.id('acme'), 'Project X', test.id('alice'));
select test.assert_fails(
    format($q$insert into project_nodes (tenant_id, project_id, node_id) values (%L, %L, %L)$q$,
           test.id('acme'), test.id('proj_x'), test.id('p_root')),
    '23514', 'private nodes cannot be project members');

-- Bindings
insert into llm_providers (id, tenant_id, name, api_style, secret_ref)
values (test.id('llm'), test.id('acme'), 'Main', 'openai_compatible', 'vault:kv/llm/main');
select test.assert_fails(
    format($q$insert into node_bindings (node_id, tenant_id, kind, autonomy_level) values (%L, %L, 'human', 3)$q$,
           test.id('vp_eng'), test.id('acme')),
    '23514', 'human-bound nodes have autonomy level 0');
select test.assert_fails(
    format($q$insert into node_bindings (node_id, tenant_id, kind) values (%L, %L, 'agent')$q$,
           test.id('vp_eng'), test.id('acme')),
    '23514', 'agent bindings need an LLM provider (BYO key)');
insert into node_bindings (node_id, tenant_id, kind, autonomy_level, llm_provider_id, model)
values (test.id('backend_lead'), test.id('acme'), 'hybrid', 2, test.id('llm'), 'some-model');

-- #30: a binding may set its agent's reasoning effort; empty means the default (low from the charter, medium with tools).
select test.assert((select reasoning_effort is null from node_bindings where node_id = test.id('backend_lead')),
                   'no reasoning effort set: the default applies');
update node_bindings set reasoning_effort = 'high' where node_id = test.id('backend_lead');
select test.assert_fails(
    format($q$update node_bindings set reasoning_effort = 'none' where node_id = %L$q$, test.id('backend_lead')),
    '23514', 'only the reasoning efforts OrgAsk sends are allowed');
select test.assert_fails(
    format($q$update node_bindings set reasoning_effort = 'HIGH' where node_id = %L$q$, test.id('backend_lead')),
    '23514', 'reasoning effort is stored lower case, as sent on the wire');


-- I7: an active node's parent is active (#23). Checked at commit, so a subtree can be archived in one transaction;
-- made immediate here because the test never commits.
insert into nodes (id, tenant_id, graph_id, parent_id, title) values
    (test.id('team_x'),   test.id('acme'), test.id('acme_org'), test.id('vp_sales'), 'Team X'),
    (test.id('member_x'), test.id('acme'), test.id('acme_org'), test.id('team_x'),   'Member X');
set constraints nodes_parent_active immediate;
select test.assert_fails(
    format($q$update nodes set status = 'archived', archived_at = now() where id = %L$q$, test.id('team_x')),
    '23514', 'a node with active reports cannot be archived (I7)');
update nodes set status = 'archived', archived_at = now() where id = test.id('member_x');
update nodes set status = 'archived', archived_at = now() where id = test.id('team_x');
select test.assert((select status from nodes where id = test.id('team_x')) = 'archived',
                   'archiving the reports first, then the node, succeeds');
select test.assert_fails(
    format($q$insert into nodes (id, tenant_id, graph_id, parent_id, title) values (%L, %L, %L, %L, 'New')$q$,
           test.id('new_x'), test.id('acme'), test.id('acme_org'), test.id('team_x')),
    '23514', 'no new active node under an archived one (I7)');
select test.assert_fails(
    format($q$update nodes set parent_id = %L where id = %L$q$, test.id('team_x'), test.id('eng_mgr_2')),
    '23514', 'no moving an active node under an archived one (I7)');
select test.assert_fails(
    format($q$update nodes set status = 'active', archived_at = null where id = %L$q$, test.id('member_x')),
    '23514', 'no reactivating a node under an archived parent (I7)');

-- Deferred: a whole subtree archived in one statement, checked when constraints are checked.
insert into nodes (id, tenant_id, graph_id, parent_id, title) values
    (test.id('team_y'),   test.id('acme'), test.id('acme_org'), test.id('vp_sales'), 'Team Y'),
    (test.id('member_y'), test.id('acme'), test.id('acme_org'), test.id('team_y'),   'Member Y'),
    (test.id('team_z'),   test.id('acme'), test.id('acme_org'), test.id('vp_sales'), 'Team Z'),
    (test.id('member_z'), test.id('acme'), test.id('acme_org'), test.id('team_z'),   'Member Z');
set constraints nodes_parent_active deferred;
update nodes set status = 'archived', archived_at = now() where id in (test.id('team_y'), test.id('member_y'));
set constraints nodes_parent_active immediate;
select test.assert((select count(*) from nodes where id in (test.id('team_y'), test.id('member_y'))
                    and status = 'archived') = 2, 'a subtree archives in one statement');
set constraints nodes_parent_active deferred;
update nodes set status = 'archived', archived_at = now() where id = test.id('team_z');
select test.assert_fails('set constraints nodes_parent_active immediate', '23514',
                         'a deferred archive that leaves active reports fails at the check (I7)');

-- The deferred check runs as the changed row's tenant, whatever the session has set by then (review finding).
insert into nodes (id, tenant_id, graph_id, parent_id, title) values
    (test.id('team_w'),   test.id('acme'), test.id('acme_org'), test.id('vp_sales'), 'Team W'),
    (test.id('member_w'), test.id('acme'), test.id('acme_org'), test.id('team_w'),   'Member W');
set constraints nodes_parent_active deferred;
update nodes set status = 'archived', archived_at = now() where id = test.id('team_w');
select set_config('app.tenant_id', '', true);
select test.assert_fails('set constraints nodes_parent_active immediate', '23514',
                         'a deferred check with no tenant set still sees the active reports (I7)');
select test.assert(coalesce(current_setting('app.tenant_id', true), '') = '', 'the session''s tenant setting is put back');

rollback;
