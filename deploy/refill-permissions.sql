-- Sends SpiceDB everything again that it has to know. ./deploy/check.sh names this if SpiceDB has lost something, for example after a restore.
--   docker compose exec -T postgres psql -U postgres orgask < deploy/refill-permissions.sql
-- It only makes a list. OrgAsk works on it while it's running: it compares each entry with SpiceDB, and corrects what differs.
-- Doing it once too often does no harm.
insert into authz_outbox (tenant_id, object_type, object_id)
select id, 'tenant', id from tenants
union all select tenant_id, 'graph', id from graphs
union all select tenant_id, 'node', id from nodes
union all select tenant_id, 'project', id from projects
union all select tenant_id, 'case', id from cases
union all select tenant_id, 'task', id from tasks
union all select tenant_id, 'response', id from responses;
