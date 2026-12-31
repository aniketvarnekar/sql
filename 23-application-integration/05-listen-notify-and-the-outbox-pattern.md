# LISTEN, NOTIFY and the Outbox Pattern

Previous: [Retries and Idempotency](04-retries-and-idempotency.md) | [Module 23 contents](README.md) | Next: [Roles and Authentication](../24-security/01-roles-and-authentication.md)

When an order arrives, other parts of the system should know: the warehouse, the email service, the search index. This chapter shows how PostgreSQL sends signals, and how an event reliably leaves the database, without being lost or invented.

**You will learn to:**

- send and receive signals with `LISTEN` and `NOTIFY`
- explain why writing to two systems goes wrong
- build an outbox in Java, with a relay
- avoid the trap of the "highest number seen"

## LISTEN and NOTIFY

A session subscribes to a *channel* with `LISTEN`. Every other session can send to it with `NOTIFY`:

```sql
-- Session A
LISTEN orders;
-- Session B
BEGIN;
NOTIFY orders, 'order 1';
NOTIFY orders, 'order 1';
SELECT pg_notify('orders', 'order ' || 2);
-- Session A
SELECT 'nothing yet' AS result;
-- Session B
COMMIT;
-- Session A
SELECT 'now' AS result;
```

```text
-- Session A
LISTEN

-- Session B
BEGIN
NOTIFY
NOTIFY
 pg_notify
-----------

(1 row)

-- Session A
   result
-------------
 nothing yet
(1 row)

-- Session B
COMMIT

-- Session A
 result
--------
 now
(1 row)

Asynchronous notification "orders" with payload "order 1" received from server process with PID 102.
Asynchronous notification "orders" with payload "order 2" received from server process with PID 102.
```

`psql` only displays signals after a statement. An application receives them immediately. The example shows three properties:

- **Signals are sent on `COMMIT`.** After a `ROLLBACK`, nobody receives anything. Recipients therefore always find the changed data.
- **Identical signals in a transaction are combined.** `order 1` arrives only once.
- **`pg_notify`** does the same as `NOTIFY`, but accepts expressions and parameters.

In Java, the driver delivers them:

```java
PGNotification[] signals = listener.unwrap(PGConnection.class).getNotifications(1_000);
```

The method waits for up to 1,000 ms, and returns as soon as something arrives.

### Limits

| Property | Consequence |
|---|---|
| Signals are not stored | Whoever is not connected at that moment never receives them |
| Text of less than 8,000 bytes | Send an id, not the data |
| Needs a permanent connection of its own | Not through PgBouncer in transaction mode |
| All listeners receive every signal | Not a queue that distributes work |
| `COMMIT`s with a signal wait for each other | Slow with many writers |

I measured the last point, with a transaction that inserts a row:

| Simultaneous clients | Without `NOTIFY` | With `NOTIFY` |
|---|---|---|
| 1 | about 5,300 per second | about 4,800 per second |
| 16 | about 18,000 per second | about 7,200 per second |
| 64 | about 19,600 per second | about 6,400 per second |

For most applications, this is plenty. With thousands of transactions per second, a signal in each one becomes a bottleneck.

> [!IMPORTANT]
> `NOTIFY` is a **doorbell**, not a letterbox. It says "take a look", so that nobody has to ask every second. The data itself belongs in a table. If a signal is lost, the next regular check finds it.

Typical uses are waking the workers of a [job queue](../22-transactions-and-concurrency/08-job-queues-and-advisory-locks.md), and telling all instances to empty a cache.

## Writing to two systems

An order should be saved in PostgreSQL *and* reported to a message broker such as Kafka. The obvious code does one after the other:

| Order | Crash in between |
|---|---|
| Save, then send | The order exists, but the warehouse never hears about it |
| Send, then save | The warehouse ships an order that does not exist |
| Send inside the transaction | If the `COMMIT` fails, the warehouse also ships an order that does not exist |

This is the **dual write problem**. It has no solution by reordering, because there is no shared transaction across both systems. It is also hard to notice: it occurs only with a crash at precisely the wrong moment, and then two systems contradict each other.

## The outbox pattern

The solution: write the event to a **table in the same database**, in the same transaction. A separate process, the *relay*, then sends it.

