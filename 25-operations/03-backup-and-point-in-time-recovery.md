# Backup and Point-in-Time Recovery

Previous: [Monitoring and Statistics Views](02-monitoring-and-statistics-views.md) | [Module 25 contents](README.md) | Next: [Replication](04-replication.md)

Somebody executes `DELETE FROM reviews` without a `WHERE`, at 14:32. The backup is from 02:00 last night. Are more than twelve hours of work lost? With a dump, yes. With the method in this chapter, you return to 14:31:59. You can try it out in the lab.

**You will learn to:**

- choose between logical and physical backups
- create and restore dumps with `pg_dump`
- restore a server to any point in time
- plan backups that work in an emergency

## Two questions first

| Term | Question | Example |
|---|---|---|
| **RPO** (*recovery point objective*) | How much data may be lost? | At most 5 minutes |
| **RTO** (*recovery time objective*) | How long may restoring take? | At most 1 hour |

The answers come from the business, and not from technology. They decide everything else.

A replica does not replace a backup. It copies the wrong `DELETE` within milliseconds.

## Two kinds of backup

| | Logical (`pg_dump`) | Physical (`pg_basebackup` and WAL) |
|---|---|---|
| Content | SQL statements and data | The server's files |
| Scope | One database, or individual tables | Always the entire server |
| Restore to | The moment of the dump | **Any** moment since the backup |
| Other version or processor | Possible | Not possible |
| Restoring 1 TB | Many hours: indexes are rebuilt | Copying the files |
| Suitable for | Small databases, moving, single tables | Production |

## Logical: pg_dump

Start the lab first. The commands apply to the folder `25-operations/lab`:

```bash
docker compose --profile restore up -d --wait
primary() { docker compose exec -T primary psql -X -U student -d bookstore "$@" < /dev/null; }
```

A dump shows a consistent state, even if data is being changed meanwhile, because it runs in a single `REPEATABLE READ` transaction. It blocks neither reading nor writing, only DDL.

```bash
docker compose exec primary pg_dump -U student -Fc -f /backups/bookstore.dump bookstore
docker compose exec primary createdb -U student copy
docker compose exec primary pg_restore -U student -d copy --exit-on-error /backups/bookstore.dump
docker compose exec -T primary psql -X -U student -d copy -c "SELECT count(*) AS orders FROM orders"
docker compose exec primary dropdb -U student copy
```

```text
 orders
--------
     14
(1 row)
```

| Format | Option | Properties |
|---|---|---|
| Text | `-Fp` | Readable SQL, restored with `psql`. Not compressed |
| Custom | `-Fc` | Compressed, and individual tables can be selected |
| Directory | `-Fd -j 4` | As before, plus several processes when dumping |

