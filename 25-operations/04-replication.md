# Replication

Previous: [Backup and Point-in-Time Recovery](03-backup-and-point-in-time-recovery.md) | [Module 25 contents](README.md) | Next: [High Availability and Failover](05-high-availability-and-failover.md)

A second server that always holds the same data has two uses: it can take over if the first one fails, and it can answer queries in the meantime. PostgreSQL creates it by continuously sending the WAL to it. This chapter builds such a pair, and shows what can go wrong with it.

**You will learn to:**

- set up a standby with streaming replication
- measure how far it lags behind, and what the application notices of it
- weigh up asynchronous and synchronous replication
- distinguish physical from logical replication

## A primary and a standby

The lab contains both. The standby copies the primary when it starts for the first time:

```bash
docker compose --profile replication up -d --wait
primary() { docker compose exec -T primary psql -X -U student -d bookstore "$@" < /dev/null; }
standby() { docker compose exec -T standby psql -X -U student -d bookstore "$@" < /dev/null; }
sleep 1
```

```bash
primary -c "UPDATE books SET stock = 99 WHERE book_id = 1"
sleep 1
standby -c "SELECT stock, pg_is_in_recovery() AS is_standby FROM books WHERE book_id = 1"
standby -c "UPDATE books SET stock = 0 WHERE book_id = 1"
```

```text
UPDATE 1
 stock | is_standby
-------+------------
    99 | t
(1 row)

ERROR:  cannot execute UPDATE in a read-only transaction
```

The change has arrived. The standby itself accepts only reading queries. It is called a *hot standby*, or *read replica*.

```mermaid
flowchart LR
    A["Application"] -->|"reads and writes"| P["Primary"]
    P -->|"WAL sender"| W["WAL receiver"]
    subgraph S["Standby"]
        W --> R["Startup process<br/>applies the WAL"]
    end
    Q["Reports"] -->|"only reads"| S
```

### What it takes

The script [`start-standby.sh`](lab/init/start-standby.sh) essentially runs one command:

```text
pg_basebackup -d "host=primary user=replicator password=..." -D "$PGDATA" -R -C -S standby
```

| Part | Meaning |
|---|---|
| The role `replicator` | Has the attribute `REPLICATION`, and a line for `replication` in `pg_hba.conf` |
| `-R` | Writes the connection settings and the empty file `standby.signal`, which makes the server a standby |
| `-C -S standby` | Creates a replication slot, see below |

So a standby is a base backup that never finishes recovering, and receives its WAL over the network instead of from an archive.

## The lag

The primary knows how far each standby has got:

```bash
primary -c "SELECT application_name, state, sync_state,
                   pg_wal_lsn_diff(pg_current_wal_lsn(), replay_lsn) < 1000000 AS nearly_up_to_date
            FROM pg_stat_replication"
```

```text
 application_name |   state   | sync_state | nearly_up_to_date
------------------+-----------+------------+-------------------
 standby          | streaming | async      | t
(1 row)
```

| Column | The standby has … the WAL up to here |
|---|---|
| `sent_lsn` | been sent |
| `write_lsn` | written |
| `flush_lsn` | saved to disk |
| `replay_lsn` | applied. Only now is it visible to queries |

Within a data centre, the lag is usually a few milliseconds. It grows with large imports, long queries on the standby, or a weak network. To make it visible, we pause applying the WAL:

```bash
standby -q -At -c "SELECT pg_wal_replay_pause()"
primary -c "UPDATE books SET stock = 7 WHERE book_id = 1"
sleep 1
standby -c "SELECT stock AS standby_shows FROM books WHERE book_id = 1"
primary -c "SELECT replay_lsn < flush_lsn AS received_but_not_applied FROM pg_stat_replication"
standby -q -At -c "SELECT pg_wal_replay_resume()"
sleep 1
standby -c "SELECT stock AS standby_shows FROM books WHERE book_id = 1"
```

