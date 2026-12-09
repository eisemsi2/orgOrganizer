-- Builds the org of authz/validations/06-archived-private-graph.yaml through
-- the real archival path (ending the owner's holding) and prints authz_relationships.
begin;
do $$
declare
    acme uuid := test.id('acme');
begin
    insert into tenants (id, slug, name) values (acme, 'acme', 'Acme');
    perform set_config('app.tenant_id', acme::text, true);

    insert into users (id, tenant_id, email, display_name)
    select test.id(n), acme, n || '@acme.test', n
    from unnest(array['maya', 'priya', 'alice', 'zoe', 'frank']) n;

    insert into graphs (id, tenant_id, kind, name) values (test.id('acme_org'), acme, 'canonical', 'Acme');
    insert into nodes (id, tenant_id, graph_id, parent_id, title) values
        (test.id('vp_eng'),    acme, test.id('acme_org'), null,              'VP Eng'),
        (test.id('eng_mgr_1'), acme, test.id('acme_org'), test.id('vp_eng'), 'EM 1'),
        (test.id('staff_eng'), acme, test.id('acme_org'), test.id('vp_eng'), 'Staff Eng');
    insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at) values
        (gen_random_uuid(), acme, test.id('vp_eng'),    test.id('priya'), 'holder', now() - interval '1 year'),
        (test.id('alice@em1'), acme, test.id('eng_mgr_1'), test.id('alice'), 'holder', now() - interval '1 year');

    insert into graphs (id, tenant_id, kind, name, owner_user_id, anchor_node_id) values
        (test.id('alice_team'), acme, 'private', 'Alice team', test.id('alice'), test.id('eng_mgr_1')),
        (test.id('old_team'),   acme, 'private', 'Old team',   test.id('alice'), test.id('eng_mgr_1'));
    insert into graph_shares (tenant_id, graph_id, user_id, expires_at)
    values (acme, test.id('alice_team'), test.id('frank'), '2031-06-01T00:00:00Z');
    insert into nodes (id, tenant_id, graph_id, parent_id, title) values
        (test.id('p_root'),           acme, test.id('alice_team'), null,             'root'),
        (test.id('p_carol_insights'), acme, test.id('alice_team'), test.id('p_root'), 'carol'),
        (test.id('old_root'),         acme, test.id('old_team'),   null,             'old root');

    -- Hand-over: alice moves to staff_eng, zoe takes eng_mgr_1. This archives both graphs.
    update node_assignments set ends_at = now() where id = test.id('alice@em1');
    insert into node_assignments (id, tenant_id, node_id, user_id, kind) values
        (gen_random_uuid(), acme, test.id('eng_mgr_1'), test.id('zoe'),   'holder'),
        (gen_random_uuid(), acme, test.id('staff_eng'), test.id('alice'), 'holder');

    -- Fix retention dates to match the scenario (one window open, one passed).
    update graphs set retention_until = '2030-01-01T00:00:00Z' where id = test.id('alice_team');
    update graphs set retention_until = '2020-01-01T00:00:00Z' where id = test.id('old_team');
end
$$;
select * from test.relationships();
rollback;
