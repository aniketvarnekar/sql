# Tuning Case Studies

Previous: [Table Partitioning](05-table-partitioning.md) | [Module 21 contents](README.md) | Next: [ACID Properties](../22-transactions-and-concurrency/01-acid-properties.md)

This chapter puts together everything from the last three modules. Six slow queries, as they occur in practice, are examined and improved. Before you read the solution, look at the plan and form your own opinion: where does the time go, and what would you change?

**You will learn to:**

- go from the symptom to the cause, using the plan
- choose between an index, a rewritten query and preparation
- recognise when an improvement is sufficient

All cases use the [large practice tables](../database/README.md). The changes are made in a transaction, and undone at the end. Times are from my computer, with most pages in memory.

| Case | Symptom | Before | After |
|---|---|---|---|
| 1 | A customer's order list | 58 ms | 0.1 ms |
| 2 | Next orders to be processed | 37 ms | 0.3 ms |
| 3 | First orders since a date | 93 ms | 0.07 ms |
| 4 | Best customers of a month | 310 ms | 55 ms |
| 5 | Dashboard | 150 ms | 67 ms, then below 1 ms |
| 6 | List by status, sometimes slow | 75 ms | 0.01 ms |

## Case 1: a customer's order list

> "The page My Orders is sluggish. It is our most visited page."

```sql
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT order_id, ordered_at, status, total
FROM large.orders
WHERE customer_id = 77
ORDER BY ordered_at DESC
LIMIT 20;
```

```text
                         QUERY PLAN
------------------------------------------------------------
 Limit (actual rows=10.00 loops=1)
   ->  Sort (actual rows=10.00 loops=1)
         Sort Key: ordered_at DESC
         Sort Method: quicksort  Memory: 25kB
         ->  Seq Scan on orders (actual rows=10.00 loops=1)
               Filter: (customer_id = 77)
               Rows Removed by Filter: 999990
(7 rows)
```

**Diagnosis.** 999,990 rows are read and discarded, to find ten. An index on the customer is missing.

**Solution.** An index on filter and order. Equality comes first, then the sort column:

```sql
BEGIN;
CREATE INDEX orders_customer_date ON large.orders (customer_id, ordered_at DESC);
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT order_id, ordered_at, status, total
FROM large.orders
WHERE customer_id = 77
ORDER BY ordered_at DESC
LIMIT 20;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                                       QUERY PLAN
-----------------------------------------------------------------------------------------
 Limit (actual rows=10.00 loops=1)
   ->  Sort (actual rows=10.00 loops=1)
         Sort Key: ordered_at DESC
         Sort Method: quicksort  Memory: 25kB
         ->  Bitmap Heap Scan on orders (actual rows=10.00 loops=1)
               Recheck Cond: (customer_id = 77)
               Heap Blocks: exact=10
               ->  Bitmap Index Scan on orders_customer_date (actual rows=10.00 loops=1)
                     Index Cond: (customer_id = 77)
                     Index Searches: 1
(10 rows)

ROLLBACK
```

**Result.** From 58 ms to 0.1 ms, and from 8,334 pages to 13. Surprisingly, the planner still sorts. With only ten rows, collecting them with a bitmap and sorting them costs less, by its estimate, than fetching them in index order. For a customer with thousands of orders, it would use the order of the index, and stop after 20.

**Lesson.** 58 ms do not sound bad. But on the most visited page, with 100 simultaneous users, two processor cores can only handle about 35 such queries per second.

## Case 2: the next orders to be processed

> "A background process fetches the 50 oldest open orders every second. The server is constantly busy."

```sql
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT order_id
FROM large.orders
WHERE status = 'pending'
ORDER BY ordered_at
LIMIT 50;
```

```text
                          QUERY PLAN
---------------------------------------------------------------
 Limit (actual rows=50.00 loops=1)
   ->  Sort (actual rows=50.00 loops=1)
         Sort Key: ordered_at
         Sort Method: top-N heapsort  Memory: 26kB
         ->  Seq Scan on orders (actual rows=10000.00 loops=1)
               Filter: (status = 'pending'::text)
               Rows Removed by Filter: 990000
(7 rows)
```

**Diagnosis.** Only 1% of the orders are open. All are read, 10,000 are sorted, and 50 are needed.

**Solution.** A partial index that contains only the open orders, in the desired order:

```sql
BEGIN;
CREATE INDEX orders_pending ON large.orders (ordered_at) WHERE status = 'pending';
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT order_id
FROM large.orders
WHERE status = 'pending'
ORDER BY ordered_at
LIMIT 50;
SELECT pg_size_pretty(pg_relation_size('large.orders_pending')) AS index_size;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                                 QUERY PLAN
-----------------------------------------------------------------------------
 Limit (actual rows=50.00 loops=1)
   ->  Index Scan using orders_pending on orders (actual rows=50.00 loops=1)
         Index Searches: 1
(3 rows)

 index_size
------------
 240 kB
(1 row)

ROLLBACK
```

**Result.** From 37 ms to 0.3 ms, with an index that is less than 1% of the table in size. When an order is completed, it disappears from the index.

**Lesson.** For queues, a partial index is nearly always right. How several processes share the work is covered in [Module 22](../22-transactions-and-concurrency/08-job-queues-and-advisory-locks.md#skip-locked).

## Case 3: the first orders since a date

> "The export of new orders has an index on the date, but does not use it. Without `LIMIT`, it is faster!"

This is the [LIMIT trap](02-query-rewriting.md#the-limit-trap). The planner goes through the primary key, because it expects matches everywhere, and reads 993,599 rows in vain.

**Solution.** Sort by the column that is filtered:

```text
ORDER BY order_id               -- 93 ms
ORDER BY ordered_at, order_id   -- 0.07 ms
```

**Lesson.** "Slower with `LIMIT`" is a clear signal. Look for an index scan that serves the sort order, with a large number of `Rows Removed by Filter`.

## Case 4: the best customers of a month

> "The report takes a third of a second, and longer every month."

```sql
EXPLAIN (COSTS OFF)
SELECT c.customer_id, c.email, sum(o.total) AS turnover
FROM large.customers AS c
JOIN large.orders AS o USING (customer_id)
WHERE to_char(o.ordered_at, 'YYYY-MM') = '2025-06'
GROUP BY c.customer_id
ORDER BY turnover DESC
LIMIT 10;
```

```text
                                         QUERY PLAN
--------------------------------------------------------------------------------------------
 Limit
   ->  Sort
         Sort Key: (sum(o.total)) DESC
         ->  HashAggregate
               Group Key: c.customer_id
               ->  Hash Join
                     Hash Cond: (o.customer_id = c.customer_id)
                     ->  Seq Scan on orders o
                           Filter: (to_char(ordered_at, 'YYYY-MM'::text) = '2025-06'::text)
                     ->  Hash
                           ->  Seq Scan on customers c
(11 rows)
```

**Diagnosis.** Two problems. `to_char` on the column makes an index useless, so every order is read. And all 100,000 customers are read and joined, although ten are shown.

**Solution.** A range in place of the function, an index on the date, and joining only at the end:

```sql
BEGIN;
CREATE INDEX orders_date ON large.orders (ordered_at);
EXPLAIN (COSTS OFF)
SELECT c.customer_id, c.email, top.turnover
FROM (
    SELECT customer_id, sum(total) AS turnover
    FROM large.orders
    WHERE ordered_at >= '2025-06-01' AND ordered_at < '2025-07-01'
    GROUP BY customer_id
    ORDER BY turnover DESC
    LIMIT 10
) AS top
JOIN large.customers AS c USING (customer_id)
ORDER BY top.turnover DESC;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                                                                                    QUERY PLAN
----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------
 Nested Loop
   ->  Limit
         ->  Sort
               Sort Key: (sum(orders.total)) DESC
               ->  HashAggregate
                     Group Key: orders.customer_id
                     ->  Index Scan using orders_date on orders
                           Index Cond: ((ordered_at >= '2025-06-01 00:00:00+00'::timestamp with time zone) AND (ordered_at < '2025-07-01 00:00:00+00'::timestamp with time zone))
   ->  Index Scan using customers_pkey on customers c
         Index Cond: (customer_id = orders.customer_id)
(10 rows)

ROLLBACK
```

**Result.** From 310 ms to 55 ms. What remains is adding up the 28,800 orders of the month. This work is really necessary.

**Lesson.** More important than the factor: the time now depends on the size of *one month*, and no longer on the whole table. It will not get slower in the coming years. If it has to be faster still, prepare the sums per customer and month.

## Case 5: the dashboard

> "The start page shows four numbers, and sends four queries."

**Diagnosis.** Each query reads the entire table. No index is of much use for counting 945,000 delivered orders.

**Solution, step 1.** [One query with `FILTER`](04-counting-and-reporting-queries.md#several-figures-in-one-pass): from 150 ms to 67 ms.

**Step 2.** Does the number of delivered orders have to be exact to the second? No. Then a materialised view, refreshed every five minutes, reduces the time to well below 1 ms. The number of *open* orders should be up to date, and comes live from the small partial index of case 2:

```sql
BEGIN;
CREATE INDEX orders_pending ON large.orders (ordered_at) WHERE status = 'pending';
CREATE MATERIALIZED VIEW order_counts AS
SELECT status, count(*) AS orders FROM large.orders GROUP BY status;

SELECT status, orders FROM order_counts WHERE status <> 'pending'
UNION ALL
SELECT 'pending', count(*) FROM large.orders WHERE status = 'pending'
ORDER BY orders DESC;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
SELECT 4
  status   | orders
-----------+--------
 delivered | 945000
 cancelled |  25000
 shipped   |  20000
 pending   |  10000
(4 rows)

ROLLBACK
```

**Lesson.** First ask how up to date each number has to be. This is a question for the department, and not for the database.

## Case 6: the list that is sometimes slow

> "The list by status is fast. After a while, it becomes slow for some values. A restart of the application helps."

There are indexes on the date and on the status. The application uses a prepared statement. `returned` is a status that no order has at the moment:

```sql
BEGIN;
CREATE INDEX orders_date ON large.orders (ordered_at);
CREATE INDEX orders_status ON large.orders (status);
PREPARE by_status (text) AS
SELECT order_id, ordered_at FROM large.orders
WHERE status = $1 ORDER BY ordered_at DESC LIMIT 20;

EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF) EXECUTE by_status ('returned');

-- Four calls with a frequent value. Their results are not displayed.
EXECUTE by_status ('delivered') \g /dev/null
EXECUTE by_status ('delivered') \g /dev/null
EXECUTE by_status ('delivered') \g /dev/null
EXECUTE by_status ('delivered') \g /dev/null

EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF) EXECUTE by_status ('returned');
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
CREATE INDEX
PREPARE
                                   QUERY PLAN
---------------------------------------------------------------------------------
 Limit (actual rows=0.00 loops=1)
   ->  Sort (actual rows=0.00 loops=1)
         Sort Key: ordered_at DESC
         Sort Method: quicksort  Memory: 25kB
         ->  Index Scan using orders_status on orders (actual rows=0.00 loops=1)
               Index Cond: (status = 'returned'::text)
               Index Searches: 1
(7 rows)

                                    QUERY PLAN
----------------------------------------------------------------------------------
 Limit (actual rows=0.00 loops=1)
   ->  Index Scan Backward using orders_date on orders (actual rows=0.00 loops=1)
         Filter: (status = $1)
         Rows Removed by Filter: 1000000
         Index Searches: 1
(5 rows)

ROLLBACK
```

**Diagnosis.** The same call with the same value has two different plans. "After a while" and "a restart helps" point to this. The first five executions are planned with their values. After that, PostgreSQL chose a [generic plan](../20-query-planner/01-how-the-planner-works.md#custom-and-generic-plans), recognisable by `$1`. It assumes that each status makes up a quarter of the orders, and that 20 of them are found quickly by going backwards through the dates. For `returned`, it reads all million rows in vain: 75 ms in place of 0.01 ms.

**Solution.** An index that suits *every* value: `(status, ordered_at DESC)`. The generic plan then uses it too, and takes 0.01 ms. If this is not possible, `plan_cache_mode = force_custom_plan` for this role helps.

**Lesson.** "Sometimes slow" has other causes than "always slow": different values, plans that change, locks, a cold cache. Compare the plan of a slow execution with that of a fast one. `auto_explain` writes them to the log.

## The common thread

```mermaid
flowchart LR
    A["Symptom"] --> B["Plan with<br/>real values"]
    B --> C["Where is work done<br/>that nobody needs?"]
    C --> D["Avoid it: index,<br/>rewrite, prepare"]
    D --> E["Measure:<br/>pages and time"]
```

In all six cases, the solution was not "more performance", but **less work**. This is why the number of pages is such a good measure. It shows the work, regardless of the cache and the computer.

And when do you stop? When the goal has been reached. From 0.3 to 0.1 ms, nobody notices a difference, but every additional index has to be maintained for ever.

## Differences in other databases

The cases are not specific to PostgreSQL. In MySQL, SQL Server or Oracle, you would proceed in the same way, with that system's tools. The differences are in the details: MySQL has no partial indexes, SQL Server has similar problems with stored plans (*parameter sniffing*), and Oracle and SQL Server solve case 4 partly by themselves.

## Common mistakes

- **Starting with a solution** ("we need a cache"), and not with the plan.
- **Checking the improvement only with one value.**
- **Forgetting the effect on writes** with each new index.
- **Not writing down why** an index exists. `COMMENT ON INDEX` is made for this.
- **Improving further after the goal has been reached.**

## Interview questions

<details>
<summary><strong>1. Describe how you improved a slow query.</strong></summary>

A good answer has a structure: how the problem was noticed and measured, what the plan showed, what the cause was, which alternatives there were, what was changed, and what it brought, with numbers. Case 4 is a good example: from 310 to 55 ms, and above all, the time no longer grows with the table.

</details>

<details>
<summary><strong>2. A query takes 50 ms. Is this slow?</strong></summary>

It depends. For a monthly report, it is excellent. For a query that runs 200 times per second, it is a disaster, as it would keep ten processor cores busy. I look at the frequency, the goal, and the amount of work in relation to the result.

</details>

<details>
<summary><strong>3. The query is optimal, and still too slow. What then?</strong></summary>

If the work is really necessary, I do it in advance (a summary, a materialised view), less often (a cache), elsewhere (a replica, a data warehouse), or with more resources (parallel processes, memory). Or I question the requirement.

</details>

<details>
<summary><strong>4. Why should you look at the number of pages, and not only at the time?</strong></summary>

The time fluctuates with the cache, the load and the computer. The pages show how much work the query causes, and are nearly constant. A query that reads 8,000 pages from memory looks fast in a test, and becomes slow when the cache is cold or many users arrive.

</details>

## Exercises

**1.** Which index do you suggest, and why?

```text
SELECT order_id, total
FROM large.orders
WHERE customer_id = $1 AND status = 'cancelled'
ORDER BY ordered_at DESC
LIMIT 5;
```

<details>
<summary>Show answer</summary>

`(customer_id, ordered_at DESC)` is probably already there because of case 1, and is enough: a customer has few orders, and the status is checked in passing. Only with customers who have very many orders and few cancellations is a partial index `(customer_id, ordered_at DESC) WHERE status = 'cancelled'` worthwhile.

</details>

**2.** Examine this query with `EXPLAIN`, and improve it. It should return the orders of 1 June 2025 with a total over 199.

```text
SELECT order_id, total FROM large.orders WHERE ordered_at::date = '2025-06-01' AND total > 199;
```

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE INDEX orders_date ON large.orders (ordered_at);
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT order_id, total FROM large.orders
WHERE ordered_at::date = '2025-06-01' AND total > 199;

EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT order_id, total FROM large.orders
WHERE ordered_at >= '2025-06-01' AND ordered_at < '2025-06-02' AND total > 199;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                                     QUERY PLAN
------------------------------------------------------------------------------------
 Seq Scan on orders (actual rows=4.00 loops=1)
   Filter: ((total > '199'::numeric) AND ((ordered_at)::date = '2025-06-01'::date))
   Rows Removed by Filter: 999996
(3 rows)

                                                                        QUERY PLAN
----------------------------------------------------------------------------------------------------------------------------------------------------------
 Index Scan using orders_date on orders (actual rows=4.00 loops=1)
   Index Cond: ((ordered_at >= '2025-06-01 00:00:00+00'::timestamp with time zone) AND (ordered_at < '2025-06-02 00:00:00+00'::timestamp with time zone))
   Filter: (total > '199'::numeric)
   Rows Removed by Filter: 956
   Index Searches: 1
(5 rows)

ROLLBACK
```

With the range, only the 960 orders of this day are read. An index on `(ordered_at, total)` would save little more.

</details>

**3.** After your new index, the reading query is 100 times faster, but the nightly import takes twice as long. What do you do?

<details>
<summary>Show answer</summary>

Weigh up both. Does the import have to be fast at night? Often this does not matter. Otherwise: check whether another index has become redundant, make the index smaller (partial, fewer columns), or, with a complete reload, create the indexes only after loading.

</details>

## Summary

- Begin with the plan, and ask which work is done in vain.
- A suitable index solved most of the cases, and a rewritten query the rest.
- Good solutions make the time independent of the growth of the table.
- "Sometimes slow" is a problem of its own: values, plans, locks, cache.
- Stop when the goal has been reached.

---

Previous: [Table Partitioning](05-table-partitioning.md) | [Module 21 contents](README.md) | Next: [ACID Properties](../22-transactions-and-concurrency/01-acid-properties.md)
