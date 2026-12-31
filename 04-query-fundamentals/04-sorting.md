# Sorting

Previous: [Pattern Matching and Regex](03-pattern-matching-and-regex.md) | [Module 4 contents](README.md) | Next: [DISTINCT and DISTINCT ON](05-distinct-and-distinct-on.md)

A table has no order, and neither does the result of a query, unless you ask for one. `ORDER BY` is how you ask. The clause itself is simple. The interesting parts are what happens to ties, where `NULL` goes, and how to sort in an order that is neither alphabetical nor numerical.

**You will learn to:**

- sort by one or more columns and by expressions
- make an order complete, so that results are repeatable
- control the position of `NULL`
- define a custom order

## No ORDER BY, no order

Without `ORDER BY`, rows often come back in the order they were inserted, which tempts people to rely on it. Watch what an unrelated update does:

```sql
BEGIN;
CREATE TEMP TABLE shelf AS
    SELECT book_id, title, stock FROM books WHERE book_id <= 4 ORDER BY book_id;
SELECT book_id, title FROM shelf;
UPDATE shelf SET stock = stock + 1 WHERE book_id = 1;
SELECT book_id, title FROM shelf;
ROLLBACK;
```

```text
BEGIN
SELECT 4
 book_id |          title
---------+-------------------------
       1 | The Silent Harbour
       2 | Queries in Practice
       3 | A Winter in Kyoto
       4 | Designing Small Systems
(4 rows)

UPDATE 1
 book_id |          title
---------+-------------------------
       2 | Queries in Practice
       3 | A Winter in Kyoto
       4 | Designing Small Systems
       1 | The Silent Harbour
(4 rows)

ROLLBACK
```

Book 1 has moved to the end. PostgreSQL writes a new version of an updated row in a new place ([Module 18](../18-storage-internals/02-mvcc-and-row-visibility.md)), and a plain read follows the storage. The order can also change with an index, a parallel plan or an upgrade. If order matters, state it.

## Sorting by columns

`ASC` (ascending) is the default. `DESC` reverses the direction:

```sql
SELECT title, price
FROM books
ORDER BY price DESC
LIMIT 4;
```

```text
            title            | price
-----------------------------+-------
 Designing Small Systems     | 42.00
 Data Structures Illustrated | 38.00
 Queries in Practice         | 34.50
 The Quiet Algorithm         | 29.00
(4 rows)
```

With several columns, later ones decide only between rows that are equal in the earlier ones. Each has its own direction:

```sql
SELECT department, last_name, salary
FROM employees
WHERE department <> 'Operations'
ORDER BY department, salary DESC, last_name;
```

```text
 department  | last_name |  salary
-------------+-----------+-----------
 Engineering | Bell      | 120000.00
 Engineering | Rivera    |  95000.00
 Engineering | Diallo    |  78000.00
 Engineering | Sato      |  78000.00
 Executive   | Menon     | 150000.00
(5 rows)
```

`DESC` applies only to the column directly before it. `ORDER BY department, salary DESC` sorts departments ascending.

You can sort by columns that you do not select, and by any expression:

```sql
SELECT title
FROM books
ORDER BY price * stock DESC, book_id
LIMIT 3;
```

```text
          title
-------------------------
 The Quiet Algorithm
 Queries in Practice
 Designing Small Systems
(3 rows)
```

### Sorting by alias or position

`ORDER BY` can use the aliases of the `SELECT` list, because it takes place later:

```sql
SELECT title, price * stock AS stock_value
FROM books
ORDER BY stock_value DESC, book_id
LIMIT 3;
```

```text
          title          | stock_value
-------------------------+-------------
 The Quiet Algorithm     |     1450.00
 Queries in Practice     |      862.50
 Designing Small Systems |      756.00
(3 rows)
```

An alias works only on its own, not inside a larger expression. `ORDER BY stock_value / 2` is an error.

`ORDER BY 2` sorts by the second column of the list. It is quick to type in `psql`, but breaks silently when someone adds a column. Avoid it in code.

## Ties and repeatable results

Two pairs of books have the same price. When rows are equal on every sort column, PostgreSQL can return them in either order, and that order may differ between two runs of the same query.

This becomes a real fault when you combine sorting with `LIMIT`. "The ten cheapest books" might differ from one page load to the next. The cure is a **tiebreaker**: finish with a column that is unique, normally the primary key.

```sql
SELECT book_id, title, price
FROM books
WHERE price < 20
ORDER BY price, book_id;
```

