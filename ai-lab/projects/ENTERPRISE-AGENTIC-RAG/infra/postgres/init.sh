#!/usr/bin/env bash
set -euo pipefail
psql --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" --set=ON_ERROR_STOP=1 \
 --set=owner_password="$COPILOT_MIGRATION_PASSWORD" --set=app_password="$COPILOT_DB_PASSWORD" --set=ingest_password="$COPILOT_INGEST_PASSWORD" <<'SQL'
CREATE ROLE copilot_owner LOGIN PASSWORD :'owner_password' NOSUPERUSER NOBYPASSRLS;
CREATE ROLE copilot_app LOGIN PASSWORD :'app_password' NOSUPERUSER NOBYPASSRLS;
CREATE ROLE copilot_ingest LOGIN PASSWORD :'ingest_password' NOSUPERUSER NOBYPASSRLS;
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pg_search;
ALTER SCHEMA public OWNER TO copilot_owner;
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO copilot_app,copilot_ingest;
SQL
