# The Write-Ahead Log and Checkpoints

Previous: [TOAST and Large Values](05-toast-and-large-values.md) | [Module 18 contents](README.md) | Next: [B-tree Structure](../19-indexes/01-b-tree-structure.md)

`COMMIT` returns, and a millisecond later the power fails. Is the order still there? Yes, PostgreSQL promises this. At the same time, it would be far too slow to write every changed page to its place on the disk at each commit. The solution is an old idea from accounting: first note every change in a log, and transfer it to the books later. This log is called the **write-ahead log**, or WAL. Recovery after a crash, replication and backups are all based on it.

**You will learn to:**

- explain what happens at a commit, and what happens later
- follow how a database recovers after a crash
- understand what checkpoints do, and how they influence speed
- decide when less safety is acceptable for more speed

## The principle

![At COMMIT, the log is written to disk. The changed pages follow later.](images/write-ahead-log.svg)

*Figure 1. The log is written first, and hence its name.*

A change takes place in these steps:

1. The page is changed in memory. It is now *dirty*, meaning newer than the version on the disk.
2. A record of the change goes into the WAL buffer.
3. At `COMMIT`, the WAL is written up to this point, and the operating system is asked to bring it to the disk safely (`fsync`). Only then does `COMMIT` return.
4. The page itself is written some time later.

Why is this faster, although everything is written twice? The WAL is written from front to back, without jumping. The changed pages are scattered across the whole disk. In addition, a page that is changed a hundred times is written only once.

## After a crash

I tried this out. In a separate container, one transaction had been committed shortly before, and another was still open. Then I killed the server without warning, and started it again:

```text
Session 1:  INSERT INTO crash_test VALUES (1, 'committed after the checkpoint');
Session 2:  BEGIN;
            INSERT INTO crash_test VALUES (2, 'never committed');
Session 1:  INSERT INTO crash_test VALUES (3, 'committed just before the crash');

docker kill -s KILL ...
docker start ...
```

The log of the server when starting again (excerpt):

```text
LOG:  database system was interrupted; last known up at 2026-12-31 12:21:27 UTC
LOG:  database system was not properly shut down; automatic recovery in progress
LOG:  redo starts at 0/2BD63280
LOG:  invalid record length at 0/2BD66C00: expected at least 24, got 0
LOG:  redo done at 0/2BD66BD8
```

And the table:

```text
 id |              note
----+---------------------------------
  1 | committed after the checkpoint
  3 | committed just before the crash
(2 rows)
```