```text
 book_id |         title          | price
---------+------------------------+-------
      11 | Collected Folk Tales   |  9.99
       1 | The Silent Harbour     | 12.99
       8 | The Glass Orchard      | 12.99
       5 | The Last Cartographer  | 14.50
      10 | Mountains Without Maps | 16.75
       3 | A Winter in Kyoto      | 18.00
       7 | Rivers of Lagos        | 18.00
(7 rows)
```

Now there is only one correct order. Make this a habit for anything with `LIMIT`, pagination, exports or tests that compare output.

## Where NULL goes

PostgreSQL treats `NULL` as larger than every other value. It comes last in ascending order and first in descending order, which is rarely what you want in "newest first":

```sql
\pset null '(null)'
SELECT title, published_year
FROM books
ORDER BY published_year DESC, book_id
LIMIT 3;
```

```text
Null display is "(null)".
         title          | published_year
------------------------+----------------
 Collected Folk Tales   |         (null)
 The Quiet Algorithm    |           2025
 Mountains Without Maps |           2024
(3 rows)
```

State the position with `NULLS LAST` or `NULLS FIRST`:

```sql
SELECT title, published_year
FROM books
ORDER BY published_year DESC NULLS LAST, book_id
LIMIT 3;
```

```text
         title          | published_year
------------------------+----------------
 The Quiet Algorithm    |           2025
 Mountains Without Maps |           2024
 Bread and Salt         |           2023
(3 rows)
```