```text
UPDATE 1
 standby_shows
---------------
            99
(1 row)

 received_but_not_applied
--------------------------
 t
(1 row)


 standby_shows
---------------
             7
(1 row)
```

### Reading your own writes

This is noticeable to users. Somebody saves their address, the next page reads from the standby, and shows the old one. There are several remedies:

| Remedy | Effort |
|---|---|
| Send only reports and searches to the standby, and everything else to the primary | Low. Usually sufficient |
| After a change, read from the primary for a few seconds for this user | Medium |
| Remember the position (`pg_current_wal_insert_lsn()`) after writing, and check whether the standby has reached it | High |
| `synchronous_commit = remote_apply` | Every `COMMIT` waits, see below |

With Java, you create two pools: one for the primary, and one for the standby. In Spring, `@Transactional(readOnly = true)` can be used to choose between them.

## Replication slots

If the standby is switched off for an hour, the primary continues to write. How long does it keep the WAL for it? Without a **slot**, it deletes it at some point. The standby then has to be created anew, unless it can fetch the missing files from a WAL archive. With a slot, it keeps everything:

```bash
docker compose stop standby
primary -q -c "CREATE TABLE filler AS SELECT n, repeat('x', 500) AS text FROM generate_series(1, 200000) AS n"
```

```bash
primary -c "SELECT slot_name, active, wal_status,
                   pg_wal_lsn_diff(pg_current_wal_lsn(), restart_lsn) > 100000000 AS holds_over_100_mb
            FROM pg_replication_slots"
```

```text
 slot_name | active | wal_status | holds_over_100_mb
-----------+--------+------------+-------------------
 standby   | f      | reserved   | t
(1 row)
```

```bash
docker compose --profile replication up -d --wait
sleep 2
```

```bash
primary -c "SELECT slot_name, active,
                   pg_wal_lsn_diff(pg_current_wal_lsn(), restart_lsn) > 100000000 AS holds_over_100_mb
            FROM pg_replication_slots"
```

```text
 slot_name | active | holds_over_100_mb
-----------+--------+-------------------
 standby   | t      | f
(1 row)
```

The standby has caught up, and the WAL is released again.

> [!WARNING]
> A slot whose recipient never returns holds back WAL **forever**, until the disk is full and the primary stops. This is one of the most common causes of outages with replication. Set `max_slot_wal_keep_size`, for example to 50 GB. If it is exceeded, the slot becomes invalid, and only the standby is lost, not the primary. Delete slots that are no longer needed with `pg_drop_replication_slot`.

## Asynchronous or synchronous?

By default, the primary does not wait for the standby. If it fails, the last transactions may be missing on the standby, although the application received a confirmation. With **synchronous** replication, the `COMMIT` waits:

![The commit can wait for the primary's own disk, for the standby to receive the WAL, for it to be saved on the standby's disk, or for it to be applied there.](images/sync-levels.svg)

*Figure 1. What a `COMMIT` waits for, depending on `synchronous_commit`. The times were measured with one client in the lab, where both servers are on the same computer.*

| `synchronous_commit` | Survives | 1 client | 16 clients |
|---|---|---|---|
| `local` (asynchronous) | A crash of the primary, if its disk is intact | 4,450 per second | 18,000 per second |
| `remote_write` | In addition: loss of the primary | 3,970 per second | 15,800 per second |
| `on` | In addition: a power failure of both | 2,990 per second | 13,700 per second |
| `remote_apply` | As before, and the standby shows the change | 2,940 per second | 12,900 per second |

The time on the network is added to each `COMMIT`. Between two data centres with 10 ms, one connection would manage at most 100 commits per second. The setting applies per transaction: an important payment can wait, while a log entry does not.

### The price of being synchronous

What happens if the only synchronous standby fails?

