# Module 26: Scaling and Ecosystem

The last module looks beyond the single PostgreSQL server: what to do when it is no longer sufficient, how it works together with other systems, what can be added to it, and what is different elsewhere. A recurring theme is restraint. Most applications need far less than one would think.

**Before you start:** you should know [query tuning](../21-query-tuning/README.md), [partitioning](../21-query-tuning/05-table-partitioning.md) and [replication](../25-operations/04-replication.md).

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [Read Scaling and Caching](01-read-scaling-and-caching.md) | The order of measures, caches, stampedes, replicas |
| 2 | [Sharding](02-sharding.md) | Shard key, moving data, distributed transactions, CAP |
| 3 | [Foreign Data Wrappers](03-foreign-data-wrappers.md) | Tables on other servers, pushdown, files |
| 4 | [Extensions](04-extensions.md) | Installing, judging, distances, searching by meaning |
| 5 | [SQL Across Database Systems](05-sql-across-database-systems.md) | Differences from MySQL, SQL Server, Oracle, SQLite, and choosing a system |

## The lab

Chapter 3 and a part of Chapter 4 use several servers, which are independent of the course database. Work in this folder:

```bash
cd 26-scaling-and-ecosystem/lab
```

| Service | Role | Started for |
|---|---|---|
| `shop` | The bookstore | Chapter 3 |
| `warehouse` | Another system with its own table | Chapter 3 |
| `shard1`, `shard2` | Two servers that share a table | Chapter 3 |
| `vector` | PostgreSQL with `pgvector`, from an image by the makers of the extension | Chapter 4 |

As in [Module 25](../25-operations/README.md#the-lab), execute the commands of a chapter in order, and in the same terminal window. To start again from a clean state:

```bash
docker compose --profile shards --profile vector down -v
```

All other examples run on the course database. The program in Chapter 1 belongs to the [Java examples of Module 23](../23-application-integration/README.md#running-the-java-examples).

## Which measure for which problem?

| Problem | First measure | Later |
|---|---|---|
| Individual slow queries | Index, rewriting | |
| Much reading of the same | Cache | |
| Much reading of different things | Larger server | Replicas |
| Much writing | Batches, fewer indexes, larger server | Sharding |
| Large tables with old data | Partitioning, archive | |
| Heavy reports | Replica, materialised view | Column store |
| Data from another system | Foreign data wrapper | Logical replication |
| Search by words or meaning | Full-text search, `pgvector` | Specialised search |

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| Scaling up and out | A larger server, and more servers |
| Partitioning and sharding | Parts on one server, and on several |
| Replica and shard | The same data several times, and different data on each |
| C in ACID and C in CAP | Rules are respected, and every read shows the latest write |
| Two-phase commit and saga | Everything at once with locks, and step by step with compensation |
| Foreign table and materialised view | Fetches each time, and stores a copy |
| `hnsw` and `ivfflat` | A network of neighbours, and lists |
| OLTP and OLAP | Many small transactions, and few large analyses |

## Check yourself

1. Why does a cache not help against too much writing?
2. What is a cache stampede?
3. Which three properties does a good shard key have?
4. Why do you not use `hash(key) % number_of_servers`?
5. Where do you see what a foreign server calculates itself?
6. Which differences between database systems produce wrong results without an error?

## The end of the course

You have reached the end. If you have worked through all the modules, you can design a schema, write and tune demanding queries, handle concurrent changes, and operate a database responsibly. To make this knowledge last:

- **Apply it to a real project.** Look at the ten most expensive queries in `pg_stat_statements` of a database you work with.
- **Go through the "Check yourself" sections** again in a few weeks, without looking anything up. They show what is worth repeating.
- **Practise an emergency.** Repeat the restore from [Module 25](../25-operations/03-backup-and-point-in-time-recovery.md) with your own backup.
- **Read the source.** The [PostgreSQL documentation](https://www.postgresql.org/docs/current/) is excellent, and you now know all the terms it uses. The release notes each autumn show what is new.

[Back to course contents](../README.md) | Previous: [Module 25, Operations](../25-operations/README.md)
