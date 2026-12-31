# Inner Joins

Previous: [Statistical and Ordered-Set Aggregates](../06-aggregation/06-statistical-and-ordered-set-aggregates.md) | [Module 7 contents](README.md) | Next: [Outer Joins](02-outer-joins.md)

A well-designed database keeps each fact in one place, so customers, orders and books live in separate tables. A **join** puts them back together for a particular question. It is the operation that makes relational databases relational, and the one you will spend the most time getting right.

**You will learn to:**

- picture how a join matches rows
- write joins with `ON` and `USING`, and avoid `NATURAL JOIN`
- join on several columns, and on conditions other than equality
- recognise which rows an inner join leaves out

## How a join works

A join compares the rows of two tables, and produces **one result row for each pair that satisfies the condition**:

![Asha matches orders 1 and 3, and Ben matches order 2. Isabel and the guest order 7 have no partner.](images/inner-join.svg)

*Figure 1. Matching customers with orders.*

```sql
SELECT c.first_name, o.order_id, o.status
FROM customers AS c
JOIN orders AS o ON o.customer_id = c.customer_id
WHERE o.order_id <= 3
ORDER BY o.order_id;
```

```text
 first_name | order_id |  status
------------+----------+-----------
 Asha       |        1 | delivered
 Ben        |        2 | delivered
 Asha       |        3 | delivered
(3 rows)
```

The condition after `ON` says which rows belong together. Usually it compares a foreign key with the primary key it refers to.

Three consequences follow from the definition, and they explain nearly everything that surprises people about joins:

1. **A row with several partners appears several times.** Asha placed two of these orders, and is listed twice.
2. **A row without a partner disappears.** Isabel, who has never ordered, is not in the result. Neither is an order without a customer.
3. **`NULL` never matches**, not even another `NULL`, since a comparison with `NULL` is unknown.

`JOIN` is short for `INNER JOIN`. The order of the two tables makes no difference to the result of an inner join.

## How many rows will come out?

Before running a join, predict the number of rows. Look at the direction of the relationship:

| Join | Each row on the left matches | Rows in the result |
|---|---|---|
| `orders` to its customer | At most one customer | At most as many as there are orders |
| `customers` to their orders | Any number of orders | One for each matching order |

```sql
SELECT (SELECT count(*) FROM orders) AS orders,
       (SELECT count(*)
        FROM orders AS o
        JOIN customers AS c ON c.customer_id = o.customer_id) AS joined;
```

```text
 orders | joined
--------+--------
     14 |     12
(1 row)
```

Two orders were lost. They are the guest orders, whose `customer_id` is `NULL`. If this were a revenue report, their sales would be missing, and nothing would have warned you. The next chapter shows how to keep them.

## Writing the condition

### USING

If the column has the same name in both tables, `USING` is shorter:

```sql
SELECT order_id, o.status AS order_status, p.status AS payment_status
FROM orders AS o
JOIN payments AS p USING (order_id)
WHERE order_id IN (5, 6)
ORDER BY order_id, p.payment_id;
```

```text
 order_id | order_status | payment_status
----------+--------------+----------------
        5 | cancelled    | refunded
        6 | delivered    | failed
        6 | delivered    | paid
(3 rows)
```

`USING` also merges the two columns into one, so `order_id` needs no table name. Both `ON` and `USING` are good style. `ON` is more flexible, and this course mostly uses it.

### Never use NATURAL JOIN

`NATURAL JOIN` joins on *all* columns that have the same name. That sounds convenient. Here is what happens with the same two tables:

```sql
SELECT count(*) AS with_natural_join
FROM orders
NATURAL JOIN payments;
```

```text
 with_natural_join
-------------------
                 0
(1 row)
```

Both tables also have a column called `status`. The join therefore required the order's status to equal the payment's status, and "delivered" never equals "paid". There is no error, just an empty result. The query also changes meaning whenever somebody adds a column. State your conditions.

### The old comma syntax

In older code you will see tables separated by commas, with the condition in `WHERE`:

```text
SELECT c.first_name, o.order_id
FROM customers c, orders o
WHERE o.customer_id = c.customer_id;
```

This works, and is equally fast. Its weakness is that if you forget the condition, you get every combination of rows without any error. With `JOIN`, a missing `ON` is a syntax error. `JOIN` also keeps two different things apart: how tables are connected, and which rows you want.

## Joining on several columns

If a relationship consists of more than one column, compare all of them. Did customers review books they had actually bought?

```sql
SELECT r.review_id, r.customer_id, r.book_id, o.order_id
FROM reviews AS r
JOIN orders AS o ON o.customer_id = r.customer_id
JOIN order_items AS oi ON oi.order_id = o.order_id
                      AND oi.book_id = r.book_id
WHERE r.review_id <= 4
ORDER BY r.review_id;
```

```text
 review_id | customer_id | book_id | order_id
-----------+-------------+---------+----------
         1 |           1 |       1 |        1
         2 |           1 |       2 |        1
         3 |           2 |       4 |        2
         4 |           3 |       3 |        4
(4 rows)
```

The second join needs both parts: an item *of this order* and *for this book*. Leaving out the second condition would pair every review with everything that the customer ever bought.

## Conditions other than equality

A join condition can be any expression. A common case is finding the value that was valid at a certain time. What was the list price of each book on the day it was ordered?

```sql
SELECT o.order_id, o.ordered_at::date AS day, oi.unit_price, ph.price AS list_price
FROM orders AS o
JOIN order_items AS oi ON oi.order_id = o.order_id
JOIN price_history AS ph ON ph.book_id = oi.book_id
                        AND o.ordered_at::date >= ph.valid_from
                        AND (o.ordered_at::date < ph.valid_to OR ph.valid_to IS NULL)
WHERE oi.book_id = 2
ORDER BY o.order_id;
```

