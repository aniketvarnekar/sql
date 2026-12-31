# Sharding

Previous: [Read Scaling and Caching](01-read-scaling-and-caching.md) | [Module 26 contents](README.md) | Next: [Foreign Data Wrappers](03-foreign-data-wrappers.md)

If a single server can no longer cope with *writing*, or the data no longer fits, only one thing remains: distributing the data over several servers. This is called sharding. It removes the limit, and takes away many things you have taken for granted throughout this course: joins, transactions and unique constraints across all data.

**You will learn to:**

- explain what sharding changes, and what it costs
- choose a shard key
- add servers without moving all the data
- understand the CAP theorem

## Partitioning and sharding

| | [Partitioning](../21-query-tuning/05-table-partitioning.md) | Sharding |
|---|---|---|
| Where are the parts? | In one database, on one server | On several servers |
| More capacity for writing | No | Yes |
| Joins and transactions across parts | As usual | Difficult, slow, or impossible |
| Failure of one server | Everything is down | One part is down |
| Who divides the data? | PostgreSQL | The application, an extension, or the database system |

![Three servers, each with the customers, orders and order items of its own customers. Small tables such as categories are copied to every server.](images/sharding.svg)

*Figure 1. All data belonging to one customer is on the same server. The application finds it through the shard key.*

## The shard key

The *shard key* determines which server a row belongs to. This is the most important decision, and correcting it later means moving everything. A good key has three properties:

1. **It occurs in almost every query.** Otherwise, all servers have to be asked.
2. **It distributes evenly**, the data as well as the load.
3. **It keeps together what is changed together.** Then transactions remain on one server.

| Candidate for the shop | Query contains it | Even | Keeps together | Verdict |
|---|---|---|---|---|
| `customer_id` | Order history, basket, account | Yes | Order, items, payment | **Good** |
| `order_id` | Only individual orders | Yes | Order and items, but not the customer | Moderate |
| `ordered_at` | Reports | No: all new orders go to one server | No | Bad |
| `country` | Sometimes | No: one country may have half the customers | Yes | Bad |

For software used by many companies, the **tenant** is almost always the right key. Each query belongs to exactly one, and nobody joins the data of two companies.

A single, very large customer remains a problem (*hot shard*). Give such customers their own server. This only works if the assignment is not a fixed formula, as you will see below.

> [!TIP]
> Even without sharding, it can pay to have the tenant or customer in every large table and in its primary key. It costs little, helps with [row-level security](../24-security/03-row-level-security.md), and keeps the way open.

## From the key to the server

| Method | Works like this | Advantage | Disadvantage |
|---|---|---|---|
| **Range** | 1 to 1,000,000 on A, then B | Range queries on one server | New customers all go to the last one |
| **Hash** | `hash(key)`, then divided | Even | Ranges are distributed over all |
| **Directory** | A table says where each customer is | Freely movable | The table is needed for every request |

The obvious formula for hashing is `hash(key) % number_of_servers`. But what happens when you go from four servers to five?

```sql
WITH customers AS (
    SELECT abs(hashint4(n)::bigint) AS h
    FROM generate_series(1, 100000) AS n
)
SELECT round(100.0 * count(*) FILTER (WHERE h % 4 <> h % 5) / count(*)) AS percent_moved
FROM customers;
```

```text
 percent_moved
---------------
            80
(1 row)
```

Four out of five customers would have to move, although one in five would be sufficient. This is why you use an intermediate step: a **fixed** and large number of *logical shards*, for example 1,024, and a small table that says which server each is on. For the fifth server, you move only as many logical shards as it should receive:

```sql
WITH customers AS (
    SELECT abs(hashint4(n)::bigint) % 1024 AS shard
    FROM generate_series(1, 100000) AS n
), assignment AS (
    SELECT shard,
           shard % 4 AS old_server,
           CASE WHEN shard % 5 = 4 THEN 4 ELSE shard % 4 END AS new_server
    FROM generate_series(0, 1023) AS shard
)
SELECT round(100.0 * count(*) FILTER (WHERE old_server <> new_server) / count(*)) AS percent_moved
FROM customers
JOIN assignment USING (shard);
```

```text
 percent_moved
---------------
            20
(1 row)
```

Only a fifth moves. The formula for the logical shard never changes, and the assignment table is small enough for every application to keep it in memory. A large customer can also receive a logical shard of their own. *Consistent hashing* is a related method that manages without a table.

## What you lose

### Queries across all shards

"How many orders were there today?" now has to be asked on every server, and the results have to be combined (*scatter and gather*). This works, but the slowest server determines the duration. With 50 servers, there is almost always one that is slow at the moment.

Some calculations cannot simply be combined:

| Calculation | Combined from the partial results? |
|---|---|
| `count`, `sum`, `min`, `max` | Yes |
| `avg` | Only from `sum` and `count` |
| `count(DISTINCT ...)`, median | No. The values themselves are needed, or an approximation such as HyperLogLog |
| `ORDER BY ... LIMIT 10` | Fetch 10 from each, then sort |
| `OFFSET 10000` | Fetch 10,010 from each |

Reports are therefore better directed at a separate data warehouse.

### Joins

A join works on one server if both tables have the same shard key. So `order_items` also needs the column `customer_id`, although this is redundant according to the [normal forms](../13-data-modelling/03-first-to-third-normal-form.md). Small tables that rarely change, such as categories, are copied to every server (*reference tables*).

### Unique values

A unique constraint only applies within one server. That an email address exists only once in the entire system has to be ensured differently, for example with a separate table that is sharded by email. For ids, use values that are unique without coordination:

- [`uuidv7()`](../03-data-types/04-boolean-uuid-and-binary.md), the simplest solution
- sequences with an offset: server 1 assigns 1, 11, 21, and server 2 assigns 2, 12, 22 (`INCREMENT BY 10`)

### Transactions

If Amira on server A sends money to Ben on server B, two databases must do the same thing. There are two ways:

**Two-phase commit.** All servers first *prepare* the transaction and promise that they can carry it out. Only then does a coordinator tell them to commit. PostgreSQL has `PREPARE TRANSACTION` for this. If the coordinator fails in between, the prepared transactions remain open, together with all their locks. That is why it is switched off by default (`max_prepared_transactions = 0`), and rarely used directly.

**Saga.** Each server executes its own transaction, and passes the next step on as an [event](../23-application-integration/05-listen-notify-and-the-outbox-pattern.md). If a step fails, the previous ones are undone by opposite transactions.

```mermaid
sequenceDiagram
    participant A as Server A (Amira)
    participant B as Server B (Ben)
    A->>A: withdraw 50, write event (one transaction)
    A->>B: event "credit 50"
    alt possible
        B->>B: credit 50
    else account closed
        B->>A: event "not possible"
        A->>A: refund 50
    end
```

In between, the money has been withdrawn, but not yet credited. The application must be able to deal with this state, and each step must be [idempotent](../23-application-integration/04-retries-and-idempotency.md). Banks have always worked in this way: "transfer in progress".

### Operation

Migrations must run on every server, and for a while different ones are in different states. Every server needs a standby, a backup and monitoring. Restoring all of them to exactly the same moment is not possible without further effort.

## The CAP theorem

As soon as data is on several servers, the network between them can be interrupted. For this case, the CAP theorem states that a system must choose:

| Letter | Meaning |
|---|---|
| **C**, *consistency* | Every read shows the latest write. (This is a different meaning from the C in [ACID](../22-transactions-and-concurrency/01-acid-properties.md)) |
| **A**, *availability* | Every server that is running answers |
| **P**, *partition tolerance* | The system continues to work although the network is interrupted |

![The network between two servers is interrupted. A system that chooses consistency refuses to answer on the side without a majority. A system that chooses availability answers on both sides, but possibly with outdated values.](images/cap.svg)

*Figure 2. During an interruption, there are only these two possibilities.*

"Choose two out of three" is misleading. An interruption of the network is not something you can choose. The only question is what happens *during* one:

- **CP:** the side without a majority refuses. Examples: etcd, CockroachDB, PostgreSQL with Patroni and synchronous replication. Suitable for money and stock.
- **AP:** both sides continue, and reconcile later. Examples: Cassandra, DynamoDB in its default setting. Suitable for shopping baskets, likes and measured values.

