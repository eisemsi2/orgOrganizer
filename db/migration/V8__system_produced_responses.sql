-- V8: responses produced by the platform itself.
--
-- The v0 aggregator merges child responses without an LLM or a human, so the
-- result is neither 'agent' nor 'human'. Recording it as 'system' keeps the
-- provenance honest (FR-B5); the LLM aggregator and human approval of
-- aggregated answers (autonomy levels, FR-C2) will produce 'agent'/'hybrid'.

alter table responses drop constraint responses_produced_by_check;
alter table responses add constraint responses_produced_by_check
    check (produced_by in ('human', 'agent', 'hybrid', 'integration', 'external_agent', 'system'));
