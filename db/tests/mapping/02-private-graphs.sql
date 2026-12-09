-- Builds the org of authz/validations/02-private-graphs.yaml in Postgres and
-- prints authz_relationships. scripts/test-db.sh compares the output with the
-- scenario's relationships, proving the view emits what the schema tests assume.
begin;
do $$
declare
    acme uuid := test.id('acme');
begin
    insert into tenants (id, slug, name) values (acme, 'acme', 'Acme');
    perform set_config('app.tenant_id', acme::text, true);

    insert into users (id, tenant_id, email, display_name, is_admin)
    select test.id(n), acme, n || '@acme.test', n, n = 'ada'
    from unnest(array['ada', 'maya', 'priya', 'alice', 'bob', 'erin', 'frank', 'gina']) n;

    insert into graphs (id, tenant_id, kind, name) values (test.id('acme_org'), acme, 'canonical', 'Acme');
    insert into nodes (id, tenant_id, graph_id, parent_id, title) values
        (test.id('ceo'),       acme, test.id('acme_org'), null,              'CEO'),
        (test.id('vp_eng'),    acme, test.id('acme_org'), test.id('ceo'),    'VP Eng'),
        (test.id('eng_mgr_1'), acme, test.id('acme_org'), test.id('vp_eng'), 'EM 1');

    insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at, ends_at) values
        (gen_random_uuid(), acme, test.id('ceo'),       test.id('maya'),  'holder',   now() - interval '1 year', null),
        (gen_random_uuid(), acme, test.id('vp_eng'),    test.id('priya'), 'holder',   now() - interval '1 year', null),
        (gen_random_uuid(), acme, test.id('eng_mgr_1'), test.id('alice'), 'holder',   now() - interval '1 year', null),
        (gen_random_uuid(), acme, test.id('eng_mgr_1'), test.id('bob'),   'delegate', now() - interval '1 day', '2030-01-01T00:00:00Z');

    insert into graphs (id, tenant_id, kind, name, owner_user_id, anchor_node_id)
    values (test.id('alice_team'), acme, 'private', 'Alice team', test.id('alice'), test.id('eng_mgr_1'));
    insert into graph_shares (tenant_id, graph_id, user_id, expires_at) values
        (acme, test.id('alice_team'), test.id('frank'), '2030-01-01T00:00:00Z'),
        (acme, test.id('alice_team'), test.id('gina'),  '2020-01-01T00:00:00Z');

    insert into nodes (id, tenant_id, graph_id, parent_id, title) values
        (test.id('p_root'),           acme, test.id('alice_team'), null,                    'root'),
        (test.id('p_carol_insights'), acme, test.id('alice_team'), test.id('p_root'),        'carol'),
        (test.id('p_dan_insights'),   acme, test.id('alice_team'), test.id('p_root'),        'dan'),
        (test.id('p_dan_deepdive'),   acme, test.id('alice_team'), test.id('p_dan_insights'), 'dan deep dive');
    insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at)
    values (gen_random_uuid(), acme, test.id('p_dan_deepdive'), test.id('erin'), 'holder', now() - interval '1 day');
end
$$;
select * from test.relationships();
rollback;