```mermaid
flowchart LR
    subgraph T["One transaction"]
        O["INSERT INTO orders"]
        E["INSERT INTO outbox"]
    end
    T --> R["Relay<br/>reads unsent events"]
    R --> B["Broker or service"]
    B --> C["Recipient<br/>ignores duplicates"]
    R -->|"sent_at = now()"| T
```

Either both rows exist or neither does. The table has few columns:

```text
CREATE TABLE lab.outbox (
    event_id   bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_type text NOT NULL,
    payload    jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    sent_at    timestamptz
);
CREATE INDEX outbox_unsent ON lab.outbox (event_id) WHERE sent_at IS NULL;
```

The partial index contains only what is still to be sent, and so stays small, even with millions of old events.

### In Java

The first part saves the order, the event and the signal together. This is an excerpt from [`Outbox.java`](examples/src/main/java/Outbox.java):

```java
event.setInt(1, orderId);
event.setString(2, book);
event.executeUpdate();
notify.execute("NOTIFY outbox");
```

The relay fetches unsent events, sends them, and marks them:

```java
ResultSet rows = select.executeQuery("""
        SELECT event_id, event_type, payload
        FROM lab.outbox
        WHERE sent_at IS NULL
        ORDER BY event_id
        LIMIT 100
        FOR UPDATE SKIP LOCKED
        """)) {
    while (rows.next()) {
        send(rows.getLong(1), rows.getString(2), rows.getString(3));
        done.setLong(1, rows.getLong(1));
        done.executeUpdate();
        sent++;
    }
    connection.commit();
```

The program places three orders, the second of which fails before the `COMMIT`:

```bash
mvn -q compile exec:java -Dexec.mainClass=Outbox
```

```text
Second order: error before the commit
Signal received: true
   sent 1 order_placed {"book": "A Winter in Kyoto", "order_id": 1}
   sent 3 order_placed {"book": "Bread and Salt", "order_id": 3}
First run: 2
Second run: 0
```

There is neither an order nor an event for the second. Number 2 is missing, because [sequences are not rolled back](../11-tables-and-constraints/06-identity-sequences-and-generated-columns.md).

In operation, the relay runs in an endless loop. The signal wakes it at once, and the time limit of ten seconds covers the case that one was lost:

```java
while (!Thread.currentThread().isInterrupted()) {
    while (relay(relay) > 0) {
        // There may be more than one batch.
    }
    listener.unwrap(PGConnection.class).getNotifications(10_000);
}
```

`LISTEN` must be executed *before* the first check. Otherwise, an event that arrives between the two goes unnoticed until the time limit.

> [!NOTE]
> Here, the relay sends inside a transaction, contrary to the rule from the previous chapter. This is acceptable for a broker that answers in milliseconds, with a short time limit. If the recipient is slow, reserve the events first with a status and a time, as with the [job queue](../22-transactions-and-concurrency/08-job-queues-and-advisory-locks.md), and send them outside the transaction.

### The recipient must tolerate duplicates

If the relay crashes after sending but before the `COMMIT`, it sends the event again after restarting. So the outbox delivers **at least once**. The recipient remembers the processed `event_id`s, in the same transaction as its own change:

```sql
BEGIN;
CREATE TEMP TABLE processed_events (event_id bigint PRIMARY KEY);
CREATE TEMP TABLE shipments (order_id integer);
WITH new_event AS (
    INSERT INTO processed_events VALUES (1) ON CONFLICT DO NOTHING RETURNING event_id
)
INSERT INTO shipments SELECT 1 FROM new_event;
WITH new_event AS (
    INSERT INTO processed_events VALUES (1) ON CONFLICT DO NOTHING RETURNING event_id
)
INSERT INTO shipments SELECT 1 FROM new_event;
SELECT count(*) AS shipments FROM shipments;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
INSERT 0 1
INSERT 0 0
 shipments
-----------
         1
(1 row)

ROLLBACK
```

The event arrived twice, but was only shipped once. This counterpart on the recipient's side is called an *inbox*.

## The trap of the highest number

Why the column `sent_at`? It seems simpler to remember only the last `event_id` sent, and to ask for `event_id > last` next time. This loses events:

