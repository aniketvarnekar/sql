# Major Version Upgrades

Previous: [High Availability and Failover](05-high-availability-and-failover.md) | [Module 25 contents](README.md) | Next: [Read Scaling and Caching](../26-scaling-and-ecosystem/01-read-scaling-and-caching.md)

A new major version of PostgreSQL appears every autumn, and each is supported for five years. After that, there are no more security updates. So sooner or later, everyone has to upgrade. This chapter shows three ways, from "simple with a long interruption" to "complicated with almost none".

**You will learn to:**

- distinguish minor from major versions
- choose between dump, `pg_upgrade` and logical replication
- carry out an upgrade with logical replication in the lab
- prepare an upgrade so that there are no surprises

## Minor and major

| | Minor: 18.6 to 18.7 | Major: 17 to 18 |
|---|---|---|
| Content | Only corrections, no new functions | New functions, changed behaviour |
| Data directory | Can be used unchanged | The system tables differ, so the new version refuses to start with it |
| Effort | Replace the program, restart | A project |
| How often | Every three months, promptly | Every one to four years |
| Risk of waiting | Known security holes and data errors | At the end, no support |

Many people avoid minor updates for fear of change. This is the wrong way round: not updating is riskier. Read the release notes nevertheless. Occasionally, they ask for a small task afterwards, such as rebuilding certain indexes.

Major versions can be skipped. You can go directly from 14 to 18.

## Three ways

| | Dump and restore | `pg_upgrade` | Logical replication |
|---|---|---|---|
| Interruption | Hours | Minutes | Seconds |
| Effort | Low | Medium | High |
| Space needed | Twice | Twice, or almost none with `--link` | Twice |
| Way back | The old server is unchanged | With `--link`: only the backup | The old server is unchanged |
| In addition | Removes all bloat | Statistics are kept from version 18 | Sequences and DDL need handling |
| Suitable for | Up to some tens of GB | Most cases | Large databases that may hardly stop |

## 1. Dump and restore

The lab contains a server with version 17, and an empty one with version 18:

```bash
docker compose --profile upgrade up -d --wait old new
old() { docker compose exec -T old psql -X -U student -d bookstore "$@" < /dev/null; }
new() { docker compose exec -T new psql -X -U student -d bookstore "$@" < /dev/null; }
```

```bash
old -At -c "SELECT split_part(current_setting('server_version'), '.', 1)"
new -At -c "SELECT split_part(current_setting('server_version'), '.', 1)"
```

```text
17
18
```

Always use the `pg_dump` of the **newer** version. It understands older servers. The reverse does not work:

```bash
docker compose exec old pg_dump -h new -U student bookstore 2>&1 | head -1
docker compose exec new sh -c "pg_dump -h old -U student -Fc bookstore | pg_restore -U student -d bookstore --exit-on-error"
new -c "SELECT count(*) AS orders FROM orders"
```

```text
pg_dump: error: aborting because of server version mismatch
 orders
--------
     14
(1 row)
```

The application must be stopped meanwhile. Otherwise, changes made after the start of the dump are missing. We empty the target again for the next way:

```bash
docker compose exec new dropdb -U student bookstore
docker compose exec new createdb -U student bookstore
```

## 2. pg_upgrade

`pg_upgrade` creates new system tables, and takes over the files with your data unchanged, because their format hardly ever changes. Apart from copying the files, the duration therefore depends on the number of tables, and not on their size.

Both versions must be installed on the same machine. The steps are:

```text
# 1. Create an empty cluster with the new version, and transfer the configuration
/usr/lib/postgresql/18/bin/initdb -D /data/18

# 2. Check only. The old server may still be running
/usr/lib/postgresql/18/bin/pg_upgrade --check \
    -b /usr/lib/postgresql/17/bin -B /usr/lib/postgresql/18/bin -d /data/17 -D /data/18

# 3. Stop the old server, and run the same command without --check
# 4. Start the new server
# 5. Update statistics and extensions, as pg_upgrade explains at the end
```

I tried it with a table of 8 million rows (2.3 GB):

| Mode | Time | Properties |
|---|---|---|
| `--copy` (default) | 2.7 s | Copies the files. The old server remains usable |
| `--link` | 1.8 s | Both use the same files. Once the new server has started, the old one can no longer be used |
| `--clone` | not measured | Like `--link`, but the old one stays intact. Only on certain file systems, such as XFS |

On a fast local disk, the difference is small. With terabytes, copying takes hours, while `--link` remains at seconds to minutes. Version 18 adds `--swap`, which is even faster with very many tables.

> [!IMPORTANT]
> Up to version 17, the planner's statistics were lost, and all queries were slow until `ANALYZE` had finished. Version 18 transfers most of them. Extended statistics are still missing, so run both `vacuumdb` commands that `pg_upgrade` displays at the end.

