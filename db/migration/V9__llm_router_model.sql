-- V9: which model routes questions for a tenant (ADR-0019).
--
-- The routing model belongs to one of the tenant's own providers, so it uses that
-- provider's endpoint and key (BYO keys, ADR-0005). At most one provider per tenant
-- sets it; a tenant without one routes with deterministic rules (FR-B12).

alter table llm_providers
    add column router_model text check (router_model is null or btrim(router_model) <> '');

create unique index llm_providers_one_router_per_tenant on llm_providers (tenant_id) where router_model is not null;

comment on column llm_providers.router_model is
    'Model id used by the LLM router (e.g. muse-ember-1.1). At most one provider per tenant; null everywhere means rule-based routing.';
