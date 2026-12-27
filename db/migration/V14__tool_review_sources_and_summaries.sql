-- V14: reviewing tool data quickly (ADR-0025 §8, FR-E9).
--
--   tool_calls.scope     the grant scope entry a call's arguments matched, e.g. {"owner": "acme", "repo": "web"}:
--                        what the review groups held claims by. Null for refused calls and grants without scopes.
--   claims.safe_summary  the agent's suggested safe version of a tool-based claim, offered to its holder as
--                        "Send summary". Shown only in the review; what goes up is a new claim, never this column.
--
-- A summary must never quote the evidence of its own claim (whitespace and case aside): the code drops such
-- summaries, and the triggers below refuse them whichever row is written last.
--
-- Reverse (loses the recorded scopes and summaries):
--   drop trigger claim_summary_check on claims; drop trigger claim_evidence_summary_check on claim_evidence;
--   drop function claim_summary_check(); drop function claim_evidence_summary_check();
--   drop function tool_text_normalised(text);
--   alter table claims drop column safe_summary;
--   alter table tool_calls drop column scope;

------------------------------------------------------------------------------
-- The scope a call ran under
------------------------------------------------------------------------------

alter table tool_calls add column scope jsonb;
alter table tool_calls add constraint tool_calls_scope_valid check (
    scope is null
    or (jsonb_typeof(scope) = 'object'
        and scope <> '{}'::jsonb
        and not jsonb_path_exists(scope, '$.* ? (@.type() != "string")')
        and outcome <> 'refused'));

comment on column tool_calls.scope is
    'The node_tools.allowed_scopes entry the call''s arguments matched (ADR-0025 §8): its source for review grouping.';

------------------------------------------------------------------------------
-- Suggested safe summaries
------------------------------------------------------------------------------

alter table claims add column safe_summary text
    check (safe_summary is null or (btrim(safe_summary) <> '' and char_length(safe_summary) <= 300));

comment on column claims.safe_summary is
    'The agent''s suggested safe version of a tool-based claim (ADR-0025 §8b). Only the review reads it.';

-- Text compared the way a reader would: case, and runs of whitespace, aside.
create function tool_text_normalised(t text) returns text
    language sql immutable
as $$
    select lower(regexp_replace(btrim(t), '\s+', ' ', 'g'))
$$;

-- A claim's summary contains none of its evidence quotes.
create function claim_summary_check() returns trigger
    language plpgsql
as $$
begin
    if new.safe_summary is not null and exists (
        select 1 from claim_evidence e
        where e.claim_id = new.id
          and position(tool_text_normalised(e.quote) in tool_text_normalised(new.safe_summary)) > 0
    ) then
        perform raise_check_violation('a summary must not quote its claim''s evidence');
    end if;
    return new;
end
$$;

create trigger claim_summary_check
    before insert or update of safe_summary on claims
    for each row execute function claim_summary_check();

-- Evidence added after the summary is checked against it too.
create function claim_evidence_summary_check() returns trigger
    language plpgsql
as $$
begin
    if exists (
        select 1 from claims c
        where c.id = new.claim_id
          and c.safe_summary is not null
          and position(tool_text_normalised(new.quote) in tool_text_normalised(c.safe_summary)) > 0
    ) then
        perform raise_check_violation('a summary must not quote its claim''s evidence');
    end if;
    return new;
end
$$;

create trigger claim_evidence_summary_check
    before insert or update on claim_evidence
    for each row execute function claim_evidence_summary_check();
