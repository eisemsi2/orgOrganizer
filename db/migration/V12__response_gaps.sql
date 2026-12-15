-- V12: a response's gaps, as data (ADR-0024 §2, AC13).
--
-- A gap is a part of the question a node did not answer: {"node", "reason", "text"}, where reason is
-- not_covered (an agent answered only part), declined, timed_out or failed (a child didn't answer). Aggregation
-- carries every gap up; the answer text no longer holds a "No answer from:" paragraph.
--
-- Invariants:
--   * gaps is an array of exactly those three keys, a known reason, a non-blank node and text of at most 300
--     characters (Gap.MAX_TEXT);
--   * kind = 'answer' has no gaps, kind = 'partial' has at least one. 'declined' may list them (who didn't answer).
--
-- Partial rows from before V12 kept their gaps only in their text. Each gets one gap saying so, so the invariant
-- holds for every row. responses has FORCE ROW LEVEL SECURITY (V7), so the backfill sets each tenant in turn, as
-- background workers do; adding the constraint afterwards scans every row regardless of RLS, so a missed row fails
-- the migration instead of slipping through.
--
-- Reverse (gaps are lost; the text of answers written after V12 doesn't contain them):
--   alter table responses drop constraint responses_gaps_match_kind, drop constraint responses_gaps_valid,
--       drop column gaps;
--   drop function response_gaps_valid(jsonb);

alter table responses add column gaps jsonb not null default '[]';

comment on column responses.gaps is
    'What this answer does not cover, carried up from below (ADR-0024): [{"node", "reason", "text"}].';

create function response_gaps_valid(p_gaps jsonb) returns boolean
    language sql immutable
as $$
    select case
        when jsonb_typeof(p_gaps) <> 'array' then false
        else not exists (
            select 1
            from jsonb_array_elements(p_gaps) as gap
            where case
                when jsonb_typeof(gap) <> 'object' then true
                else (select count(*) from jsonb_object_keys(gap)) <> 3
                    or jsonb_typeof(gap -> 'node') is distinct from 'string'
                    or jsonb_typeof(gap -> 'reason') is distinct from 'string'
                    or jsonb_typeof(gap -> 'text') is distinct from 'string'
                    or btrim(gap ->> 'node') = ''
                    or gap ->> 'reason' not in ('not_covered', 'declined', 'timed_out', 'failed')
                    or char_length(gap ->> 'text') > 300
            end)
    end
$$;

do $$
declare
    v_tenant uuid;
begin
    for v_tenant in select id from tenants loop
        perform set_config('app.tenant_id', v_tenant::text, true);
        update responses r
        set gaps = jsonb_build_array(jsonb_build_object(
                'node', n.title,
                'reason', 'not_covered',
                'text', 'Recorded before gaps were stored separately: see the answer text.'))
        from nodes n
        where r.kind = 'partial' and r.gaps = '[]' and n.tenant_id = r.tenant_id and n.id = r.author_node_id;
    end loop;
    perform set_config('app.tenant_id', '', true);
end
$$;

alter table responses
    add constraint responses_gaps_valid check (response_gaps_valid(gaps)),
    add constraint responses_gaps_match_kind check (
        (kind <> 'answer' or gaps = '[]'::jsonb) and (kind <> 'partial' or gaps <> '[]'::jsonb));