```bash
primary -q -c "ALTER SYSTEM SET synchronous_standby_names = 'standby'"
primary -q -At -c "SELECT pg_reload_conf()"
sleep 1
primary -c "SELECT application_name, sync_state FROM pg_stat_replication"
```

```text
t
 application_name | sync_state
------------------+------------
 standby          | sync
(1 row)
```

```bash
docker compose stop standby
```

```bash
primary -c "SET statement_timeout = '2s'" -c "UPDATE books SET stock = 8 WHERE book_id = 1" &
sleep 5
primary -c "SELECT state, wait_event, query FROM pg_stat_activity WHERE wait_event = 'SyncRep'"
primary -q -At -c "SELECT pg_cancel_backend(pid) FROM pg_stat_activity WHERE wait_event = 'SyncRep'"
wait
primary -c "SELECT stock FROM books WHERE book_id = 1"
```

```text
SET
 state  | wait_event |                    query
--------+------------+----------------------------------------------
 active | SyncRep    | UPDATE books SET stock = 8 WHERE book_id = 1
(1 row)

t
WARNING:  canceling wait for synchronous replication due to user request
DETAIL:  The transaction has already committed locally, but might not have been replicated to the standby.
UPDATE 1
 stock
-------
     8
(1 row)
```

The `UPDATE` waits **without limit**. Even the time limit of two seconds does not end it, because the statement itself is finished, and only the `COMMIT` is waiting. After it was cancelled, the message says something important: the change *is* saved on the primary.

So a single synchronous standby makes a system *less* available: now both must work. You therefore need at least two, of which one has to confirm:

```text
synchronous_standby_names = 'ANY 1 (standby_a, standby_b)'
```

We return to the asynchronous state:

```bash
primary -q -c "ALTER SYSTEM RESET synchronous_standby_names"
primary -q -At -c "SELECT pg_reload_conf()"
docker compose --profile replication up -d --wait
sleep 1
```

## Queries on the standby

A long report on the standby reads old row versions. If the primary has already cleaned them up with `VACUUM`, the standby receives the instruction to delete them too. It then waits for up to 30 seconds (`max_standby_streaming_delay`), and cancels the report:

```text
ERROR:  canceling statement due to conflict with recovery
DETAIL:  User query might have needed to see row versions that must be removed.
```

| Remedy | Disadvantage |
|---|---|
| Increase `max_standby_streaming_delay` | The standby lags further behind during the report |
| `hot_standby_feedback = on` | The primary cleans up later, and its tables can grow |
| A separate standby only for reports | A further server |

A common solution: one standby for failover with a short delay, and another one for reports with a long delay.

## Logical replication

So far, the standby was an exact copy of the entire server. **Logical** replication instead sends the changes to individual *rows*:

| | Physical (streaming) | Logical |
|---|---|---|
| Content | The entire server, byte by byte | Selected tables |
| Target | Read-only | An ordinary, writable server |
| Versions | The same major version | May differ |
| DDL | Included | **Not** included |
| Sequences | Included | **Not** included |
| Use | Failover, read replicas | Upgrades, merging data, data warehouses |

It uses a *publication* on the source and a *subscription* on the target:

```text
-- on the source
CREATE PUBLICATION reports FOR TABLE orders, order_items;
-- on the target, where the tables must already exist
CREATE SUBSCRIPTION reports CONNECTION 'host=... dbname=bookstore' PUBLICATION reports;
```

The source needs `wal_level = logical`, and changing this requires a restart. The lab has it already. For `UPDATE` and `DELETE`, the table needs a primary key. The target can have additional indexes, or different ones, which is practical for reports. [Chapter 6](06-major-version-upgrades.md) uses this for an upgrade almost without interruption.