Checksums have been on by default since version 18. If the old cluster has none, `pg_upgrade` refuses. Either create the new one with `initdb --no-data-checksums`, or activate them beforehand on the stopped old server with `pg_checksums --enable`.

Standbys are not upgraded along with it. The simplest solution is to create them anew. The documentation also describes a faster method with `rsync`.

## 3. Logical replication

The new server receives all data while the old one continues to work. In the end, only the applications are switched over.

![First, the structure is copied. Then the initial copy of the data runs, followed by ongoing changes. Finally, writing stops for a few seconds, sequences are set, and the applications switch.](images/logical-upgrade.svg)

*Figure 1. Only the last step interrupts the application.*

**Transfer the structure**, without data:

```bash
docker compose exec new sh -c "pg_dump -h old -U student --schema-only bookstore | psql -X -q -o /dev/null -U student -d bookstore"
```

**Start the replication.** This requires `wal_level = logical` on the old server, and changing it needs a restart. In the lab, it is already set. The subscription first copies all existing rows, and then applies each change:

```bash
old -c "CREATE PUBLICATION upgrade FOR ALL TABLES"
new -q -c "CREATE SUBSCRIPTION upgrade
           CONNECTION 'host=old user=student password=student dbname=bookstore'
           PUBLICATION upgrade" 2>/dev/null
sleep 3
new -c "SELECT count(*) AS tables, count(*) FILTER (WHERE srsubstate = 'r') AS ready FROM pg_subscription_rel"
old -c "UPDATE books SET price = 19 WHERE book_id = 3"
sleep 1
new -c "SELECT price FROM books WHERE book_id = 3"
```

```text
CREATE PUBLICATION
 tables | ready
--------+-------
     12 |    12
(1 row)

UPDATE 1
 price
-------
 19.00
(1 row)
```

All 12 tables have been copied, and a later change arrived as well. This state can last for days, while you test the new version with real data.

**Before switching over**, there are two traps. The first are **sequences**. Their state is not replicated:

```bash
new -c "INSERT INTO categories (name) VALUES ('Comics')"
```

```text
ERROR:  duplicate key value violates unique constraint "categories_pkey"
DETAIL:  Key (category_id)=(1) already exists.
```

The rows arrived with their numbers, but the counter on the new server is still at the beginning. So you must set all sequences:

```bash
old -At -c "SELECT format('SELECT setval(%L, %s);', schemaname || '.' || sequencename, last_value + 1000)
            FROM pg_sequences WHERE last_value IS NOT NULL" > sequences.sql
docker compose exec -T new psql -X -q -o /dev/null -U student -d bookstore < sequences.sql
rm sequences.sql
new -c "INSERT INTO categories (name) VALUES ('Comics') RETURNING category_id > 1000 AS new_range"
```

```text
 new_range
-----------
 t
(1 row)

INSERT 0 1
```

The 1,000 is a reserve for rows added in the meantime. The second trap is **DDL**. If somebody changes a table on the old server, the replication stops:

```bash
old -q -c "ALTER TABLE books ADD COLUMN pages integer"
old -q -c "UPDATE books SET pages = 300 WHERE book_id = 1"
sleep 3
docker compose logs new 2>&1 | grep -o 'logical replication target relation.*' | head -1
```

```text
logical replication target relation "public.books" is missing replicated column: "pages"
```

It repeats the attempt continually, and continues as soon as the column exists on the new server too. So pause migrations during this time, or execute them on both servers: a new column first on the new one, and dropping a column first on the old one.

**Switching over:**

1. Stop the application's write access, for example with a maintenance mode.
2. Wait until everything has arrived: on the old server, `replay_lsn` in `pg_stat_replication` reaches the value of `pg_current_wal_lsn()`.
3. Set the sequences.
4. Point the applications to the new server.
5. Delete the subscription with `DROP SUBSCRIPTION`.

This takes seconds to a few minutes. Whoever wants to keep a way back sets up replication in the opposite direction before step 4.

```bash
docker compose --profile upgrade down -v
```

> [!NOTE]
> Tables without a primary key need `REPLICA IDENTITY FULL` for `UPDATE` and `DELETE`, which is slow for large tables. Version 17 brought `pg_createsubscriber`, which turns a physical standby into a logical subscriber. This avoids the initial copy with very large databases.

Cloud providers offer this procedure as "blue/green deployment".

## Preparation decides

The technical upgrade is the smaller part. Most problems come from changed behaviour and forgotten dependencies:

1. **Read the release notes** of *every* version in between, especially the section on incompatibilities.
2. **Check extensions.** Is there a version of PostGIS, pgvector and all others for the new one? Afterwards, run `ALTER EXTENSION ... UPDATE`.
3. **Check drivers and tools:** JDBC driver, backup tool, monitoring, pooler.
4. **Rehearse it** with a restored copy of production, and measure the time.
5. **Run the application's tests** against the new version, and compare the plans of the most important queries.
6. **Take a backup**, and decide until when you can go back, and who decides.
7. **After the upgrade:** `ANALYZE`, a new base backup, and watch closely for a few days.

