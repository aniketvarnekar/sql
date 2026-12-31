# LIMIT, OFFSET and Keyset Pagination

Previous: [DISTINCT and DISTINCT ON](05-distinct-and-distinct-on.md) | [Module 4 contents](README.md) | Next: [Logical Execution Order](07-logical-execution-order.md)

Almost every application shows long lists one page at a time. The obvious way to do it, `LIMIT` with `OFFSET`, works perfectly in development. In production it gets slower with every page, and occasionally shows an item twice or not at all. This chapter explains why, and presents the alternative used by large systems.

**You will learn to:**

- return the first rows of a result, with or without ties
- explain the two problems of `OFFSET`
- implement keyset pagination, including ties and mixed directions
- choose between the two

## LIMIT

`LIMIT` cuts the result off after a number of rows:

```sql
SELECT title, price
FROM books
ORDER BY price DESC, book_id
LIMIT 3;
```

```text
            title            | price
-----------------------------+-------
 Designing Small Systems     | 42.00
 Data Structures Illustrated | 38.00
 Queries in Practice         | 34.50
(3 rows)
```

Always combine it with `ORDER BY`. Without one, "the first three" are any three.

The standard form is `FETCH FIRST`. It does the same and has one extra ability, `WITH TIES`, which also returns further rows equal to the last one:

```sql
SELECT title, price
FROM books
ORDER BY price
FETCH FIRST 2 ROWS WITH TIES;
```

```text
        title         | price
----------------------+-------
 Collected Folk Tales |  9.99
 The Glass Orchard    | 12.99
 The Silent Harbour   | 12.99
(3 rows)
```

Two rows were requested and three returned, since two books share second place. For a list of prizewinners, that is the fair answer. Leave out the tiebreaker here, because it would remove the ties.

## OFFSET

`OFFSET` skips rows before returning any. For page *n* with *s* rows per page, the offset is `(n - 1) * s`:

```sql
SELECT order_id, ordered_at
FROM orders
ORDER BY ordered_at DESC, order_id DESC
LIMIT 3 OFFSET 3;
```

```text
 order_id |       ordered_at
----------+------------------------
       11 | 2025-07-04 19:25:00+00
       10 | 2025-06-21 13:00:00+00
        9 | 2025-06-09 07:35:00+00
(3 rows)
```

This is page 2. It is simple, and lets users jump to any page. It has two weaknesses.

### Problem 1: deep pages are slow

`OFFSET` does not jump. PostgreSQL has to produce the skipped rows, count them, and throw them away. The plan of a deep page in a larger table shows this:

```sql
BEGIN;
CREATE TEMP TABLE events AS
    SELECT n AS id, 'event ' || n AS name FROM generate_series(1, 200000) AS n;
ALTER TABLE events ADD PRIMARY KEY (id);
ANALYZE events;

EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, BUFFERS OFF, SUMMARY OFF)
SELECT * FROM events ORDER BY id LIMIT 10 OFFSET 100000;

EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, BUFFERS OFF, SUMMARY OFF)
SELECT * FROM events WHERE id > 100000 ORDER BY id LIMIT 10;
ROLLBACK;
```

```text
BEGIN
SELECT 200000
ALTER TABLE
ANALYZE
                                  QUERY PLAN
------------------------------------------------------------------------------
 Limit (actual rows=10.00 loops=1)
   ->  Index Scan using events_pkey on events (actual rows=100010.00 loops=1)
         Index Searches: 1
(3 rows)

                                QUERY PLAN
--------------------------------------------------------------------------
 Limit (actual rows=10.00 loops=1)
   ->  Index Scan using events_pkey on events (actual rows=10.00 loops=1)
         Index Cond: (id > 100000)
         Index Searches: 1
(4 rows)

ROLLBACK
```

Compare the `rows` of the two index scans. The first read 100,010 rows to return ten. The second, which starts from a known position, read ten.

![OFFSET reads and discards 100,000 rows. Keyset pagination goes straight to the starting point and reads ten.](images/offset-and-keyset.svg)

*Figure 1. The same page, reached in two ways.*

People rarely look at page 10,000. Search engine crawlers, export scripts and API clients do.

### Problem 2: pages shift

