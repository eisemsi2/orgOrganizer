-- Test helpers, installed in the test database only.

create schema if not exists test;

-- Deterministic, readable ids: test.id('alice') always returns the same uuid,
-- and test.name(uuid) maps it back for rendering relationships.
create table if not exists test.names (name text primary key, id uuid not null unique);

create or replace function test.id(p_name text) returns uuid
    language plpgsql
as $$
declare
    v_id uuid := md5('orgorganizer-test:' || p_name)::uuid;
begin
    insert into test.names (name, id) values (p_name, v_id) on conflict do nothing;
    return v_id;
end
$$;

create or replace function test.name(p_id uuid) returns text
    language sql stable
as $$
    select coalesce((select name from test.names where id = p_id), p_id::text)
$$;

create or replace function test.assert(p_condition boolean, p_label text) returns void
    language plpgsql
as $$
begin
    if p_condition is distinct from true then
        raise exception 'ASSERTION FAILED: %', p_label;
    end if;
end
$$;

-- Asserts that p_sql fails with SQLSTATE p_state (e.g. 23514 check, 23503 FK,
-- 23505 unique, 23P01 exclusion, 42501 RLS / insufficient privilege).
create or replace function test.assert_fails(p_sql text, p_state text, p_label text) returns void
    language plpgsql
as $$
begin
    begin
        execute p_sql;
    exception when others then
        if sqlstate <> p_state then
            raise exception 'ASSERTION FAILED: % (expected SQLSTATE %, got %: %)', p_label, p_state, sqlstate, sqlerrm;
        end if;
        return;
    end;
    raise exception 'ASSERTION FAILED: % (statement succeeded, expected SQLSTATE %)', p_label, p_state;
end
$$;

-- Renders authz_relationships in zed syntax using test names.
create or replace function test.relationships() returns setof text
    language sql stable
as $$
    select format('%s:%s#%s@%s:%s%s%s',
                  resource_type, test.name(resource_id), relation,
                  subject_type, test.name(subject_id),
                  case when subject_relation is not null then '#' || subject_relation else '' end,
                  case when expires_at is not null
                       then '[expiration:' || to_char(expires_at at time zone 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"') || ']'
                       else '' end)
    from authz_relationships
$$;

-- Standard fixture (call inside a transaction that is rolled back):
--
-- tenant acme; canonical graph acme_org:
--   ceo (maya)
--   ├── vp_eng (priya)
--   │   ├── eng_mgr_1 (alice)
--   │   │   └── backend_lead (carol)
--   │   └── eng_mgr_2 (dan)
--   └── vp_sales (sam)
-- private graph alice_team (owner alice, anchor eng_mgr_1): p_root -> p_carol_insights
-- ada is a tenant admin; bob, erin, frank, zoe hold nothing.
create or replace function test.seed_acme() returns void
    language plpgsql
as $$
declare
    acme uuid := test.id('acme');
    org  uuid := test.id('acme_org');
begin
    insert into tenants (id, slug, name) values (acme, 'acme', 'Acme');
    perform set_config('app.tenant_id', acme::text, true);

    insert into users (id, tenant_id, email, display_name, is_admin)
    select test.id(n), acme, n || '@acme.test', initcap(n), n = 'ada'
    from unnest(array['ada', 'maya', 'priya', 'alice', 'bob', 'carol', 'dan', 'erin', 'frank', 'sam', 'zoe']) n;

    insert into graphs (id, tenant_id, kind, name) values (org, acme, 'canonical', 'Acme');

    insert into nodes (id, tenant_id, graph_id, parent_id, title) values
        (test.id('ceo'),          acme, org, null,                 'CEO'),
        (test.id('vp_eng'),       acme, org, test.id('ceo'),       'VP Engineering'),
        (test.id('vp_sales'),     acme, org, test.id('ceo'),       'VP Sales'),
        (test.id('eng_mgr_1'),    acme, org, test.id('vp_eng'),    'Engineering Manager 1'),
        (test.id('eng_mgr_2'),    acme, org, test.id('vp_eng'),    'Engineering Manager 2'),
        (test.id('backend_lead'), acme, org, test.id('eng_mgr_1'), 'Backend Lead');

    insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at)
    select test.id('holder:' || node || ':' || person), acme, test.id(node), test.id(person), 'holder', now() - interval '30 days'
    from (values ('ceo', 'maya'), ('vp_eng', 'priya'), ('vp_sales', 'sam'), ('eng_mgr_1', 'alice'),
                 ('eng_mgr_2', 'dan'), ('backend_lead', 'carol')) v (node, person);

    insert into graphs (id, tenant_id, kind, name, owner_user_id, anchor_node_id)
    values (test.id('alice_team'), acme, 'private', 'Alice team insights', test.id('alice'), test.id('eng_mgr_1'));

    insert into nodes (id, tenant_id, graph_id, parent_id, title) values
        (test.id('p_root'),           acme, test.id('alice_team'), null,             'Team overview'),
        (test.id('p_carol_insights'), acme, test.id('alice_team'), test.id('p_root'), 'Carol insights');
end
$$;
