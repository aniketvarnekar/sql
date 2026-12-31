# The Life of a Query

Previous: [psql and the Sample Database](04-psql-and-sample-database.md) | [Module 1 contents](README.md) | Next: [Relations, Tuples and Keys](../02-relational-model/01-relations-tuples-and-keys.md)

You send a line of text to the server, and rows come back. This chapter follows that text through PostgreSQL. You do not need any of this to write your first queries, but it explains why error messages differ, why the same query can be fast one day and slow the next, and where to look when it is. Later modules build on this picture.

**You will learn to:**

- name the five stages a query passes through, and what each one does
- tell from an error message which stage rejected your query
- read a simple execution plan
- describe the processes and memory that make up a running server

The chapter follows one query, which finds orders from London customers:

```sql
SELECT o.order_id, c.first_name
FROM orders AS o
JOIN customers AS c ON c.customer_id = o.customer_id
WHERE c.city = 'London'
ORDER BY o.order_id;
```

```text
 order_id | first_name
----------+------------
        2 | Ben
        6 | Ben
       10 | Grace
(3 rows)
```

## Before the query: the connection

When a client connects, the main PostgreSQL process, traditionally called the **postmaster**, accepts the connection and starts a new operating system process for it. This **backend process** checks the user's identity, and then serves that one client until it disconnects.

```mermaid
flowchart LR
    C1["Client 1"] --> B1
    C2["Client 2"] --> B2
    subgraph server["PostgreSQL server"]
        P["Postmaster<br/>(accepts connections)"]
        B1["Backend 1"]
        B2["Backend 2"]
        SB["Shared memory<br/>table pages, locks"]
        BG["Background processes"]
    end
    D[("Data files<br/>and log")]
    P -.->|starts| B1
    P -.->|starts| B2
    B1 <--> SB
    B2 <--> SB
    SB <--> D
    BG <--> SB
    BG <--> D
```

Each connection therefore costs a process and some memory. A few hundred connections are fine, but thousands are a problem, so busy applications share a small set of them through a **connection pool** ([Module 23](../23-application-integration/02-connection-pooling.md)).

## The five stages

![SQL text passes through parse, analyse, rewrite, plan and execute. Analysis and rewriting consult the system catalogs, planning also uses statistics, and execution reads table pages from shared buffers.](images/query-lifecycle.svg)

*Figure 1. The path from SQL text to rows.*

### Stage 1: Parse

The parser checks the text against the grammar of SQL and turns it into a **syntax tree**. It knows the rules of the language but nothing about your tables. A spelling mistake in a keyword is caught here:

```sql
SELEC title FROM books;
```

```text
ERROR:  syntax error at or near "SELEC"
LINE 1: SELEC title FROM books;
        ^
```

The phrase `syntax error` always means this stage. The marker `^` shows where the parser stopped understanding, so the actual mistake is there or just *before* it.

### Stage 2: Analyse

The analyser gives the tree meaning. It looks up every table, column, function and type in the system catalogs, and works out the type of every expression. A query can be perfect SQL and still fail here:

```sql
SELECT titel FROM books;
```

```text
ERROR:  column "titel" does not exist
LINE 1: SELECT titel FROM books;
               ^
HINT:  Perhaps you meant to reference the column "books.title".
```

Type problems are found at this stage too:

```sql
SELECT title FROM books WHERE price > 'cheap';
```

```text
ERROR:  invalid input syntax for type numeric: "cheap"
LINE 1: SELECT title FROM books WHERE price > 'cheap';
                                              ^
```

PostgreSQL knows that `price` is numeric, so it tried to read `'cheap'` as a number.

The result is a **query tree**, in which every name has been replaced by a reference to a real object.

### Stage 3: Rewrite

The rewriter applies stored rules to the query tree. Its main job is to expand **views**. A view is a saved query that you can use like a table. Here is one, created inside a transaction so that it can be undone:

```sql
BEGIN;
CREATE VIEW affordable_books AS
    SELECT book_id, title, stock FROM books WHERE price < 15;
EXPLAIN (COSTS OFF)
SELECT title FROM affordable_books WHERE stock > 0;
ROLLBACK;
```

```text
BEGIN
CREATE VIEW
                     QUERY PLAN
-----------------------------------------------------
 Seq Scan on books
   Filter: ((price < '15'::numeric) AND (stock > 0))
(2 rows)

ROLLBACK
```

`EXPLAIN` shows how PostgreSQL would run the query. The view does not appear at all. The rewriter replaced it with its definition, and the two conditions were combined into one filter on `books`. This is why an ordinary view neither stores data nor speeds anything up by itself.

### Stage 4: Plan

