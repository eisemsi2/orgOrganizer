-- V11: a human request's draft belongs to the request's own task (ADR-0023 AC11, FR-C2).
--
-- Hybrid nodes (ADR-0023) attach the agent's draft to the holder's request: 'approve_draft' at L2, an 'answer' with
-- notes at L1. Reviews (V10) attach the held answer. Until now the foreign key only proved the draft was some
-- response of the tenant, so a bug could show one node's draft in another task's request. The key now includes the
-- task, like holds' keys (V10), through responses_tenant_task_id_key.
--
-- Deleting a draft still clears only the link (column-list SET NULL): a plain ON DELETE SET NULL on a composite key
-- would null tenant_id and task_id too.
--
-- Reverse (no data changes):
--   alter table hitl_requests drop constraint hitl_requests_draft_same_task_fkey;
--   alter table hitl_requests add constraint hitl_requests_tenant_id_draft_response_id_fkey
--       foreign key (tenant_id, draft_response_id) references responses (tenant_id, id)
--       on delete set null (draft_response_id);

alter table hitl_requests drop constraint hitl_requests_tenant_id_draft_response_id_fkey;
alter table hitl_requests add constraint hitl_requests_draft_same_task_fkey
    foreign key (tenant_id, task_id, draft_response_id) references responses (tenant_id, task_id, id)
    on delete set null (draft_response_id);
