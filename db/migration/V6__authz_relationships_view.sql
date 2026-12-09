-- V6: the desired SpiceDB relationships, computed from Postgres state.
--
-- This view is the single mapping from tables to authz/schema.zed. The outbox
-- relay resyncs one object at a time:
--   select ... from authz_relationships where resource_type = $1 and resource_id = $2
-- and a full rebuild scans it entirely. db/tests check that it produces
-- exactly the relationships used in authz/validations.
--
-- Expired relationships are filtered out here; SpiceDB also ignores them once
-- they pass their expiration.

create view authz_relationships with (security_invoker = true) as

-- tenant#member / tenant#admin
select u.tenant_id, 'tenant' as resource_type, u.tenant_id as resource_id, 'member' as relation,
       'user' as subject_type, u.id as subject_id, null::text as subject_relation, null::timestamptz as expires_at
from users u
where u.status = 'active'

union all
select u.tenant_id, 'tenant', u.tenant_id, 'admin', 'user', u.id, null, null
from users u
where u.status = 'active' and u.is_admin

-- graph#tenant
union all
select g.tenant_id, 'graph', g.id, 'tenant', 'tenant', g.tenant_id, null, null
from graphs g

-- canonical graph: browsable by members, restructurable by admins (I5)
union all
select g.tenant_id, 'graph', g.id, 'browser', 'tenant', g.tenant_id, 'member', null
from graphs g
where g.kind = 'canonical'

union all
select g.tenant_id, 'graph', g.id, 'structure_admin', 'tenant', g.tenant_id, 'admin', null
from graphs g
where g.kind = 'canonical'

-- private graph owner (active)
union all
select g.tenant_id, 'graph', g.id, 'owner', 'user', g.owner_user_id, null, null
from graphs g
where g.kind = 'private' and g.status = 'active'

-- archived private graph: former owner keeps read-only access until retention ends (ADR-0016)
union all
select g.tenant_id, 'graph', g.id, 'member', 'user', g.owner_user_id, null, g.retention_until
from graphs g
where g.kind = 'private' and g.status = 'archived' and g.retention_until > now()

-- private graph shares, capped at the retention date once archived
union all
select s.tenant_id, 'graph', s.graph_id, 'member', 'user', s.user_id, null,
       case when g.status = 'archived' then least(s.expires_at, g.retention_until) else s.expires_at end
from graph_shares s
join graphs g on g.id = s.graph_id
where (case when g.status = 'archived' then least(s.expires_at, g.retention_until) else s.expires_at end) > now()

-- node#graph, node#parent
union all
select n.tenant_id, 'node', n.id, 'graph', 'graph', n.graph_id, null, null
from nodes n

union all
select n.tenant_id, 'node', n.id, 'parent', 'node', n.parent_id, null, null
from nodes n
where n.parent_id is not null

-- node#holder, node#delegate (current assignments only)
union all
select a.tenant_id, 'node', a.node_id, a.kind, 'user', a.user_id, null, a.ends_at
from node_assignments a
where a.starts_at <= now() and (a.ends_at is null or a.ends_at > now())

-- node#consultable_by
union all
select c.tenant_id, 'node', c.target_node_id, 'consultable_by', 'node', c.source_node_id, null, null
from consult_links c

-- project
union all
select p.tenant_id, 'project', p.id, 'tenant', 'tenant', p.tenant_id, null, null
from projects p

union all
select p.tenant_id, 'project', p.id, 'lead', 'user', p.lead_user_id, null, null
from projects p
where p.lead_user_id is not null

union all
select pn.tenant_id, 'project', pn.project_id, 'member_node', 'node', pn.node_id, null, null
from project_nodes pn

-- case
union all
select c.tenant_id, 'case', c.id, 'origin', 'node', c.origin_node_id, null, null
from cases c

union all
select c.tenant_id, 'case', c.id, 'asker', 'user', c.asker_user_id, null, null
from cases c

union all
select s.tenant_id, 'case', s.case_id, 'shared_with', 'user', s.user_id, null, s.expires_at
from case_shares s
where s.expires_at > now()

-- task
union all
select t.tenant_id, 'task', t.id, 'case', 'case', t.case_id, null, null
from tasks t

union all
select t.tenant_id, 'task', t.id, 'assignee', 'node', t.assignee_node_id, null, null
from tasks t

-- response: drafts are NOT exposed through SpiceDB; they are visible only to
-- the recipients of the related hitl_requests.
union all
select r.tenant_id, 'response', r.id, 'task', 'task', r.task_id, null, null
from responses r
where r.status in ('submitted', 'superseded', 'retracted')

union all
select r.tenant_id, 'response', r.id, 'author', 'node', r.author_node_id, null, null
from responses r
where r.status in ('submitted', 'superseded', 'retracted')

union all
select s.tenant_id, 'response', s.response_id, 'shared_with', 'user', s.user_id, null, s.expires_at
from response_shares s
join responses r on r.id = s.response_id
where s.expires_at > now() and r.status in ('submitted', 'superseded', 'retracted');

comment on view authz_relationships is
    'Desired SpiceDB relationships derived from Postgres. Must stay in step with authz/schema.zed.';
