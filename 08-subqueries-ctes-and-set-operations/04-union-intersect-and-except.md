# UNION, INTERSECT and EXCEPT

Previous: [EXISTS, IN, ANY and ALL](03-exists-in-any-and-all.md) | [Module 8 contents](README.md) | Next: [Common Table Expressions](05-common-table-expressions.md)

A join places tables side by side and adds *columns*. The **set operations** place results on top of each other and work with whole *rows*: all rows of both, the rows they share, or the rows that only one of them has.

**You will learn to:**

- combine the results of several queries
- choose between `UNION` and `UNION ALL`
- find shared and missing rows
- check that two queries return the same result

## The operations

![UNION ALL keeps all seven rows. UNION, INTERSECT and EXCEPT remove repeated rows.](images/set-operations.svg)

*Figure 1. The set operations on two small lists.*

| Operation | Returns |
|---|---|
| `A UNION ALL B` | All rows of both |
| `A UNION B` | All rows of both, without repeats |
| `A INTERSECT B` | Rows that occur in both, without repeats |
| `A EXCEPT B` | Rows of A that do not occur in B, without repeats |

Three rules apply to all of them:

1. Both queries must have the **same number of columns**, with compatible types.
2. Columns are matched by **position**, not by name. The names in the result come from the first query.
3. `ORDER BY` and `LIMIT` at the end apply to the **whole** result.

## UNION ALL

The most frequently used of the four combines similar data from different tables. Here is the history of customer 2 as one timeline:

```sql
SELECT ordered_at::date AS day, 'order' AS event, 'order ' || order_id AS detail
FROM orders
WHERE customer_id = 2
UNION ALL
SELECT p.processed_at::date, 'payment', p.status || ', ' || p.amount
FROM payments AS p
JOIN orders AS o ON o.order_id = p.order_id
WHERE o.customer_id = 2
UNION ALL
SELECT created_on, 'review', rating || ' stars for book ' || book_id
FROM reviews
WHERE customer_id = 2
ORDER BY day, event, detail;
```

```text
    day     |  event  |       detail
------------+---------+--------------------
 2025-03-05 | order   | order 2
 2025-03-05 | payment | paid, 42.00
 2025-03-25 | review  | 5 stars for book 4
 2025-05-06 | order   | order 6
 2025-05-06 | payment | failed, 92.48
 2025-05-06 | payment | paid, 92.48
 2025-05-20 | review  | 5 stars for book 2
 2025-05-27 | review  | 4 stars for book 9
(8 rows)
```

Adding a constant column such as `event` tells you where each row came from.

### UNION or UNION ALL?

`UNION` removes repeated rows, and `UNION ALL` does not:

```sql
SELECT (SELECT count(*) FROM (
            SELECT book_id FROM order_items UNION ALL SELECT book_id FROM reviews
        ) AS a) AS with_union_all,
       (SELECT count(*) FROM (
            SELECT book_id FROM order_items UNION SELECT book_id FROM reviews
        ) AS b) AS with_union;
```

```text
 with_union_all | with_union
----------------+------------
             35 |         11
(1 row)
```

**Use `UNION ALL` unless you need repeats removed.** There are two reasons:

- **Correctness.** `UNION` removes *all* equal rows, including those that are equal within one of the queries. Two real payments of 12.00 on the same day become one, and a total built on the result is too low.
- **Speed.** Removing repeats requires sorting or hashing the entire result.

`UNION` is right for questions such as "which books were sold *or* reviewed?", where each book should be listed once.

### Columns are matched by position

Nothing checks that the columns *mean* the same:

```sql
SELECT first_name, last_name FROM customers WHERE customer_id = 1
UNION ALL
SELECT last_name, first_name FROM employees WHERE employee_id = 1;
```

```text
 first_name | last_name
------------+-----------
 Asha       | Rao
 Menon      | Priya
(2 rows)
```

Priya Menon appears with the names exchanged. Both columns are text, so the database cannot notice. Only different types give an error:

```sql
SELECT title FROM books
UNION ALL
SELECT price FROM books;
```