```sql
-- Session A
BEGIN;
INSERT INTO lab.outbox (event_type, payload) VALUES ('order_placed', '{"order_id": 1}') RETURNING event_id;
-- Session B
INSERT INTO lab.outbox (event_type, payload) VALUES ('order_placed', '{"order_id": 2}') RETURNING event_id;
-- Session C
SELECT event_id, payload FROM lab.outbox WHERE event_id > 0 ORDER BY event_id;
-- Session A
COMMIT;
-- Session C
SELECT event_id, payload FROM lab.outbox WHERE event_id > 2 ORDER BY event_id;
SELECT event_id, payload FROM lab.outbox WHERE sent_at IS NULL ORDER BY event_id;
```

```text
-- Session A
BEGIN
 event_id
----------
        1
(1 row)

INSERT 0 1

-- Session B
 event_id
----------
        2
(1 row)

INSERT 0 1

-- Session C
 event_id |     payload
----------+-----------------
        2 | {"order_id": 2}
(1 row)

-- Session A
COMMIT

-- Session C
 event_id | payload
----------+---------
(0 rows)

 event_id |     payload
----------+-----------------
        1 | {"order_id": 1}
        2 | {"order_id": 2}
(2 rows)
```

![Event 1 is committed after event 2. A reader that remembers the highest number, 2, never sees event 1.](images/event-gap.svg)

*Figure 1. Numbers are assigned on `INSERT`, but rows become visible on `COMMIT`.*

The reader (session C) sees event 2 and remembers the number 2. Then event 1 becomes visible, and `event_id > 2` never finds it. The last query, using `sent_at`, finds both.

A timestamp such as `updated_at > last_time` has exactly the same gap, because `now()` is the start of the transaction. This error is widespread in programs that copy data to a search index or a data warehouse. It occurs rarely and leaves no trace.

## Order

With one relay, events are sent in the order of `event_id`, apart from late arrivals like the one above. With several relays and `SKIP LOCKED`, they can overtake each other.

Usually, only the order *within* one object matters: `order_placed` before `order_cancelled` for the same order. There are three ways to deal with this:

- **Only one relay at a time**, ensured with an advisory lock. This is simple and usually fast enough.
- **Pass on the object's id** as the key. Kafka keeps the order for each key.
- **A version number in the event.** The recipient ignores anything older than what it already knows.

## Cleaning up

Without cleaning up, the table grows forever. Delete events some time after they were sent, in small batches. With a large volume, [partitions](../21-query-tuning/05-table-partitioning.md) per day are better, because you can drop them at once.

Also monitor the age of the **oldest unsent** event. If it rises, the relay is not running or cannot keep up:

```sql
BEGIN;
CREATE TEMP TABLE outbox (event_id integer, created_at timestamptz, sent_at timestamptz);
INSERT INTO outbox VALUES
    (1, now() - interval '20 minutes', now()),
    (2, now() - interval '5 minutes', NULL),
    (3, now() - interval '1 minute', NULL);
SELECT count(*) AS unsent, now() - min(created_at) AS oldest
FROM outbox
WHERE sent_at IS NULL;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 3
 unsent |  oldest
--------+----------
      2 | 00:05:00
(1 row)

ROLLBACK
```

## Without a relay: reading the WAL

The [write-ahead log](../18-storage-internals/06-write-ahead-log-and-checkpoints.md) already contains every change, in the order of the commits. *Logical decoding* makes it readable, and tools such as **Debezium** forward the changes to Kafka. This is called **change data capture** (CDC).

