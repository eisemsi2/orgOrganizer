-- V7: row-level security on every tenant-scoped table.
--
-- FORCE makes policies apply to the table owner too, so a single database role
-- can run migrations and the app (simpler self-hosting). Superusers and roles
-- with BYPASSRLS still bypass RLS: the app must NOT connect as one.
--
-- `tenants` has no RLS: it holds no sensitive data and background workers
-- iterate over it, setting app.tenant_id per tenant before touching anything else.
-- Foreign-key checks are not subject to RLS, so constraints still hold.

do $$
declare
    t text;
begin
    foreach t in array array[
        'users', 'chat_identities',
        'graphs', 'graph_shares', 'nodes', 'node_assignments', 'consult_links',
        'charter_versions', 'llm_providers', 'mcp_servers', 'user_credentials',
        'node_bindings', 'node_tools', 'projects', 'project_nodes',
        'cases', 'case_shares', 'tasks', 'responses', 'response_shares',
        'claims', 'declassifications', 'hitl_requests',
        'audit_events', 'authz_outbox'
    ]
    loop
        execute format('alter table %I enable row level security', t);
        execute format('alter table %I force row level security', t);
        execute format(
            'create policy tenant_isolation on %I using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant())',
            t);
    end loop;
end
$$;
