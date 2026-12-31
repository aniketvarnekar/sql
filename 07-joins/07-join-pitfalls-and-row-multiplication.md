# Join Pitfalls and Row Multiplication

Previous: [Lateral Joins](06-lateral-joins.md) | [Module 7 contents](README.md) | Next: [Scalar Subqueries and Derived Tables](../08-subqueries-ctes-and-set-operations/01-scalar-subqueries-and-derived-tables.md)

A query that fails with an error is a small problem. A query that returns a believable, wrong number is a large one, because someone will act on it. Most such numbers come from joins, in one of two ways: rows were **multiplied**, or rows were **lost**. This chapter shows how both happen, how to detect them, and how to write queries that are immune.

**You will learn to:**

- recognise the two shapes of query that multiply rows
- repair them by aggregating before joining
- check that a join has neither multiplied nor lost rows

## Multiplication 1: adding up the "one" side

How much stock do we hold of the reviewed books? The stock is a column of `books`. To keep the numbers easy to follow, look only at books 1 and 2:

```sql
SELECT sum(b.stock) AS wrong
FROM books AS b
JOIN reviews AS r ON r.book_id = b.book_id
WHERE b.book_id IN (1, 2);
```

```text
 wrong
-------
   155
(1 row)
```

Books 1 and 2 have 40 and 25 copies, which makes 65. After the join, each book is repeated once per review. Book 1 has two reviews and book 2 has three, so the sum became 2 × 40 + 3 × 25.

**After joining to a "many" side, never add up or average a column from the "one" side.**

The question only asked whether a review exists, so a semi join is right:

```sql
SELECT sum(b.stock) AS correct
FROM books AS b
WHERE b.book_id IN (1, 2)
  AND EXISTS (SELECT 1 FROM reviews AS r WHERE r.book_id = b.book_id);
```

```text
 correct
---------
      65
(1 row)
```

## Multiplication 2: two "many" sides