| | Outbox with your own relay | CDC, for example Debezium |
|---|---|---|
| Additional systems | None | Debezium, usually Kafka |
| Load on the database | Additional writes and queries | Low |
| Order | Needs care | As committed |
| What is sent | Events you define | Changes to rows |
| Risk | The table grows | If the reader stops, the WAL grows until the disk is full ([Module 25](../25-operations/04-replication.md#replication-slots)) |

Both can be combined: Debezium reads only the outbox table. The recipients then see defined events, and not the internal structure of your tables. For a start, your own relay is sufficient.

## Which method for which purpose?

| Task | Means |
|---|---|
| Empty a cache in all instances | `NOTIFY` |
| Work in the background of the same application | A job queue in a table, with `NOTIFY` for waking |
| Reliably inform another system | Outbox |
| Inform many systems, or replay events | Outbox and a broker, or CDC |
| Copy all tables to a data warehouse | CDC |

## Differences in other databases

- **`LISTEN`/`NOTIFY`** hardly exists elsewhere in this form. Oracle has `DBMS_ALERT` and Advanced Queuing, SQL Server has Service Broker and query notifications. MySQL has nothing comparable.
- **The outbox pattern** works with any database that has transactions.
- **CDC** reads the binlog in MySQL and the redo log in Oracle. SQL Server has a built-in feature for it.
- **MongoDB** offers change streams.

## Common mistakes

- **Relying on `NOTIFY` alone.** Anything sent during a restart is lost.
- **Sending data in the signal**, instead of an id.
- **Writing to the database and broker one after the other** and hoping for the best.
- **Remembering the highest `id` or `updated_at`**.
- **Expecting exactly one delivery** from an outbox.
- **Forgetting the partial index, cleaning up or monitoring.**

## Interview questions

<details>
<summary><strong>1. What is the dual write problem?</strong></summary>

An application changes two systems without a shared transaction, such as a database and a message broker. After a crash in between, one has the change and the other does not. Changing the order only changes which side is wrong. An outbox or change data capture solves it, because only the database is written to, and everything else is derived from it.

</details>

<details>
<summary><strong>2. How does the outbox pattern work, and what does it guarantee?</strong></summary>

The event is inserted into a table in the same transaction as the business data. A relay reads unsent events, sends them and marks them. No event is lost, and there are none for transactions that were rolled back. Delivery is at least once, so recipients must be idempotent.

</details>

<details>
<summary><strong>3. Why is NOTIFY not a replacement for a queue?</strong></summary>

Signals are not stored, every listener receives all of them, and there is no confirmation. Whoever is not connected misses them. It is a good addition to a table, because it saves constant polling.

</details>

<details>
<summary><strong>4. A program copies new rows with WHERE id > last_id. Occasionally some are missing. Why?</strong></summary>

The number is assigned on <code>INSERT</code>, but the row only becomes visible on <code>COMMIT</code>. A slow transaction with a lower number can become visible after one with a higher number has already been processed. Better are a marker per row, such as <code>sent_at IS NULL</code>, or change data capture, which follows the order of commits.

</details>

## Exercises

**1.** A listener is restarted, which takes 20 seconds. Meanwhile, five orders arrive. What happens with (a) `NOTIFY` alone, and (b) an outbox with `NOTIFY`?

<details>
<summary>Show answer</summary>

(a) The five signals are lost, and nobody ever learns of these orders. (b) The signals are lost too, but the events are in the table. After the start, the relay checks it first and sends all five.

</details>

**2.** The relay sets `sent_at` and commits *first*, and only then sends the event. What does this change?

<details>
<summary>Show answer</summary>

After a crash in between, the event counts as sent but never left. "At least once" has become "at most once". For events that must not be lost, this is wrong. It would only be acceptable where a duplicate is worse than a loss.

</details>

**3.** An outbox contains 5 million sent events and 40 unsent. How large is the index `outbox_unsent`, compared with an ordinary index on `event_id`? What is needed for the relay's query to use it?

<details>
<summary>Show answer</summary>

It only contains entries for the 40 unsent rows, a few kilobytes instead of more than 100 MB. (After heavy use, it can be somewhat larger until `VACUUM` has cleaned up.) The query must contain the condition `sent_at IS NULL`, as [Module 19](../19-indexes/04-partial-and-expression-indexes.md#the-query-must-match) explains.

</details>

## Summary

- `NOTIFY` wakes others on `COMMIT`, but stores nothing. The data belongs in a table.
- Never write to two systems one after the other. Save the event in the same transaction as the data.
- A relay sends at least once, and recipients ignore duplicates.
- Do not remember the highest number, because commits do not follow the order of numbers.
- Clean up the outbox, and monitor the oldest unsent event.

---

Previous: [Retries and Idempotency](04-retries-and-idempotency.md) | [Module 23 contents](README.md) | Next: [Roles and Authentication](../24-security/01-roles-and-authentication.md)
