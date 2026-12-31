# Module 18: Storage Internals

This module begins the part of the course on performance and concurrency. It looks beneath the surface: how rows lie on the disk, what an `UPDATE` really does, and why no data is lost in a crash. This may seem theoretical, but nearly every rule in the following modules on indexes, plans and locks has its reason here.

**Before you start:** complete [Module 12](../12-modifying-data/README.md) on changing data. The chapter [The Life of a Query](../01-introduction/05-life-of-a-query.md) gives an overview of the parts of the server.

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [Pages and Tuples](01-pages-and-tuples.md) | Files, pages of 8 kB, the size of a row |
| 2 | [MVCC and Row Visibility](02-mvcc-and-row-visibility.md) | Row versions, snapshots, readers and writers |
| 3 | [Vacuum, Bloat and Wraparound](03-vacuum-bloat-and-wraparound.md) | Clearing up, autovacuum, tables that are too large |
| 4 | [HOT Updates and Fillfactor](04-hot-updates-and-fillfactor.md) | Updates that leave the indexes alone |
| 5 | [TOAST and Large Values](05-toast-and-large-values.md) | Long texts, documents and files |
| 6 | [The Write-Ahead Log and Checkpoints](06-write-ahead-log-and-checkpoints.md) | Commit, crash recovery, checkpoints |

## From symptom to cause

| Symptom | Possible cause | Chapter |
|---|---|---|
| Table keeps growing with the same number of rows | Vacuum is prevented or too rare | 3 |
| No free disk space after a large `DELETE` | Normal. The space is reused | 3 |
| Updates become slower with each index | No HOT updates | 4 |
| Reading a few rows takes a long time | Large values with `SELECT *` | 5 |
| Import of single rows is slow | A commit for each row | 6 |
| Directory `pg_wal` is growing | Abandoned replication slot | 6 |
| First execution slow, second fast | Pages are in memory afterwards | 1 |

## Checklist for a table with many changes

1. Is autovacuum adjusted to the size of the table?
2. Are there transactions that stay open for a long time?
3. Is the share of HOT updates high?
4. Are there indexes on columns that change constantly?
5. Are large values stored separately from values that change often?
6. Are related changes combined in one transaction?

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| Row and tuple | The logical row, and one stored version of it |
| Dead rows and bloat | Versions still to be removed, and space that is unused |
| `VACUUM` and `VACUUM FULL` | Makes space reusable, and rewrites the table under a lock |
| `VACUUM` and `ANALYZE` | Clears up, and collects statistics |
| WAL and data files | The log of changes, and the current state |
| `synchronous_commit` and `fsync` | Risks the last transactions, and risks everything |
| Checkpoint and commit | Writes changed pages, and writes the log |

## Check yourself

1. Why does a table with one integer column need 36 bytes per row?
2. What is on the page after an `UPDATE`?
3. Why can an open transaction in one table make another table grow?
4. Which two conditions must a HOT update meet?
5. Why is reading only the title so much faster than `SELECT *`?
6. What does PostgreSQL do after a crash with a transaction that was not committed?

[Back to course contents](../README.md) | Previous: [Module 17, JSON and Text Search](../17-json-and-text-search/README.md) | Next: [Module 19, Indexes](../19-indexes/README.md)
