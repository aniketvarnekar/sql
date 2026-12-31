# Top N per Group

Previous: [Distribution Functions](../09-window-functions/06-distribution-functions.md) | [Module 10 contents](README.md) | Next: [Finding and Removing Duplicates](02-finding-and-removing-duplicates.md)

The latest order of each customer. The three best-selling books in each category. The current price of each product. Few problems appear as often as this one, and few have as many solutions. You have met most of them already. This chapter puts them side by side, with measurements, so that you can choose.

**You will learn to:**

- write four solutions, and know what each is good at
- treat ties and empty groups deliberately
- choose by the number of groups and the available index

## Four solutions

The task is to find the latest order for each of the customers 1 to 4.

### 1. Window function

```sql
SELECT customer_id, order_id, day
FROM (
    SELECT customer_id, order_id, ordered_at::date AS day,
           row_number() OVER (PARTITION BY customer_id ORDER BY ordered_at DESC, order_id DESC) AS n
    FROM orders
    WHERE customer_id <= 4
) AS o
WHERE n = 1
ORDER BY customer_id;
```

```text
 customer_id | order_id |    day
-------------+----------+------------
           1 |       11 | 2025-07-04
           2 |        6 | 2025-05-06
           3 |        4 | 2025-04-03
           4 |       14 | 2025-07-22
(4 rows)
```

It works in every database, and for any number of rows per group: `n <= 3` gives the latest three. This is the version to remember if you remember only one.

### 2. DISTINCT ON

```sql
SELECT DISTINCT ON (customer_id)
       customer_id, order_id, ordered_at::date AS day
FROM orders
WHERE customer_id <= 4
ORDER BY customer_id, ordered_at DESC, order_id DESC;
```

```text
 customer_id | order_id |    day
-------------+----------+------------
           1 |       11 | 2025-07-04
           2 |        6 | 2025-05-06
           3 |        4 | 2025-04-03
           4 |       14 | 2025-07-22
(4 rows)
```

It is the shortest version, but works in few databases other than PostgreSQL, and only for exactly one row per group. The `ORDER BY` must begin with the columns in `DISTINCT ON`. To sort the result differently, wrap the query in a subquery.

### 3. Lateral join

```sql
SELECT c.customer_id, latest.order_id, latest.day
FROM customers AS c
CROSS JOIN LATERAL (
    SELECT o.order_id, o.ordered_at::date AS day
    FROM orders AS o
    WHERE o.customer_id = c.customer_id
    ORDER BY o.ordered_at DESC, o.order_id DESC
    LIMIT 1
) AS latest
WHERE c.customer_id <= 4
ORDER BY c.customer_id;
```

```text
 customer_id | order_id |    day
-------------+----------+------------
           1 |       11 | 2025-07-04
           2 |        6 | 2025-05-06
           3 |        4 | 2025-04-03
           4 |       14 | 2025-07-22
(4 rows)
```

It works for any number of rows, and needs a table that lists the groups. With `LEFT JOIN LATERAL ... ON true`, it is the only one of the four that also shows customers *without* orders, with no extra effort.

### 4. Joining to the maximum

```sql
SELECT o.customer_id, o.order_id, o.ordered_at::date AS day
FROM orders AS o
JOIN (
    SELECT customer_id, max(ordered_at) AS latest
    FROM orders
    GROUP BY customer_id
) AS m ON m.customer_id = o.customer_id AND m.latest = o.ordered_at
WHERE o.customer_id <= 4
ORDER BY o.customer_id;
```

```text
 customer_id | order_id |    day
-------------+----------+------------
           1 |       11 | 2025-07-04
           2 |        6 | 2025-05-06
           3 |        4 | 2025-04-03
           4 |       14 | 2025-07-22
(4 rows)
```

This version is found in older code. It returns *all* rows that share the maximum, so a customer with two orders at the same moment would appear twice. It cannot return the top three.

> [!WARNING]
> `SELECT customer_id, order_id, max(ordered_at) ... GROUP BY customer_id` is not a solution. PostgreSQL rejects it. Older MySQL versions accept it, and return the `order_id` of an arbitrary row next to the latest date.

## Comparison

| | Window function | `DISTINCT ON` | Lateral join | Join to maximum |
|---|---|---|---|---|
| More than one row per group | Yes | No | Yes | No |
| All rows that tie for first | With `rank()` | No | With `FETCH FIRST 1 ROW WITH TIES` | Always |
| Groups without rows | No | No | Yes, with `LEFT JOIN` | No |
| Other databases | All | Few | Most | All |
| Reads | All rows | All rows | A few rows per group, with an index | All rows |

## Which is fastest?

The last row of the table decides. A window function and `DISTINCT ON` pass through every row, even if only one per group is needed. With the right index, a lateral join goes directly to the first row of each group:

![A window function reads all eight index entries. A lateral join reads only the first entry for each of the four customers.](images/index-per-group.svg)

*Figure 1. Two ways of using the same index.*

These times were measured with PostgreSQL 18 on a table of one million orders, once with few customers and once with many. The data was in memory, and parallel execution was switched off. Your times will differ, but the proportions show what to expect:

| Latest order per customer | 100 customers, 10,000 orders each | 200,000 customers, 5 orders each |
|---|---|---|
| Window function, no index | 480 ms | 330 ms |
| `DISTINCT ON`, no index | 470 ms | 300 ms |
| Lateral join, no index | 3,500 ms | Stopped after 40 seconds |
| Window function, index on `(customer_id, ordered_at DESC)` | 530 ms | 590 ms |
| `DISTINCT ON`, same index | 470 ms | 500 ms |
| Lateral join, same index | **under 1 ms** | 410 ms |
| Window function, index that also contains `order_id` | 80 ms | 130 ms |
| `DISTINCT ON`, same index | 60 ms | **70 ms** |
| Lateral join, same index | **under 1 ms** | 290 ms |

Four lessons can be drawn from this:

1. **Few groups with many rows each: lateral join with an index.** The gain is enormous, because nearly all rows are skipped.
2. **Many small groups: `DISTINCT ON` or a window function.** Almost every page has to be read anyway, and jumping back and forth 200,000 times costs more than one pass.
3. **An index does not automatically help the window function.** With the first index, the database still had to visit the table for each row to fetch `order_id`, and saved nothing. An index that contains *all* the columns the query needs makes the difference ([Module 19](../19-indexes/03-covering-indexes-and-index-only-scans.md)).
4. **Never use a lateral join for this without an index.** It then reads the entire table once per group.

## When there is no table of groups

A lateral join needs a list of the groups. If there is no table such as `customers`, `SELECT DISTINCT customer_id FROM orders` would supply one, but it reads all rows, and most of the advantage is lost. A recursive query can jump from group to group instead:

```sql
WITH RECURSIVE latest AS (
    (SELECT customer_id, order_id, ordered_at
     FROM orders
     WHERE customer_id IS NOT NULL
     ORDER BY customer_id, ordered_at DESC, order_id DESC
     LIMIT 1)
    UNION ALL
    SELECT n.customer_id, n.order_id, n.ordered_at
    FROM latest AS l
    CROSS JOIN LATERAL (
        SELECT o.customer_id, o.order_id, o.ordered_at
        FROM orders AS o
        WHERE o.customer_id > l.customer_id
        ORDER BY o.customer_id, o.ordered_at DESC, o.order_id DESC
        LIMIT 1
    ) AS n
)
SELECT customer_id, order_id, ordered_at::date AS day
FROM latest
ORDER BY customer_id
LIMIT 4;
```

```text
 customer_id | order_id |    day
-------------+----------+------------
           1 |       11 | 2025-07-04
           2 |        6 | 2025-05-06
           3 |        4 | 2025-04-03
           4 |       14 | 2025-07-22
(4 rows)
```

Each step finds the first row of the *next* customer. This is worth the trouble only for few groups in a very large table. In ordinary cases, prefer one of the simple versions.

## Ties

"The best-selling book in each category" may have two answers. Decide which rows you want, and say so in the query:

| Wanted | Use |
|---|---|
| Exactly one, no matter which | `row_number()`, with the key as a tie-breaker so that it is always the same one |
| All that share first place | `rank() = 1` |
| All with one of the three highest values | `dense_rank() <= 3` |

## If the question is asked constantly

