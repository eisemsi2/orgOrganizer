-- Charter versions never change, and point to the change of their own graph that made them (ADR-0035).
begin;
set constraints all immediate;
select test.seed_acme();

create function pg_temp.change(p_name text, p_graph text, p_number int, p_at timestamptz) returns void language sql as $$
    insert into charter_changes (id, tenant_id, graph_id, number, made_at, made_by, how, reasons)
    values (test.id(p_name), test.id('acme'), test.id(p_graph), p_number, p_at, 'Maya', 'assistant', array['Refunds: Billing answers']);
$$;
create function pg_temp.version(p_name text, p_node text, p_version int, p_change text) returns void language sql as $$
    insert into charter_versions (id, tenant_id, node_id, version, spec, summary, change_id)
    values (test.id(p_name), test.id('acme'), test.id(p_node), p_version, '{"answers": "refunds"}', 'refunds', test.id(p_change));
$$;

select pg_temp.change('change1', 'acme_org', 1, '2026-12-28 10:00+01');
select pg_temp.version('v1', 'vp_sales', 1, 'change1');
select pg_temp.version('v2', 'vp_eng', 1, 'change1');
select test.assert((select count(*) from charter_versions where change_id = test.id('change1')) = 2, 'one change can make several versions');
insert into charter_versions (id, tenant_id, node_id, version, spec, summary)
values (test.id('v3'), test.id('acme'), test.id('vp_sales'), 2, '{}', 'refunds');
select test.assert((select change_id is null from charter_versions where id = test.id('v3')), 'a version can be without a change');

-- A stored version never changes
select test.assert_fails($q$update charter_versions set summary = 'x'$q$, '42501', 'the text of a version cannot change');
select test.assert_fails($q$update charter_versions set spec = '{"answers": "x"}'$q$, '42501', 'nor its parts');
select test.assert_fails($q$update charter_versions set version = version + 10$q$, '42501', 'nor its number');
select test.assert_fails($q$update charter_versions set change_id = null where change_id is not null$q$, '42501', 'nor where it came from');
select test.assert_fails($q$delete from charter_versions$q$, '42501', 'a version cannot be deleted while its position exists');
select test.assert_fails($q$truncate charter_versions cascade$q$, '42501', 'not even all at once');
update charter_versions set embedding = '[1,2,3]', embedding_model = 'm' where id = test.id('v1');
select test.assert((select embedding_model = 'm' from charter_versions where id = test.id('v1')), 'the search index can be computed again');
select test.assert_fails($q$update charter_versions set embedding_model = 'n', summary = 'x' where embedding is not null$q$, '42501', 'but not together with the text');

-- A change doesn't change either. A run that goes on adds reasons, and its author can ask to be forgotten
select test.assert_fails($q$update charter_changes set reasons = array['x']$q$, '42501', 'the reasons of a change cannot change');
select test.assert_fails($q$update charter_changes set reasons = array['x'] || reasons$q$, '42501', 'nor begin with something else');
select test.assert_fails($q$update charter_changes set reasons = '{}'$q$, '42501', 'nor go away');
select test.assert_fails($q$update charter_changes set reasons = reasons || 'x'::text, how = 'hand'$q$, '42501', 'nothing changes along with more reasons');
update charter_changes set reasons = reasons || 'Support: opening hours'::text;
select test.assert((select reasons[1] = 'Refunds: Billing answers' and cardinality(reasons) = 2 from charter_changes), 'reasons can be added');
select test.assert_fails($q$update charter_changes set made_by = 'Tom'$q$, '42501', 'nobody else can become its author');
select test.assert_fails($q$update charter_changes set made_by = null, number = 7$q$, '42501', 'nothing changes along with it');
select test.assert_fails($q$delete from charter_changes$q$, '42501', 'a change cannot be deleted while its graph exists');
select test.assert_fails($q$truncate charter_changes cascade$q$, '42501', 'not even all at once');
update charter_changes set made_by = null;
select test.assert((select made_by is null and number = 1 from charter_changes), 'the author can be erased');

-- Numbers begin again with a new history, but the same change isn't there twice
select pg_temp.change('new1', 'acme_org', 1, '2026-12-30 10:00+01');
select test.assert_fails($q$select pg_temp.change('again', 'acme_org', 1, '2026-12-28 09:00+00')$q$, '23505', 'the same change is there once');
select test.assert_fails($q$select pg_temp.change('zero', 'acme_org', 0, now())$q$, '23514', 'numbers begin with 1');

-- Private graphs have their own changes
select pg_temp.change('private1', 'alice_team', 1, '2026-12-28 10:00+01');
select pg_temp.version('p1', 'p_root', 1, 'private1');
select test.assert_fails($q$select pg_temp.version('wrong', 'vp_sales', 9, 'private1')$q$, '23514', 'a company charter cannot point to a private change');
select test.assert_fails($q$select pg_temp.version('wrong', 'p_root', 9, 'change1')$q$, '23514', 'and a private one not to the company''s');

update node_assignments set ends_at = now() where id = test.id('holder:eng_mgr_1:alice');
update graphs set retention_until = now() - interval '1 second' where id = test.id('alice_team');
select test.assert(purge_expired_private_graphs() = 1, 'the private graph is purged');
select test.assert(not exists (select 1 from charter_versions where id = test.id('p1')), 'its versions go with it');
select test.assert(not exists (select 1 from charter_changes where id = test.id('private1')), 'and its changes');
select test.assert((select count(*) from charter_changes) = 2, 'the company keeps its own');

-- pg_dump writes foreign keys in the order of their names. After a restore, the changes of a graph are therefore deleted before its nodes.
alter table nodes drop constraint nodes_tenant_id_graph_id_fkey;
alter table nodes add constraint nodes_tenant_id_graph_id_fkey foreign key (tenant_id, graph_id) references graphs (tenant_id, id) on delete cascade;
insert into graphs (id, tenant_id, kind, name, owner_user_id, anchor_node_id)
values (test.id('dan_team'), test.id('acme'), 'private', 'Dan team', test.id('dan'), test.id('eng_mgr_2'));
insert into nodes (id, tenant_id, graph_id, title) values (test.id('d_root'), test.id('acme'), test.id('dan_team'), 'Dan');
select pg_temp.change('dan1', 'dan_team', 1, '2026-12-28 10:00+01');
select pg_temp.version('d1', 'd_root', 1, 'dan1');
update users set status = 'deactivated', deactivated_at = now() where id = test.id('dan');
update graphs set retention_until = now() - interval '1 second' where id = test.id('dan_team');
set constraints all deferred;   -- as in the app
select test.assert(purge_expired_private_graphs() = 1, 'a private graph can also be purged after a restore');
set constraints all immediate;
select test.assert(not exists (select 1 from charter_changes where id = test.id('dan1')), 'and nothing is left of it');

-- Nobody else's
insert into tenants (id, slug, name) values (test.id('globex'), 'globex', 'Globex');
select set_config('app.tenant_id', test.id('globex')::text, true);
select test.assert((select count(*) from charter_changes) = 0, 'globex sees no changes of acme (RLS)');
select test.assert_fails($q$select pg_temp.change('x', 'acme_org', 5, now())$q$, '42501', 'and can add none');
rollback;
