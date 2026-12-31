# High Availability and Failover

Previous: [Replication](04-replication.md) | [Module 25 contents](README.md) | Next: [Major Version Upgrades](06-major-version-upgrades.md)

A standby alone does not make a system highly available. When the primary fails, somebody has to notice it, promote the standby, redirect the applications, and ensure that the old primary does not simply continue to write when it comes back. In this chapter, you go through all of this by hand, to understand what tools do for you.

**You will learn to:**

- carry out a failover, step by step
- recognise the danger of two primaries
- bring a failed server back as a standby
- choose the right architecture for your requirements

## What does "highly available" mean?

| Availability | Permitted downtime per year | Realistic with |
|---|---|---|
| 99% | 3.7 days | One server and good backups |
| 99.9% | 8.8 hours | A standby, failover by hand |
| 99.99% | 53 minutes | Automatic failover |
| 99.999% | 5 minutes | Great effort in all parts, not only the database |

Planned interruptions often count too, such as upgrades and migrations. Before you invest in automatic failover, check whether these are not the larger part.

## A failover by hand

```bash
docker compose --profile replication up -d --wait
primary() { docker compose exec -T primary psql -X -U student -d bookstore "$@" < /dev/null; }
standby() { docker compose exec -T standby psql -X -U student -d bookstore "$@" < /dev/null; }
sleep 1
```

The primary "crashes":

```bash
docker compose kill primary
```

The standby continues to run and answers queries, but nobody can write. We promote it:

```bash
standby -c "SELECT pg_promote()"
standby -c "SELECT pg_is_in_recovery() AS is_standby"
standby -c "INSERT INTO categories (name) VALUES ('Science')"
```

```text
 pg_promote
------------
 t
(1 row)

 is_standby
------------
 f
(1 row)

INSERT 0 1
```

That was all. Technically, a failover is simple. The difficult questions are different ones:

1. **Is the primary really dead?** Or is only the network between you and it interrupted?
2. **How up to date is the standby?** With asynchronous replication, the last transactions may be missing.
3. **How do the applications learn of the new address?**
4. **What happens when the old primary returns?**

## Split brain

Let us see what happens with the last question. The old server restarts, because a colleague has replaced the power supply:

```bash
docker compose --profile replication up -d --wait
```

```bash
primary -c "SELECT pg_is_in_recovery() AS is_standby"
primary -c "INSERT INTO categories (name) VALUES ('Comics')"
primary -c "SELECT string_agg(name, ', ') AS old_primary FROM categories WHERE name IN ('Science', 'Comics')"
standby -c "SELECT string_agg(name, ', ') AS new_primary FROM categories WHERE name IN ('Science', 'Comics')"
```

```text
 is_standby
------------
 f
(1 row)

INSERT 0 1
 old_primary
-------------
 Comics
(1 row)

 new_primary
-------------
 Science
(1 row)
```

It knows nothing of the promotion, and accepts changes. There are now **two primaries** with different data. This is called *split brain*. Every application that still uses the old address writes to the wrong server. PostgreSQL cannot merge the two states. That is manual work, and often impossible.

So the most important step of a failover comes *before* the promotion: make sure that the old primary can no longer write. This is called **fencing**: switch the machine off, disconnect it from the network, or withdraw its access to the storage.

## Bringing the old server back

The old server should become the standby of the new one. Its state deviates, however, because it contains "Comics". `pg_rewind` resets it to the point at which the two diverged:

```bash
docker compose stop primary
standby -q -At -c "SELECT pg_create_physical_replication_slot('old_primary') IS NOT NULL"
```

```bash
docker compose run --rm --no-deps --user postgres --entrypoint bash primary -c "
  pg_rewind -D \$PGDATA -R --source-server='host=standby user=student password=student dbname=postgres' > /tmp/log 2>&1
  tail -1 /tmp/log
  echo \"primary_slot_name = 'old_primary'\" >> \$PGDATA/postgresql.auto.conf" 2>/dev/null
```

```text
pg_rewind: Done!
```

```bash
docker compose --profile replication up -d --wait
sleep 2
```

```bash
standby -c "SELECT state FROM pg_stat_replication"
primary -c "SELECT pg_is_in_recovery() AS is_standby, string_agg(name, ', ') AS categories
            FROM categories WHERE name IN ('Science', 'Comics')"
```

```text
   state
-----------
 streaming
(1 row)

 is_standby | categories
------------+------------
 t          | Science
(1 row)
```

