-- V17: a node's agent may set its reasoning effort (#30).
--
-- Empty means OrgAsk's default: low when the agent answers from its charter alone (mostly a lookup), medium when it
-- reads tool data (ADR-0019, as amended). Values are the ones OrgAsk sends on the wire, lower case. 'none' is not
-- offered: Meta's models reject it.
alter table node_bindings
    add column reasoning_effort text
        check (reasoning_effort in ('minimal', 'low', 'medium', 'high', 'xhigh', 'max'));

comment on column node_bindings.reasoning_effort is
    'The agent''s reasoning effort; null = default (low from the charter, medium with tools).';