```text
 order_id |    day     | unit_price | list_price
----------+------------+------------+------------
        1 | 2025-03-02 |      29.99 |      29.99
        6 | 2025-05-06 |      34.50 |      34.50
       10 | 2025-06-21 |      34.50 |      34.50
       14 | 2025-07-22 |      34.50 |      34.50
(4 rows)
```

The price of book 2 changed in April, and each order is matched with the right period. This works because the periods of a book do not overlap. If they did, an order would match two prices and appear twice. [Range Types](../03-data-types/07-range-types.md) showed how to guarantee that.

Joins on ranges are called *non-equi joins*. They are harder for the database to carry out quickly than comparisons with `=`, so keep at least one equality in the condition where you can, like `book_id` here.

## ON or WHERE?

For an inner join, a filter gives the same result in either place. Use the convention that readers expect:

- `ON` describes how the tables are **connected**.
- `WHERE` describes which rows you **want**.

For outer joins the place matters a great deal, as the next chapter shows.

## Join on keys, not on names

It is tempting to join on whatever looks the same, such as a name or a title. Names are not unique and get misspelled. If two customers were called "Asha Rao", each would receive the other's orders as well. Join on keys. If two systems share no key, matching their records is a real task that needs checking, not a simple join.

## Differences in other databases

- `JOIN ... ON` is standard and works everywhere. `USING` is not available in SQL Server.
- **MySQL** treats `JOIN` without `ON` as a cross join and gives no error. **SQLite** does the same.
- **Oracle** code from before 2001 may use `(+)` in `WHERE` for outer joins.

## Common mistakes

- **Not noticing that rows without a partner have vanished.**
- **Leaving out part of a condition with several columns.**
- **Using `NATURAL JOIN`.**
- **Joining on names.**
- **Selecting a column that exists in both tables without saying which.** PostgreSQL reports it as ambiguous. Prefix every column.

## Interview questions

<details>
<summary><strong>1. What does an inner join return?</strong></summary>

One row for every pair of rows, one from each table, for which the condition is true. Rows without a partner are left out, and rows with several partners are repeated. `NULL` keys never match.

</details>

<details>
<summary><strong>2. Table A has 100 rows and table B has 50. How many rows can an inner join return?</strong></summary>

Anything from 0 to 5,000. If the join uses B's primary key, each row of A has at most one partner, so there are at most 100. If all rows had the same value in the join column, every combination would match, giving 5,000.

</details>

<details>
<summary><strong>3. What is the difference between <code>ON</code> and <code>USING</code>?</strong></summary>

`ON` accepts any condition. `USING (column)` is a short form for equality of columns with the same name, and returns that column once instead of twice. In a full join ([next chapter](02-outer-joins.md#full-join)), the merged column takes its value from whichever side has one.

</details>

<details>
<summary><strong>4. Why should you avoid <code>NATURAL JOIN</code>?</strong></summary>

It joins on every column name the tables have in common, which may include unrelated columns such as `status`, `name` or `created_at`. Adding a column to either table can silently change the result. The condition is also not visible to the reader.

</details>

## Exercises

**1.** List the titles and quantities of order 6.

<details>
<summary>Show answer</summary>

```sql
SELECT b.title, oi.quantity
FROM order_items AS oi
JOIN books AS b ON b.book_id = oi.book_id
WHERE oi.order_id = 6
ORDER BY b.title;
```

```text
            title            | quantity
-----------------------------+----------
 Collected Folk Tales        |        2
 Data Structures Illustrated |        1
 Queries in Practice         |        1
(3 rows)
```

</details>

**2.** How many rows does a join of `books` and `reviews` on `book_id` return? Work it out before running it. Then find how many different books are in the result.

<details>
<summary>Show answer</summary>

Every review belongs to exactly one book, and `book_id` is `NOT NULL`, so there is one row per review: 12.

```sql
SELECT count(*) AS joined_rows,
       count(DISTINCT b.book_id) AS different_books
FROM books AS b
JOIN reviews AS r ON r.book_id = b.book_id;
```

```text
 joined_rows | different_books
-------------+-----------------
          12 |               8
(1 row)
```

The number of rows happens to equal the number of books, which could easily mislead you. Only eight books have been reviewed.

</details>

**3.** Which books are sold for less than the average price of their category? Join `books` to a subquery that calculates the averages.

<details>
<summary>Show answer</summary>

```sql
SELECT b.title, b.price, round(a.average, 2) AS category_average
FROM books AS b
JOIN (
    SELECT category_id, avg(price) AS average
    FROM books
    GROUP BY category_id
) AS a ON a.category_id = b.category_id
      AND b.price < a.average
ORDER BY b.title;
```

```text
         title          | price | category_average
------------------------+-------+------------------
 Mountains Without Maps | 16.75 |            17.38
 The Glass Orchard      | 12.99 |            13.75
(2 rows)
```

You can join to a subquery as you would to a table. Most categories contain a single book, which cannot be below its own average.

</details>

## Summary

- An inner join returns one row per matching pair.
- Rows without a partner disappear, and rows with several partners are repeated.
- Predict the number of rows before you run a join.
- Use `ON` or `USING`, and never `NATURAL JOIN`.
- Join on complete keys, and use other conditions, such as periods, with care.

---

Previous: [Statistical and Ordered-Set Aggregates](../06-aggregation/06-statistical-and-ordered-set-aggregates.md) | [Module 7 contents](README.md) | Next: [Outer Joins](02-outer-joins.md)