`-R` again writes the connection settings and `standby.signal`. The slot needs attention: `pg_rewind` also copies the configuration of the other server, which names the slot `standby`. That slot only existed on the old primary, because slots are not replicated. Without the new slot and the last line, the server would start, look healthy, and never receive any changes. Always check `pg_stat_replication` at the end.

The roles are reversed: the service named `primary` is now the standby. "Comics" has disappeared. `pg_rewind` **discards** everything that only the old server had. If these changes matter, save them beforehand. The alternative to `pg_rewind` is to create the standby from scratch, which takes longer with large databases.

> [!NOTE]
> `pg_rewind` needs checksums, which are on by default from version 18, or `wal_log_hints = on`. Set this up before you need it.

```bash
docker compose --profile replication down -v
```

## Failover by a tool

Nobody reliably carries out these steps at 3 a.m. within a minute. A tool must therefore do it, and it has a difficult problem to solve: a program that only *believes* the primary is dead causes a split brain. The solution is a **majority**:

```mermaid
flowchart TD
    subgraph C["Three independent machines agree"]
        E1["etcd 1"] --- E2["etcd 2"]
        E2 --- E3["etcd 3"]
        E1 --- E3
    end
    P["Primary<br/>with agent"] -->|"renews its lock<br/>every few seconds"| C
    S1["Standby A<br/>with agent"] -->|observes| C
    S2["Standby B<br/>with agent"] -->|observes| C
```

This is how **Patroni** works, the most widely used tool. Each server has an *agent*. The primary holds a lock with a short lifetime, for example 30 seconds, in a system such as etcd, and has to renew it continually.

- If the primary crashes, the lock expires, and the most up-to-date standby takes it and is promoted.
- If the primary only loses its connection to the others, it cannot renew the lock. It then **demotes itself**. This is the fencing.
- The decision needs a majority: two of three machines. With two machines, neither could know whether the other is dead or merely unreachable. This is why you need at least three, ideally in three different locations. The number is usually odd, because a fourth machine would not make it possible to survive the loss of more than one.

| Tool | Approach |
|---|---|
| **Patroni** | An agent per server, etcd or Kubernetes for the majority |
| **CloudNativePG** and other operators | For Kubernetes |
| **pg_auto_failover** | A monitor observes a pair of servers |
| **repmgr** | Older, with less protection against split brain |
| Cloud providers | "Multi-AZ" at the push of a button. Usually the best choice for small teams |

## How the application finds the primary

| Way | Advantage and disadvantage |
|---|---|
| Several hosts in the connection string | Nothing additional is needed. Each driver must support it |
| A proxy such as HAProxy, which regularly asks each server for its role | One address for all. The proxy must itself be available twice |
| A virtual IP address or a DNS entry | Simple for applications. DNS is cached, so it can take time |

The first is easy. Java's driver tries all hosts, and chooses the one that accepts changes:

```text
jdbc:postgresql://db1:5432,db2:5432/bookstore?targetServerType=primary
```

`psql` and drivers based on `libpq` use `target_session_attrs=read-write`.

But the application must play its part as well:

- **Open connections break** during a failover. The pool must detect dead connections and open new ones.
- **Transactions fail**, and must be [repeated](../23-application-integration/04-retries-and-idempotency.md). After a failure during `COMMIT`, it is uncertain whether it succeeded. That is why idempotency is needed.
- **Set short time limits** for connecting (`connectTimeout`) and for silent connections (`socketTimeout`, `tcpKeepAlive`). Otherwise, threads wait for minutes for a server that no longer exists.
- Java caches DNS entries. With a DNS-based failover, reduce `networkaddress.cache.ttl`.

## Planned changes

A **switchover** is a failover with notice: the primary is shut down cleanly, the standby receives the last WAL, and only then takes over. Nothing is lost, and the interruption is a few seconds. It is used for maintenance, and it is the best test for an emergency. Practise it regularly in production, at quiet times. A failover that has never been tried does not work when it counts.

## Which architecture?

| Architecture | RPO | RTO | For whom |
|---|---|---|---|
| One server, backup with WAL archive | Minutes | Hours | Internal applications, early projects |
| Primary and standby, asynchronous, by hand | Seconds | 10 to 60 minutes | Many small companies |
| Three servers with Patroni, or Multi-AZ | 0 to seconds | About 30 to 60 seconds | Most online services |
| In addition, a standby in another region | Seconds to minutes | Minutes to hours | Protection against the loss of a data centre |