Each page is a separate query. If the data changes between them, rows move:

![A new order arrives after page 1 is shown. Every row moves down, and order 12 appears again on page 2.](images/offset-page-drift.svg)

*Figure 2. A new row pushes the others down.*

```sql
BEGIN;
SELECT order_id FROM orders
ORDER BY ordered_at DESC, order_id DESC LIMIT 3;

INSERT INTO orders (order_id, customer_id, ordered_at, status)
VALUES (15, 2, '2025-07-23 09:00+00', 'pending');

SELECT order_id FROM orders
ORDER BY ordered_at DESC, order_id DESC LIMIT 3 OFFSET 3;
ROLLBACK;
```

```text
BEGIN
 order_id
----------
       14
       13
       12
(3 rows)

INSERT 0 1
 order_id
----------
       12
       11
       10
(3 rows)

ROLLBACK
```

Order 12 is on both pages. A deletion does the opposite, and a row is never shown. In a news feed that is a small annoyance. In a script that processes every order page by page, it is a serious fault.

## Keyset pagination

Instead of saying "skip 3 rows", say "continue after the last row I saw". The application remembers the sort values of the last row on the page, and passes them to the next query:

```sql
SELECT order_id, ordered_at
FROM orders
WHERE (ordered_at, order_id) < ('2025-07-15 05:50+00', 12)
ORDER BY ordered_at DESC, order_id DESC
LIMIT 3;
```

```text
 order_id |       ordered_at
----------+------------------------
       11 | 2025-07-04 19:25:00+00
       10 | 2025-06-21 13:00:00+00
        9 | 2025-06-09 07:35:00+00
(3 rows)
```

Order 12 was the last row of page 1. This returns the next three, however many orders have arrived in the meantime. With an index on `(ordered_at, order_id)`, page 10,000 is as fast as page 1. The method is also called *cursor pagination* or the *seek method*.

The comparison of two pairs works from left to right: an earlier time, or the same time and a smaller number.

### Why the tiebreaker is essential

Suppose you sort books by price, and remember only the price. Books 3 and 7 both cost 18.00, and the page ends between them:

```sql
SELECT book_id, title, price
FROM books
ORDER BY price DESC, book_id DESC
LIMIT 6;

SELECT book_id, title, price
FROM books
WHERE price < 18.00
ORDER BY price DESC, book_id DESC
LIMIT 3;

SELECT book_id, title, price
FROM books
WHERE (price, book_id) < (18.00, 7)
ORDER BY price DESC, book_id DESC
LIMIT 3;
```

```text
 book_id |            title            | price
---------+-----------------------------+-------
       4 | Designing Small Systems     | 42.00
       9 | Data Structures Illustrated | 38.00
       2 | Queries in Practice         | 34.50
      12 | The Quiet Algorithm         | 29.00
       6 | Bread and Salt              | 22.00
       7 | Rivers of Lagos             | 18.00
(6 rows)

 book_id |         title          | price
---------+------------------------+-------
      10 | Mountains Without Maps | 16.75
       5 | The Last Cartographer  | 14.50
       8 | The Glass Orchard      | 12.99
(3 rows)

 book_id |         title          | price
---------+------------------------+-------
       3 | A Winter in Kyoto      | 18.00
      10 | Mountains Without Maps | 16.75
       5 | The Last Cartographer  | 14.50
(3 rows)
```

The second query has lost book 3, "A Winter in Kyoto". The third, with the unique `book_id` included, continues correctly.

### Rules for keyset pagination

1. **The sort must end with a unique column.**
2. **The condition must use exactly the columns of `ORDER BY`**, in the same order.
3. **An index on those columns** is what makes it fast.
4. **All columns must sort in the same direction** for the short `(a, b) < (x, y)` form.
5. **The sort columns should be `NOT NULL`.** Comparisons with `NULL` are unknown, so those rows would vanish.

### Mixed directions

For `ORDER BY price DESC, title ASC`, a row comparison does not work. Write the two cases out:

```sql
SELECT book_id, title, price
FROM books
WHERE price <= 18.00
  AND (price < 18.00 OR title > 'A Winter in Kyoto')
ORDER BY price DESC, title
LIMIT 3;
```

