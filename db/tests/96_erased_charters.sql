-- What an old charter says can be erased, all of it and for good. Nothing else about it changes (ADR-0036).
begin;
set constraints all immediate;
select test.seed_acme();

create function pg_temp.version(p_name text, p_node text, p_version int, p_graph text default 'acme_org') returns void language sql as $$
    insert into charter_changes (id, tenant_id, graph_id, number, made_at, made_by, how, reasons)
    values (test.id(p_name || ' change'), test.id('acme'), test.id(p_graph), p_version, now(), 'Maya', 'hand', array['Phones: Sales answers', 'x']);
    insert into charter_versions (id, tenant_id, node_id, version, spec, source_text, summary, embedding, embedding_model, change_id)
    values (test.id(p_name), test.id('acme'), test.id(p_node), p_version, '{"answers": "call 0151"}', 'answers: call 0151', 'call 0151', '[1,2,3]', 'm',
            test.id(p_name || ' change'));
$$;
create function pg_temp.erase(p_name text) returns void language sql as $$
    update charter_versions set spec = '{}', source_text = null, summary = '', embedding = null, embedding_model = null, erased_at = now()
    where id = test.id(p_name);
$$;

select pg_temp.version('v1', 'vp_sales', 1);
select test.assert_fails($q$select pg_temp.erase('v1')$q$, '42501', 'the charter that questions are routed with cannot be erased');
select pg_temp.version('v2', 'vp_sales', 2);
select pg_temp.erase('v1');
select test.assert((select spec = '{}' and source_text is null and summary = '' and embedding is null and embedding_model is null and erased_at is not null
                    from charter_versions where id = test.id('v1')), 'an older one can');
select test.assert((select version = 1 and change_id = test.id('v1 change') and node_id = test.id('vp_sales') from charter_versions where id = test.id('v1')),
                   'its number, position and change stay');
select test.assert((select summary = 'call 0151' from charter_versions where id = test.id('v2')), 'the one after it stays');

-- All of it, and nothing else
select pg_temp.version('v3', 'vp_sales', 3);
select test.assert_fails($q$update charter_versions set summary = 'call', erased_at = now() where id = test.id('v2')$q$, '23514', 'part of a text cannot be erased');
select test.assert_fails($q$update charter_versions set spec = '{}', summary = '', embedding = null, embedding_model = null, erased_at = now()
                            where id = test.id('v2')$q$, '23514', 'the source goes, too');
select test.assert_fails($q$update charter_versions set spec = '{}', summary = '', source_text = null, erased_at = now()
                            where id = test.id('v2')$q$, '23514', 'and the search index, because it gives a text away');
select test.assert_fails($q$update charter_versions set spec = '{}', summary = '', source_text = null where id = test.id('v2')$q$, '42501', 'not without a note');
select test.assert_fails($q$update charter_versions set spec = '{}', source_text = null, summary = '', embedding = null, embedding_model = null,
                            erased_at = now(), version = 9 where id = test.id('v2')$q$, '42501', 'nothing else changes along with it');

-- For good
select test.assert_fails($q$update charter_versions set spec = '{"answers": "x"}', summary = 'x', erased_at = null where id = test.id('v1')$q$, '42501', 'it cannot be filled again');
select test.assert_fails($q$update charter_versions set erased_at = null where id = test.id('v1')$q$, '42501', 'nor lose its note');
select test.assert_fails($q$update charter_versions set erased_at = now() + interval '1 day' where id = test.id('v1')$q$, '42501', 'nor change it');
select test.assert_fails($q$update charter_versions set embedding = '[1]', embedding_model = 'm' where id = test.id('v1')$q$, '23514', 'nor get a search index');
select test.assert_fails($q$delete from charter_versions where id = test.id('v1')$q$, '42501', 'nor be deleted');

-- A position that is gone routes nothing, so its last charter can go as well
select pg_temp.version('last', 'eng_mgr_2', 4);
update nodes set status = 'archived', archived_at = now() where parent_id = test.id('eng_mgr_2');
update nodes set status = 'archived', archived_at = now() where id = test.id('eng_mgr_2');
select pg_temp.erase('last');
select test.assert((select erased_at is not null from charter_versions where id = test.id('last')), 'the last charter of an archived position can be erased');

-- Why something changed can say it, too
select test.assert_fails($q$update charter_changes set reasons = array['x'] where id = test.id('v1 change')$q$, '42501', 'single reasons cannot be taken out');
select test.assert_fails($q$update charter_changes set reasons = '{}', reasons_erased_at = now(), number = 8 where id = test.id('v1 change')$q$, '42501', 'nothing changes along with it');
select test.assert_fails($q$update charter_changes set reasons = '{}' where id = test.id('v1 change')$q$, '42501', 'not without a note');
select test.assert_fails($q$update charter_changes set reasons_erased_at = now() where id = test.id('v1 change')$q$, '23514', 'nor a note without it');
update charter_changes set reasons = '{}', reasons_erased_at = now() where id = test.id('v1 change');
select test.assert_fails($q$update charter_changes set reasons = array['Phones: Sales answers', 'x'] where id = test.id('v1 change')$q$, '23514', 'they cannot come back');
select test.assert_fails($q$update charter_changes set reasons = array['x'], reasons_erased_at = null where id = test.id('v1 change')$q$, '42501', 'not even without the note');
select test.assert((select reasons = '{}' and number = 1 and made_by = 'Maya' from charter_changes where id = test.id('v1 change')), 'all of them can be erased');

-- Nobody else's
insert into tenants (id, slug, name) values (test.id('globex'), 'globex', 'Globex');
select set_config('app.tenant_id', test.id('globex')::text, true);
select pg_temp.erase('v2');
select set_config('app.tenant_id', test.id('acme')::text, true);
select test.assert((select summary = 'call 0151' from charter_versions where id = test.id('v2')), 'globex can erase nothing of acme (RLS)');
rollback;