More parts also mean more that can break. A badly understood cluster causes more outages than a single good server. Start with good backups and a managed service, and only add what your requirements really demand.

In all cases, the backup from [Chapter 3](03-backup-and-point-in-time-recovery.md) remains necessary.

## Differences in other databases

- **MySQL** has *Group Replication* and *InnoDB Cluster* with a built-in majority decision.
- **SQL Server** has *Availability Groups* with a cluster service and a *listener* as a fixed address.
- **Oracle** has *RAC*: several servers work on the same data at the same time. It also has *Data Guard* with *Fast-Start Failover*.
- **CockroachDB**, **YugabyteDB** and similar systems have no primary in this sense. They decide each change by majority, and thus survive the loss of a server without a failover. The price is slower transactions.

## Common mistakes

- **Promoting the standby without making sure** that the old primary is off.
- **Automatic failover with only two servers** and no majority.
- **Never testing the failover.**
- **Forgetting the application:** no repetition, no time limits, stale DNS entries.
- **Primary and standby in the same rack** or the same data centre.
- **A standby that is much weaker** than the primary. After the failover, it collapses under the load.

## Interview questions

<details>
<summary><strong>1. What is split brain, and how do you prevent it?</strong></summary>

Two servers consider themselves the primary and accept changes. Their data diverges and can no longer be merged. It is prevented by fencing, that is, making sure the old primary can no longer write, and by a decision by majority, so that an isolated server gives up its role.

</details>

<details>
<summary><strong>2. Why do you need at least three nodes for automatic failover?</strong></summary>

With two, a node that cannot reach the other cannot tell whether that one is dead or the network is interrupted. With three, there is always at most one side with a majority. Only it may have a primary. The third node may be a small machine without data.

</details>

<details>
<summary><strong>3. What does your application have to do so that a failover goes almost unnoticed?</strong></summary>

It must find the new primary, detect broken connections quickly, and repeat transactions. This requires short time limits, a pool that checks its connections, and idempotent operations, because after an interruption during the commit, the result is uncertain.

</details>

<details>
<summary><strong>4. What does pg_rewind do?</strong></summary>

It resets a former primary to the state of the new one, by replacing only the blocks that have changed since they diverged. It can then follow as a standby, without copying everything. Changes that only the old one had are lost.

</details>

## Exercises

**1.** A company has a primary in Frankfurt and a synchronous standby in Dublin, 25 ms away. They wonder why saving an order with 12 individual transactions takes so long. Explain it, and suggest something better.

<details>
<summary>Show answer</summary>

Each commit waits 25 ms, so it takes at least 300 ms. First, the 12 changes belong in one transaction, which leaves 25 ms. Second, it is better to have a synchronous standby in another data centre in Frankfurt (1 ms), and an asynchronous one in Dublin, in case the entire region fails.

</details>

**2.** The monitoring system cannot reach the primary, but the standby can: `pg_stat_wal_receiver` shows current data. Do you promote the standby?

<details>
<summary>Show answer</summary>

No. The primary is running, and is even sending WAL. Only the path between the monitoring and the primary is interrupted. A promotion would create two primaries. That is exactly why no single observer should decide about a failover.

</details>

**3.** Write an instruction of about six steps for a failover by hand, for a colleague on call.

<details>
<summary>Show answer</summary>

1. Check from two different places whether the primary is really unavailable. Can it be restarted within a few minutes? Then do that instead.
2. Switch the old primary off, or disconnect it from the network, and verify it.
3. If there are several standbys, choose the one with the highest `pg_last_wal_receive_lsn()`.
4. Execute `SELECT pg_promote();` there, and check with `SELECT pg_is_in_recovery();`.
5. Switch the applications over, and check that writing works.
6. Create a new standby, check that backups are running from the new primary, and write down the time and possible data loss.

</details>

## Summary

- Promoting is easy. Deciding when to, and switching off the old primary, is hard.
- Two primaries are worse than a short outage. Fencing and a majority prevent them.
- `pg_rewind` turns the old primary into a standby, and discards its own changes.
- The application needs time limits, repetition and a way to find the new primary.
- Practise the failover, and only build what your requirements demand.

---

Previous: [Replication](04-replication.md) | [Module 25 contents](README.md) | Next: [Major Version Upgrades](06-major-version-upgrades.md)
