# Query Rewriting

Previous: [Finding Slow Queries](01-finding-slow-queries.md) | [Module 21 contents](README.md) | Next: [Common Anti-Patterns](03-common-anti-patterns.md)

The planner finds a good way for the query that you wrote. But it does not know what you really wanted. Two queries with the same result can differ in time by a factor of a thousand, because one of them asks for unnecessary work. This chapter shows the most important conversions, with measurements, including those that brought nothing.

**You will learn to:**

- write conditions in such a way that an index can be used
- replace `OR` across tables with `UNION`
- avoid the trap of `ORDER BY` with `LIMIT`
- prove that a rewritten query returns the same result

All times are medians of several runs on my computer, with the million orders from `large.orders`, and suitable indexes where they are mentioned.

## Leave the column alone

If the column is inside a function or a calculation, an ordinary index on it cannot be used:

```sql
BEGIN;
CREATE INDEX od ON large.orders (ordered_at);
EXPLAIN (COSTS OFF) SELECT count(*) FROM large.orders WHERE date_trunc('month', ordered_at) = '2024-06-01';
EXPLAIN (COSTS OFF) SELECT count(*) FROM large.orders WHERE ordered_at >= '2024-06-01' AND ordered_at < '2024-07-01';
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                                                  QUERY PLAN
--------------------------------------------------------------------------------------------------------------
 Aggregate
   ->  Seq Scan on orders
         Filter: (date_trunc('month'::text, ordered_at) = '2024-06-01 00:00:00+00'::timestamp with time zone)
(3 rows)

                                                                           QUERY PLAN
----------------------------------------------------------------------------------------------------------------------------------------------------------------
 Aggregate
   ->  Index Only Scan using od on orders
         Index Cond: ((ordered_at >= '2024-06-01 00:00:00+00'::timestamp with time zone) AND (ordered_at < '2024-07-01 00:00:00+00'::timestamp with time zone))
(3 rows)

ROLLBACK
```

It took 89 ms with the function, and 1.1 ms with the range. A condition that can use an index is called *sargable* (from *search argument*). The rule: **the column stands alone on one side, and the calculation is on the other.**

