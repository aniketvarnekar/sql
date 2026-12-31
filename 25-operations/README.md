# Module 25: Operations

A database in production has to survive full disks, broken hardware, human mistakes and new versions. Even if a cloud provider takes care of much of this, you make the decisions: how much data may be lost, what triggers an alert, when to upgrade. This module shows how it works, and you try the emergencies out yourself.

**Before you start:** you should know [the write-ahead log](../18-storage-internals/06-write-ahead-log-and-checkpoints.md), [vacuum](../18-storage-internals/03-vacuum-bloat-and-wraparound.md) and [roles](../24-security/01-roles-and-authentication.md).

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [Server Configuration](01-server-configuration.md) | The settings that matter, and how to change them |
| 2 | [Monitoring and Statistics Views](02-monitoring-and-statistics-views.md) | Views, alerts, proceeding when it is slow |
| 3 | [Backup and Point-in-Time Recovery](03-backup-and-point-in-time-recovery.md) | Dumps, base backups, back to just before a mistake |
| 4 | [Replication](04-replication.md) | Standby, lag, slots, synchronous, logical |
| 5 | [High Availability and Failover](05-high-availability-and-failover.md) | Promotion, split brain, automatic failover |
| 6 | [Major Version Upgrades](06-major-version-upgrades.md) | Three ways from one version to the next |

## The lab

Chapters 1 and 3 to 6 use a lab of their own, with up to two servers at a time. It is independent of the course database and does not touch it. Work in this folder:

```bash
cd 25-operations/lab
```

| Service | Role | Started for |
|---|---|---|
| `primary` | The main server, with a WAL archive | Chapters 1, 3, 4, 5 |
| `standby` | A copy that follows the primary | Chapters 4, 5 |
| `restore` | An empty machine for restoring backups | Chapter 3 |
| `old`, `new` | PostgreSQL 17 and 18 | Chapter 6 |

Execute the commands of a chapter **in order, and in the same terminal window**, because they build on each other. They are written for `bash` or `zsh`, as on macOS and Linux. On Windows, use WSL. If something goes wrong, start the chapter again from a clean state:

```bash
docker compose --profile replication --profile restore --profile upgrade down -v
```

> [!NOTE]
> This deletes only the lab's data. The course database belongs to a different project, and remains.

## Which protection against which event?

| Event | Means | Chapter |
|---|---|---|
| Somebody deletes the wrong rows | Point-in-time recovery | 3 |
| The server breaks down | Standby and failover | 4, 5 |
| The data centre burns down | Backup and standby elsewhere | 3, 5 |
| The disk fills up | Alerts, limits for slots | 2, 4 |
| Everything is suddenly slow | A fixed order for the search | 2 |
| Reports slow down the application | A standby for reading | 4 |
| Support for the version ends | Upgrade in good time | 6 |
| Ransomware | Backups with separate access | 3 |

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| Backup and replica | Goes back in time, and copies every mistake immediately |
| RPO and RTO | How much data may be lost, and how long it may take |
| Logical and physical | Rows and SQL, and files and WAL |
| Failover and switchover | After a failure, and planned |
| Synchronous and asynchronous | The commit waits for the standby, and it does not |
| Reload and restart | Without interruption, and with one |
| Minor and major version | Only corrections, and new functions with different system tables |
| Slot and archive | The primary keeps WAL for one recipient, and WAL is copied elsewhere |

## Check yourself

1. How do you find out whether a changed setting needs a restart?
2. Why does a replica not replace a backup?
3. What do you need to restore the state of yesterday at 14:31?
4. What can happen if you forget a replication slot?
5. Why must the old primary be switched off before a promotion?
6. Which two things are not transferred by logical replication?

[Back to course contents](../README.md) | Previous: [Module 24, Security](../24-security/README.md) | Next: [Module 26, Scaling and Ecosystem](../26-scaling-and-ecosystem/README.md)