I dumped and restored the [large practice tables](../database/README.md#large-practice-tables) (114 MB with indexes):

| | Time | Size |
|---|---|---|
| Text | 0.5 s | 64 MB |
| Custom, default compression | 1.1 s | 15 MB |
| Custom, `-Z zstd` | 0.4 s | 12 MB |
| Restoring | 1.1 s | |

`zstd` was faster *and* smaller here than the default. With `pg_restore -j 4`, several tables and indexes are restored at the same time, which is worthwhile for large databases.

Two things are easily forgotten:

- `pg_dump` does not include **roles**. They belong to the server. Save them with `pg_dumpall --globals-only`.
- A single table can be restored from a dump with `pg_restore -t reviews`. This brings back the table and its rows, but not its indexes and constraints.

## Physical: base backup and archive

A physical backup consists of two parts: a copy of all files (the *base backup*), and all WAL files written since then. Since the WAL contains every change, it can be used to continue the copy to any point.

![A base backup at 02:00, followed by WAL files up to now. The mistake happens at 14:32. Recovery starts from the base backup and applies WAL up to 14:31:59.](images/pitr.svg)

*Figure 1. Recovery starts from the last base backup and applies the WAL up to just before the mistake.*

For this, PostgreSQL must keep each completed WAL file elsewhere. In the lab, this is already set:

```text
archive_mode = on
archive_command = 'test ! -f /archive/%f && cp %p /archive/%f'
```

`%p` is the path of the file, and `%f` its name. PostgreSQL deletes the original only when the command has reported success. In reality, the archive is on a **different** machine, and the command is that of a backup tool.

A WAL file is archived when it is full (16 MB). On a quiet server, this can take hours. `archive_timeout = '5min'` limits this, and thereby your RPO.

### Creating a base backup

```bash
docker compose exec -u postgres primary pg_basebackup -U student -D /backups/base -c fast
docker compose exec -u postgres primary pg_verifybackup /backups/base
```

```text
backup successfully verified
```

This works during operation. `pg_verifybackup` compares each file with a checksum from the backup's manifest.

## The emergency

Now the mistake happens. We save the time just before it. In real life, you would find it in the server or application log:

```bash
BEFORE=$(primary -At -c "SELECT now()")
sleep 1
primary -c "DELETE FROM reviews"
primary -c "UPDATE books SET price = 20 WHERE book_id = 3"
primary -c "SELECT count(*) AS reviews FROM reviews"
```

```text
DELETE 12
UPDATE 1
 reviews
---------
       0
(1 row)
```

All reviews are gone. For the restore, the archive needs the last WAL file as well, so we have it completed. The answer is only `t`, for true:

```bash
primary -q -At -c "SELECT pg_switch_wal() IS NOT NULL"
sleep 2
```

### Restoring

The service `restore` is an empty machine with access to the backup and the archive. Never restore over the damaged server: you still need it to compare, or if something goes wrong.

First, copy the base backup and configure the recovery:

```bash
docker compose exec -u postgres restore bash -c "
  cp -r /backups/base/. \$PGDATA/
  touch \$PGDATA/recovery.signal
  echo \"restore_command = 'cp /archive/%f %p'\"    >> \$PGDATA/postgresql.auto.conf
  echo \"recovery_target_time = '$BEFORE'\"         >> \$PGDATA/postgresql.auto.conf
  echo \"recovery_target_action = 'pause'\"         >> \$PGDATA/postgresql.auto.conf
"
```

| Setting | Meaning |
|---|---|
| `recovery.signal` | An empty file. It says: "start in recovery mode" |
| `restore_command` | Fetches a WAL file from the archive |
| `recovery_target_time` | How far the WAL is applied |
| `recovery_target_action` | `pause` stops there, so that you can check before continuing |

Then start the server, and check:

```bash
docker compose exec -u postgres restore pg_ctl start -w -s -l /tmp/server.log
restored() { docker compose exec -T -u postgres restore psql -X -U student -d bookstore "$@" < /dev/null; }
restored -c "SELECT (SELECT count(*) FROM reviews) AS reviews,
                    (SELECT price FROM books WHERE book_id = 3) AS price,
                    pg_is_in_recovery() AS in_recovery"
```

```text
 reviews | price | in_recovery
---------+-------+-------------
      12 | 18.00 | t
(1 row)
```

All 12 reviews are back, and the price has its old value too. The server is paused in recovery mode and is read-only. If the time was wrong, you can now set a *later* one and restart. For an *earlier* one, you have to start again from the base backup.

If everything is right, end the recovery:

```bash
restored -q -At -c "SELECT pg_wal_replay_resume()"
sleep 2
restored -c "SELECT pg_is_in_recovery() AS in_recovery, (SELECT timeline_id FROM pg_control_checkpoint()) > 1 AS new_timeline"
```

```text
 in_recovery | new_timeline
-------------+--------------
 f           | t
(1 row)
```

The server now accepts changes. It has started a new **timeline**, so that its WAL files are not confused with those of the old server.

### Which server continues?

This is a decision. If you replace the old server with the restored one, all changes made after 14:32 are lost, including correct orders. Often it is better to fetch only the missing data:

```bash
docker compose exec -u postgres restore pg_dump -U student --data-only -t reviews -f /tmp/reviews.sql bookstore
docker compose exec -T -u postgres restore cat /tmp/reviews.sql > reviews.sql
docker compose exec -T primary psql -X -q -o /dev/null -U student -d bookstore < reviews.sql
primary -c "SELECT (SELECT count(*) FROM reviews) AS reviews, (SELECT price FROM books WHERE book_id = 3) AS price"
rm reviews.sql
```

```text
 reviews | price
---------+-------
      12 | 20.00
(1 row)
```

The reviews are back, and the new price has been kept. (`-T` is needed when input comes from a file.)

```bash
docker compose --profile restore down -v
```

## Incremental backups

A daily copy of 2 TB is a lot of data. From version 17, `pg_basebackup --incremental` saves only the pages changed since an earlier backup. This requires `summarize_wal = on`. For restoring, `pg_combinebackup` puts together a complete copy. In the lab with its tiny database, 48 MB became 24 MB. The larger the unchanged part, the greater the gain.

## In practice: a tool

The building blocks are part of PostgreSQL, but a production system also needs retention periods, encryption, parallel transfer and monitoring. Do not write this yourself:

| Tool | Special feature |
|---|---|
| **pgBackRest** | Very widespread, incremental, parallel, encryption, S3 |
| **Barman** | Manages the backups of many servers centrally |
| **WAL-G** | Lean, made for cloud storage |
| Cloud provider | Automatic backups and PITR at the push of a button. Check how long they are kept, and whether they survive deleting the database |

## Rules for backups

1. **3-2-1:** three copies, on two kinds of storage, one of them in a different place.
2. **Separate access.** Whoever takes over the database server must not be able to delete the backups. This is the most important protection against ransomware.
3. **Encrypted**, with a key that is not only on the server.
4. **Monitored:** when was the last successful one, and how large was it?
5. **Tested.** Restore automatically at regular intervals, and execute a few queries.
6. **Documented.** In an emergency, somebody under stress and without experience must be able to follow the instructions.

> [!IMPORTANT]
> A backup that has never been restored is only a hope. Typical discoveries on the first attempt: the archive has had gaps for months, the roles are missing, nobody has the key, or it takes nine hours instead of one.

## Differences in other databases

- **MySQL** has `mysqldump` and `mydumper` for logical backups, and Percona XtraBackup for physical ones. The binlog enables point-in-time recovery.
- **SQL Server** and **Oracle** have full, differential and log backups built in, including management (RMAN with Oracle).
- **SQLite**: use `.backup` or `VACUUM INTO`, and do not simply copy the file while it is being written to.
- **Oracle** can also view earlier states directly (*flashback*). PostgreSQL has nothing comparable.

## Common mistakes

- **Regarding a replica as a backup.**
- **Never testing the restore.**
- **Storing backups on the same server**, or under the same account.
- **An `archive_command` that reports success** although the copy failed.
- **Only a nightly dump**, when the business cannot do without a day's data.
- **Forgetting roles and configuration.**
- **Restoring over the damaged database.**

## Interview questions

<details>
<summary><strong>1. What is the difference between pg_dump and pg_basebackup?</strong></summary>

<code>pg_dump</code> creates a logical backup of one database, which can be restored on other versions, but only to the moment of the dump. <code>pg_basebackup</code> copies the files of the entire server. Together with archived WAL, any later point in time can be restored, but only with the same major version.

</details>

<details>
<summary><strong>2. How does point-in-time recovery work?</strong></summary>

You restore the last base backup from before the desired time, and PostgreSQL applies the archived WAL up to the given time. It then starts a new timeline. The requirements are an archive without gaps and a base backup from before the event.

</details>

<details>
<summary><strong>3. Somebody deleted a table an hour ago. The application continues to run. What do you do?</strong></summary>

I leave the production server running, and restore the state just before the deletion on a separate one. From there, I export only the missing table and import it. This keeps all changes made since. If foreign keys or later changes are involved, the data has to be reconciled.

</details>

<details>
<summary><strong>4. What do RPO and RTO mean?</strong></summary>

RPO is the maximum acceptable data loss, measured in time. RTO is the maximum duration until operation resumes. A nightly dump has an RPO of up to 24 hours, and continuous archiving one of minutes. The RTO depends mostly on the size, the method and practice.

</details>

## Exercises

**1.** A base backup is created every Sunday, and the WAL is archived continuously. On Friday, you have to restore. What is the disadvantage compared with a daily base backup, and is there data loss?

<details>
<summary>Show answer</summary>

There is no additional data loss, because the WAL contains everything. But the WAL of five days has to be applied, which can take hours. In addition, every single file is needed: if one is missing, recovery ends there. Daily incremental backups are a good compromise.

</details>

**2.** `archive_command` is `cp %p /mnt/backup/%f`, and the network drive is unavailable for two days. What happens?

<details>
<summary>Show answer</summary>

The command fails, and PostgreSQL retries again and again. Nothing is lost, but WAL accumulates in `pg_wal` until the disk is full and the server stops. `failed_count` in `pg_stat_archiver` rises. This is why there must be an alert for it.

</details>

**3.** The business demands: at most 1 minute of data loss, and at most 15 minutes of interruption, with a database of 3 TB. Is a backup sufficient?

<details>
<summary>Show answer</summary>

For the first requirement, archiving with a short `archive_timeout` or continuous streaming (`pg_receivewal`) would almost suffice. But copying 3 TB in 15 minutes is hardly possible. A standby is needed that can take over at once ([Chapter 5](05-high-availability-and-failover.md)). The backup is still required, for mistakes that the standby copies.

</details>

## Summary

- First determine RPO and RTO.
- `pg_dump` for small databases, single tables and moving. Base backup and WAL archive for production.
- Point-in-time recovery restores the state just before a mistake, on a separate server.
- Often it is best to fetch only the missing data from the restored server.
- Restore regularly. Everything else is hope.

---

Previous: [Monitoring and Statistics Views](02-monitoring-and-statistics-views.md) | [Module 25 contents](README.md) | Next: [Replication](04-replication.md)
