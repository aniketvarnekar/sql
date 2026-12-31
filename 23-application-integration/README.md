# Module 23: Application Integration

Until now, you have typed SQL into `psql`. In practice, applications execute it, with many users, broken connections and other systems around them. This module shows how a Java application works with PostgreSQL safely, quickly and reliably.

**Before you start:** you should know [transactions](../22-transactions-and-concurrency/02-transactions-and-savepoints.md) and [`ON CONFLICT`](../12-modifying-data/04-upsert-with-on-conflict.md). The examples are in Java, but the ideas apply to every language. Some use the practice tables in the schema `lab`:

```bash
docker compose up -d --wait
docker compose exec db psql -U student -d bookstore -f /concurrency/reset.sql
```

If you changed these tables in Module 22, the second command returns them to their starting state.

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [Parameterised Queries and SQL Injection](01-parameterised-queries-and-sql-injection.md) | JDBC, the attack and the protection, data types |
| 2 | [Connection Pooling](02-connection-pooling.md) | Costs, pool size, leaks, PgBouncer |
| 3 | [ORMs and the N+1 Problem](03-orms-and-the-n-plus-one-problem.md) | Hibernate, round trips, batches, large results |
| 4 | [Retries and Idempotency](04-retries-and-idempotency.md) | Error codes, repeating, external services |
| 5 | [LISTEN, NOTIFY and the Outbox Pattern](05-listen-notify-and-the-outbox-pattern.md) | Signals, reliable events, CDC |

## Running the Java examples

The folder [`examples`](examples) is a small Maven project with ten programs. You need Java 21 or later, and Maven. Run this in the folder `23-application-integration/examples`, and replace the name of the class as required:

```bash
mvn -q compile exec:java -Dexec.mainClass=FirstQuery
```

If you have an older version of Java, or no Maven, let Docker do it. This works in the same folder, on macOS and Linux:

```bash
docker run --rm --network sql-course_default \
  -e DB_URL=jdbc:postgresql://db:5432/bookstore \
  -v "$PWD":/app -w /app maven:3-eclipse-temurin-21 \
  mvn -q compile exec:java -Dexec.mainClass=FirstQuery
```

| Program | Chapter | Shows | Needs |
|---|---|---|---|
| [`FirstQuery`](examples/src/main/java/FirstQuery.java) | 1 | A query with JDBC | |
| [`SqlInjection`](examples/src/main/java/SqlInjection.java) | 1 | An attack, and three safe methods | |
| [`PoolDemo`](examples/src/main/java/PoolDemo.java) | 2 | What a pool does, and what remains in a connection | |
| [`NPlusOne`](examples/src/main/java/NPlusOne.java) | 3 | The number of statements with Hibernate | |
| [`BatchInsert`](examples/src/main/java/BatchInsert.java) | 3 | Four ways to insert rows | |
| [`LargeResult`](examples/src/main/java/LargeResult.java) | 3 | Reading a million rows with a cursor | [Large tables](../database/README.md#large-practice-tables) |
| [`Charge`](examples/src/main/java/Charge.java) | 4 | An idempotent payment | `reset.sql` |
| [`Retry`](examples/src/main/java/Retry.java) | 4 | Repeating a transaction | `reset.sql` |
| [`Outbox`](examples/src/main/java/Outbox.java) | 5 | Events, relay and signal | `reset.sql` |
| [`CacheDemo`](examples/src/main/java/CacheDemo.java) | [Module 26](../26-scaling-and-ecosystem/01-read-scaling-and-caching.md#cache-aside) | Many requests for one cache entry | `reset.sql` |

Run `reset.sql` before each of the last four. The last program belongs to [Module 26](../26-scaling-and-ecosystem/01-read-scaling-and-caching.md#cache-aside).

## Which solution for which problem?

| Problem | Means | Chapter |
|---|---|---|
| A value comes from outside | Parameter | 1 |
| The user chooses the sorting | Fixed list | 1 |
| `too many clients already` | Pool, count the instances, PgBouncer | 2 |
| The pool is exhausted | Shorter transactions, find leaks | 2 |
| A page executes hundreds of statements | Join, batches, projection | 3 |
| Importing takes too long | JDBC batch, `COPY` | 3 |
| Out of memory when reading | Fetch size, without autocommit | 3 |
| Error `40001` or `40P01` | Repeat the entire transaction | 4 |
| A request arrives twice | Idempotency key | 4 |
| Another system must be informed | Outbox | 5 |

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| `Statement` and `PreparedStatement` | Only text, and text with separate values |
| Pool and pooler | In the application, and a separate program such as PgBouncer |
| Session mode and transaction mode | How long a client keeps the server connection |
| Lazy and eager loading | On access, and immediately |
| Batch and fetch size | Groups when writing, and groups when reading |
| Repeatable and idempotent | You may try again, and trying again changes nothing |
| `NOTIFY` and outbox | A fleeting signal, and a stored event |
| Outbox and CDC | You write the events, and they are read from the WAL |

## Check yourself

1. Why is a `PreparedStatement` with joined text not safe?
2. Why can a smaller pool be faster?
3. What does `SET` do with a pool, and what is the alternative?
4. How do you notice an N+1 problem in production?
5. What do you know when the connection breaks during `COMMIT`?
6. Why does an outbox deliver an event twice in some cases?

[Back to course contents](../README.md) | Previous: [Module 22, Transactions and Concurrency](../22-transactions-and-concurrency/README.md) | Next: [Module 24, Security](../24-security/README.md)