```text
ERROR:  UNION types text and numeric cannot be matched
LINE 3: SELECT price FROM books;
               ^
```

Never use `SELECT *` in a set operation. As soon as someone adds a column to one of the tables, the query fails, or worse, combines the wrong columns.

If one of the queries lacks a column, fill the gap with `NULL`, and give it a type if necessary, as in `NULL::date`.

## INTERSECT and EXCEPT

Books that were both sold and reviewed:

```sql
SELECT count(*) AS sold_and_reviewed
FROM (
    SELECT book_id FROM order_items
    INTERSECT
    SELECT book_id FROM reviews
) AS b;
```

```text
 sold_and_reviewed
-------------------
                 8
(1 row)
```

Books that were sold but never reviewed:

```sql
SELECT book_id FROM order_items
EXCEPT
SELECT book_id FROM reviews
ORDER BY book_id;
```

```text
 book_id
---------
       5
       8
      11
(3 rows)
```

For `EXCEPT` the order matters. The other way round, it finds reviewed books that were never sold. Oracle also calls the operation `MINUS`, which is a good way to remember that.

These answer the same questions as `EXISTS` and `NOT EXISTS`. The set operations compare *entire rows* and return only the columns they compare. If you need other columns, such as the title and stock of the unreviewed books, `NOT EXISTS` is more practical.

### NULL counts as equal

In set operations, two `NULL`s are treated as the same value, unlike in a comparison with `=`:

```sql
SELECT customer_id FROM customers
EXCEPT
SELECT customer_id FROM orders
ORDER BY customer_id;
```

```text
 customer_id
-------------
           9
          10
(2 rows)
```

The guest orders with a `NULL` customer do no harm here. With `NOT IN`, the same question returned nothing.

### Keeping repeats

`INTERSECT ALL` and `EXCEPT ALL` count how often each row occurs. If a row occurs three times in A and once in B, `EXCEPT ALL` returns it twice. This is rarely needed, with one valuable exception.

## Do two queries return the same result?

You have rewritten a slow query. Does the new version give the same rows? Subtract each from the other. Both results must be empty:

```sql
WITH old_query AS (
    SELECT DISTINCT c.customer_id
    FROM customers AS c
    JOIN orders AS o ON o.customer_id = c.customer_id
),
new_query AS (
    SELECT c.customer_id
    FROM customers AS c
    WHERE EXISTS (SELECT 1 FROM orders AS o WHERE o.customer_id = c.customer_id)
)
(SELECT 'only in old' AS difference, customer_id FROM old_query
 EXCEPT ALL
 SELECT 'only in old', customer_id FROM new_query)
UNION ALL
(SELECT 'only in new', customer_id FROM new_query
 EXCEPT ALL
 SELECT 'only in new', customer_id FROM old_query);
```

```text
 difference | customer_id
------------+-------------
(0 rows)
```

No rows, so the results are the same, apart from the order, which this test does not compare. Use `EXCEPT ALL` here. Plain `EXCEPT` would not notice that one version returns some rows twice, which is the most common fault in a rewritten join.

## Order of evaluation

`INTERSECT` is evaluated before `UNION` and `EXCEPT`, as multiplication comes before addition. The others are evaluated from left to right:

```sql
SELECT 1 AS n UNION SELECT 2 INTERSECT SELECT 3;
```

```text
 n
---
 1
(1 row)
```

`2 INTERSECT 3` is empty, and then `1` is added. Written with parentheses, `(SELECT 1 UNION SELECT 2) INTERSECT SELECT 3` gives no rows. Always use parentheses when you mix operations.

Parentheses are also needed to sort or limit *one* of the queries. The two cheapest and the two most expensive books:

```sql
(SELECT title, price FROM books ORDER BY price, title LIMIT 2)
UNION ALL
(SELECT title, price FROM books ORDER BY price DESC, title LIMIT 2)
ORDER BY price;
```

```text
            title            | price
-----------------------------+-------
 Collected Folk Tales        |  9.99
 The Glass Orchard           | 12.99
 Data Structures Illustrated | 38.00
 Designing Small Systems     | 42.00
(4 rows)
```

## Differences in other databases

