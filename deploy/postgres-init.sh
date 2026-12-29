#!/usr/bin/env bash
# Runs once, on the first start with an empty volume (see compose.yaml). One database server, three roles: OrgAsk,
# SpiceDB and Temporal can't read each other's data, and none of them is a superuser.
set -euo pipefail

psql -X -q -v ON_ERROR_STOP=1 -U postgres -d postgres \
     -v app="$ORGASK_DB_PASSWORD" -v spicedb="$SPICEDB_DB_PASSWORD" -v temporal="$TEMPORAL_DB_PASSWORD" <<'SQL'
create role orgask_app login password :'app' nosuperuser nobypassrls nocreatedb nocreaterole;
create role spicedb    login password :'spicedb' nosuperuser nobypassrls nocreatedb nocreaterole;
create role temporal   login password :'temporal' nosuperuser nobypassrls nocreatedb nocreaterole;
create database orgask owner orgask_app;
create database spicedb owner spicedb;
create database temporal owner temporal;
create database temporal_visibility owner temporal;
revoke connect on database orgask, spicedb, temporal, temporal_visibility from public;
\c orgask
create extension vector;
create extension btree_gist;
-- Last: no superuser over the network. It can only connect from inside this container.
alter role postgres password null;
SQL