Both committed rows are there, and the open transaction has left no trace. PostgreSQL read the WAL from the last checkpoint, and repeated all changes (*redo*). The "invalid record" is not an error. It simply marks the end of the log. Nothing needs to be undone, because rows without a commit are [invisible anyway](02-mvcc-and-row-visibility.md#rolling-back-is-free).

This test ended only the database processes, and not the operating system. In a real power failure, it also matters that the disk does not confirm a write before the data is really safe. Good server disks have a capacitor or a battery for this.

## Checkpoints

Without a limit, PostgreSQL would have to repeat the entire history after a crash. Therefore, it regularly makes a **checkpoint**. All dirty pages are written to the disk. Everything in the WAL before that is then no longer needed for recovery.

```mermaid
flowchart LR
    A["Checkpoint 1"] --> B["Changes in the WAL"] --> C["Checkpoint 2"] --> D["Changes in the WAL"] --> E["Crash"]
    E -.->|"recovery reads<br/>only from here"| C
```

These settings control the checkpoints:

| Setting | Default | Meaning |
|---|---|---|
| `checkpoint_timeout` | 5 min | At the latest after this time |
| `max_wal_size` | 1 GB | Or earlier, if this much WAL has accumulated |
| `checkpoint_completion_target` | 0.9 | The writing is spread over 90% of the interval |

```sql
SELECT name, current_setting(name) AS value
FROM (VALUES ('wal_level'), ('synchronous_commit'), ('full_page_writes'), ('checkpoint_timeout'), ('max_wal_size')) AS s (name);
```

```text
        name        |  value
--------------------+---------
 wal_level          | replica
 synchronous_commit | on
 full_page_writes   | on
 checkpoint_timeout | 5min
 max_wal_size       | 1GB
(5 rows)
```

### Why frequent checkpoints are expensive

After a checkpoint, PostgreSQL writes the **complete page** to the WAL at the first change to each page, and not only the change itself. This protects against pages that were only half written during a power failure. I changed the same 2,000 rows twice, in 2,000 different pages:

| | WAL written |
|---|---|
| First change after the checkpoint | 8.4 MB |
| Second change | 0.27 MB |

(It is not the full 16 MB for 2,000 pages, because the pages of this table were half empty, and PostgreSQL leaves out the free space.) This is thirty times as much. The more often checkpoints occur, the more often this happens. For systems with many writes, the default of 1 GB for `max_wal_size` is usually too small. Set it high enough that checkpoints are normally triggered by time, and not by volume. Values of 4 to 16 GB are common, and more on servers with very many writes. The price is a longer recovery after a crash. You can see the ratio with:

```text
SELECT num_timed, num_requested, buffers_written FROM pg_stat_checkpointer;
```

If `num_requested` is high in normal operation, increase `max_wal_size`. The setting `wal_compression = lz4` also reduces the volume.

## What a commit costs

Each commit waits for the disk. This is the reason why many small transactions are so much slower than one large one. I inserted 2,000 rows:

| | Time |
|---|---|
| One commit per row | 257 ms |
| One commit for all | 3 ms |
| One commit per row, `synchronous_commit = off` | 6 ms |

This was on a fast SSD in a laptop with Docker, where the wait is unusually short. On a server with network storage, one commit often takes one to several milliseconds. The first variant then takes several seconds, and the second hardly any longer than here.

So combine related changes into one transaction. You gain speed, and it is usually also the right thing to do for the data.

### synchronous_commit

With `synchronous_commit = off`, `COMMIT` returns before the WAL is on the disk. It follows within less than a second.

> [!IMPORTANT]
> After a crash, the transactions of the last fraction of a second may be missing, although the application received a confirmation. The database itself remains **consistent**. No transaction is half there.

You can choose this for each transaction, and that is what makes it useful:

```sql
BEGIN;
SET LOCAL synchronous_commit = off;
SHOW synchronous_commit;
COMMIT;
SHOW synchronous_commit;
```

```text
BEGIN
SET
 synchronous_commit
--------------------
 off
(1 row)

COMMIT
 synchronous_commit
--------------------
 on
(1 row)
```

For page views and technical logs, this is fine. For orders and payments, it is not.

> [!WARNING]
> The setting `fsync = off` is something completely different. After a crash, it can leave behind a **destroyed** database. It is acceptable only for test systems that you can create again at any time.

## Unlogged tables

`CREATE UNLOGGED TABLE` creates a table whose data does not go into the WAL. For one million rows, I measured:

| | Time | WAL |
|---|---|---|
| Ordinary table | 531 ms | 115 MB |
| Unlogged table | 419 ms | 0 |

In the crash test above, there was also an unlogged table with 500 rows. After the restart, it was **empty**. This is intended: without a log, PostgreSQL cannot know whether the contents are intact. On standby servers, such tables cannot be read at all.

They are suitable for intermediate results of imports, and for caches that can be created again. With `ALTER TABLE ... SET LOGGED`, you can turn them into ordinary tables, which writes all contents to the WAL.

## What else the WAL is used for

The WAL describes every change completely, and this is useful for more than recovery:

| Use | How | Module |
|---|---|---|
| Physical replication | A standby server receives the WAL, and applies it continuously | [25](../25-operations/04-replication.md) |
| Point-in-time recovery | Restore an old backup, and repeat the WAL up to a chosen moment | [25](../25-operations/03-backup-and-point-in-time-recovery.md) |
| Logical replication, change data capture | The WAL is translated back into row changes | [23](../23-application-integration/05-listen-notify-and-the-outbox-pattern.md#without-a-relay-reading-the-wal), [25](../25-operations/04-replication.md#logical-replication) |

A WAL file has 16 MB. PostgreSQL deletes or reuses files that are no longer needed. If the directory `pg_wal` grows without end, something is holding them back: usually a [replication slot](../25-operations/04-replication.md#replication-slots) (a bookmark for a standby server) without a recipient, or a failed archive command, which copies the WAL files to a backup location. If the disk is full, the server stops.

> [!WARNING]
> Never delete files in `pg_wal` by hand. The database would no longer be able to recover. Find the cause, and remove the abandoned slot.

## Reducing the volume

Less WAL means less load on the disk, faster replication and smaller archives:

- Combine many small commits.
- Avoid updates that change nothing.
- Drop unused indexes. Each one writes WAL of its own.
- Encourage [HOT updates](04-hot-updates-and-fillfactor.md).
- Use `COPY` for loading, and create indexes afterwards.
- Choose UUIDs of version 7 in place of version 4. Random keys change many different pages, each of which is written completely after a checkpoint.

`EXPLAIN (ANALYZE, WAL)` shows how much a single statement writes.

## Differences in other databases

All serious database systems use a write-ahead log. In **MySQL (InnoDB)**, it is the *redo log*, with a *binary log* alongside it for replication. In **Oracle**, it is the *redo log*, and in **SQL Server** the *transaction log*, which also serves to undo changes. **SQLite** has a WAL mode, which allows reading during writing.

## Common mistakes

- **A commit for each row** when loading data.
- **`fsync = off` in production.**
- **Keeping the default `max_wal_size`** on systems with many writes.
- **Deleting files in `pg_wal`.**
- **Unlogged tables for data that is needed.**
- **Abandoned replication slots.**

## Interview questions

<details>
<summary><strong>1. What is the write-ahead log, and why does it exist?</strong></summary>

A log in which each change is recorded before the changed page is written to the disk. At a commit, only the log has to be safe. This provides durability at a high speed. After a crash, the changes are repeated from the log. Replication and point-in-time recovery also use it.

</details>

<details>
<summary><strong>2. What is a checkpoint?</strong></summary>

A moment at which all changes up to then have been transferred from memory to the data files. After a crash, recovery begins there. Frequent checkpoints shorten the recovery, but increase the write load, as whole pages are written to the WAL after each one.

</details>

<details>
<summary><strong>3. What is the difference between <code>synchronous_commit = off</code> and <code>fsync = off</code>?</strong></summary>

With the first, the last transactions may be lost after a crash, but the database remains consistent. It can be set per transaction. With the second, PostgreSQL no longer ensures that data reaches the disk in the right order, and the database can be destroyed. It must never be used in production.

</details>

<details>
<summary><strong>4. The directory <code>pg_wal</code> is filling up the disk. What do you do?</strong></summary>

Find the reason why the files are kept: `pg_replication_slots` with an inactive slot, a failing `archive_command` in `pg_stat_archiver`, or a standby server that is far behind. Then drop the slot or repair the archive. Never delete the files directly. As a precaution, set `max_slot_wal_keep_size`.

</details>

## Exercises

**1.** An import writes 500,000 rows, each with its own commit, on a server where a commit takes 2 ms. How long does it wait for commits alone? And with 1,000 rows per commit?

<details>
<summary>Show answer</summary>

```sql
SELECT make_interval(secs => 500000 * 0.002) AS per_row,
       make_interval(secs => 500000 / 1000 * 0.002) AS per_1000;
```

```text
 per_row  | per_1000
----------+----------
 00:16:40 | 00:00:01
(1 row)
```

</details>

**2.** At the time of a crash, these transactions existed: A committed before the last checkpoint. B committed after it. C began before the checkpoint, and was still running. Which are there after the restart, and why?

<details>
<summary>Show answer</summary>

A and B. The changes of A were already in the data files. Those of B are repeated from the WAL. Some of C's changes may even be in the data files, but without a commit, they remain invisible, and vacuum removes them later.

</details>

**3.** For which of these would you use `synchronous_commit = off` or an unlogged table? (a) payments, (b) page views for statistics, (c) an intermediate table during a nightly import, (d) user sessions

<details>
<summary>Show answer</summary>

- (a) Neither.
- (b) `synchronous_commit = off`. Losing the last fraction of a second does not matter.
- (c) An unlogged table. After a crash, the import is started again anyway.
- (d) Either is possible. With an unlogged table, all users would have to log in again after a crash, and also after a switch to the standby server.

</details>

## Summary

- Changes are first written to the WAL. `COMMIT` waits only for this.
- After a crash, PostgreSQL repeats the WAL from the last checkpoint.
- Every commit costs a wait for the disk. Combine related changes.
- After a checkpoint, whole pages are logged. `max_wal_size` should be large enough.
- `synchronous_commit = off` risks the last moments, and `fsync = off` the whole database.

---

Previous: [TOAST and Large Values](05-toast-and-large-values.md) | [Module 18 contents](README.md) | Next: [B-tree Structure](../19-indexes/01-b-tree-structure.md)
