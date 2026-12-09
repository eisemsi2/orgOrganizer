-- V1: extensions and shared helpers.
--
-- Extensions must be creatable by the migration role, or pre-created by a DBA
-- (self-hosted installs: see db/README.md).

create extension if not exists vector;       -- pgvector: charter / memory embeddings
create extension if not exists btree_gist;   -- exclusion constraints mixing = and && (one holder at a time)

-- Tenant context for row-level security. The app runs
--   SET LOCAL app.tenant_id = '<uuid>'
-- at the start of every transaction. Unset => NULL => policies match no rows.
create function app_current_tenant() returns uuid
    language sql stable
as $$
    select nullif(current_setting('app.tenant_id', true), '')::uuid
$$;

-- Raise a check_violation (SQLSTATE 23514) from triggers with a readable message.
create function raise_check_violation(p_message text) returns void
    language plpgsql
as $$
begin
    raise exception using errcode = '23514', message = p_message;
end
$$;

-- Ordering of sensitivity labels, lowest to highest.
create function label_rank(p_label text) returns int
    language sql immutable
as $$
    select case p_label
        when 'public' then 0
        when 'internal' then 1
        when 'confidential' then 2
        when 'restricted' then 3
    end
$$;