*Logical decoding*, on which it is based, is also used by tools such as Debezium, which passes changes on to [other systems](../23-application-integration/05-listen-notify-and-the-outbox-pattern.md#without-a-relay-reading-the-wal).

```bash
docker compose --profile replication down -v
```

## Differences in other databases

- **MySQL** replicates logically through the binlog. A replica is writable unless you set `super_read_only`.
- **SQL Server** has *Always On Availability Groups*, synchronous or asynchronous.
- **Oracle** has *Data Guard*. Reading on the standby requires an additional licence.
- **MongoDB** and other systems have replication with an automatic choice of the primary built in. PostgreSQL needs an additional tool for this, as the next chapter shows.
- **Amazon Aurora** and similar services do not send WAL to a standby in this way. Their servers share a common, distributed storage.

## Common mistakes

- **Regarding a standby as a backup.** A wrong `DELETE` arrives immediately. (A standby with `recovery_min_apply_delay = '1h'` gives you some time.)
- **Forgetting a slot** after removing a standby.
- **One single synchronous standby.**
- **Reading from the standby directly after writing**, and being surprised.
- **Not monitoring the lag.**
- **Forgetting DDL and sequences** with logical replication.

## Interview questions

<details>
<summary><strong>1. What is replication lag, and how does an application deal with it?</strong></summary>

The time until a change on the primary becomes visible on the standby. The application only sends queries to the standby for which slightly outdated data is acceptable, and reads a user's own changes from the primary. The lag is monitored, and if it is too great, the standby is no longer used.

</details>

<details>
<summary><strong>2. What are the advantages and disadvantages of synchronous replication?</strong></summary>

A confirmed transaction survives the loss of the primary. In return, each commit waits for the network and the standby, and if no synchronous standby is available, writing stops. You therefore use at least two standbys, of which one must confirm.

</details>

<details>
<summary><strong>3. What does a replication slot do, and what is its danger?</strong></summary>

It makes the primary keep the WAL until the recipient has confirmed it, so that a standby can catch up after an interruption. If the recipient disappears, the WAL grows until the disk is full. <code>max_slot_wal_keep_size</code> and monitoring protect against this.

</details>

<details>
<summary><strong>4. When do you use logical instead of physical replication?</strong></summary>

If only some tables are needed, the target has another major version or must be writable, or data from several sources is combined. For failover, physical replication is better, because it transfers everything, including DDL and sequences.

</details>

## Exercises

**1.** An online shop reads product pages from the standby, and the shopping cart from the primary. Why this division?

<details>
<summary>Show answer</summary>

A product description that is a second old does not bother anyone, and such pages make up most of the load. In the shopping cart, users immediately see what they have just changed, and stock and prices must be correct. That requires the current state.

</details>

**2.** The network between the primary and a synchronous standby takes 5 ms there and back. How many commits per second can one connection make, and what does this mean for 100 connections?

<details>
<summary>Show answer</summary>

At most 1000 / 5 = 200 per connection. The connections wait independently of each other, so 100 can together reach up to 20,000. The throughput of the server is therefore hardly reduced, but a program that commits one after the other becomes slow. Combine several changes into one transaction there.

</details>

**3.** On the primary, `pg_replication_slots` shows a slot with `active = false`, holding 180 GB. What do you check before deleting it?

<details>
<summary>Show answer</summary>

Whom it belongs to: is a standby being serviced, or is a CDC tool stopped that would lose its position without the slot? If the recipient will never return, delete it with `pg_drop_replication_slot`. The WAL is removed at the next checkpoint. Then find out why there was no alert.

</details>

## Summary

- A standby receives the WAL and applies it. It can answer reading queries, with a small delay.
- A slot keeps the WAL for the standby. Limit it and monitor it.
- Asynchronous replication can lose the last transactions. Synchronous replication costs time, and needs at least two standbys.
- Logical replication transfers rows of selected tables, also between versions, but neither DDL nor sequences.

---

Previous: [Backup and Point-in-Time Recovery](03-backup-and-point-in-time-recovery.md) | [Module 25 contents](README.md) | Next: [High Availability and Failover](05-high-availability-and-failover.md)