There are usually many ways to compute the same result. The **planner**, also called the optimiser, compares them and picks the one it expects to be cheapest. For our query it must decide:

- how to read each table: from start to end, or through an index
- which table to start with
- how to match the rows of the two tables
- how to produce the requested order

It estimates the cost of each option from **statistics**: the size of each table and how its values are distributed. The chosen **plan** is a tree of steps, which `EXPLAIN` prints without running the query:

```sql
EXPLAIN
SELECT o.order_id, c.first_name
FROM orders AS o
JOIN customers AS c ON c.customer_id = o.customer_id
WHERE c.city = 'London'
ORDER BY o.order_id;
```

```text
                                 QUERY PLAN
-----------------------------------------------------------------------------
 Sort  (cost=2.36..2.37 rows=3 width=9)
   Sort Key: o.order_id
   ->  Hash Join  (cost=1.15..2.34 rows=3 width=9)
         Hash Cond: (o.customer_id = c.customer_id)
         ->  Seq Scan on orders o  (cost=0.00..1.14 rows=14 width=8)
         ->  Hash  (cost=1.12..1.12 rows=2 width=9)
               ->  Seq Scan on customers c  (cost=0.00..1.12 rows=2 width=9)
                     Filter: (city = 'London'::text)
(8 rows)
```

Read it from the most indented lines outwards:

```mermaid
flowchart BT
    A["Seq Scan on customers<br/>keep city = 'London'"] --> B["Hash<br/>build a lookup table in memory"]
    B --> D["Hash Join<br/>match on customer_id"]
    C["Seq Scan on orders<br/>read every order"] --> D
    D --> E["Sort<br/>by order_id"]
    E --> F["Result"]
```

1. Read `customers` from start to end and keep those in London.
2. Put them in a hash table, much like a `HashMap` in Java, with `customer_id` as the key.
3. Read `orders`, and look up each order's `customer_id` in the hash table.
4. Sort the matches by `order_id`.

The numbers are estimates. In `cost=2.36..2.37`, the first is the cost before the first row can be returned, and the second the total. The unit is arbitrary, and costs are only useful for comparing plans. `rows` is how many rows the planner expects, and `width` their average size in bytes.

A full scan is the right choice here. With so few rows, using an index would be more work than reading everything. On a large table the planner might choose differently for exactly the same query, and it makes that decision again as the data changes.

### Stage 5: Execute

The executor runs the plan. It works by **pulling** rows: the top step asks the step below it for one row, that step asks the one below it, and so on. A row travels up as soon as it is ready, so simple queries can return their first rows before they have read the whole table.

Some steps cannot work row by row. A sort has to see every row before it knows which comes first, and a hash table must be complete before it can be searched. These are called **blocking** steps.

`EXPLAIN ANALYZE` runs the query and adds what actually happened. Some options are switched off here to keep the output short:

```sql
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT o.order_id, c.first_name
FROM orders AS o
JOIN customers AS c ON c.customer_id = o.customer_id
WHERE c.city = 'London'
ORDER BY o.order_id;
```

```text
                              QUERY PLAN
----------------------------------------------------------------------
 Sort (actual rows=3.00 loops=1)
   Sort Key: o.order_id
   Sort Method: quicksort  Memory: 25kB
   ->  Hash Join (actual rows=3.00 loops=1)
         Hash Cond: (o.customer_id = c.customer_id)
         ->  Seq Scan on orders o (actual rows=14.00 loops=1)
         ->  Hash (actual rows=2.00 loops=1)
               Buckets: 1024  Batches: 1  Memory Usage: 9kB
               ->  Seq Scan on customers c (actual rows=2.00 loops=1)
                     Filter: (city = 'London'::text)
                     Rows Removed by Filter: 8
(11 rows)
```

Now `rows` is a measurement. The scan of `customers` kept 2 rows and removed 8, and the join produced 3. The planner had estimated 3, so its statistics were good. A large gap between the estimated and actual number of rows is the first thing to look for in a slow query, and [Module 20](../20-query-planner/05-statistics-and-row-estimates.md) explains why.

> [!WARNING]
> `EXPLAIN ANALYZE` really runs the statement. With `UPDATE` or `DELETE`, the changes are made. Wrap it in `BEGIN` and `ROLLBACK` if you only want the measurements.

Some errors can appear only at this stage, because they depend on the data:

```sql
SELECT title, price / stock AS price_per_copy
FROM books;
```

```text
ERROR:  division by zero
```

The query is valid and was planned successfully. It failed on reaching *The Last Cartographer*, whose stock is 0.

### Which stage failed?

