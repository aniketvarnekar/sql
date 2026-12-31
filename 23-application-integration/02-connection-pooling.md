# Connection Pooling

Previous: [Parameterised Queries and SQL Injection](01-parameterised-queries-and-sql-injection.md) | [Module 23 contents](README.md) | Next: [ORMs and the N+1 Problem](03-orms-and-the-n-plus-one-problem.md)

A connection to PostgreSQL is expensive, and there are only a limited number of them. Applications therefore keep a small set open and share it. The most frequent question about this has a surprising answer: *how large should the pool be?*

**You will learn to:**

- explain why connections are expensive
- configure a pool in Java, and choose its size
- find and avoid connection leaks and blocked pools
- know what no longer works with an external pooler such as PgBouncer

## What a connection costs

For each connection, the server starts its own process ([Module 1](../01-introduction/05-life-of-a-query.md)). In addition, there is the login, and with encryption also the TLS handshake. I had `pgbench` execute a short query as often as possible, with a single client:

| | Queries per second | Average time |
|---|---|---|
| New connection for every query | 205 | 4.9 ms |
| One connection that stays open | 13,450 | 0.07 ms |

The connection costs more than 60 times as much as the query. From Java on the host, a connection took about 10 ms. Over a real network with TLS, it takes longer still.

The number is limited as well:

```sql
SHOW max_connections;
```

```text
 max_connections
-----------------
 100
(1 row)
```

When all are in use, further attempts fail. With 150 clients, `pgbench` stopped with `FATAL: sorry, too many clients already`.

## A pool in Java

A **connection pool** opens connections in advance and lends them out. The usual library in Java is HikariCP, which Spring Boot also uses by default:

```java
HikariConfig config = new HikariConfig();
config.setJdbcUrl(URL);
config.setUsername(USER);
config.setPassword(PASSWORD);
config.setMaximumPoolSize(size);
config.setConnectionTimeout(2_000);
return new HikariDataSource(config);
```

There is **one** pool per application, created at the start. The code borrows a connection, and `close()` gives it back rather than closing it:

```java
try (Connection connection = pool.getConnection();
     Statement statement = connection.createStatement();
     ResultSet rows = statement.executeQuery(sql)) {
```

The program [`PoolDemo.java`](examples/src/main/java/PoolDemo.java) shows four properties, with a pool of two connections:

```bash
mvn -q compile exec:java -Dexec.mainClass=PoolDemo
```

```text
1. close() returns the connection, the server process stays the same
   same process: true
2. All connections are in use
   SQLTransientConnectionException after two seconds of waiting
3. Settings of a session survive close()
   next user of the connection sees: amira
4. Settings of a transaction do not
   next user of the connection sees: ''
```

If no connection is free, `getConnection()` waits, and after `connectionTimeout` it throws an exception.

| Setting in HikariCP | Default | Recommendation |
|---|---|---|
| `maximumPoolSize` | 10 | See the next section |
| `connectionTimeout` | 30 s | A few seconds. Nobody waits 30 seconds for a page |
| `maxLifetime` | 30 min | Shorter than any time limit in the network or server |
| `leakDetectionThreshold` | off | For troubleshooting: reports connections that are not returned |

## How large should the pool be?

If requests wait for a connection, a larger pool seems the obvious remedy. I tested it with 200 threads and a query that calculates for some milliseconds. The server has two processor cores.

![From 4 connections on, the throughput stays at about 330 to 350 queries per second, while the time for each query rises from 11 to 261 ms.](images/pool-size.svg)

*Figure 1. From four connections on, more connections do not bring more throughput. They only make each query slower.*

Two cores can calculate two queries at a time. With 90 connections, 90 queries compete for them, and all take longer. They keep their locks, snapshots and memory for longer too. The waiting does not disappear. It moves from the pool, where it costs almost nothing, into the database, where it is expensive.

A common rule of thumb for the *total* number of connections that are busy at the same time:

> connections ≈ 2 × processor cores + number of disks

It is a starting point for measuring, not a law. Queries that wait for the disk a lot can use more. For this server, it gives about 5, which matches the measurement.

### Calculate for all instances

The database sees the sum of all pools:

| | |
|---|---|
| 10 instances × 20 connections | 200 |
| During a deployment, old and new run together | 400 |
| `max_connections` | 100 |

So the application does not fail in the test with one instance, but on the first deployment in production. Leave some connections free for migrations, monitoring and yourself.

> [!TIP]
> If a pool is always exhausted, first ask why the connections are occupied for so long. A pool of 10 connections whose transactions take 5 ms can handle up to 2,000 transactions per second. If each takes 500 ms, it is 20. Shorter transactions almost always help more than a larger pool.

## Three ways to exhaust a pool

**A leak.** Code borrows a connection and does not return it after an error. `try (...)` prevents it. `leakDetectionThreshold` finds the place, because it logs where the connection was borrowed.

