-- V15: I7, an active node's parent is active (#23).
--
-- Routing walks active children only, so archiving a node with active reports silently cut them off: no question
-- reached them and no gap named them. Now archiving waits until the reports are moved or archived, and nothing
-- active can be placed or reactivated under an archived node.
--
-- A deferrable constraint trigger, checked at commit: a whole subtree can be archived in one transaction (or one
-- statement), whatever order the rows are updated in. The per-graph advisory lock is the one the hierarchy check
-- (I2) takes, so an archive and a concurrent insert or move under it are serialized and the second sees the first.

create function nodes_check_parent_active() returns trigger
    language plpgsql
as $$
declare
    v_previous text := current_setting('app.tenant_id', true);
    v_row      nodes;
begin
    -- Deferred to commit, the session's tenant may by then be another one, or none: RLS would hide every row and
    -- the check would pass silently. Check as the row's own tenant (the write itself passed RLS for it), then put
    -- the session's setting back.
    perform set_config('app.tenant_id', new.tenant_id::text, true);
    perform pg_advisory_xact_lock(hashtextextended(new.graph_id::text, 0));

    -- Re-read the row: with the check deferred, it may have changed again since this event, or been deleted.
    select * into v_row from nodes where id = new.id;
    if found then
        if v_row.status = 'active' and v_row.parent_id is not null
           and exists (select 1 from nodes p where p.id = v_row.parent_id and p.status = 'archived') then
            perform raise_check_violation(
                format('node %s: an active node cannot sit under an archived one', v_row.id));
        end if;
        if v_row.status = 'archived'
           and exists (select 1 from nodes c where c.parent_id = v_row.id and c.status = 'active') then
            perform raise_check_violation(
                format('node %s: has active reports; move or archive them before archiving it', v_row.id));
        end if;
    end if;

    perform set_config('app.tenant_id', coalesce(v_previous, ''), true);
    return null;
end
$$;

create constraint trigger nodes_parent_active
    after insert or update of status, parent_id on nodes
    deferrable initially deferred
    for each row execute function nodes_check_parent_active();

-- Existing data must already satisfy I7, or the deploy stops here with the offending nodes named. Per tenant, as
-- in V12: nodes is under forced RLS and Flyway runs with no tenant set.
do $$
declare
    v_tenant uuid;
    v_bad    text;
begin
    for v_tenant in select id from tenants loop
        perform set_config('app.tenant_id', v_tenant::text, true);
        select string_agg(c.id::text, ', ') into v_bad
        from nodes c join nodes p on p.id = c.parent_id
        where c.status = 'active' and p.status = 'archived';
        if v_bad is not null then
            raise exception 'I7 violated in tenant %: active nodes under archived parents: %', v_tenant, v_bad;
        end if;
    end loop;
    perform set_config('app.tenant_id', '', true);
end
$$;