| Message contains | Stage | What to check |
|---|---|---|
| `syntax error at or near` | Parse | Spelling, commas, quotes and clause order, at the marker or just before it |
| `does not exist` | Analyse | Names, quotes, and whether you are in the right database |
| `invalid input syntax for type` | Analyse, for values written in the query | The type of the column and the value |
| `permission denied` | Start of execution | The privileges of the current user |
| `division by zero`, `violates ... constraint` | Execute | The data itself |

## Reading data: shared buffers

The executor does not read table files directly. PostgreSQL stores tables in **pages** of 8 kB, and keeps recently used pages in an area of shared memory called **shared buffers**. If a page is already there, no disk access is needed.

This is why a query is often slower the first time than the second. PostgreSQL has not saved the *result*. It runs the query again in full, but this time the pages it needs are in memory. Always run a query several times before comparing its speed.

## Changing data: the log comes first

`INSERT`, `UPDATE` and `DELETE` go through the same five stages. The difference lies in how changes reach the disk:

```mermaid
sequenceDiagram
    participant C as Client
    participant B as Backend
    participant M as Shared buffers
    participant W as Write-ahead log (disk)
    participant D as Data files (disk)
    C->>B: UPDATE, then COMMIT
    B->>M: change the page in memory
    B->>W: write a description of the change
    W-->>B: safely stored
    B-->>C: COMMIT succeeded
    Note over M,D: Later, in the background
    M->>D: write the changed page
```

The **write-ahead log** (WAL) records every change before the change is made to the data files. When `COMMIT` returns, the log is safely on disk, but the table's file may not have been updated yet. If the server crashes, it replays the log on restart and loses nothing that was committed.

Writing the log is fast because it is written in sequence, while the changed pages are scattered across the disk. [Module 18](../18-storage-internals/06-write-ahead-log-and-checkpoints.md) covers this in detail.

## The background processes

Several processes work behind the scenes. You can list them:

```sql
SELECT backend_type, count(*) AS processes
FROM pg_stat_activity
WHERE datname IS NULL
  AND backend_type <> 'client backend'
GROUP BY backend_type
ORDER BY backend_type;
```

```text
         backend_type         | processes
------------------------------+-----------
 autovacuum launcher          |         1
 background writer            |         1
 checkpointer                 |         1
 io worker                    |         3
 logical replication launcher |         1
 walwriter                    |         1
(6 rows)
```

| Process | Job |
|---|---|
| Autovacuum launcher | Starts workers that clean up old row versions and refresh statistics |
| Background writer | Writes changed pages to disk steadily, so that backends rarely have to |
| Checkpointer | Periodically writes all changed pages, which limits how much log must be replayed after a crash |
| IO worker | Reads pages for other processes. New in version 18 |
| Logical replication launcher | Starts workers that copy changes from other servers |
| Walwriter | Writes the log to disk in the background |

Your list may differ slightly. An `autovacuum worker`, for example, appears for a moment while a table is being cleaned up, and the number of IO workers is a setting.

## Running a query many times

Parsing and planning are repeated every time a statement is sent. For a query that runs thousands of times with different values, a **prepared statement** saves some of that work:

```sql
PREPARE customers_in(text) AS
    SELECT first_name FROM customers WHERE city = $1 ORDER BY first_name;
EXECUTE customers_in('London');
EXECUTE customers_in('Tokyo');
```

```text
PREPARE
 first_name
------------
 Ben
 Grace
(2 rows)

 first_name
------------
 Hiro
(1 row)
```

`$1` is a parameter. The statement is parsed and analysed once, and each `EXECUTE` supplies a value. PostgreSQL makes a new plan for each value at first, and may switch to one reusable plan if that proves about as good.

Prepared statements have a second and more important benefit. The value is sent separately from the SQL text, so it can never be interpreted as SQL. That is the standard defence against **SQL injection** ([Module 23](../23-application-integration/01-parameterised-queries-and-sql-injection.md)). Most application drivers use this mechanism when you pass parameters.

A prepared statement belongs to one connection and disappears when it closes. PostgreSQL does not share plans between connections, unlike Oracle and SQL Server.

## Common misconceptions

| Misconception | Reality |
|---|---|
| "Clauses run in the order I write them" | The planner chooses the order of work. SQL fixes only what the result must be |
| "The second run is faster because the result was cached" | The *pages* were cached. PostgreSQL has no cache of query results |
| "A view makes a query faster" | An ordinary view is replaced by its definition. A *materialised* view does store its result ([Module 15](../15-views/03-materialised-views.md)) |
| "A full table scan is always bad" | For small tables, or when most rows are needed, it is the fastest option |
| "`EXPLAIN` shows how long a query takes" | It shows estimates in arbitrary units. `EXPLAIN ANALYZE` measures real time |