Without an interruption, another trade-off remains: whoever wants every server to show the latest state must wait for the network with every change. You saw this with [synchronous replication](../25-operations/04-replication.md#asynchronous-or-synchronous).

## Ways to shard

| Way | Description | Suitable if |
|---|---|---|
| **In the application** | A pool per server, and the code chooses | One clear key, such as the tenant |
| **Citus** | An extension that distributes tables, queries and joins | You want to stay with PostgreSQL |
| **Partitions with foreign tables** | Built in, see [Chapter 3](03-foreign-data-wrappers.md#shards-with-built-in-means) | Limited, mostly for learning and archives |
| **Distributed SQL**: CockroachDB, YugabyteDB, Spanner | A different system with an SQL interface. YugabyteDB and CockroachDB speak PostgreSQL's protocol | A new project with very large requirements |
| **Vitess** | The same as Citus, for MySQL | You use MySQL |

With **Citus**, two calls are enough to distribute the shop:

```text
SELECT create_distributed_table('orders', 'customer_id');
SELECT create_distributed_table('order_items', 'customer_id');  -- same key, so the same server
SELECT create_reference_table('categories');                    -- copied to every server
```

Primary keys and unique constraints must contain the shard key, as with partitioning.

## Do you need it?

Probably not. A single PostgreSQL server on current hardware can handle many thousands of writing transactions per second, and tables of several terabytes. My small lab with two cores managed 18,000 small commits per second in [Module 25](../25-operations/04-replication.md#asynchronous-or-synchronous). Before sharding, try the following:

1. Go through all steps in [Chapter 1](01-read-scaling-and-caching.md#the-order).
2. Move individual large areas into a **database of their own**, such as logs or messages. This "vertical" division is much easier, because each part remains a normal database.
3. Move old data away.

If sharding is needed nevertheless, plan several months.

## Differences in other databases

- **MongoDB**, **Cassandra** and **DynamoDB** have sharding built in. In return, joins and transactions across shards are limited, and you also have to choose the key well.
- **Oracle** offers sharding as an option that costs extra.
- **SQL Server** has no built-in sharding. Azure offers *Elastic Database Tools* for it.

## Common mistakes

- **Sharding too early.**
- **Choosing the shard key by data volume**, and not by the queries.
- **`hash % number_of_servers`** without logical shards.
- **A key that increases with time**, so that one server receives all new rows.
- **Transactions across shards** as a normal case. This shows that the key is wrong.
- **Forgetting reports** until everything has been distributed.

## Interview questions

<details>
<summary><strong>1. What makes a good shard key?</strong></summary>

It occurs in almost every query, distributes data and load evenly, and keeps together what is changed in one transaction. For software with several tenants this is usually the tenant, and for a shop the customer. Increasing values such as a date are unsuitable for range distribution, because all new rows end up on one server.

</details>

<details>
<summary><strong>2. How do you add a server without moving everything?</strong></summary>

With a fixed, large number of logical shards and a table that assigns them to servers, or with consistent hashing. Then only the share for the new server moves. With <code>hash % n</code>, almost every row would change its server.

</details>

<details>
<summary><strong>3. Explain the CAP theorem.</strong></summary>

If the network between the servers of a distributed system is interrupted, the system can either remain consistent, and refuse requests on one side, or remain available, and accept that the sides differ. Since interruptions occur, partition tolerance is not an option. Without an interruption, both are possible, but consistency costs time.

</details>

<details>
<summary><strong>4. How do you transfer money between two accounts on different shards?</strong></summary>

Either with two-phase commit, which blocks if the coordinator fails, or as a saga: one transaction withdraws the amount and writes an event to the outbox, and a second one credits it on the other server. The steps are idempotent, and a failure is compensated by an opposite transaction. Better still is a key for which this is rarely necessary.

</details>

## Exercises

**1.** A messenger stores messages with `sender_id`, `conversation_id` and `sent_at`. The most frequent query shows the last 50 messages of a conversation. Which shard key do you choose?

<details>
<summary>Show answer</summary>

`conversation_id`. The query then needs only one server, and the index `(conversation_id, sent_at)` delivers the 50 messages immediately. With `sender_id`, the messages of a conversation would be distributed over several servers. The list of all conversations of one user is stored in a separate table with `user_id` as the key.

</details>

**2.** The data is sharded by `customer_id`. How do you find an order if only the order number is known?

<details>
<summary>Show answer</summary>

There are three ways. You can ask all servers, which is acceptable for rare queries by customer service. You can put the logical shard into the order number, for example `0417-000123`, so that it can be read from it directly. Or you keep a small table that leads from the order number to the customer, and is itself sharded by the order number.

</details>

**3.** During a network interruption, should these systems rather refuse, or continue with possibly outdated data: a cash machine, a counter for likes, the booking of cinema seats?

<details>
<summary>Show answer</summary>

- Likes: continue. Nobody notices a small difference.
- Cinema seats: refuse. Two people on the same seat is worse than an error message.
- Cash machine: in practice, many continue with a low limit. The bank accepts a small risk and settles it afterwards. This is a business decision, and shows that the choice does not have to be the same for the entire system.

</details>

## Summary

- Sharding distributes writing and data over several servers. It costs joins, transactions, unique constraints and simplicity.
- The shard key decides everything: contained in every query, evenly distributed, and it keeps together what belongs together.
- Logical shards make it possible to add servers later.
- CAP: during an interruption, a system is either consistent or available.
- Most applications never need sharding.

---

Previous: [Read Scaling and Caching](01-read-scaling-and-caching.md) | [Module 26 contents](README.md) | Next: [Foreign Data Wrappers](03-foreign-data-wrappers.md)
