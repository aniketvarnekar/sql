# SQL Across Database Systems

Previous: [Extensions](04-extensions.md) | [Module 26 contents](README.md) | [Back to course contents](../README.md)

Your next project may use MySQL, SQL Server or Oracle. The good news: the ideas in this course apply everywhere. Joins, normal forms, indexes, transactions and execution plans are the same. The details differ, however, and some of these differences are dangerous, because the same query runs without an error and returns something else. This chapter gathers the most important ones.

**You will learn to:**

- translate the most common constructs
- know the differences that silently produce wrong results
- choose the right kind of system for a task
- plan a move from one system to another

> [!NOTE]
> I tried out the statements about MySQL (8.4) and SQLite (3.54) for this chapter. Those about SQL Server and Oracle come from their documentation and general knowledge, and I have not run them. New versions close many gaps, so check with yours.

## The standard and the dialects

There is an SQL standard (ISO/IEC 9075), and every system implements most of it, plus its own additions. PostgreSQL is comparatively close to it. In practice, "portable SQL" means: the core of `SELECT`, `INSERT`, `UPDATE`, `DELETE`, joins, grouping, CTEs and window functions.

## The same thing, written differently

| Task | PostgreSQL | MySQL | SQL Server | Oracle | SQLite |
|---|---|---|---|---|---|
| First 10 rows | `LIMIT 10` or `FETCH FIRST 10 ROWS ONLY` | `LIMIT 10` | `TOP (10)` or `OFFSET ... FETCH` | `FETCH FIRST 10 ROWS ONLY` | `LIMIT 10` |
| Join texts | `a \|\| b` | `CONCAT(a, b)` | `CONCAT(a, b)`, `a + b` | `a \|\| b` | `a \|\| b` |
| Automatic id | `GENERATED ... AS IDENTITY` | `AUTO_INCREMENT` | `IDENTITY(1, 1)` | `GENERATED ... AS IDENTITY` | `INTEGER PRIMARY KEY` |
| Insert or update | `ON CONFLICT` | `ON DUPLICATE KEY UPDATE` | `MERGE` | `MERGE` | `ON CONFLICT` |
| Return changed rows | `RETURNING` | not available | `OUTPUT` | `RETURNING ... INTO` | `RETURNING` |
| Current time | `now()` | `NOW()` | `SYSDATETIMEOFFSET()` | `SYSTIMESTAMP` | `datetime('now')` |
| Add a month | `+ interval '1 month'` | `+ INTERVAL 1 MONTH` | `DATEADD(month, 1, d)` | `ADD_MONTHS(d, 1)` | `date(d, '+1 month')` |
| Collect as text | `string_agg` | `GROUP_CONCAT` | `STRING_AGG` | `LISTAGG` | `group_concat` |
| Names with special characters | `"name"` | `` `name` `` | `[name]` or `"name"` | `"name"` | `"name"` |
| Show the plan | `EXPLAIN ANALYZE` | `EXPLAIN ANALYZE` | Actual execution plan | `DBMS_XPLAN` | `EXPLAIN QUERY PLAN` |

## What is missing where

| Construct | PostgreSQL | MySQL | SQL Server | Oracle | SQLite |
|---|---|---|---|---|---|
| `FULL JOIN` | Yes | **No** | Yes | Yes | Yes |
| `FILTER (WHERE ...)` | Yes | **No** | **No** | **No** | Yes |
| `NULLS LAST` | Yes | **No** | **No** | Yes | Yes |
| `EXCEPT` | Yes | Yes | Yes | `MINUS`, newer versions also `EXCEPT` | Yes |
| Partial index | Yes | **No** | Yes, *filtered index* | Only by a detour | Yes |
| `MERGE` | Yes | **No** | Yes | Yes | **No** |
| `DISTINCT ON`, exclusion constraints | Yes | **No** | **No** | **No** | **No** |

If you know the standard form, you can almost always find a replacement: `CASE` instead of `FILTER`, a window function instead of `DISTINCT ON`, `ORDER BY price IS NULL, price` instead of `NULLS LAST`.

## The same statement, a different result

These differences are more dangerous, because no error appears:

| Statement | PostgreSQL | MySQL | SQL Server | Oracle | SQLite |
|---|---|---|---|---|---|
| `7 / 2` | 3 | **3.5000** | 3 | **3.5** | 3 |
| `'a' \|\| 'b'` | `ab` | **0** (means `OR`) | Error in older versions | `ab` | `ab` |
| `'Tea' = 'tea'` | False | **True** | **True** | False | False |
| `ORDER BY price`: `NULL` comes | Last | **First** | **First** | Last | **First** |
| `'' IS NULL` | False | False | False | **True** | False |
| `'5 apples' + 1` | Error | **6** | Error | Error | **6** |
| 31 January plus one month | 28 February | 28 February | 28 February | 28 February | **3 March** |
| `"title"` | Column | **The text "title"** | Column | Column | Column |