An ordinary index is stored in ascending order with `NULL` last. PostgreSQL can read it backwards for `DESC`, which puts `NULL` first. For `DESC NULLS LAST` on a large table, create an index with the same specification ([Module 19](../19-indexes/02-composite-indexes-and-skip-scan.md#directions-and-null)).

## Custom orders

Order statuses have a natural sequence that is not alphabetical. Alphabetically, "cancelled" comes first. There are several ways to define your own order.

**`array_position`** is the shortest for a fixed list:

```sql
SELECT status, count(*) AS orders
FROM orders
GROUP BY status
ORDER BY array_position(ARRAY['pending', 'shipped', 'delivered', 'cancelled'], status);
```

```text
  status   | orders
-----------+--------
 pending   |      2
 shipped   |      3
 delivered |      8
 cancelled |      1
(4 rows)
```

**`CASE`** is more flexible. Here, pending orders come first, and all others follow by date:

```sql
SELECT order_id, status, ordered_at::date AS day
FROM orders
WHERE order_id >= 9
ORDER BY CASE WHEN status = 'pending' THEN 0 ELSE 1 END,
         ordered_at DESC;
```

```text
 order_id |  status   |    day
----------+-----------+------------
       14 | pending   | 2025-07-22
       13 | pending   | 2025-07-19
       12 | shipped   | 2025-07-15
       11 | shipped   | 2025-07-04
       10 | shipped   | 2025-06-21
        9 | delivered | 2025-06-09
(6 rows)
```

A boolean is shorter still. `false` sorts before `true`, so `ORDER BY status <> 'pending', ordered_at DESC` does the same.

If the same sequence is needed in many queries, store it once, as an enum or as a `sort_order` column in a lookup table ([Enums and Domains](../03-data-types/05-enums-and-domains.md)).

## Sorting text

Text is sorted by the rules of a collation, which decide how capitals, accents and punctuation compare. Three points are worth remembering from [Text and Collations](../03-data-types/02-text-and-collations.md):

- The same query can sort differently on two servers with different default collations.
- Numbers stored as text sort as text, so `'10'` comes before `'9'`. Convert them with `::integer`, or better, change the column's type.
- To ignore a leading "The", sort by an expression:

```sql
SELECT title
FROM books
WHERE title LIKE 'The %' OR title LIKE 'A %' OR title LIKE 'Q%'
ORDER BY regexp_replace(title, '^(The|A) ', '');
```

```text
         title
-----------------------
 The Glass Orchard
 The Last Cartographer
 Queries in Practice
 The Quiet Algorithm
 The Silent Harbour
 A Winter in Kyoto
(6 rows)
```

## What sorting costs

Sorting needs all the rows before it can return the first one. PostgreSQL uses one of three methods:

| Situation | Method |
|---|---|
| The result fits in the memory setting `work_mem` | A quicksort in memory |
| It does not fit | A merge sort using temporary files on disk, which is slower |
| There is a `LIMIT` | A *top-N* sort that keeps only the best rows so far |

There is also a fourth possibility: no sort at all. An index already holds its entries in order, so `ORDER BY price LIMIT 10` with an index on `price` reads ten entries and stops. [Module 20](../20-query-planner/06-sorting-memory-and-parallelism.md#sorting) shows how to see which method was used.

## Differences in other databases

| | `NULL` in ascending order | `NULLS LAST` |
|---|---|---|
| **PostgreSQL, Oracle** | Last | Supported |
| **MySQL, SQL Server** | First | Not supported. Sort by `x IS NULL` (MySQL) or a `CASE` first |
| **SQLite** | First | Supported |

## Common mistakes

- **Relying on the order without `ORDER BY`.**
- **Sorting by a column with ties, then using `LIMIT`.**
- **Expecting `DESC` to apply to every column in the list.**
- **Forgetting that `DESC` puts `NULL` first.**
- **Using `ORDER BY 1, 2` in code that will change.**
- **Sorting inside a subquery and expecting the outer query to keep the order.** Only the outermost `ORDER BY` counts.

## Interview questions

<details>
<summary><strong>1. In what order are rows returned without <code>ORDER BY</code>?</strong></summary>

In no defined order. It depends on where rows are stored, which plan is chosen and whether it runs in parallel. It may look like insertion order and change after updates, vacuuming, or the creation of an index.

</details>

<details>
<summary><strong>2. Users report that an item sometimes appears on two pages of a sorted list, and another never appears. What might cause this?</strong></summary>

The sort column has ties and there is no unique tiebreaker, so each page's query may arrange the tied rows differently. Add the primary key to the end of `ORDER BY`. A second possible cause is that rows are inserted or deleted between requests while the list uses `OFFSET`. Keyset pagination fixes that.

</details>

<details>
<summary><strong>3. How do you sort by a custom sequence such as high, medium, low?</strong></summary>

With `CASE` giving a number for each value, with `array_position` and a list, with an enum type declared in that order, or by joining a lookup table that has a sort column. The last two keep the sequence in one place.

</details>

<details>
<summary><strong>4. How can a query with <code>ORDER BY</code> avoid sorting?</strong></summary>

By reading from a B-tree index whose order matches the `ORDER BY`, including the directions and the position of `NULL`. An index can also be read backwards. This helps most together with `LIMIT`, because the query can stop after a few entries instead of reading everything.

</details>

## Exercises

**1.** List all customers by city in alphabetical order, with those whose city is unknown first, and by last name within a city.

<details>
<summary>Show answer</summary>

```sql
\pset null '(null)'
SELECT last_name, city
FROM customers
ORDER BY city NULLS FIRST, last_name;
```

```text
Null display is "(null)".
 last_name |  city
-----------+--------
 Petrova   | (null)
 Wilson    | (null)
 Khan      | Dubai
 Santos    | Lisbon
 Carter    | London
 Miller    | London
 Rao       | Mumbai
 Martin    | Paris
 Kim       | Seoul
 Tanaka    | Tokyo
(10 rows)
```

</details>

**2.** List employees so that managers (people whose title begins with "Head" or "Chief", or ends in "Manager") come first, then everyone else, with the longest-serving first in each group.

<details>
<summary>Show answer</summary>

```sql
SELECT last_name, job_title, hired_on
FROM employees
ORDER BY job_title ~ '^(Head|Chief)|Manager$' DESC, hired_on, employee_id;
```

```text
 last_name |      job_title      |  hired_on
-----------+---------------------+------------
 Menon     | Chief Executive     | 2019-02-01
 Bell      | Head of Engineering | 2019-06-17
 Lindgren  | Head of Operations  | 2020-01-13
 Kowalski  | Warehouse Manager   | 2020-04-20
 Rivera    | Senior Developer    | 2020-09-01
 Sato      | Developer           | 2022-03-14
 Haddad    | Warehouse Assistant | 2022-08-22
 Diallo    | Developer           | 2023-05-08
 Brandt    | Warehouse Assistant | 2023-11-06
 Reid      | Support Agent       | 2024-02-05
(10 rows)
```

The regex gives a boolean. `true` is greater than `false`, so `DESC` puts managers first.

</details>

**3.** Is this order complete, or can results vary: `SELECT * FROM order_items ORDER BY order_id`? If it can vary, fix it.

<details>
<summary>Show answer</summary>

It can vary, because an order may have several items. The primary key of the table is `(order_id, book_id)`, so `ORDER BY order_id, book_id` is complete.

</details>

## Summary

- Without `ORDER BY` there is no guaranteed order.
- Later columns break ties in earlier ones. Finish with a unique column for repeatable results.
- `NULL` sorts as the largest value. Use `NULLS LAST` with `DESC` where it matters.
- Use `CASE`, `array_position`, an enum or a lookup table for custom orders.
- An index in the right order can avoid sorting altogether.

---

Previous: [Pattern Matching and Regex](03-pattern-matching-and-regex.md) | [Module 4 contents](README.md) | Next: [DISTINCT and DISTINCT ON](05-distinct-and-distinct-on.md)