```text
 book_id |         title          | price
---------+------------------------+-------
       7 | Rivers of Lagos        | 18.00
      10 | Mountains Without Maps | 16.75
       5 | The Last Cartographer  | 14.50
(3 rows)
```

(Titles are unique here. In general, add the key as a third column.) The condition `price <= 18.00` looks unnecessary, but it gives PostgreSQL a simple starting point in an index.

### In an API

Do not make clients assemble these values. Return an opaque token with each page, for example an encoded form of `2025-07-15T05:50:00Z,12`, and let the client send it back:

```mermaid
sequenceDiagram
    participant C as Client
    participant A as Application
    participant D as Database
    C->>A: GET /orders?limit=3
    A->>D: ORDER BY ... LIMIT 4
    D-->>A: 14, 13, 12, 11
    A-->>C: 14, 13, 12 and next = token(12)
    C->>A: GET /orders?limit=3&after=token(12)
    A->>D: WHERE (ordered_at, order_id) < (...) LIMIT 4
    D-->>A: 11, 10, 9, 8
    A-->>C: 11, 10, 9 and next = token(9)
```

The application asks for one row more than it needs. If the extra row arrives, there is another page, and no separate count is required.

## Choosing between them

| | `OFFSET` | Keyset |
|---|---|---|
| **Jump to page 50** | Yes | No, only next and previous |
| **Speed of deep pages** | Gets slower | Constant, with an index |
| **Stable while data changes** | No | Yes |
| **Any sort order** | Yes | Needs a unique ending, and an index for each order |
| **Effort** | Trivial | Moderate |

Use `OFFSET` for small or slowly changing lists, such as an admin page with a few hundred rows. Use keyset pagination for feeds, infinite scrolling, public APIs, and any program that must visit every row.

### The total count

"Page 1 of 4,213" needs `count(*)`, which has to visit every matching row and often costs more than the page itself. Ask whether anybody needs the exact number. Alternatives are "next" without a total, "more than 1,000 results", or an estimate from the planner's statistics ([Module 21](../21-query-tuning/04-counting-and-reporting-queries.md)).

### Processing every row

