-- V2: tenants, users, chat identities.
--
-- Convention: every tenant-scoped table has `tenant_id` and a UNIQUE (tenant_id, id)
-- so other tables can use composite foreign keys (tenant_id, x_id). That makes
-- cross-tenant references impossible at the database level (authz invariant I6).

create table tenants (
    id          uuid primary key,
    slug        text not null unique check (slug ~ '^[a-z0-9][a-z0-9-]{1,62}$'),
    name        text not null,
    settings    jsonb not null default '{}' check (jsonb_typeof(settings) = 'object'),
    created_at  timestamptz not null default now()
);

comment on column tenants.settings is
    'Tenant policies, e.g. {"private_graph_retention_days": 30}.';

create table users (
    id              uuid primary key,
    tenant_id       uuid not null references tenants (id),
    email           text not null,
    display_name    text not null,
    is_admin        boolean not null default false,
    status          text not null default 'active' check (status in ('active', 'deactivated')),
    created_at      timestamptz not null default now(),
    deactivated_at  timestamptz,
    unique (tenant_id, id),
    check ((status = 'deactivated') = (deactivated_at is not null))
);

create unique index users_tenant_email_uq on users (tenant_id, lower(email));

comment on table users is
    'Users are never hard-deleted (audit and history reference them). Offboarding sets status = deactivated; erasure anonymizes email/display_name.';

-- Mapping of Slack / Teams accounts to users.
create table chat_identities (
    id                uuid primary key,
    tenant_id         uuid not null,
    user_id           uuid not null,
    provider          text not null check (provider in ('slack', 'teams')),
    workspace_id      text not null,
    external_user_id  text not null,
    created_at        timestamptz not null default now(),
    foreign key (tenant_id, user_id) references users (tenant_id, id) on delete cascade,
    unique (provider, workspace_id, external_user_id)
);