### A hidden danger: sorting

PostgreSQL mostly uses the operating system's rules for sorting text. If the operating system is also replaced, its rules may have changed, and B-tree indexes on text are then sorted incorrectly. Queries no longer find existing rows, and unique constraints permit duplicates, without any error.

This affects physical replication and `pg_upgrade` across different operating system versions. In this case, run `REINDEX` for all indexes on text. PostgreSQL warns about it with `collation version mismatch`. Dump and logical replication are not affected, because they rebuild the indexes. From version 17, the built-in provider with `C.UTF-8` avoids the problem altogether.

## Differences in other databases

- **MySQL** upgrades the files automatically at the first start with the new version. There is no way back, except from a backup, and versions may not be skipped.
- **SQL Server** upgrades on the spot or by restoring a backup on the new version. A *compatibility level* keeps the old behaviour of the planner for each database.
- **Oracle** has tools such as AutoUpgrade, and with *Data Guard* a rolling method.
- With **cloud providers**, a major upgrade is often a button, but the preparation remains your task. At the end of support, some upgrade automatically, or charge considerably more.

## Common mistakes

- **Not installing minor updates.**
- **Waiting until support has expired**, and then upgrading under pressure.
- **Not testing with real data.**
- **Forgetting `ANALYZE`**, and believing the new version is slow.
- **`--link` without a backup.**
- **Forgetting sequences** with logical replication.
- **Changing the operating system and the major version at the same time**, without `REINDEX`.

## Interview questions

<details>
<summary><strong>1. How do you upgrade a database of 5 TB with as little interruption as possible?</strong></summary>

If a few minutes are acceptable: <code>pg_upgrade --link</code>, after rehearsals and with a tested backup. If only seconds are possible: logical replication to a new server with the new version, then stop writing briefly, transfer sequences and switch over. It requires more preparation, but offers an easier way back.

</details>

<details>
<summary><strong>2. Why is pg_upgrade so much faster than a dump?</strong></summary>

It only recreates the system tables, and takes over the data files unchanged, or even just links them. A dump has to read, transfer and write every row, and then rebuild all indexes.

</details>

<details>
<summary><strong>3. After a major upgrade, many queries are slow. What do you check first?</strong></summary>

Whether the statistics exist. Before version 18, <code>pg_upgrade</code> did not transfer them, so <code>ANALYZE</code> must run. Then I compare the plans of the slowest queries with those from before, and check whether the configuration was transferred, such as <code>shared_buffers</code> and <code>random_page_cost</code>.

</details>

<details>
<summary><strong>4. What is not transferred by logical replication?</strong></summary>

DDL, the state of sequences, large objects, roles, and materialised views, which have to be refreshed. Tables also need a primary key or another replica identity for changes and deletions.

</details>

## Exercises

**1.** A server runs 18.2, and version 18.7 is available. Which steps are necessary?

<details>
<summary>Show answer</summary>

Read the release notes from 18.3 to 18.7 for tasks after the update. Then install the new packages, or use the new image, and restart. The data files remain. With a standby, update that first, then do a switchover, and then update the old primary. This leaves an interruption of a few seconds.

</details>

**2.** A company has 80 GB of data, a nightly maintenance window of one hour, and one server. Which way do you recommend?

<details>
<summary>Show answer</summary>

`pg_upgrade` with `--copy`. The copy of 80 GB takes a few minutes on an SSD, the old server remains as a way back, and the window is sufficient. A dump could be too slow because of rebuilding the indexes, and logical replication would be unnecessary effort. A rehearsal beforehand shows the real duration.

</details>

**3.** In the lab, the sequences were set to `last_value + 1000`. Why not simply to `last_value`? When would this be sufficient?

<details>
<summary>Show answer</summary>

Between reading the values on the old server and switching over, more rows can be inserted there. Their numbers would then collide with those the new server assigns. If all writing on the old server has stopped *before* the values are read, `last_value` is sufficient.

</details>

## Summary

- Install minor updates promptly. Plan a major upgrade well before support ends.
- `pg_upgrade` is right for most cases. Logical replication reduces the interruption to seconds.
- With logical replication, sequences and DDL need special attention.
- Rehearse with real data, and check extensions, drivers and plans.
- When the operating system changes, indexes on text may have to be rebuilt.

---

Previous: [High Availability and Failover](05-high-availability-and-failover.md) | [Module 25 contents](README.md) | Next: [Read Scaling and Caching](../26-scaling-and-ecosystem/01-read-scaling-and-caching.md)