This is the case from [GROUP BY](../06-aggregation/02-group-by.md#joins-multiply-before-grouping). An order has several items *and* several payments. The two lists have nothing to do with each other, so the join pairs each item with each payment:

![Order 9 has two items and two payments. Joined, they give four rows, and both sums double from 62.00 to 124.00.](images/fan-out.svg)

*Figure 1. Two independent lists multiply each other.*

The danger is that most orders have a single payment and are correct. Only a few are affected, so the total is slightly too high, and nobody notices. Compare the full sums:

```sql
SELECT (SELECT sum(quantity * unit_price) FROM order_items) AS items_really,
       sum(oi.quantity * oi.unit_price) AS items_joined
FROM orders AS o
JOIN order_items AS oi ON oi.order_id = o.order_id
LEFT JOIN payments AS p ON p.order_id = o.order_id;
```

```text
 items_really | items_joined
--------------+--------------
       626.91 |       781.39
(1 row)
```

Only orders 6 and 9 have two payments. They are responsible for the whole difference.

## Why DISTINCT is not the answer

`sum(DISTINCT amount)` looks like a quick repair. It removes equal *amounts*, not repeated *rows*:

```sql
SELECT sum(DISTINCT line_total) AS with_distinct,
       sum(line_total) AS correct
FROM (
    SELECT quantity * unit_price AS line_total
    FROM order_items
    WHERE order_id IN (1, 8)
) AS t;
```

```text
 with_distinct | correct
---------------+---------
         57.48 |   70.47
(1 row)
```

Orders 1 and 8 each contain a copy of book 1 for 12.99. `DISTINCT` counts that amount once. Two different sales that happen to cost the same are merged.

`count(DISTINCT key)` *is* safe, because keys are unique. That is why it is acceptable for counts, but not for sums or averages.

## The repair: aggregate first, then join

Bring every "many" table down to one row per key before joining. Then nothing can be multiplied:

```sql
SELECT o.order_id,
       coalesce(i.total, 0) AS items_total,
       coalesce(p.paid, 0) AS paid,
       coalesce(i.total, 0) - coalesce(p.paid, 0) AS open_amount
FROM orders AS o
LEFT JOIN (
    SELECT order_id, sum(quantity * unit_price) AS total
    FROM order_items
    GROUP BY order_id
) AS i ON i.order_id = o.order_id
LEFT JOIN (
    SELECT order_id, sum(amount) AS paid
    FROM payments
    WHERE status = 'paid'
    GROUP BY order_id
) AS p ON p.order_id = o.order_id
WHERE o.order_id IN (6, 9, 13, 14)
ORDER BY o.order_id;
```

```text
 order_id | items_total | paid  | open_amount
----------+-------------+-------+-------------
        6 |       92.48 | 92.48 |        0.00
        9 |       62.00 | 62.00 |        0.00
       13 |        9.99 |     0 |        9.99
       14 |       81.99 |     0 |       81.99
(4 rows)
```

Each subquery is grouped by the column on which it is joined, so it has at most one row per order. This is the most important pattern in the chapter. There are three ways to write it:

| Form | Good for |
|---|---|
| Subqueries grouped by the key, as above | Reports over many rows |
| [Lateral](06-lateral-joins.md) subqueries with an aggregate | A few rows, with suitable indexes |
| Common table expressions ([Module 8](../08-subqueries-ctes-and-set-operations/05-common-table-expressions.md)) | Longer queries, in which the steps deserve names |

## Lost rows

The opposite mistake gives numbers that are too *low*. How rows disappear:

| Cause | Example | Remedy |
|---|---|---|
| Inner join, partner missing | Guest orders have no customer | `LEFT JOIN` |
| Filter on the optional table in `WHERE` | `WHERE p.status = 'paid'` after a left join | Move it to `ON` |
| Inner join after a left join | Through an optional table | Left joins to the end |
| `NULL` in the join column | `NULL = NULL` is unknown | `IS NOT DISTINCT FROM`, if they should match |
| Keys that look equal but are not | `'BK-01'` and `'bk-01 '` | Clean the data |

How much would a sales report miss if it used an inner join to `customers`?

```sql
SELECT sum(oi.quantity * oi.unit_price) AS all_orders,
       sum(oi.quantity * oi.unit_price) FILTER (WHERE c.customer_id IS NOT NULL) AS with_customer
FROM order_items AS oi
JOIN orders AS o ON o.order_id = oi.order_id
LEFT JOIN customers AS c ON c.customer_id = o.customer_id;
```

```text
 all_orders | with_customer
------------+---------------
     626.91 |        594.92
(1 row)
```

An inner join, perhaps added only to show a name, would have removed all guest sales from the report without a warning.

## Checking a join

These checks take a minute and find nearly every problem.

**1. Compare the row count with the number of distinct keys.** If one row should stand for one order, both must be equal:

```sql
SELECT count(*) AS rows, count(DISTINCT o.order_id) AS orders
FROM orders AS o
LEFT JOIN payments AS p ON p.order_id = o.order_id;
```

```text
 rows | orders
------+--------
   16 |     14
(1 row)
```

Sixteen rows for 14 orders: some are repeated.

**2. Find out which keys are repeated**, and look at them:

```sql
SELECT o.order_id, count(*) AS rows
FROM orders AS o
LEFT JOIN payments AS p ON p.order_id = o.order_id
GROUP BY o.order_id
HAVING count(*) > 1
ORDER BY o.order_id;
```

```text
 order_id | rows
----------+------
        6 |    2
        9 |    2
(2 rows)
```

**3. Compare totals with a query that has no joins.** The sum of all items is `SELECT sum(quantity * unit_price) FROM order_items`. If your report should cover everything, it must show the same total.

**4. Check that the column you join to is unique.** The table definition tells you: look for a primary key or `UNIQUE` constraint. If there is none, the table can contain duplicates, and one day it will. Constraints do not only protect the data. They tell you which joins are safe.

## A checklist

Before trusting a query with joins and totals:

1. What does one row of the result stand for?
2. For each join, can there be more than one partner? Can there be none?
3. Is there more than one "many" side?
4. Does every aggregate use columns from the *last* "many" table, or a subquery already grouped?
5. Do the totals agree with a simple query on one table?

## Common mistakes

- **Adding `DISTINCT` until the number looks right.**
- **Testing only with orders that have one payment.** Test data needs the awkward cases: none, one and several.
- **Adding a join for one more column to an existing report** without checking the totals again.
- **Joining to a table that should be unique, but has no constraint.**
- **Changing a left join to an inner join because it is "faster".**

## Interview questions

<details>
<summary><strong>1. A report shows higher revenue than the accounts. What do you check first?</strong></summary>

Whether a join repeats rows: a second "many" table such as payments, shipments or tags, or a lookup table with duplicate keys. Compare `count(*)` with `count(DISTINCT order_id)`, and the total with a sum over the item table alone. Then check which orders are included, such as cancelled ones, and how refunds and tax are treated.

</details>

<details>
<summary><strong>2. How do you combine totals from two child tables of the same parent?</strong></summary>

Aggregate each child table by the parent's key in its own subquery or common table expression, then left join both to the parent and wrap the totals in `coalesce`. Joining the child tables directly would create every combination for each parent.

</details>

<details>
<summary><strong>3. Why is <code>sum(DISTINCT amount)</code> not a valid fix for duplicates?</strong></summary>

It removes equal values, not repeated rows. Two different payments of the same amount would count once. It gives the right result only when all amounts happen to differ.

</details>

<details>
<summary><strong>4. How can constraints prevent wrong query results?</strong></summary>

A primary key or `UNIQUE` constraint on the join column guarantees at most one partner, so the join cannot multiply rows. A `NOT NULL` foreign key guarantees exactly one, so an inner join cannot lose rows. Without such guarantees, a query that is correct today can become wrong when the data changes.

</details>

## Exercises

**1.** This query should show the number of orders and of reviews for each customer. What is wrong with it? Test it for customer 2 and correct it.

```text
SELECT c.first_name, count(o.order_id), count(r.review_id)
FROM customers c
LEFT JOIN orders o ON o.customer_id = c.customer_id
LEFT JOIN reviews r ON r.customer_id = c.customer_id
GROUP BY c.customer_id;
```

<details>
<summary>Show answer</summary>

Ben has 2 orders and 3 reviews. The join makes 6 rows, and both counts show 6. Either count distinct keys, or aggregate first:

```sql
SELECT c.first_name,
       count(o.order_id) AS wrong_orders,
       count(r.review_id) AS wrong_reviews,
       count(DISTINCT o.order_id) AS orders,
       count(DISTINCT r.review_id) AS reviews
FROM customers AS c
LEFT JOIN orders AS o ON o.customer_id = c.customer_id
LEFT JOIN reviews AS r ON r.customer_id = c.customer_id
WHERE c.customer_id = 2
GROUP BY c.customer_id;
```

```text
 first_name | wrong_orders | wrong_reviews | orders | reviews
------------+--------------+---------------+--------+---------
 Ben        |            6 |             6 |      2 |       3
(1 row)
```

`count(DISTINCT ...)` on the keys is correct here. For a customer with 1,000 orders and 1,000 reviews, though, it would first build a million rows, so aggregating in subqueries scales better.

</details>

**2.** Show, for each book, the copies sold and the average rating, for books 1 to 3. Neither figure may be affected by the other table.

<details>
<summary>Show answer</summary>

```sql
SELECT b.title, s.copies, r.average_rating
FROM books AS b
LEFT JOIN (
    SELECT book_id, sum(quantity) AS copies
    FROM order_items
    GROUP BY book_id
) AS s ON s.book_id = b.book_id
LEFT JOIN (
    SELECT book_id, round(avg(rating), 2) AS average_rating
    FROM reviews
    GROUP BY book_id
) AS r ON r.book_id = b.book_id
WHERE b.book_id <= 3
ORDER BY b.book_id;
```

```text
        title        | copies | average_rating
---------------------+--------+----------------
 The Silent Harbour  |      2 |           4.00
 Queries in Practice |      5 |           4.33
 A Winter in Kyoto   |      4 |           3.00
(3 rows)
```

</details>

**3.** A table of exchange rates has the columns `currency`, `valid_on` and `rate`. A colleague joins payments to it on `currency` only, and the total grows enormously. Explain why, and describe the correct join.

<details>
<summary>Show answer</summary>

There is one rate per currency *and day*, so each payment is repeated for every day in the table. The join must also fix the day: `ON r.currency = p.currency AND r.valid_on = p.paid_on`. If rates are missing for weekends, use a lateral subquery for the latest rate on or before the payment's date. A primary key on `(currency, valid_on)` documents that both columns are needed.

</details>

## Summary

- A join to a "many" side repeats the "one" side. Do not add up its columns afterwards.
- Two "many" sides multiply each other. Aggregate each one before joining.
- `sum(DISTINCT ...)` does not repair a join.
- Inner joins, misplaced filters and `NULL` keys lose rows silently.
- Compare rows with distinct keys, and totals with a query without joins.

---

Previous: [Lateral Joins](06-lateral-joins.md) | [Module 7 contents](README.md) | Next: [Scalar Subqueries and Derived Tables](../08-subqueries-ctes-and-set-operations/01-scalar-subqueries-and-derived-tables.md)
