-- Partial answers (ADR-0024 AC13): a response's gaps are well-formed and agree with its kind.
begin;
set constraints all immediate;
select test.seed_acme();

insert into cases (id, tenant_id, graph_id, origin_node_id, asker_user_id, question)
values (test.id('c1'), test.id('acme'), test.id('acme_org'), test.id('vp_eng'), test.id('priya'), 'Is checkout ready?');
insert into tasks (id, tenant_id, graph_id, case_id, assignee_node_id, question, depth)
values (test.id('t_vp'), test.id('acme'), test.id('acme_org'), test.id('c1'), test.id('vp_eng'), 'Is checkout ready?', 0);

-- Inserts a draft response of VP Engineering's task with the given kind and gaps; returns nothing.
create function pg_temp.respond(p_name text, p_kind text, p_gaps jsonb) returns void
    language sql
as $$
    insert into responses (id, tenant_id, graph_id, task_id, author_node_id, version, kind, answer, produced_by, gaps)
    values (test.id(p_name), test.id('acme'), test.id('acme_org'), test.id('t_vp'), test.id('vp_eng'),
            (select coalesce(max(version), 0) + 1 from responses where task_id = test.id('t_vp')),
            p_kind, 'x', 'system', p_gaps)
$$;

------------------------------------------------------------------------------
-- Well-formed gaps, agreeing with the kind
------------------------------------------------------------------------------

select pg_temp.respond('full', 'answer', '[]');
select pg_temp.respond('partial', 'partial', $j$[
    {"node": "Frontend lead", "reason": "not_covered", "text": "the accessibility review outcome"},
    {"node": "Legal", "reason": "declined", "text": "not our area"},
    {"node": "Sales", "reason": "timed_out", "text": ""},
    {"node": "Billing", "reason": "failed", "text": ""},
    {"node": "VP Engineering", "reason": "not_asked", "text": "who orders the laptops?"}]$j$);
select pg_temp.respond('nobody', 'declined', '[{"node": "Sales", "reason": "timed_out", "text": ""}]');
select pg_temp.respond('declined_plain', 'declined', '[]');
select pg_temp.respond('at_limit', 'partial',
    jsonb_build_array(jsonb_build_object('node', 'Legal', 'reason', 'declined', 'text', repeat('é', 300))));
select test.assert((select gaps = '[]'::jsonb from responses where id = test.id('full')),
                   'an answer written without gaps has an empty list');

select test.assert_fails(format($q$select pg_temp.respond('answer_with_gap', 'answer', %L)$q$,
    '[{"node": "Sales", "reason": "timed_out", "text": ""}]'), '23514', 'a full answer has no gaps');
select test.assert_fails($q$select pg_temp.respond('partial_without', 'partial', '[]')$q$,
    '23514', 'a partial answer names at least one gap');
select test.assert_fails(
    format($q$update responses set gaps = '[]' where id = %L$q$, test.id('partial')),
    '23514', 'a partial answer can''t lose its gaps later');

------------------------------------------------------------------------------
-- Malformed gaps are rejected
------------------------------------------------------------------------------

select test.assert_fails(format($q$select pg_temp.respond(%L, 'partial', %L)$q$, 'bad_' || bad.label, bad.gaps),
                         '23514', 'rejects a gap: ' || bad.label)
from (values
    ('not an array', '{"node": "Sales", "reason": "timed_out", "text": ""}'),
    ('not an object', '["Sales timed out"]'),
    ('unknown reason', '[{"node": "Sales", "reason": "busy", "text": ""}]'),
    ('missing text', '[{"node": "Sales", "reason": "timed_out"}]'),
    ('extra key', '[{"node": "Sales", "reason": "timed_out", "text": "", "label": "public"}]'),
    ('blank node', '[{"node": "  ", "reason": "timed_out", "text": ""}]'),
    ('node not a string', '[{"node": 7, "reason": "timed_out", "text": ""}]'),
    ('text not a string', '[{"node": "Sales", "reason": "timed_out", "text": null}]'),
    ('text too long', jsonb_build_array(jsonb_build_object('node', 'Legal', 'reason', 'declined',
                                                           'text', repeat('x', 301)))::text)
) as bad (label, gaps);

select test.assert_fails($q$select pg_temp.respond('null_gaps', 'answer', null)$q$,
    '23502', 'gaps is never null');

rollback;
