-- Tenant isolation: row-level security and composite foreign keys.
begin;

-- Catch-all: every table with a tenant_id column (except tenants itself) has
-- RLS enabled AND forced, with a tenant_isolation policy. A new table that
-- forgets RLS fails here.
select test.assert(
    not exists (
        select 1
        from pg_class c
        join pg_namespace ns on ns.oid = c.relnamespace and ns.nspname = 'public'
        where c.relkind = 'r'
          and exists (select 1 from pg_attribute a where a.attrelid = c.oid and a.attname = 'tenant_id' and not a.attisdropped)
          and (not c.relrowsecurity or not c.relforcerowsecurity
               or not exists (select 1 from pg_policy p where p.polrelid = c.oid and p.polname = 'tenant_isolation'))
    ),
    'every tenant-scoped table has forced RLS and a tenant_isolation policy: ' || coalesce((
        select string_agg(c.relname, ', ')
        from pg_class c
        join pg_namespace ns on ns.oid = c.relnamespace and ns.nspname = 'public'
        where c.relkind = 'r'
          and exists (select 1 from pg_attribute a where a.attrelid = c.oid and a.attname = 'tenant_id' and not a.attisdropped)
          and (not c.relrowsecurity or not c.relforcerowsecurity
               or not exists (select 1 from pg_policy p where p.polrelid = c.oid and p.polname = 'tenant_isolation'))), ''));

select test.seed_acme();

insert into tenants (id, slug, name) values (test.id('globex'), 'globex', 'Globex');
select set_config('app.tenant_id', test.id('globex')::text, true);
insert into users (id, tenant_id, email, display_name)
values (test.id('mallory'), test.id('globex'), 'mallory@globex.test', 'Mallory');

select test.assert((select count(*) from users) = 1, 'a tenant sees only its own users');
select test.assert((select count(*) from nodes) = 0, 'a tenant sees no other tenant''s nodes');
select test.assert((select count(*) from authz_relationships where tenant_id = test.id('acme')) = 0,
                   'authz_relationships respects RLS (security_invoker)');

select test.assert_fails(
    format($q$insert into users (id, tenant_id, email, display_name) values (%L, %L, 'x@acme.test', 'X')$q$,
           test.id('intruder'), test.id('acme')),
    '42501', 'RLS blocks writing rows for another tenant');

select test.assert_fails(
    format($q$insert into graphs (id, tenant_id, kind, name) values (%L, %L, 'canonical', 'Globex');
              insert into nodes (id, tenant_id, graph_id, parent_id, title) values (%L, %L, %L, %L, 'Sneaky')$q$,
           test.id('globex_org'), test.id('globex'), test.id('sneaky'), test.id('globex'), test.id('acme_org'), test.id('ceo')),
    '23503', 'composite FK blocks referencing another tenant''s graph (I6)');

select set_config('app.tenant_id', test.id('acme')::text, true);
select test.assert((select count(*) from users) = 11, 'acme sees its own users');
select test.assert_fails(
    format($q$update users set tenant_id = %L where id = %L$q$, test.id('globex'), test.id('bob')),
    '42501', 'RLS blocks moving a row to another tenant');

select set_config('app.tenant_id', '', true);
select test.assert((select count(*) from users) = 0, 'no tenant context means no rows');
select test.assert((select count(*) from tenants) = 2, 'tenants table is readable for background iteration');

rollback;
