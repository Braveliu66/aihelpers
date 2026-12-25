#!/bin/sh
# Executed only by PostgreSQL on a fresh volume. No application superuser.
(
set -eu
case "$POSTGRES_DB" in
  youpu_campus) role=youpu ;;
  market_hitwh) role=market_app ;;
  *) exit 1 ;;
esac
psql -X -U postgres -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 -v role="$role" -v db="$POSTGRES_DB" <<'SQL'
SELECT format('CREATE ROLE %I LOGIN PASSWORD %L', :'role', trim(pg_read_file('/run/secrets/app'))) \gexec
ALTER DATABASE :"db" OWNER TO :"role";
GRANT CREATE ON SCHEMA public TO :"role";
SQL
if [ "$role" = youpu ]; then
  psql -X -U "$role" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 -f /init/001_sources.sql
fi
)