The behaviour of MySQL and SQL Server when comparing depends on the collation, and the values shown are the usual default settings. Three consequences:

- An application that finds `Anna@Example.com` with MySQL no longer finds the address after moving to PostgreSQL. A unique constraint also suddenly permits both spellings. Solutions are in [Module 3](../03-data-types/02-text-and-collations.md).
- In Oracle, `WHERE name <> ''` never returns a row, because `''` is `NULL`.
- An average calculated with integer division, such as `sum(quantity) / count(*)`, gives different figures after a move.

**SQLite** also checks types only loosely. The column `price numeric(8,2)` accepted the text `not a number` in my test without complaint. Only tables created with `STRICT` are strict, and they know only a few simple types.

## Different under the surface

| Property | PostgreSQL | MySQL (InnoDB) | SQL Server | Oracle |
|---|---|---|---|---|
| Default isolation level | Read committed | **Repeatable read** | Read committed | Read committed |
| Readers and writers block each other | No | No | **Yes**, unless `READ_COMMITTED_SNAPSHOT` is on | No |
| Old row versions | In the table, `VACUUM` | Undo log | `tempdb`, if row versions are in use | Undo |
| Table storage | Heap | **Sorted by primary key** | Usually sorted by the *clustered index* | Heap |
| DDL can be rolled back | Yes | **No** | Yes | **No** |
| One connection is | A process | A thread | A thread | Usually a process |

The practical effects:

- **DDL in MySQL and Oracle ends the running transaction.** In my test with MySQL, a row inserted before `CREATE TABLE` was still there after the `ROLLBACK`. A failed migration therefore remains half done.
- **MySQL sorts the table by its primary key.** Random UUIDs are particularly expensive there, and every other index also contains the primary key.
- **SQL Server** blocks readers by default when somebody is writing. This surprises everyone who comes from PostgreSQL. Azure SQL has switched on the snapshot version by default.

## Writing portable applications?

Many projects avoid everything specific, "in case we change the database". This rarely happens. The price is paid every day: no `ON CONFLICT`, no `jsonb`, no partial indexes, and more code in the application.

A better approach: use the strengths of your database, but in one place, so that all SQL can be found. If your product really has to run with customers on several systems, use a library such as jOOQ, which translates dialects, and run the tests against *each* system. A test with H2 instead of PostgreSQL proves little. Testcontainers starts the real one.

## Moving to another system

1. **Take stock.** Tables, types, triggers, procedures, and queries in applications and reports. Procedures are usually the largest part.
2. **Transfer the schema.** Tools such as `ora2pg` or `pgloader` (from MySQL) do the groundwork. Check types by hand, especially dates, booleans and character sets.
3. **Adapt queries**, using the tables above. Compare the results of important reports on both systems.
4. **Transfer data**, first as a copy, and then with ongoing changes (CDC, for example with Debezium).
5. **Run both in parallel.** The new system receives everything, and is only compared.
6. **Switch over**, with a way back.

