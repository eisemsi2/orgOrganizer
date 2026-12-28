-- V19: a gap can say that nobody was asked about a part of the question (#48, ADR-0024 §3a).
--
-- When a question had two parts and the router passed on only one, the other vanished and the answer looked complete.
-- The routing node now reports it as a gap with the reason 'not_asked'. Only the list of reasons changes.
--
-- To reverse: rewrite existing 'not_asked' gaps to 'not_covered' in responses.gaps, then restore the function from V13.

create or replace function response_gaps_valid(p_gaps jsonb) returns boolean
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
                    or gap ->> 'reason' not in
                       ('not_covered', 'declined', 'timed_out', 'failed', 'withheld', 'not_asked')
                    or char_length(gap ->> 'text') > 300
            end)
    end
$$;
