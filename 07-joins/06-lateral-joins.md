# Lateral Joins

Previous: [Semi and Anti Joins](05-semi-and-anti-joins.md) | [Module 7 contents](README.md) | Next: [Join Pitfalls and Row Multiplication](07-join-pitfalls-and-row-multiplication.md)

Normally, a subquery in `FROM` stands alone. It cannot see the other tables in the query. The keyword `LATERAL` removes that limit: the subquery may use columns of the tables before it, and is evaluated for each of their rows. If you think in loops, this is the "for each" of SQL.

**You will learn to:**

- fetch the latest or best few related rows for each row
- call a function that returns rows, once per row
- name a calculation and reuse it
- judge when a lateral join is faster than the alternatives

## For each row, run this

Show the two latest orders of each customer. In a program you would loop over the customers and run a small query for each. A lateral join does the same in one statement:

```sql
SELECT c.first_name, latest.order_id, latest.ordered_at::date AS day
FROM customers AS c
CROSS JOIN LATERAL (
    SELECT o.order_id, o.ordered_at
    FROM orders AS o
    WHERE o.customer_id = c.customer_id
    ORDER BY o.ordered_at DESC
    LIMIT 2
) AS latest
WHERE c.customer_id IN (1, 2, 9)
ORDER BY c.customer_id, latest.ordered_at DESC;
```

```text
 first_name | order_id |    day
------------+----------+------------
 Asha       |       11 | 2025-07-04
 Asha       |        3 | 2025-03-20
 Ben        |        6 | 2025-05-06
 Ben        |        2 | 2025-03-05
(4 rows)
```

![For Asha, Ben and Isabel, the subquery runs once with their id. Isabel has no orders and yields no rows.](images/lateral-join.svg)

*Figure 1. The subquery runs once for each customer.*

The subquery uses `c.customer_id`, which comes from the table to its left. Without `LATERAL`, this fails:

```sql
SELECT c.first_name, latest.order_id
FROM customers AS c
CROSS JOIN (
    SELECT o.order_id FROM orders AS o WHERE o.customer_id = c.customer_id LIMIT 2
) AS latest;
```

```text
ERROR:  invalid reference to FROM-clause entry for table "c"
LINE 4: ...o.order_id FROM orders AS o WHERE o.customer_id = c.customer...
                                                             ^
DETAIL:  There is an entry for table "c", but it cannot be referenced from this part of the query.
HINT:  To reference that table, you must mark this subquery with LATERAL.
```

The hint in the error message tells you what is missing.

### Keeping rows without a match

Isabel has no orders, so Isabel is missing from the result of the first query. The connection to the customer is *inside* the subquery, so there is nothing left to write after `ON`. Use `LEFT JOIN LATERAL ... ON true`:

```sql
\pset null '(null)'
SELECT c.first_name, latest.order_id, latest.status
FROM customers AS c
LEFT JOIN LATERAL (
    SELECT o.order_id, o.status
    FROM orders AS o
    WHERE o.customer_id = c.customer_id
    ORDER BY o.ordered_at DESC
    LIMIT 1
) AS latest ON true
WHERE c.customer_id IN (1, 2, 9)
ORDER BY c.customer_id;
```

```text
Null display is "(null)".
 first_name | order_id |  status
------------+----------+-----------
 Asha       |       11 | shipped
 Ben        |        6 | delivered
 Isabel     |   (null) | (null)
(3 rows)
```

## Compared with a scalar subquery

A subquery in the `SELECT` list also runs for each row, but may return only *one value*. If you need three columns of the latest order, you would have to write three nearly identical subqueries. A lateral join returns any number of columns, and any number of rows.

It is also a good way to attach several aggregates of a related table without multiplying rows:

```sql
SELECT b.title, r.reviews, r.average, s.copies
FROM books AS b
CROSS JOIN LATERAL (
    SELECT count(*) AS reviews, round(avg(rating), 2) AS average
    FROM reviews
    WHERE reviews.book_id = b.book_id
) AS r
CROSS JOIN LATERAL (
    SELECT coalesce(sum(quantity), 0) AS copies
    FROM order_items
    WHERE order_items.book_id = b.book_id
) AS s
WHERE b.book_id IN (1, 2, 12)
ORDER BY b.book_id;
```

```text
        title        | reviews | average | copies
---------------------+---------+---------+--------
 The Silent Harbour  |       2 |    4.00 |      2
 Queries in Practice |       3 |    4.33 |      5
 The Quiet Algorithm |       0 |         |      0
(3 rows)
```

Each subquery is an aggregate without `GROUP BY`, so it always returns exactly one row, even for a book with no reviews. `CROSS JOIN` therefore loses nothing.

## Functions that return rows

Functions such as `unnest`, `generate_series` and `jsonb_array_elements` often need a value from another table. They may use columns from the left even without writing `LATERAL`, which is implied for functions:

```sql
SELECT b.title, word, position
FROM books AS b
CROSS JOIN string_to_table(b.title, ' ') WITH ORDINALITY AS t (word, position)
WHERE b.book_id IN (6, 7)
ORDER BY b.book_id, position;
```

```text
      title      |  word  | position
-----------------+--------+----------
 Bread and Salt  | Bread  |        1
 Bread and Salt  | and    |        2
 Bread and Salt  | Salt   |        3
 Rivers of Lagos | Rivers |        1
 Rivers of Lagos | of     |        2
 Rivers of Lagos | Lagos  |        3
(6 rows)
```

`WITH ORDINALITY` adds the position of each element, as in [Arrays and Composite Types](../03-data-types/06-arrays-and-composite-types.md#between-arrays-and-rows). You will use such functions constantly with arrays and JSON ([Module 17](../17-json-and-text-search/01-querying-jsonb.md#expanding-documents-into-rows)).

## Naming a calculation

The aliases of a `SELECT` list cannot be used in `WHERE`, or in the same list ([Logical Execution Order](../04-query-fundamentals/07-logical-execution-order.md)). A lateral subquery without a table gives a calculation a name that is available everywhere:

```sql
SELECT b.title, v.stock_value, round(v.stock_value * 0.2, 2) AS tax
FROM books AS b
CROSS JOIN LATERAL (SELECT b.price * b.stock AS stock_value) AS v
WHERE v.stock_value > 700
ORDER BY v.stock_value DESC;
```

```text
          title          | stock_value |  tax
-------------------------+-------------+--------
 The Quiet Algorithm     |     1450.00 | 290.00
 Queries in Practice     |      862.50 | 172.50
 Designing Small Systems |      756.00 | 151.20
(3 rows)
```

Several can be chained, each using the names defined before it. For long formulas this is easier to follow than nested subqueries. PostgreSQL merges such a subquery into the main query while planning, so it does not add a step to the plan.

## Performance

A lateral join with `LIMIT` is carried out as a loop: for each row on the left, run the subquery. That makes the performance easy to reason about:

| Situation | Best approach |
|---|---|
| Few rows on the left, and an index for the subquery | Lateral join. Each step reads a handful of index entries |
| Many rows on the left, or no suitable index | A window function, which reads the table once ([Module 9](../09-window-functions/02-ranking-functions.md#the-first-few-of-each-group)) |

To see the difference, take 100 customers with 1,000 orders each, and ask for the latest order of three of them:

```sql
BEGIN;
CREATE TEMP TABLE c AS SELECT n AS id FROM generate_series(1, 100) AS n;
CREATE TEMP TABLE o AS
    SELECT n AS order_id, 1 + n % 100 AS customer_id, n AS placed
    FROM generate_series(1, 100000) AS n;
CREATE INDEX ON o (customer_id, placed);
ANALYZE c;
ANALYZE o;
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, BUFFERS OFF, SUMMARY OFF)
SELECT c.id, l.order_id
FROM c
CROSS JOIN LATERAL (
    SELECT order_id FROM o
    WHERE o.customer_id = c.id
    ORDER BY placed DESC
    LIMIT 1
) AS l
WHERE c.id <= 3;
ROLLBACK;
```

```text
BEGIN
SELECT 100
SELECT 100000
CREATE INDEX
ANALYZE
ANALYZE
                                           QUERY PLAN
------------------------------------------------------------------------------------------------
 Nested Loop (actual rows=3.00 loops=1)
   ->  Seq Scan on c (actual rows=3.00 loops=1)
         Filter: (id <= 3)
         Rows Removed by Filter: 97
   ->  Limit (actual rows=1.00 loops=3)
         ->  Index Scan Backward using o_customer_id_placed_idx on o (actual rows=1.00 loops=3)
               Index Cond: (customer_id = c.id)
               Index Searches: 3
(8 rows)

ROLLBACK
```

`loops=3` shows the loop, and each round read a single row from the index. The other 99,997 orders were never touched. The index on `(customer_id, placed)` makes this possible. Without it, every round would read the whole table.

## Differences in other databases

- **SQL Server** and **Oracle** write `CROSS APPLY` for `CROSS JOIN LATERAL`, and `OUTER APPLY` for `LEFT JOIN LATERAL ... ON true`. Oracle also supports `LATERAL`.
- **MySQL** has supported `LATERAL` since version 8.0.14.
- **SQLite** does not support it for subqueries.

## Common mistakes

- **Losing rows with `CROSS JOIN LATERAL`** when the subquery returns nothing. Use `LEFT JOIN LATERAL ... ON true`.
- **Forgetting `ORDER BY` in a subquery with `LIMIT`.** The rows are then arbitrary.
- **Using a lateral join for every row of a large table without an index.**
- **Using it where an ordinary join would do.** If there is no `LIMIT`, aggregate or function, you probably do not need it.

## Interview questions

<details>
<summary><strong>1. What does <code>LATERAL</code> do?</strong></summary>

It allows a subquery in `FROM` to refer to columns of the tables that come before it. Logically, the subquery is evaluated once for each of their rows, and the results are joined to that row. Without it, a subquery in `FROM` cannot see the other tables.

</details>

<details>
<summary><strong>2. How would you get the three most recent orders of each customer?</strong></summary>

Either with a lateral subquery that has `ORDER BY ordered_at DESC LIMIT 3`, or with `row_number() OVER (PARTITION BY customer_id ORDER BY ordered_at DESC)` and a filter on the number. The lateral form is excellent for few customers and an index on `(customer_id, ordered_at)`. The window function is better when most of the table is needed.

</details>

<details>
<summary><strong>3. When would you use a lateral join instead of a correlated subquery in the <code>SELECT</code> list?</strong></summary>

When more than one column or more than one row is needed from the subquery, or when its result is to be used in `WHERE`, `ORDER BY` or further joins. A subquery in the `SELECT` list can return a single value only.

</details>

<details>
<summary><strong>4. Why is <code>ON true</code> needed in <code>LEFT JOIN LATERAL ... ON true</code>?</strong></summary>

The syntax of a left join requires a condition, but the relationship is already expressed inside the subquery. `ON true` accepts every row that the subquery returns, and the left join keeps the outer row when it returns none.

</details>

## Exercises

**1.** For each main category (without a parent), show the most expensive book among its direct sub-categories.

<details>
<summary>Show answer</summary>

```sql
SELECT m.name AS main_category, top.title, top.price
FROM categories AS m
LEFT JOIN LATERAL (
    SELECT b.title, b.price
    FROM categories AS s
    JOIN books AS b ON b.category_id = s.category_id
    WHERE s.parent_id = m.category_id
    ORDER BY b.price DESC, b.book_id
    LIMIT 1
) AS top ON true
WHERE m.parent_id IS NULL
ORDER BY m.name;
```

```text
 main_category |         title         | price
---------------+-----------------------+-------
 Fiction       | The Last Cartographer | 14.50
 Non-fiction   | The Quiet Algorithm   | 29.00
(2 rows)
```

Books on databases and software design are more expensive, but they sit one level deeper, below Technology.

</details>

**2.** For books 1 to 3, show the latest review with its rating and the reviewer's first name.

<details>
<summary>Show answer</summary>

```sql
SELECT b.title, r.rating, r.first_name, r.created_on
FROM books AS b
LEFT JOIN LATERAL (
    SELECT rv.rating, rv.created_on, c.first_name
    FROM reviews AS rv
    JOIN customers AS c ON c.customer_id = rv.customer_id
    WHERE rv.book_id = b.book_id
    ORDER BY rv.created_on DESC, rv.review_id DESC
    LIMIT 1
) AS r ON true
WHERE b.book_id <= 3
ORDER BY b.book_id;
```

```text
        title        | rating | first_name | created_on
---------------------+--------+------------+------------
 The Silent Harbour  |      3 | Elena      | 2025-06-12
 Queries in Practice |      4 | Grace      | 2025-07-08
 A Winter in Kyoto   |      2 | Hiro       | 2025-07-28
(3 rows)
```

The subquery can contain joins of its own.

</details>

**3.** Suppose payment for an order is due 30 days after it is placed, with a reminder 7 days before that. Show both dates for orders 1 and 2, writing the 30 days only once.

<details>
<summary>Show answer</summary>

```sql
SELECT o.order_id, d.due_on, d.due_on - 7 AS remind_on
FROM orders AS o
CROSS JOIN LATERAL (
    SELECT (o.ordered_at AT TIME ZONE 'UTC')::date + 30 AS due_on
) AS d
WHERE o.order_id <= 2
ORDER BY o.order_id;
```

```text
 order_id |   due_on   | remind_on
----------+------------+------------
        1 | 2025-04-01 | 2025-03-25
        2 | 2025-04-04 | 2025-03-28
(2 rows)
```

</details>

## Summary

- `LATERAL` lets a subquery in `FROM` use the tables before it, once per row.
- It is ideal for "the latest *n* of each", and for several values from a related table.
- Use `LEFT JOIN LATERAL ... ON true` to keep rows without a match.
- For functions such as `unnest`, `LATERAL` is implied.
- With a suitable index and few outer rows it is very fast. Otherwise, prefer a window function.

---

Previous: [Semi and Anti Joins](05-semi-and-anti-joins.md) | [Module 7 contents](README.md) | Next: [Join Pitfalls and Row Multiplication](07-join-pitfalls-and-row-multiplication.md)
