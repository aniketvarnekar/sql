#!/bin/bash
# Copies the primary on the first start, and then starts as a standby.
set -e
mkdir -p "$PGDATA"
chown -R postgres /var/lib/postgresql
if [ ! -s "$PGDATA/PG_VERSION" ]; then
    # -R writes the connection settings and the file standby.signal.
    # -C -S creates a replication slot, so that the primary keeps the WAL the standby still needs.
    gosu postgres pg_basebackup \
        -d "host=primary user=replicator password=replication-practice application_name=standby" \
        -D "$PGDATA" -R -C -S standby -c fast
fi
exec docker-entrypoint.sh postgres
