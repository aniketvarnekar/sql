#!/bin/bash
# Runs once, when the primary is created: a role for replication, and permission to connect with it.
# student is allowed as well, because pg_rewind uses it when an old primary rejoins.
set -e
psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" \
    -c "CREATE ROLE replicator REPLICATION LOGIN PASSWORD 'replication-practice'"
echo "host replication replicator,student all scram-sha-256" >> "$PGDATA/pg_hba.conf"
