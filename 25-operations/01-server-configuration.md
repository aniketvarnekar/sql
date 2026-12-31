# Server Configuration

Previous: [Encryption and Auditing](../24-security/04-encryption-and-auditing.md) | [Module 25 contents](README.md) | Next: [Monitoring and Statistics Views](02-monitoring-and-statistics-views.md)

PostgreSQL has about 400 settings, and its defaults are chosen so that it starts on any machine, even a very small one. On a real server, about fifteen of them are worth changing. This chapter shows which, how to change them safely, and which to leave alone.

**You will learn to:**

- find out where a setting comes from, and how to change it
- know whether a reload is enough or a restart is needed
- choose sensible values for memory, disk, WAL and time limits
- recognise settings that endanger your data

## Where a setting comes from

The same setting can be specified in several places. The more specific one wins:

```mermaid
flowchart LR
    A["Built-in default"] --> B["postgresql.conf"]
    B --> C["ALTER SYSTEM"]
    C --> D["Command line"]
    D --> E["ALTER DATABASE"]
    E --> F["ALTER ROLE"]
    F --> G["SET"]
    G --> H["SET LOCAL"]
```

*From left to right, each place overrides the previous ones.*

The view `pg_settings` shows the current value and its origin:

```sql
BEGIN;
SET LOCAL work_mem = '64MB';
SELECT name, setting, unit, source, context
FROM pg_settings
WHERE name IN ('work_mem', 'shared_buffers', 'max_wal_size', 'shared_preload_libraries', 'random_page_cost')
ORDER BY name;
ROLLBACK;
```

```text
BEGIN
SET
           name           |      setting       | unit |       source       |  context
--------------------------+--------------------+------+--------------------+------------
 max_wal_size             | 1024               | MB   | configuration file | sighup
 random_page_cost         | 4                  |      | default            | user
 shared_buffers           | 16384              | 8kB  | configuration file | postmaster
 shared_preload_libraries | pg_stat_statements |      | command line       | postmaster
 work_mem                 | 65536              | kB   | session            | user
(5 rows)

ROLLBACK
```

Pay attention to `unit`. `shared_buffers` is 16,384 *pages of 8 kB*, that is, 128 MB. `SHOW shared_buffers` displays it in a more readable form.

The column `context` tells you what is needed for a change:

| `context` | A change takes effect | Example |
|---|---|---|
| `user` | Immediately, with `SET` | `work_mem` |
| `superuser` | Immediately, but only for superusers | `log_min_duration_statement` |
| `sighup` | After a reload, without interruption | `max_wal_size`, `autovacuum` |
| `postmaster` | Only after a **restart** | `shared_buffers`, `max_connections` |

## Changing a setting

`ALTER SYSTEM` writes to the file `postgresql.auto.conf`, which is read after `postgresql.conf`. You can try this in this module's [lab](README.md#the-lab), a separate server that you can break without worrying:

```bash
docker compose up -d --wait
primary() { docker compose exec -T primary psql -X -U student -d bookstore "$@" < /dev/null; }
```

The function shortens the following commands. One setting needs a reload, and the other a restart:

```bash
primary -c "ALTER SYSTEM SET log_min_duration_statement = '500ms'"
primary -c "ALTER SYSTEM SET shared_buffers = '256MB'"
primary -c "SELECT pg_reload_conf()"
primary -c "SELECT name, setting, unit, pending_restart FROM pg_settings
            WHERE name IN ('log_min_duration_statement', 'shared_buffers') ORDER BY name"
```

```text
ALTER SYSTEM
ALTER SYSTEM
 pg_reload_conf
----------------
 t
(1 row)

            name            | setting | unit | pending_restart
----------------------------+---------+------+-----------------
 log_min_duration_statement | 500     | ms   | f
 shared_buffers             | 16384   | 8kB  | t
(2 rows)
```

The first is active. The second still has its old value, and `pending_restart` shows that a restart is due. After it:

```bash
docker compose restart primary
docker compose up -d --wait
```

```bash
primary -c "SHOW shared_buffers"
```

```text
 shared_buffers
----------------
 256MB
(1 row)
```

```bash
docker compose down -v
```

> [!WARNING]
> A mistake in a setting that needs a restart is only noticed when the server no longer starts. Check the file beforehand: `SELECT * FROM pg_file_settings WHERE error IS NOT NULL;`. If the server does not start because of `ALTER SYSTEM`, delete the line from `postgresql.auto.conf`.

On a server managed by a team, the settings belong in version control, applied by a tool such as Ansible, or in the configuration of the cloud provider. `ALTER SYSTEM` on individual servers leads to differences that nobody can explain later.

## Memory

