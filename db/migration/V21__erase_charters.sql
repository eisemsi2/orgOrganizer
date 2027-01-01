-- V21: what an old charter says can be erased, for example a private phone number (ADR-0036, FR-H4, Q21).
--
--   charter_versions.erased_at   when its text was emptied: all of it, for good, and never that of the charter in use
--   charter_changes.reasons      can be emptied, too, because a reason can repeat what a charter says
--   charter_changes.reasons_erased_at   when; from then on nothing is added, because somebody's older history still has the reasons
--
-- Reverse (what was erased stays erased, and then looks like a charter that says nothing):
--   create or replace function charter_versions_immutable() and charter_changes_immutable() as in V20;
--   alter table charter_versions drop column erased_at;   -- and its constraint with it
--   alter table charter_changes drop column reasons_erased_at;

alter table charter_versions
    add column erased_at timestamptz,
    add constraint charter_versions_erased check (erased_at is null or
        (spec = '{}' and source_text is null and summary = '' and embedding is null and embedding_model is null));

comment on column charter_versions.erased_at is
    'When somebody erased what this version said. Its number, position and change stay, so that decisions still point to something.';

alter table charter_changes
    add column reasons_erased_at timestamptz,
    add constraint charter_changes_reasons_erased check (reasons_erased_at is null or reasons = '{}');

create or replace function charter_versions_immutable() returns trigger
    language plpgsql
as $$
declare
    may_change text[] := array['embedding', 'embedding_model'];
begin
    if tg_op = 'DELETE' then
        -- When a node is deleted, this cascades, and the node is gone already.
        if exists (select 1 from nodes where id = old.node_id) then
            raise exception using errcode = '42501', message = 'a charter version is deleted only together with its node';
        end if;
        return old;
    end if;
    if old.erased_at is null and new.erased_at is not null then
        if exists (select 1 from nodes where id = old.node_id and status = 'active')
           and not exists (select 1 from charter_versions where node_id = old.node_id and version > old.version) then
            raise exception using errcode = '42501', message = 'this charter is in use: store a new one before you erase it';
        end if;
        may_change := may_change || array['spec', 'source_text', 'summary', 'erased_at'];   -- the constraint says to what
    end if;
    if to_jsonb(new) - may_change is distinct from to_jsonb(old) - may_change then
        raise exception using errcode = '42501', message = 'a stored charter version never changes: add a new one';
    end if;
    return new;
end
$$;

create or replace function charter_changes_immutable() returns trigger
    language plpgsql
as $$
begin
    if tg_op = 'DELETE' then
        if exists (select 1 from graphs where id = old.graph_id) then
            raise exception using errcode = '42501', message = 'a change is deleted only together with its graph';
        end if;
        return old;
    end if;
    if new.made_by is distinct from old.made_by and new.made_by is not null
       or new.reasons[1:cardinality(old.reasons)] is distinct from old.reasons and new.reasons_erased_at is null
       or new.reasons_erased_at is distinct from old.reasons_erased_at and old.reasons_erased_at is not null
       or to_jsonb(new) - array['made_by', 'reasons', 'reasons_erased_at'] is distinct from to_jsonb(old) - array['made_by', 'reasons', 'reasons_erased_at'] then
        raise exception using errcode = '42501', message = 'a change only gets further reasons, and its author and its reasons can be erased';
    end if;
    return new;
end
$$;