An application that shows the latest order with every customer, on every page, may be better served by storing it: a column `latest_order_id` in `customers`, updated in the same transaction as the order. That is a deliberate duplication of data, with its own risks ([Module 13](../13-data-modelling/05-denormalisation.md#a-pointer-to-the-latest-row)). Try an index first.

## Differences in other databases

- The window function works everywhere, and the lateral join is written `CROSS APPLY` in SQL Server. Oracle accepts both forms.
- `DISTINCT ON` is also available in DuckDB and CockroachDB, among others.
- **Snowflake**, **BigQuery** and **DuckDB** can filter directly: `QUALIFY row_number() OVER (...) = 1`.
- **Oracle** has `max(order_id) KEEP (DENSE_RANK LAST ORDER BY ordered_at)`, an aggregate for exactly this purpose.

## Common mistakes

- **Leaving out the tie-breaker**, so that the result changes from run to run.
- **Using `GROUP BY` and `max` on several columns**, which mixes values from different rows.
- **Placing a filter outside** that belongs inside. "The latest order, if it was delivered" and "the latest delivered order" are different questions.
- **Losing groups without rows.**
- **Choosing by habit** without looking at the size of the groups.

## Interview questions

<details>
<summary><strong>1. How do you find the latest order of each customer?</strong></summary>

With `row_number() OVER (PARTITION BY customer_id ORDER BY ordered_at DESC, order_id DESC)` in a subquery and a filter on 1. In PostgreSQL, `DISTINCT ON (customer_id)` is shorter. With an index on `(customer_id, ordered_at DESC)` and relatively few customers, a lateral join with `LIMIT 1` is fastest.

</details>

<details>
<summary><strong>2. Why is <code>SELECT customer_id, max(ordered_at), max(order_id)</code> wrong?</strong></summary>

The two maxima are calculated independently. The largest `order_id` need not belong to the latest order, so the result may combine values from two rows. The query has to select a whole *row*.

</details>

<details>
<summary><strong>3. When is a lateral join faster than a window function here?</strong></summary>

When there are few groups with many rows, and an index starts with the group column followed by the sort column. The lateral join then reads a few entries per group, while the window function reads them all. With very many small groups, one pass over the data is cheaper than many separate lookups.

</details>

<details>
<summary><strong>4. How do you include customers who have no orders?</strong></summary>

Start from `customers`, and use `LEFT JOIN LATERAL (...) ON true`. Alternatively, left join `customers` to the result of the window function, with the condition `n = 1` inside the subquery or in `ON`, not in `WHERE`.

</details>

## Exercises

**1.** Show the two most expensive books of each category that has at least two books.

<details>
<summary>Show answer</summary>

```sql
SELECT category_id, title, price
FROM (
    SELECT category_id, title, price,
           row_number() OVER (PARTITION BY category_id ORDER BY price DESC, book_id) AS n,
           count(*) OVER (PARTITION BY category_id) AS books
    FROM books
) AS b
WHERE n <= 2 AND books >= 2
ORDER BY category_id, price DESC;
```

```text
 category_id |         title          | price
-------------+------------------------+-------
           4 | The Last Cartographer  | 14.50
           4 | The Glass Orchard      | 12.99
           6 | A Winter in Kyoto      | 18.00
           6 | Mountains Without Maps | 16.75
(4 rows)
```

</details>

**2.** For every customer from 7 to 10, show the latest *review* with its rating, including customers without one.

<details>
<summary>Show answer</summary>

```sql
\pset null '(null)'
SELECT c.first_name, r.book_id, r.rating, r.created_on
FROM customers AS c
LEFT JOIN LATERAL (
    SELECT book_id, rating, created_on
    FROM reviews
    WHERE reviews.customer_id = c.customer_id
    ORDER BY created_on DESC, review_id DESC
    LIMIT 1
) AS r ON true
WHERE c.customer_id >= 7
ORDER BY c.customer_id;
```

```text
Null display is "(null)".
 first_name | book_id | rating | created_on
------------+---------+--------+------------
 Grace      |       2 |      4 | 2025-07-08
 Hiro       |       3 |      2 | 2025-07-28
 Isabel     |  (null) | (null) | (null)
 Jack       |  (null) | (null) | (null)
(4 rows)
```

</details>

**3.** Write two queries: the latest order of each customer, shown only if it was delivered, and the latest *delivered* order of each customer. For which customers do they differ?

<details>
<summary>Show answer</summary>

```sql
WITH latest AS (
    SELECT DISTINCT ON (customer_id) customer_id, order_id, status
    FROM orders
    WHERE customer_id IS NOT NULL
    ORDER BY customer_id, ordered_at DESC, order_id DESC
),
latest_delivered AS (
    SELECT DISTINCT ON (customer_id) customer_id, order_id
    FROM orders
    WHERE customer_id IS NOT NULL AND status = 'delivered'
    ORDER BY customer_id, ordered_at DESC, order_id DESC
)
SELECT d.customer_id, l.order_id AS latest, l.status, d.order_id AS latest_delivered
FROM latest_delivered AS d
JOIN latest AS l ON l.customer_id = d.customer_id
WHERE l.order_id <> d.order_id;
```

```text
 customer_id | latest | status  | latest_delivered
-------------+--------+---------+------------------
           1 |     11 | shipped |                3
(1 row)
```

Only customer 1 differs. The first query would leave them out, and the second shows an earlier order.

</details>

## Summary

- The window function is the general solution, and `DISTINCT ON` the short one.
- A lateral join with an index is unbeatable for few groups with many rows.
- For many small groups, one pass over the data is better. An index helps it only if it contains all columns needed.
- Decide what should happen to ties and to empty groups.

---

Previous: [Distribution Functions](../09-window-functions/06-distribution-functions.md) | [Module 10 contents](README.md) | Next: [Finding and Removing Duplicates](02-finding-and-removing-duplicates.md)
