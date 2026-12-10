-- LLM provider configuration (ADR-0019): at most one routing model per tenant.
begin;
select test.seed_acme();

insert into llm_providers (id, tenant_id, name, api_style, base_url, secret_ref, default_model, router_model)
values (test.id('meta'), test.id('acme'), 'meta', 'openai_compatible', 'https://api.meta.ai/v1', 'env:MODEL_API_KEY',
        'muse-spark-1.3', 'muse-ember-1.1');
select test.assert((select router_model from llm_providers where id = test.id('meta')) = 'muse-ember-1.1',
                   'a provider can carry the routing model');

-- A second provider without a routing model is fine; a second routing model is not.
insert into llm_providers (id, tenant_id, name, api_style, base_url, secret_ref, default_model)
values (test.id('local'), test.id('acme'), 'local', 'openai_compatible', 'http://localhost:8000/v1', 'env:LOCAL_KEY',
        'muse-glimmer');
select test.assert_fails(
    format($q$update llm_providers set router_model = 'muse-glimmer' where id = %L$q$, test.id('local')),
    '23505', 'at most one provider per tenant has a routing model');

-- Moving the routing model to another provider works in two steps.
update llm_providers set router_model = null where id = test.id('meta');
update llm_providers set router_model = 'muse-glimmer' where id = test.id('local');
select test.assert((select count(*) from llm_providers where router_model is not null) = 1,
                   'the routing model moved to the other provider');

select test.assert_fails(
    format($q$update llm_providers set router_model = '  ' where id = %L$q$, test.id('local')),
    '23514', 'a routing model id cannot be blank');

-- The limit is per tenant: another tenant has its own routing model.
insert into tenants (id, slug, name) values (test.id('globex'), 'globex', 'Globex');
select set_config('app.tenant_id', test.id('globex')::text, true);
insert into llm_providers (id, tenant_id, name, api_style, base_url, secret_ref, router_model)
values (test.id('globex_meta'), test.id('globex'), 'meta', 'openai_compatible', 'https://api.meta.ai/v1',
        'env:GLOBEX_KEY', 'muse-ember-1.1');
select test.assert((select count(*) from llm_providers) = 1, 'globex sees only its own provider (RLS)');

rollback;