## Differences in other databases

- The stages are the same everywhere: every SQL database parses, plans and executes.
- **MySQL** and **SQL Server** serve each connection with a thread instead of a process, so connections cost less there.
- **SQL Server** and **Oracle** keep plans in a cache that all connections share. In PostgreSQL, each connection plans for itself.
- **SQLite** has no server at all. The library runs inside your program, and opens the database file directly.

## Interview questions

<details>
<summary><strong>1. What happens when you send a query to PostgreSQL?</strong></summary>

The backend process for your connection parses the text into a syntax tree, analyses it against the system catalogs to resolve names and types, and rewrites it to expand views. The planner then estimates the cost of alternative plans from statistics and chooses the cheapest. The executor runs that plan, reading pages through shared buffers, and returns rows to the client.

</details>

<details>
<summary><strong>2. What is the difference between a syntax error and a semantic error?</strong></summary>

A syntax error means the text is not valid SQL, and the parser rejects it without looking at any table. A semantic error means the SQL is well formed but refers to something that does not exist or combines types that do not fit, and it is found during analysis, using the catalogs.

</details>

<details>
<summary><strong>3. Why might the same query use a different plan next month?</strong></summary>

The planner decides from statistics. If a table has grown, its value distribution has changed, statistics have been refreshed, an index was added or a setting was altered, a different plan may now have the lowest estimated cost. The value being searched for also matters: a rare value may use an index where a common one uses a full scan.

</details>

<details>
<summary><strong>4. How can PostgreSQL confirm a commit before the table's data file is updated?</strong></summary>

Because of write-ahead logging. The change is recorded in the log, and the log is flushed to disk before `COMMIT` returns. The changed page can be written to the data file later. After a crash, the server replays the log to redo committed changes that had not reached the data files.

</details>

<details>
<summary><strong>5. Why are thousands of open connections a problem in PostgreSQL?</strong></summary>

Each connection has its own operating system process, with its own memory. Large numbers of them increase memory use, scheduling work and contention, even if many are idle. A connection pooler lets many application clients share a small number of database connections.

</details>

## Exercises

**1.** For each statement, predict which stage rejects it, then run it to check:

```text
(a) SELECT title books FROM;
(b) SELECT title FROM book;
(c) SELECT title FROM books ORDER BY rating;
(d) INSERT INTO categories (category_id, name) VALUES (1, 'Drama');
```

<details>
<summary>Show answer</summary>

(a) Parse: `FROM` has no table after it, so this is a syntax error. (b) Analyse: the grammar is fine, but there is no table named `book`. (c) Analyse: `books` has no `rating` column. (d) Execute: names and types are valid, but category 1 already exists, so the primary key is violated when the row is inserted.

</details>

**2.** Both of these divide by zero, but only one can be explained. Work out why.

```sql
EXPLAIN (COSTS OFF) SELECT price / stock FROM books;
```

```text
    QUERY PLAN
-------------------
 Seq Scan on books
(1 row)
```

```sql
EXPLAIN (COSTS OFF) SELECT 1 / 0;
```

```text
ERROR:  division by zero
```

<details>
<summary>Show answer</summary>

`EXPLAIN` runs every stage except execution. In the first query, the values of `stock` are unknown until rows are read, so planning succeeds. In the second, both numbers are constants. The planner calculates constant expressions in advance to save work, a step called *constant folding*, and so meets the error itself.

</details>

**3.** Run the query below. How does its plan differ from the one in this chapter, and why?

```sql
EXPLAIN (COSTS OFF)
SELECT order_id FROM orders WHERE status = 'shipped';
```

```text
              QUERY PLAN
--------------------------------------
 Seq Scan on orders
   Filter: (status = 'shipped'::text)
(2 rows)
```

<details>
<summary>Show answer</summary>

It has a single step: read `orders` from start to end and keep the matching rows. There is no join, because only one table is involved, and no sort, because no order was requested. Without `ORDER BY`, the rows may come back in any order.

</details>

## Summary

- A query is parsed, analysed, rewritten, planned and executed.
- Error messages tell you the stage: grammar, names and types, or the data.
- The planner chooses the cheapest plan it can find from statistics, so plans can change as data changes.
- `EXPLAIN` shows the plan. `EXPLAIN ANALYZE` runs the statement and shows what happened.
- Each connection has its own process, and all of them share cached pages.
- Changes are written to the log before the data files, which makes commits both fast and safe.

---

Previous: [psql and the Sample Database](04-psql-and-sample-database.md) | [Module 1 contents](README.md) | Next: [Relations, Tuples and Keys](../02-relational-model/01-relations-tuples-and-keys.md)