![A server with 32 GB: 8 GB shared buffers, about 6 GB for work_mem of the active queries, 2 GB for maintenance, and the remaining 16 GB as the operating system's file cache.](images/memory.svg)

*Figure 1. An example of dividing up 32 GB. The operating system's file cache is not wasted: PostgreSQL uses it for every read.*

| Setting | Default | Starting value | Purpose |
|---|---|---|---|
| `shared_buffers` | 128 MB | 25% of the memory | PostgreSQL's own cache |
| `effective_cache_size` | 4 GB | 50 to 75% of the memory | Reserves nothing. It tells the planner how much is probably cached |
| `work_mem` | 4 MB | 8 to 32 MB | Per sort or hash, **several times per query**. A hash table may use twice as much |
| `maintenance_work_mem` | 64 MB | 1 to 2 GB | `CREATE INDEX`, `VACUUM` |

`work_mem` is the dangerous one. With 100 active queries of two sorts each, 64 MB can become 12.8 GB. If the memory runs out, Linux ends a process of the server, and PostgreSQL then restarts completely. [Module 20](../20-query-planner/06-sorting-memory-and-parallelism.md) shows the calculation. Keep the general value moderate, and increase it for individual reports with `SET LOCAL`, or for a role with `ALTER ROLE`.

> [!NOTE]
> In a container, shared memory for parallel queries is limited to 64 MB by default. An error such as `could not resize shared memory segment` means that `shm_size` in `docker-compose.yml` has to be increased.

## Disk and planner

| Setting | Default | Starting value on SSD | Purpose |
|---|---|---|---|
| `random_page_cost` | 4 | 1.1 | Estimated cost of a random read. The default comes from the time of rotating disks. [Compare the plans](../20-query-planner/03-scan-methods.md) of important queries afterwards: some can also become slower |
| `effective_io_concurrency` | 16 | 16 to 200 | How many reads are requested in advance |
| `max_parallel_workers_per_gather` | 2 | 2 to 4 | Helpers per query |
| `max_parallel_workers` | 8 | Number of cores | Helpers in total |

`random_page_cost` has the greatest effect of all planner settings. With 4, PostgreSQL considers an index scan more expensive than it is on an SSD, and more often reads the entire table.

Version 18 reads asynchronously by default (`io_method = worker`), so that several reads run at the same time. There is rarely a reason to change this.

## Writing

[Module 18](../18-storage-internals/06-write-ahead-log-and-checkpoints.md) explained checkpoints. With too small a `max_wal_size`, they happen too often:

| Setting | Default | Starting value | Purpose |
|---|---|---|---|
| `max_wal_size` | 1 GB | 4 to 16 GB | Distance between checkpoints |
| `checkpoint_timeout` | 5 min | 10 to 15 min | Longest distance |
| `wal_compression` | off | `lz4` or `zstd` | Less WAL, a little more computing time |

The price of larger values is a longer recovery after a crash. In the log, `checkpoints are occurring too frequently` is a clear sign that `max_wal_size` is too small.

## Autovacuum

Leave it switched on. On busy servers, the defaults are more likely to be too cautious:

| Setting | Default | For large, busy tables |
|---|---|---|
| `autovacuum_vacuum_scale_factor` | 0.2 (20% of the rows) | 0.01 to 0.05, preferably [per table](../18-storage-internals/03-vacuum-bloat-and-wraparound.md#autovacuum) |
| `autovacuum_max_workers` | 3 | 4 to 6 |
| `autovacuum_vacuum_cost_limit` | 200 | 1,000 to 2,000 |

The three workers *share* the cost limit. More workers alone therefore do not clean up faster.

## Time limits

By default, PostgreSQL waits forever. These limits prevent one mistake from blocking everything:

| Setting | Suggestion | Protects against |
|---|---|---|
| `statement_timeout` | 5 to 30 s for the application's role | Queries that never end |
| `lock_timeout` | 1 to 5 s for migrations | [Queues behind a waiting `ALTER TABLE`](../22-transactions-and-concurrency/06-table-level-locks.md) |
| `idle_in_transaction_session_timeout` | 1 min | Forgotten transactions |
| `transaction_timeout` | A few minutes | Transactions that are too long overall (from version 17) |

Set `statement_timeout` per role, and not for the entire server. Otherwise, it also interrupts maintenance such as a manual `VACUUM` or the creation of indexes.

## Logging

The default hardly logs anything. These lines cost little, and are often the only trace after an incident:

```text
log_min_duration_statement = '500ms'
log_lock_waits = on
log_temp_files = '10MB'
log_autovacuum_min_duration = '1s'
log_checkpoints = on
log_connections = 'all'
log_line_prefix = '%m [%p] %u@%d app=%a '
```

In addition, `pg_stat_statements` belongs on every server, as does `track_io_timing = on`.

## An example

For a server with 8 cores, 32 GB of memory and an SSD, used by a web application:

```text
max_connections = 100
shared_buffers = 8GB
effective_cache_size = 24GB
work_mem = 32MB
maintenance_work_mem = 2GB
random_page_cost = 1.1
max_wal_size = 8GB
checkpoint_timeout = 15min
wal_compression = zstd
shared_preload_libraries = 'pg_stat_statements'
```

Tools such as PGTune calculate similar values. This is a starting point. After that, change **one** setting at a time, for a measured reason, and compare. A missing index usually costs more than all these settings can gain.

## What you must never switch off

| Setting | What happens if it is off |
|---|---|
| `fsync` | After a power failure, the database can be damaged beyond repair |
| `full_page_writes` | The same, for half-written pages |
| `autovacuum` | Tables grow, statistics become outdated, and in the end PostgreSQL forces a [cleanup against wraparound](../18-storage-internals/03-vacuum-bloat-and-wraparound.md#transaction-id-wraparound), often at the worst moment |

You will find advice to do so in many performance tips. It is only acceptable for a database that you can throw away at any time, such as in automated tests. If you want faster commits and can afford to lose the last fraction of a second, use [`synchronous_commit = off`](../18-storage-internals/06-write-ahead-log-and-checkpoints.md#synchronous_commit). Nothing can be damaged by it.

## Differences in other databases

- **MySQL** has one dominant setting: `innodb_buffer_pool_size`, with 50 to 75% of the memory, because InnoDB hardly uses the operating system's cache.
- **SQL Server** manages memory itself. You mainly set an upper limit.
- **Oracle** divides memory into SGA and PGA, and can balance them automatically.
- With **cloud providers**, you change settings through *parameter groups*. Many sensible values are already set there, and some cannot be changed.

## Common mistakes

- **Copying a configuration from the internet** made for a different machine.
- **A very high `work_mem`** for the entire server.
- **Raising `max_connections`** instead of using a [pool](../23-application-integration/02-connection-pooling.md).
- **Changing ten settings at once.** Nobody then knows what helped.
- **Forgetting the restart**, and believing the new value is active.
- **Using production settings nowhere else.** Problems then first appear in production.

## Interview questions

<details>
<summary><strong>1. Which settings do you change first on a new server?</strong></summary>

<code>shared_buffers</code> to about 25% of the memory, <code>effective_cache_size</code> to 50 to 75%, a moderate <code>work_mem</code>, <code>random_page_cost</code> to about 1.1 on SSDs, and a larger <code>max_wal_size</code>. In addition, logging of slow queries and lock waits, <code>pg_stat_statements</code>, and time limits per role.

</details>

<details>
<summary><strong>2. Why not set shared_buffers to 80% of the memory?</strong></summary>

PostgreSQL reads and writes through the operating system's cache. If that is too small, pages are missing there, and memory is lacking for sorting, maintenance and connections. In addition, many pages would be held twice. About a quarter has proved to be a good starting point.

</details>

<details>
<summary><strong>3. You changed a setting, but it has no effect. How do you proceed?</strong></summary>

I look in <code>pg_settings</code>: <code>source</code> shows which place the value comes from, and <code>pending_restart</code> whether a restart is missing. Often a more specific place overrides it, such as <code>ALTER ROLE</code> or <code>postgresql.auto.conf</code>. Existing connections also only receive some defaults when they reconnect.

</details>

<details>
<summary><strong>4. What does effective_cache_size do?</strong></summary>

It reserves no memory. It is an estimate for the planner of how much of the data is probably in one of the two caches. With a larger value, index scans appear cheaper.

</details>

## Exercises

**1.** A server has 16 GB of memory, 60 active connections at peak times, and `work_mem = 128MB`. An average query sorts or hashes twice. What is the risk?

<details>
<summary>Show answer</summary>

60 × 2 × 128 MB = 15 GB, in addition to `shared_buffers`. In the worst case, the memory is not sufficient, and Linux ends a process. Usually, not all queries use the full amount, so it goes well for a long time, and fails at the busiest moment. 16 to 32 MB in general, and more only for reports, would be safer.

</details>

**2.** List all settings of the course server that differ from the built-in default and come from a file or the command line.

<details>
<summary>Show answer</summary>

```text
SELECT name, current_setting(name) AS value, source
FROM pg_settings
WHERE source NOT IN ('default', 'override', 'client', 'session')
ORDER BY source, name;
```

The Docker image sets little: language, time zone, `max_connections`, `shared_buffers`, WAL sizes. `shared_preload_libraries` comes from the command line in `docker-compose.yml`.

</details>

**3.** Which of these need a restart: `work_mem`, `max_connections`, `autovacuum_max_workers`, `log_lock_waits`, `wal_level`? Check your answer.

<details>
<summary>Show answer</summary>

```sql
SELECT name, context
FROM pg_settings
WHERE name IN ('work_mem', 'max_connections', 'autovacuum_max_workers', 'log_lock_waits', 'wal_level')
ORDER BY name;
```

```text
          name          |  context
------------------------+------------
 autovacuum_max_workers | sighup
 log_lock_waits         | superuser
 max_connections        | postmaster
 wal_level              | postmaster
 work_mem               | user
(5 rows)
```

Only `max_connections` and `wal_level`. Up to version 17, `autovacuum_max_workers` needed one as well.

</details>

## Summary

- `pg_settings` shows the value, its origin, and whether a restart is due.
- Set memory, `random_page_cost`, `max_wal_size`, logging and time limits. Leave the rest until a measurement gives you a reason.
- `work_mem` applies per sort, and not per server.
- `fsync`, `full_page_writes` and `autovacuum` stay on.

---

Previous: [Encryption and Auditing](../24-security/04-encryption-and-auditing.md) | [Module 25 contents](README.md) | Next: [Monitoring and Statistics Views](02-monitoring-and-statistics-views.md)