| Not like this | But like this |
|---|---|
| `date_trunc('month', d) = '2024-06-01'` | `d >= '2024-06-01' AND d < '2024-07-01'` |
| `extract(year FROM d) = 2024` | `d >= '2024-01-01' AND d < '2025-01-01'` |
| `price * 1.2 > 100` | `price > 100 / 1.2` |
| `now() - d < interval '7 days'` | `d > now() - interval '7 days'` |
| `coalesce(status, 'new') = 'new'` | `status = 'new' OR status IS NULL` |
| `customer_id::text = '77'` | `customer_id = 77` |
| `lower(email) = 'a@b.com'` | An [expression index](../19-indexes/04-partial-and-expression-indexes.md#expression-indexes) |

## OR across two tables

```sql
BEGIN;
CREATE INDEX oc ON large.orders (customer_id);
CREATE INDEX ce ON large.customers (email);

EXPLAIN (COSTS OFF)
SELECT o.order_id, o.total
FROM large.orders AS o
JOIN large.customers AS c USING (customer_id)
WHERE o.order_id = 77 OR c.email = 'user500@example.com';

EXPLAIN (COSTS OFF)
SELECT o.order_id, o.total
FROM large.orders AS o
WHERE o.order_id = 77
UNION
SELECT o.order_id, o.total
FROM large.orders AS o
JOIN large.customers AS c USING (customer_id)
WHERE c.email = 'user500@example.com';
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
CREATE INDEX
                                  QUERY PLAN
-------------------------------------------------------------------------------
 Hash Join
   Hash Cond: (o.customer_id = c.customer_id)
   Join Filter: ((o.order_id = 77) OR (c.email = 'user500@example.com'::text))
   ->  Seq Scan on orders o
   ->  Hash
         ->  Seq Scan on customers c
(6 rows)

                                 QUERY PLAN
-----------------------------------------------------------------------------
 Unique
   ->  Sort
         Sort Key: o.order_id, o.total
         ->  Append
               ->  Index Scan using orders_pkey on orders o
                     Index Cond: (order_id = 77)
               ->  Nested Loop
                     ->  Index Scan using ce on customers c
                           Index Cond: (email = 'user500@example.com'::text)
                     ->  Bitmap Heap Scan on orders o_1
                           Recheck Cond: (customer_id = c.customer_id)
                           ->  Bitmap Index Scan on oc
                                 Index Cond: (customer_id = c.customer_id)
(13 rows)

ROLLBACK
```

162 ms before, 0.1 ms after. With `OR` across two tables, neither condition can be checked before the join, so all rows are joined. When divided, each part can use its own index.

`UNION` removes duplicates. This is needed here, as an order could satisfy both conditions. But make sure that the key is among the columns. Otherwise, two different orders with the same values would become one.

Within a *single* table, this is not necessary. PostgreSQL combines two indexes with a `BitmapOr`.

## Only ask whether something exists

| Task | Slow | Fast |
|---|---|---|
| Is there any delivered order? | `count(*) > 0`: 46 ms | `EXISTS`: 0.02 ms |
| Customers with an order over 150 | `JOIN` and `DISTINCT`: 172 ms | `EXISTS`: 102 ms |

`EXISTS` stops at the first match. In the second case, the join first produces a row for each matching order, and `DISTINCT` then removes the duplicates again. If you need a `DISTINCT` only because a join multiplied rows, a semi join is the right form.

For the same reason, write `UNION ALL` if there can be no duplicates, or if they do not matter. With 400,000 rows, `UNION` took 150 ms, and `UNION ALL` 18 ms.

## The LIMIT trap

"The first ten orders since November, sorted by number." There is an index on `ordered_at`:

```sql
BEGIN;
CREATE INDEX od ON large.orders (ordered_at);
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT order_id, total FROM large.orders
WHERE ordered_at >= '2025-11-01'
ORDER BY order_id
LIMIT 10;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                                     QUERY PLAN
------------------------------------------------------------------------------------
 Limit (actual rows=10.00 loops=1)
   ->  Index Scan using orders_pkey on orders (actual rows=10.00 loops=1)
         Filter: (ordered_at >= '2025-11-01 00:00:00+00'::timestamp with time zone)
         Rows Removed by Filter: 993599
         Index Searches: 1
(5 rows)

ROLLBACK
```

The planner did not use the index on the date, but went through the primary key. It discarded 993,599 rows before it found the first match:

![The planner assumes that the matching rows are spread evenly. In reality, they are all at the end.](images/limit-trap.svg)

*Figure 1. The calculation was right, but the assumption was wrong.*

The planner expected 6,286 matching rows in a million, evenly distributed. Ten of them would then be found after some 1,600 rows, which would be cheap. It does not know that the order numbers grow with the date.

This is one of the most frequent puzzles in practice. Typical signs: **with `LIMIT` it is slower than without**, or it is slow only for certain values. Ways out:

```sql
BEGIN;
CREATE INDEX od ON large.orders (ordered_at);
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT order_id, total FROM large.orders
WHERE ordered_at >= '2025-11-01'
ORDER BY ordered_at, order_id
LIMIT 10;

EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT order_id, total FROM large.orders
WHERE ordered_at >= '2025-11-01'
ORDER BY order_id + 0
LIMIT 10;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                                          QUERY PLAN
----------------------------------------------------------------------------------------------
 Limit (actual rows=10.00 loops=1)
   ->  Incremental Sort (actual rows=10.00 loops=1)
         Sort Key: ordered_at, order_id
         Presorted Key: ordered_at
         Full-sort Groups: 1  Sort Method: quicksort  Average Memory: 25kB  Peak Memory: 25kB
         ->  Index Scan using od on orders (actual rows=11.00 loops=1)
               Index Cond: (ordered_at >= '2025-11-01 00:00:00+00'::timestamp with time zone)
               Index Searches: 1
(8 rows)

                                          QUERY PLAN
----------------------------------------------------------------------------------------------
 Limit (actual rows=10.00 loops=1)
   ->  Sort (actual rows=10.00 loops=1)
         Sort Key: ((order_id + 0))
         Sort Method: top-N heapsort  Memory: 25kB
         ->  Index Scan using od on orders (actual rows=6401.00 loops=1)
               Index Cond: (ordered_at >= '2025-11-01 00:00:00+00'::timestamp with time zone)
               Index Searches: 1
(7 rows)

ROLLBACK
```

| Version | Time |
|---|---|
| `ORDER BY order_id` | 93 ms |
| `ORDER BY ordered_at, order_id` | 0.07 ms |
| `ORDER BY order_id + 0` | 1.1 ms |

The first solution is the best, if sorting by date is also correct in terms of content. The second is a trick: because of the calculation, the primary key can no longer deliver the order. Explain it in a comment, or someone will "tidy it up". If the filter is an equality (`status = 'pending'`), the clean solution is a composite index on the filter column and the sort column.

## First reduce, then join

"The ten customers with the highest turnover in June." The obvious query joins all orders of the month with the customers, and sorts at the end. But the name and email are only needed for ten rows:

```sql
BEGIN;
CREATE INDEX od ON large.orders (ordered_at);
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
                     ->  Index Scan using od on orders
                           Index Cond: ((ordered_at >= '2025-06-01 00:00:00+00'::timestamp with time zone) AND (ordered_at < '2025-07-01 00:00:00+00'::timestamp with time zone))
   ->  Index Scan using customers_pkey on customers c
         Index Cond: (customer_id = orders.customer_id)
(10 rows)

ROLLBACK
```

The customers table is now read only ten times by its primary key, and not completely.

This works because of the `LIMIT`. **"Aggregate first" is not a general rule.** I measured the total turnover per city for all orders in both ways:

| Version | Time |
|---|---|
| Join first, then group by city | 303 ms |
| Group by customer first, then join, then group by city | 582 ms |

Here, the "optimisation" made it almost twice as slow, because it has to form 100,000 groups in between, where otherwise ten are enough. Pre-aggregating is worthwhile if it greatly reduces the number of rows, or if it is necessary to avoid [multiplied rows](../07-joins/07-join-pitfalls-and-row-multiplication.md).

## Correlated subqueries

A number for each customer, in three ways, for all 100,000 customers:

| Version | With an index on `customer_id` |
|---|---|
| Subquery in the `SELECT` list | 112 ms |
| Grouped derived table and `LEFT JOIN` | 130 ms |
| `LEFT JOIN`, then `GROUP BY` | 301 ms |

Subqueries in the `SELECT` list have a bad reputation. With a suitable index, this one was the fastest. **Without the index**, however, each of the 100,000 executions would read the whole table. At some 30 ms each, this would take almost an hour. The grouped table does not need an index, and is therefore the more robust choice for reports. For a page with 20 customers, take the subquery.

## Optional filters

Search forms often lead to this pattern:

```sql
BEGIN;
CREATE INDEX oc ON large.orders (customer_id);
PREPARE search (int, text) AS
SELECT count(*) FROM large.orders
WHERE ($1 IS NULL OR customer_id = $1)
  AND ($2 IS NULL OR status = $2);
SET LOCAL plan_cache_mode = force_custom_plan;
EXPLAIN (COSTS OFF) EXECUTE search (77, NULL);
SET LOCAL plan_cache_mode = force_generic_plan;
EXPLAIN (COSTS OFF) EXECUTE search (77, NULL);
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
PREPARE
SET
                QUERY PLAN
------------------------------------------
 Aggregate
   ->  Index Only Scan using oc on orders
         Index Cond: (customer_id = 77)
(3 rows)

SET
                                         QUERY PLAN
--------------------------------------------------------------------------------------------
 Aggregate
   ->  Seq Scan on orders
         Filter: ((($1 IS NULL) OR (customer_id = $1)) AND (($2 IS NULL) OR (status = $2)))
(3 rows)

ROLLBACK
```

With a custom plan, the planner inserts the values, and `NULL IS NULL OR ...` disappears. A generic plan has to work for every combination, and reads everything: 0.04 ms and 37 ms. PostgreSQL compares the costs of both, and usually stays with the custom plan in a case as clear as this one. But this is not certain, and some drivers and settings enforce generic plans. A [case study](06-tuning-case-studies.md#case-6-the-list-that-is-sometimes-slow) shows a query in which the change really happens.

It is more reliable for the application to add only those conditions that are really set, with parameters for the values, and never with values inserted into the text ([Module 23](../23-application-integration/01-parameterised-queries-and-sql-injection.md#optional-filters)). Query builders do exactly this.

## Is the result the same?

A fast query with a wrong result is worthless. Compare both versions in both directions:

```sql
WITH old_version AS (
    SELECT DISTINCT c.customer_id, c.email
    FROM customers AS c JOIN orders AS o USING (customer_id)
), new_version AS (
    SELECT c.customer_id, c.email
    FROM customers AS c
    WHERE EXISTS (SELECT 1 FROM orders AS o WHERE o.customer_id = c.customer_id)
)
(SELECT 'only old' AS found, * FROM (SELECT * FROM old_version EXCEPT ALL SELECT * FROM new_version) AS a)
UNION ALL
(SELECT 'only new', * FROM (SELECT * FROM new_version EXCEPT ALL SELECT * FROM old_version) AS b);
```

```text
 found | customer_id | email
-------+-------------+-------
(0 rows)
```

No rows means: the same content, including the number of duplicates. The order is not checked. Pay special attention to `NULL`, duplicates, and customers without orders. These are the cases in which conversions go wrong.

## Differences in other databases

- The planners of **Oracle** and **SQL Server** carry out some of these conversions themselves, such as `OR` into `UNION ALL` or grouping before the join. The rules nevertheless help there too.
- **MySQL** has profited particularly from rewriting subqueries as joins in older versions. Since version 8.0, this is seldom necessary.
- The `LIMIT` trap exists in every system with a cost-based planner.

## Common mistakes

- **Rewriting without having looked at the plan.**
- **`UNION` without the key**, so that different rows are merged.
- **Replacing `UNION` with `UNION ALL`, although duplicates are possible.**
- **Applying rules from the internet without measuring.** In this chapter, aggregating before the join was slower, and so was replacing the subquery in the `SELECT` list with a join.
- **Leaving tricks such as `+ 0` without a comment.**

## Interview questions

<details>
<summary><strong>1. What does "sargable" mean?</strong></summary>

A condition is sargable if the database can use an index to search for it. For this, the column has to stand alone: `d >= '2024-01-01' AND d < '2025-01-01'`, and not `extract(year FROM d) = 2024`. In the second case, the function would have to be calculated for each row.

</details>

<details>
<summary><strong>2. A query becomes slower when you add <code>LIMIT 10</code>. How is this possible?</strong></summary>

With `LIMIT`, the planner prefers a plan that delivers the first rows quickly, for example an index in the sort order, and hopes to find ten matches soon. If the matching rows are at the end, almost the whole table is read. A composite index, a different sort order, or an expression that prevents the use of this index will help.

</details>

<details>
<summary><strong>3. How do you speed up <code>WHERE a.x = 1 OR b.y = 2</code> with a join of <code>a</code> and <code>b</code>?</strong></summary>

I divide it into two queries, each with one of the conditions, and combine them with `UNION`. Each part can then use an index before joining. The key has to be in the selected columns, so that only real duplicates are removed.

</details>

<details>
<summary><strong>4. How do you make sure that your rewritten query is correct?</strong></summary>

I compare both results with `EXCEPT ALL` in both directions, with realistic data, and check special cases: `NULL`, duplicates, empty groups and boundary values of ranges. I also compare the number of rows.

</details>

## Exercises

**1.** Make the conditions sargable: (a) `extract(year FROM joined_on) = 2023`, (b) `total / 100 > 5`, (c) `joined_on + 30 > current_date`.

<details>
<summary>Show answer</summary>

(a) `joined_on >= '2023-01-01' AND joined_on < '2024-01-01'`, (b) `total > 500`, (c) `joined_on > current_date - 30`.

</details>

**2.** Rewrite the query without `DISTINCT`, and check that the result is the same.

```text
SELECT DISTINCT b.title FROM books AS b JOIN reviews AS r USING (book_id) WHERE r.rating = 5;
```

<details>
<summary>Show answer</summary>

```sql
SELECT b.title
FROM books AS b
WHERE EXISTS (SELECT 1 FROM reviews AS r WHERE r.book_id = b.book_id AND r.rating = 5)
ORDER BY b.title;

SELECT DISTINCT b.title FROM books AS b JOIN reviews AS r USING (book_id) WHERE r.rating = 5 ORDER BY b.title;
```

```text
          title
-------------------------
 Bread and Salt
 Designing Small Systems
 Queries in Practice
 The Silent Harbour
(4 rows)

          title
-------------------------
 Bread and Salt
 Designing Small Systems
 Queries in Practice
 The Silent Harbour
(4 rows)
```

Strictly speaking, there is one difference: if two different books had the same title, `DISTINCT` would show it once, and `EXISTS` twice. The second is usually what is meant.

</details>

**3.** A colleague proposes always aggregating before joining. What do you answer?

<details>
<summary>Show answer</summary>

It depends on how much the aggregation reduces the rows, and what happens afterwards. With "top 10" and with multiplied rows, it is right. If it forms 100,000 groups that are then combined into ten, it is additional work. Measure both.

</details>

## Summary

- The column stands alone, and the calculation is on the other side.
- Divide `OR` across tables with `UNION`. Use `EXISTS` in place of `count(*) > 0` or `JOIN` with `DISTINCT`.
- `ORDER BY ... LIMIT` can lead to reading almost the whole table, if the matching rows are at the end.
- Reduce before joining when it really reduces much. Measure it.
- Compare old and new with `EXCEPT ALL` in both directions.

---

Previous: [Finding Slow Queries](01-finding-slow-queries.md) | [Module 21 contents](README.md) | Next: [Common Anti-Patterns](03-common-anti-patterns.md)