**Waiting inside a transaction.** The code opens a transaction, and then calls another service that takes three seconds to answer. The connection does nothing during this time but is occupied. The server shows it as `idle in transaction`:

```sql
-- Session A
BEGIN;
SELECT balance FROM lab.accounts WHERE account_id = 1;
-- Session B
SELECT state, query FROM pg_stat_activity WHERE state = 'idle in transaction';
-- Session A
COMMIT;
```

```text
-- Session A
BEGIN
 balance
---------
  100.00
(1 row)

-- Session B
        state        |                         query
---------------------+--------------------------------------------------------
 idle in transaction | SELECT balance FROM lab.accounts WHERE account_id = 1;
(1 row)

-- Session A
COMMIT
```

Such connections should be rare and short. `idle_in_transaction_session_timeout` ends them after a set time.

**Two connections per task.** A method borrows a connection, and calls another that borrows a second. With a pool of 4 and four simultaneous requests, each holds one connection and waits for another. None is ever returned: a deadlock that PostgreSQL cannot see. In my test, exactly this happened until the `connectionTimeout` ended it for one of them. Pass the existing connection on instead. In Spring, `REQUIRES_NEW` causes this problem, because it needs a second connection while the first is still occupied.

## State remains in the connection

Part 3 of the program shows a trap. A setting made with `SET`, or `set_config(..., false)`, stays when the connection is returned. The next request, possibly from another user, gets it as well. The same applies to:

| Remains | Safe alternative |
|---|---|
| `SET statement_timeout = ...` | `SET LOCAL`, applies until the end of the transaction |
| `pg_advisory_lock` | `pg_advisory_xact_lock` |
| Temporary tables | `ON COMMIT DROP` |
| `SET ROLE`, a tenant's id in a setting | `SET LOCAL`, `set_config(..., true)` |

```sql
BEGIN;
SET LOCAL statement_timeout = '3s';
SHOW statement_timeout;
COMMIT;
SHOW statement_timeout;
```

```text
BEGIN
SET
 statement_timeout
-------------------
 3s
(1 row)

COMMIT
 statement_timeout
-------------------
 0
(1 row)
```