- `UNION` and `UNION ALL` work everywhere. **MySQL** has had `INTERSECT` and `EXCEPT` since version 8.0.31.
- **Oracle** uses `MINUS`, and accepts `EXCEPT` from version 21c.
- **SQL Server** and **SQLite** do not support `INTERSECT ALL` and `EXCEPT ALL`.
- **SQLite** gives `INTERSECT` no priority, and evaluates everything from left to right.

## Common mistakes

- **Using `UNION` by habit** and losing genuine repeats.
- **Columns in a different order** in the two queries.
- **Using `SELECT *`.**
- **Mixing operations without parentheses.**
- **Using several `UNION ALL` queries on one table** where a single query with `CASE` or `FILTER` would read it once.

## Interview questions

<details>
<summary><strong>1. What is the difference between <code>UNION</code> and <code>UNION ALL</code>?</strong></summary>

`UNION ALL` returns all rows of both queries. `UNION` removes repeated rows, also those repeated within one query, at the cost of a sort or hash. Prefer `UNION ALL` unless you need the removal.

</details>

<details>
<summary><strong>2. When would you use a union instead of a join?</strong></summary>

To put similar rows from different sources into one list, for example events from several tables or current and archived orders. A join combines *related* rows into wider ones.

</details>

<details>
<summary><strong>3. How do you compare the contents of two tables?</strong></summary>

`(A EXCEPT ALL B) UNION ALL (B EXCEPT ALL A)`, with the columns listed explicitly. An empty result means that they have the same rows with the same frequency. To see *what* differs, use a full join on the key and compare the columns with `IS DISTINCT FROM`.

</details>

<details>
<summary><strong>4. How do the set operations treat <code>NULL</code>?</strong></summary>

As equal to another `NULL`, like `DISTINCT` and `GROUP BY` do. So `EXCEPT` is safe where `NOT IN` is not.

</details>

## Exercises

**1.** List all cities of customers and all countries of authors in one column called `place`, without repeats or `NULL`, together with a column that says which kind it is. How many are there of each kind?

<details>
<summary>Show answer</summary>

```sql
SELECT kind, count(*) AS places
FROM (
    SELECT 'city' AS kind, city AS place FROM customers WHERE city IS NOT NULL
    UNION
    SELECT 'country', country FROM authors WHERE country IS NOT NULL
) AS p
GROUP BY kind
ORDER BY kind;
```

```text
  kind   | places
---------+--------
 city    |      7
 country |      7
(2 rows)
```

`UNION` is right here, since two customers live in London and two authors come from the same country.

</details>

**2.** Which customers have ordered *and* reviewed, but have no order in the status `shipped`? Use only set operations, and return the ids.

<details>
<summary>Show answer</summary>

```sql
(SELECT customer_id FROM orders
 INTERSECT
 SELECT customer_id FROM reviews)
EXCEPT
SELECT customer_id FROM orders WHERE status = 'shipped'
ORDER BY customer_id;
```

```text
 customer_id
-------------
           2
           3
           5
           6
(4 rows)
```

The parentheses are not required, since `INTERSECT` comes first, but they save the reader from having to know that.

</details>

**3.** This report gives a total that is slightly too low. Why?

```text
SELECT sum(amount) FROM (
    SELECT amount FROM card_payments
    UNION
    SELECT amount FROM wallet_payments
) AS p;
```

<details>
<summary>Show answer</summary>

`UNION` removes equal amounts. Any two payments of the same amount, by card or wallet, are counted once. `UNION ALL` is correct.

</details>

## Summary

- Set operations combine rows, and match columns by position.
- `UNION ALL` keeps everything and should be your default. `UNION` removes repeats.
- `INTERSECT` finds shared rows, and `EXCEPT` finds missing ones. Both treat `NULL`s as equal.
- `EXCEPT ALL` in both directions proves that two queries agree.
- `INTERSECT` is evaluated first. Use parentheses.

---

Previous: [EXISTS, IN, ANY and ALL](03-exists-in-any-and-all.md) | [Module 8 contents](README.md) | Next: [Common Table Expressions](05-common-table-expressions.md)