This resembles the [upgrade with logical replication](../25-operations/06-major-version-upgrades.md#3-logical-replication), except that every query can behave differently.

## Which system for which task?

```mermaid
flowchart TD
    A{"What is the main task?"} -->|"Business data,<br/>transactions"| B["PostgreSQL, or what<br/>your company knows"]
    A -->|"Analysing billions<br/>of rows"| C["Column store: ClickHouse,<br/>BigQuery, Snowflake"]
    A -->|"Analysing files<br/>on one computer"| D["DuckDB"]
    A -->|"In an app or<br/>a device"| E["SQLite"]
    A -->|"Very fast access by key,<br/>short-lived data"| F["Redis, Valkey"]
    A -->|"Search as the<br/>main product"| G["Elasticsearch,<br/>OpenSearch"]
    A -->|"Worldwide writing,<br/>beyond one server"| H["CockroachDB, Spanner,<br/>DynamoDB, Cassandra"]
```

The most important distinction is that between two kinds of load:

| | OLTP (daily business) | OLAP (analysis) |
|---|---|---|
| Queries | Many small ones, by key | Few large ones, over millions of rows |
| Storage | By row | By column |
| Changes | Constantly, individual rows | Loaded in large batches |
| Examples | PostgreSQL, MySQL, Oracle, SQL Server | ClickHouse, BigQuery, Snowflake, DuckDB |

PostgreSQL also manages analyses over some tens of millions of rows. If they become slow, or disturb daily business, transfer the data to a column store.

> [!TIP]
> Every additional system must be operated, monitored, backed up, secured and kept in sync. "PostgreSQL for everything, until it is no longer sufficient" is a good starting point for most teams.

## Common mistakes

- **Assuming that a query that runs is correct**, after a move.
- **Testing with a different system** from the one used in production.
- **Avoiding every special feature** for a change that never comes.
- **Choosing by fashion**, instead of by task and by the team's knowledge.
- **Relying on the default isolation level**, without knowing it.
- **Introducing a second system** for something the first one can do.

## Interview questions

<details>
<summary><strong>1. What are the most important differences between PostgreSQL and MySQL?</strong></summary>

InnoDB stores tables sorted by primary key and old versions in the undo log, while PostgreSQL uses a heap and cleans up with <code>VACUUM</code>. MySQL uses repeatable read by default, compares text without regard to case, and cannot roll back DDL. PostgreSQL has more types, index types and constraints, and extensions. In MySQL, connections are cheaper because they are threads.

</details>

<details>
<summary><strong>2. A company moves from Oracle to PostgreSQL. Where do you expect problems?</strong></summary>

Empty strings, which are <code>NULL</code> in Oracle. The type <code>DATE</code>, which contains a time there. PL/SQL packages, which have to be rewritten. Hints, which PostgreSQL ignores as comments. DDL and transactions behave differently. And performance has to be checked anew for the most important queries.

</details>

<details>
<summary><strong>3. When would you not choose a relational database?</strong></summary>

For analyses over billions of rows, I choose a column store. For pure access by key with extremely high load or worldwide writing, a key-value or wide-column store. For short-lived data such as sessions, Redis. For business data with relationships and rules, I start with a relational one, because its guarantees are hard to rebuild in the application.

</details>

<details>
<summary><strong>4. Why are tests with an in-memory database such as H2 not sufficient?</strong></summary>

It has a different dialect and different behaviour for locks, isolation, types and plans. Errors that concern exactly these points are not found, and specific features cannot be used. With containers, tests can run against the real system and version.

</details>

## Exercises

**1.** Translate this query for MySQL 8.4:

```text
SELECT customer_id,
       count(*) FILTER (WHERE status = 'delivered') AS delivered,
       string_agg(order_id::text, ',' ORDER BY order_id) AS orders
FROM orders
GROUP BY customer_id
ORDER BY delivered DESC NULLS LAST
LIMIT 5;
```

<details>
<summary>Show answer</summary>

```text
SELECT customer_id,
       SUM(CASE WHEN status = 'delivered' THEN 1 ELSE 0 END) AS delivered,
       GROUP_CONCAT(order_id ORDER BY order_id SEPARATOR ',') AS orders
FROM orders
GROUP BY customer_id
ORDER BY delivered DESC
LIMIT 5;
```

`NULLS LAST` can be omitted: `delivered` is never `NULL` here, and MySQL puts `NULL` last with `DESC` anyway. Note that `GROUP_CONCAT` cuts off long results after 1,024 bytes by default.

</details>

**2.** After moving from MySQL to PostgreSQL, users complain that they can no longer log in. The passwords have been transferred correctly. What is probably the cause?

<details>
<summary>Show answer</summary>

Upper and lower case. MySQL found `Lena@example.com` when `lena@example.com` was entered, and PostgreSQL compares exactly. Compare `lower(email)`, with a unique index on `lower(email)`. Before creating it, check whether there are accounts that differ only in case.

</details>

**3.** A start-up plans: PostgreSQL for orders, MongoDB for products, Elasticsearch for searching, Redis for sessions, and Kafka in between. There are four developers and 500 customers. What do you advise?

<details>
<summary>Show answer</summary>

Start with PostgreSQL alone. Products with varying properties fit into [`jsonb`](../17-json-and-text-search/03-modelling-and-indexing-jsonb.md), the search into full-text search and trigrams, sessions into a table, and events into an [outbox](../23-application-integration/05-listen-notify-and-the-outbox-pattern.md) or a [job queue](../22-transactions-and-concurrency/08-job-queues-and-advisory-locks.md). Five systems would cost most of the team's time, and create problems of synchronisation that do not exist with one. If a part reaches its limit, it can be replaced individually, and then you also know what is required.

</details>

## Summary

- The concepts are the same everywhere, and the details are not.
- The dangerous differences are the silent ones: case, `NULL` when sorting, integer division, empty strings, DDL in transactions.
- Use the strengths of your database, and test against the real one.
- Row stores for daily business, column stores for analysis.
- Add another system only when a measured limit requires it.

---

Previous: [Extensions](04-extensions.md) | [Module 26 contents](README.md) | [Back to course contents](../README.md)