HikariCP resets what was changed through JDBC methods, such as `setAutoCommit` and the isolation level. It knows nothing of settings made with SQL. Forgetting this can show one customer the data of another, which becomes important with row-level security ([Module 24](../24-security/03-row-level-security.md#from-a-java-application)).

## A pooler outside the application

With many instances, small pools add up as well, and *serverless* functions have no lasting pool at all. In such cases, a separate program sits in front of the database. The best known is **PgBouncer**:

```mermaid
flowchart LR
    A["Instance 1<br/>pool of 20"] --> P
    B["Instance 2<br/>pool of 20"] --> P
    C["Instance 25<br/>pool of 20"] --> P
    P["PgBouncer<br/>500 client connections"] --> D["PostgreSQL<br/>10 connections"]
```

A connection to PgBouncer is cheap, because it does not start a process. It assigns real connections only when they are needed. I measured it with 10 connections to the server:

| | Directly | Through PgBouncer |
|---|---|---|
| New connection for every query, 1 client | 205 per second | 3,085 per second |
| 90 clients | 32,600 per second | 31,400 per second |
| 150 clients | Error: too many clients | - |
| 500 clients | - | 27,500 per second |

So the detour costs a little, and it makes numbers possible that PostgreSQL alone would refuse.

### Session and transaction mode

| Mode | A client keeps the server connection | Use |
|---|---|---|
| `session` | Until it disconnects | Everything works, but hardly any connections are saved |
| `transaction` | Until the transaction ends | The usual choice |
| `statement` | For one statement | Rare. No transactions possible |

In transaction mode, two consecutive transactions of the same client can run on *different* server connections. Everything that belongs to a session becomes unreliable. I tried it with PgBouncer 1.26:

| Feature | In transaction mode |
|---|---|
| `SET statement_timeout = '7s'` | A **different** client got the 7 seconds afterwards |
| `pg_advisory_lock` | The lock remained, although the client had gone |
| Temporary table | No longer found, or found by a stranger |
| `LISTEN` | Does not work. Use a direct connection ([Chapter 5](05-listen-notify-and-the-outbox-pattern.md)) |
| `PREPARE` as an SQL command | Unreliable |
| Prepared statements of the driver | Work in current versions (`max_prepared_statements`) |
| `SET LOCAL`, `pg_advisory_xact_lock`, transactions | Work |

If you always keep to the safe alternatives [listed above](#state-remains-in-the-connection), your code works with and without PgBouncer. Migrations and other tasks with session features should connect directly.

> [!NOTE]
> Many cloud providers include a pooler, often under a second port or address. Find out which mode it uses before you search for a mysterious error for days.

## Time limits, from outside to inside

A request passes through several stages, and each can wait. The inner limits together must stay below the outer one. Otherwise the database continues to work on an answer nobody is waiting for any more. In this example, waiting for a connection and one statement take at most 7 of the 10 seconds:

| Stage | Example |
|---|---|
| Browser or calling service | 10 s |
| Waiting for a connection (`connectionTimeout`) | 2 s |
| One statement (`statement_timeout`) | 5 s |
| Waiting for a lock (`lock_timeout`) | 1 s |

Set the server's limits for the application's user, with `ALTER ROLE ... SET statement_timeout = '5s'`. They then also apply when a developer forgets them in the code. In JDBC, `setQueryTimeout` limits a single statement.

## Differences in other databases

- **MySQL** uses a thread per connection instead of a process, so connections are cheaper. A pool is common there too. ProxySQL has a role similar to PgBouncer.
- **SQL Server** and **Oracle** have pools in their drivers. Oracle also offers one on the server.
- **SQLite** has no server, and so no connection costs of this kind. Only one connection can write at a time.
- For PostgreSQL, there are also Pgpool-II, PgCat and Odyssey.

## Common mistakes

- **Opening a connection per request**, or a new pool per request.
- **Increasing the pool** when the database is already fully loaded.
- **Forgetting the number of instances** when calculating.
- **Calling other services inside a transaction.**
- **Using `SET` instead of `SET LOCAL`** with a pool.
- **Raising `max_connections` to 1,000** instead of using a pooler. Each connection needs memory, and the cores do not become more numerous.

## Interview questions

<details>
<summary><strong>1. Why does an application need a connection pool?</strong></summary>

Opening a connection takes milliseconds, because of the network, login and a new process on the server. The query itself often takes far less. The pool reuses connections. It also limits their number and thereby protects the database: requests wait in the application instead of overloading the server.

</details>

<details>
<summary><strong>2. Your pool of 20 is exhausted. Do you increase it to 100?</strong></summary>

Not without looking first. If the database is already busy, more connections make everything slower. I check how long the connections are held and what for: slow queries, <code>idle in transaction</code>, calls to other services, leaks, two connections per task. Only if the server has capacity left do I increase it in steps, and measure.

</details>

<details>
<summary><strong>3. What must you pay attention to with PgBouncer in transaction mode?</strong></summary>

A session's state is not kept between transactions. So no <code>SET</code> without <code>LOCAL</code>, no session advisory locks, no temporary tables across transactions, and no <code>LISTEN</code>. The driver's prepared statements only work with versions and settings that support them.

</details>

<details>
<summary><strong>4. How can a pool deadlock without the database noticing?</strong></summary>

When each task needs a second connection while holding the first. If all connections are lent out, everyone waits for one that nobody returns. The database only sees idle sessions. The remedy is one connection per task. The pool's time limit ends the waiting, but does not solve the problem.

</details>

## Exercises

**1.** An application runs in 8 instances, with a pool of 15 each. The server has 8 cores, one SSD and `max_connections = 100`. What is wrong, and what do you suggest?

<details>
<summary>Show answer</summary>

8 × 15 = 120 connections are more than the 100 permitted, and during a deployment it could be 240. According to the rule of thumb, the server can use about 2 × 8 + 1 = 17 busy connections. A pool of 3 to 5 per instance gives 24 to 40, and 48 to 80 during the deployment. If that is not enough for short peaks, use PgBouncer rather than a higher `max_connections`.

</details>

**2.** A transaction holds a connection for 40 ms, of which 30 ms are spent on a call to a price service. How many transactions per second can a pool of 10 handle, and how many if the call happens before the transaction?

<details>
<summary>Show answer</summary>

One connection handles 1000 / 40 = 25 transactions per second, and ten handle 250. Without the call, it is 1000 / 10 = 100 per connection, and 1,000 in total, provided the database can keep up. No larger pool was necessary for this.

</details>

**3.** Show how many connections of each state the server currently has. Leave out PostgreSQL's own background processes.

<details>
<summary>Show answer</summary>

```text
SELECT state, count(*)
FROM pg_stat_activity
WHERE backend_type = 'client backend'
GROUP BY state
ORDER BY count(*) DESC;
```

The result depends on who is connected. `active` executes a statement, `idle` waits in the pool, and `idle in transaction` should be close to zero.

</details>

## Summary

- A connection costs a process and several milliseconds. A pool reuses it and limits the number.
- More connections than the server can process only make every query slower. Start small and measure.
- Count all instances, including during a deployment.
- Use `SET LOCAL` and locks with `xact`, because a session's state remains in the connection.
- PgBouncer in transaction mode serves many clients with few connections, but allows no session features.

---

Previous: [Parameterised Queries and SQL Injection](01-parameterised-queries-and-sql-injection.md) | [Module 23 contents](README.md) | Next: [ORMs and the N+1 Problem](03-orms-and-the-n-plus-one-problem.md)