A background job that works through a large table should use keyset batches as well: `WHERE id > last_id ORDER BY id LIMIT 1000`. If a single transaction can stay open for the whole job, a server-side *cursor* is an alternative ([Module 23](../23-application-integration/03-orms-and-the-n-plus-one-problem.md#reading-many-rows)).

## Differences in other databases

| System | First rows | Skip |
|---|---|---|
| PostgreSQL, SQLite | `LIMIT 10` | `OFFSET 20` |
| MySQL | `LIMIT 10` | `OFFSET 20`, or `LIMIT 20, 10` |
| SQL Server | `TOP (10)` | `OFFSET 20 ROWS FETCH NEXT 10 ROWS ONLY` |
| Oracle 12c and later | `FETCH FIRST 10 ROWS ONLY` | `OFFSET 20 ROWS` |

Row comparisons such as `(a, b) < (1, 2)` work in PostgreSQL, MySQL and SQLite. In SQL Server and Oracle, write out the cases.

## Common mistakes

- **`LIMIT` without `ORDER BY`.**
- **Sorting pages by a column with ties and no tiebreaker.**
- **Exporting a large table with `OFFSET`.** Every page is slower than the last, and changes corrupt the result.
- **Counting all rows on every page load.**
- **Accepting any page size from the client.** Set a maximum.

## Interview questions

<details>
<summary><strong>1. Why does <code>OFFSET</code> pagination become slow on deep pages?</strong></summary>

The database must generate all skipped rows in sorted order before it can return the page. The work grows with the offset, so reading a whole table page by page takes time proportional to the square of its size. An index avoids the sort, but not the reading of the skipped entries.

</details>

<details>
<summary><strong>2. Explain keyset pagination and its limitations.</strong></summary>

Each page is defined by a condition on the sort columns, such as `(created_at, id) < (last_created_at, last_id)`, with the same `ORDER BY` and a `LIMIT`. An index finds the start directly, so each page costs the same, and rows added elsewhere do not shift it. Limitations: no jumping to an arbitrary page, a unique tiebreaker is required, each sort order needs its own index, and nullable or mixed-direction columns make the condition more complicated.

</details>

<details>
<summary><strong>3. How would you implement the "previous page" button with keyset pagination?</strong></summary>

Reverse both the comparison and the sort: take the first row of the current page, select rows with `(ordered_at, order_id) > (...)`, `ORDER BY ordered_at ASC, order_id ASC LIMIT n`, and then reverse the result, either in the application or with an outer query.

</details>

<details>
<summary><strong>4. What is the difference between <code>LIMIT 10</code> and <code>FETCH FIRST 10 ROWS WITH TIES</code>?</strong></summary>

`LIMIT 10` returns at most ten rows, cutting through ties arbitrarily. `WITH TIES` also returns every further row that is equal to the tenth on the `ORDER BY` columns, so it can return more than ten. It requires `ORDER BY`.

</details>

## Exercises

**1.** Show the second page of customers, three per page, newest members first, using `OFFSET`.

<details>
<summary>Show answer</summary>

```sql
SELECT customer_id, first_name, joined_on
FROM customers
ORDER BY joined_on DESC, customer_id DESC
LIMIT 3 OFFSET 3;
```

```text
 customer_id | first_name | joined_on
-------------+------------+------------
           7 | Grace      | 2025-04-01
           6 | Farid      | 2025-03-18
           5 | Elena      | 2025-03-05
(3 rows)
```

</details>

**2.** Fetch the page after that one, using keyset pagination.

<details>
<summary>Show answer</summary>

The last row of page 2 was Elena, customer 5, who joined on 2025-03-05.

```sql
SELECT customer_id, first_name, joined_on
FROM customers
WHERE (joined_on, customer_id) < ('2025-03-05', 5)
ORDER BY joined_on DESC, customer_id DESC
LIMIT 3;
```

```text
 customer_id | first_name | joined_on
-------------+------------+------------
           4 | Daniel     | 2025-02-20
           3 | Chloe      | 2025-02-02
           2 | Ben        | 2025-01-15
(3 rows)
```

</details>

**3.** Write the query for the page *before* page 2, starting from its first row (customer 7, joined 2025-04-01). The result should be shown newest first.

<details>
<summary>Show answer</summary>

```sql
SELECT *
FROM (
    SELECT customer_id, first_name, joined_on
    FROM customers
    WHERE (joined_on, customer_id) > ('2025-04-01', 7)
    ORDER BY joined_on, customer_id
    LIMIT 3
) AS previous_page
ORDER BY joined_on DESC, customer_id DESC;
```

```text
 customer_id | first_name | joined_on
-------------+------------+------------
          10 | Jack       | 2025-06-30
           9 | Isabel     | 2025-05-09
           8 | Hiro       | 2025-04-22
(3 rows)
```

The inner query looks backwards and takes the three *closest* rows. Sorting it `DESC` at once would take the three newest in the table instead, which happens to be the same here only because this is the first page.

</details>

**4.** Which salaries are the three highest, with every employee who earns the same as the last of them? Then try it with the five highest.

<details>
<summary>Show answer</summary>

```sql
SELECT last_name, salary
FROM employees
ORDER BY salary DESC
FETCH FIRST 5 ROWS WITH TIES;
```

```text
 last_name |  salary
-----------+-----------
 Menon     | 150000.00
 Bell      | 120000.00
 Lindgren  | 105000.00
 Rivera    |  95000.00
 Diallo    |  78000.00
 Sato      |  78000.00
(6 rows)
```

With three, there are no ties and you get three rows. With five, Sato and Diallo earn the same, so there are six.

</details>

## Summary

- `LIMIT` needs `ORDER BY`, and `ORDER BY` needs a unique ending.
- `OFFSET` reads and discards every skipped row, and pages shift when data changes.
- Keyset pagination continues from the last row seen. It is fast at any depth, and stable.
- Fetch one extra row to find out whether there is a next page.
- `FETCH FIRST ... WITH TIES` includes rows equal to the last one.

---

Previous: [DISTINCT and DISTINCT ON](05-distinct-and-distinct-on.md) | [Module 4 contents](README.md) | Next: [Logical Execution Order](07-logical-execution-order.md)
