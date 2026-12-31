# Outer Joins

Previous: [Inner Joins](01-inner-joins.md) | [Module 7 contents](README.md) | Next: [Self and Cross Joins](03-self-and-cross-joins.md)

An inner join drops everything that has no partner. Often those are the rows you care about most: customers who never ordered, products that never sold, payments without an order. An **outer join** keeps them, and fills the missing side with `NULL`.

**You will learn to:**

- choose between left, right and full joins
- place conditions correctly in `ON` and `WHERE`
- count and add up correctly after a left join
- compare two lists with a full join

## The kinds of join

![Hiro has order 12, Jack has none, and order 13 has no customer. Each kind of join keeps different rows.](images/join-types.svg)

*Figure 1. The same four rows, joined in four ways.*

| Join | Keeps |
|---|---|
| `INNER JOIN` | Only matching pairs |
| `LEFT JOIN` | Pairs, and every other row of the table on the left |
| `RIGHT JOIN` | Pairs, and every other row of the table on the right |
| `FULL JOIN` | Pairs, and every other row of both |

"Left" is the table written before `JOIN`, and "right" the one after it. `OUTER` is an optional word: `LEFT OUTER JOIN` is the same as `LEFT JOIN`.

You may have seen joins explained with overlapping circles. Those diagrams describe sets, and hide the most important fact: that a row with several partners is *repeated*. Think in rows and pairs.

## LEFT JOIN

Show every customer, with their orders if they have any:

```sql
\pset null '(null)'
SELECT c.customer_id, c.first_name, o.order_id, o.status
FROM customers AS c
LEFT JOIN orders AS o ON o.customer_id = c.customer_id
WHERE c.customer_id >= 7
ORDER BY c.customer_id;
```

```text
Null display is "(null)".
 customer_id | first_name | order_id | status
-------------+------------+----------+---------
           7 | Grace      |       10 | shipped
           8 | Hiro       |       12 | shipped
           9 | Isabel     |   (null) | (null)
          10 | Jack       |   (null) | (null)
(4 rows)
```

Isabel and Jack have no orders, so all columns of `orders` are `NULL` in their rows.

This is by far the most common outer join. Put the table whose rows must all appear first: "all *customers*, with ...".

`RIGHT JOIN` does the same with the sides exchanged. Most people find left joins easier to read, and rewrite `a RIGHT JOIN b` as `b LEFT JOIN a`.

## The condition trap

You want a list of all customers, with their *pending* orders. Where does the condition on the status go?

![With the condition in ON, all three customers are kept. With the condition in WHERE, only Daniel remains.](images/on-and-where.svg)

*Figure 2. The same condition in two places.*

**In `ON`**, it is part of the matching. Customers without a pending order find no partner and are kept with `NULL`:

```sql
\pset null '(null)'
SELECT c.first_name, o.order_id, o.status
FROM customers AS c
LEFT JOIN orders AS o ON o.customer_id = c.customer_id
                     AND o.status = 'pending'
WHERE c.customer_id IN (4, 5, 9)
ORDER BY c.customer_id;
```

```text
Null display is "(null)".
 first_name | order_id | status
------------+----------+---------
 Daniel     |       14 | pending
 Elena      |   (null) | (null)
 Isabel     |   (null) | (null)
(3 rows)
```

**In `WHERE`**, it is applied after the join. Elena's only order has been delivered, so the condition is false for that row. Isabel's row is filled with `NULL`, so the condition is unknown. Both are removed:

```sql
SELECT c.first_name, o.order_id, o.status
FROM customers AS c
LEFT JOIN orders AS o ON o.customer_id = c.customer_id
WHERE c.customer_id IN (4, 5, 9)
  AND o.status = 'pending'
ORDER BY c.customer_id;
```

```text
 first_name | order_id | status
------------+----------+---------
 Daniel     |       14 | pending
(1 row)
```

The left join has become an inner join. This is one of the most common mistakes in SQL, and easy to introduce when adding "just one more filter" to an existing query. The rule:

- Conditions on the **right** table of a left join go in `ON`.
- Conditions on the **left** table go in `WHERE`.

A condition on the left table placed in `ON` surprises people in the opposite way. It does not remove any rows. It only prevents them from finding a partner.

### The one exception

`WHERE right_table.key IS NULL` is used deliberately, to find rows *without* a partner:

```sql
SELECT b.book_id, b.title
FROM books AS b
LEFT JOIN order_items AS oi ON oi.book_id = b.book_id
WHERE oi.order_id IS NULL;
```

```text
 book_id |        title
---------+---------------------
      12 | The Quiet Algorithm
(1 row)
```

Test a column that can never be `NULL` in a real row, such as part of the primary key. Otherwise you cannot tell "no partner" from "a partner with a missing value". [Semi and Anti Joins](05-semi-and-anti-joins.md) compares this with `NOT EXISTS`, which says the same more directly.

## Counting after a left join

```sql
SELECT c.first_name,
       count(*) AS wrong,
       count(o.order_id) AS orders,
       coalesce(max(o.ordered_at)::date::text, 'never') AS last_order
FROM customers AS c
LEFT JOIN orders AS o ON o.customer_id = c.customer_id
WHERE c.customer_id IN (1, 8, 9)
GROUP BY c.customer_id
ORDER BY c.customer_id;
```

```text
 first_name | wrong | orders | last_order
------------+-------+--------+------------
 Asha       |     3 |      3 | 2025-07-04
 Hiro       |     1 |      1 | 2025-07-15
 Isabel     |     1 |      0 | never
(3 rows)
```

Isabel has one result row and no orders. `count(*)` counts the row. `count(o.order_id)` counts values, and skips the `NULL`.

Decide for every column of the right table what should be shown when there is no partner: 0 for a sum, "never" for a date, or simply nothing.

## FULL JOIN

A full join keeps the unmatched rows of both sides. Its main use is **comparing two lists**: last month's stock with this month's, or your payments with those in the bank's file. Suppose the bank's file contains three payments since 20 June:

```sql
\pset null '(null)'
SELECT order_id,
       p.amount AS our_amount,
       b.amount AS bank_amount,
       CASE
           WHEN b.order_id IS NULL THEN 'missing at the bank'
           WHEN p.order_id IS NULL THEN 'unknown to us'
           WHEN p.amount <> b.amount THEN 'different amount'
           ELSE 'ok'
       END AS result
FROM (
    SELECT order_id, amount
    FROM payments
    WHERE status = 'paid' AND processed_at >= '2025-06-20 00:00+00'
) AS p
FULL JOIN (
    VALUES (10, 76.50), (12, 57.25), (99, 20.00)
) AS b (order_id, amount) USING (order_id)
ORDER BY order_id;
```

```text
Null display is "(null)".
 order_id | our_amount | bank_amount |       result
----------+------------+-------------+---------------------
       10 |      76.50 |       76.50 | ok
       11 |      18.00 |      (null) | missing at the bank
       12 |      52.75 |       57.25 | different amount
       99 |     (null) |       20.00 | unknown to us
(4 rows)
```

One query finds all three kinds of difference. `USING` is helpful in a full join, because the merged `order_id` takes its value from whichever side has one. With `ON`, you would write `coalesce(p.order_id, b.order_id)`.

Conditions deserve care here. Any filter on one side in `WHERE` removes the rows that exist only on the other. Filter each side in a subquery first, as above.

## Do you need an outer join?

Do not write `LEFT JOIN` everywhere "to be safe". It suggests to readers that rows may be missing, and limits the planner's freedom to reorder joins. Ask whether a partner can be absent:

| Situation | Join |
|---|---|
| The foreign key is `NOT NULL`, such as an order item's order | `JOIN` |
| The foreign key can be `NULL`, such as an order's customer | `LEFT JOIN`, unless those rows are not wanted |
| From a "one" to its "many", such as a customer's orders | `LEFT JOIN`, if those with none should appear |

## Differences in other databases

- **MySQL** has no `FULL JOIN`. Combine a left join with the unmatched rows of the other side, using `UNION ALL`.
- **SQLite** has supported `RIGHT` and `FULL JOIN` since version 3.39 (2022).
- **PostgreSQL** can carry out a full join only if the condition uses an equality that can be hashed or sorted. A condition such as `a.x < b.x` gives an error.

## Common mistakes

- **Filtering the right table in `WHERE`.**
- **Using `count(*)`** to count partners.
- **Following a left join with an inner join** that needs the optional table. It discards the rows again (see [Multi-Table Joins](04-multi-table-joins.md)).
- **Testing a nullable column with `IS NULL`** to find missing partners.
- **Using `LEFT JOIN` by habit.**

## Interview questions

<details>
<summary><strong>1. What is the difference between an inner join and a left join?</strong></summary>

An inner join returns only matching pairs. A left join returns those, plus each row of the left table that has no partner, with `NULL` in the columns of the right table.

</details>

<details>
<summary><strong>2. You add <code>WHERE o.status = 'paid'</code> to a query with <code>LEFT JOIN orders o</code>. What happens?</strong></summary>

Rows without a partner have `NULL` in `o.status`, so the condition is unknown and they are removed. The left join now behaves as an inner join. To keep all rows of the left table, move the condition into `ON`.

</details>

<details>
<summary><strong>3. When would you use a full join?</strong></summary>

To compare two data sets and find entries that exist in only one of them, or that differ: reconciling payments with a bank statement, checking a migration, or combining two reports by month when each may lack some months.

</details>

<details>
<summary><strong>4. How do you list all products with their number of sales, including zero?</strong></summary>

`SELECT p.product_id, count(s.sale_id) FROM products p LEFT JOIN sales s ON s.product_id = p.product_id GROUP BY p.product_id`. Count a non-nullable column of the sales table. Conditions on sales, such as a date range, go in `ON`.

</details>

## Exercises

**1.** List every author with the number of their books, including authors who have none.

<details>
<summary>Show answer</summary>

```sql
SELECT a.name, count(ba.book_id) AS books
FROM authors AS a
LEFT JOIN book_authors AS ba ON ba.author_id = a.author_id
GROUP BY a.author_id
ORDER BY books DESC, a.name;
```

```text
     name     | books
--------------+-------
 Kenji Mori   |     2
 Lucia Romano |     2
 Meera Nair   |     2
 Olivia Grant |     2
 Thomas Reed  |     2
 Hannah Weiss |     1
 Pavel Novak  |     1
 Samuel Okoro |     1
 Ruth Adler   |     0
(9 rows)
```

</details>

**2.** Show all orders placed since 1 July 2025 with the customer's first name, or "guest".

<details>
<summary>Show answer</summary>

```sql
SELECT o.order_id, coalesce(c.first_name, 'guest') AS customer
FROM orders AS o
LEFT JOIN customers AS c ON c.customer_id = o.customer_id
WHERE o.ordered_at >= '2025-07-01 00:00+00'
ORDER BY o.order_id;
```

```text
 order_id | customer
----------+----------
       11 | Asha
       12 | Hiro
       13 | guest
       14 | Daniel
(4 rows)
```

`orders` is on the left because all *orders* must appear. The date condition concerns the left table, so `WHERE` is right.

</details>

**3.** For books 1 to 4, show the number of five-star reviews, including zero.

<details>
<summary>Show answer</summary>

```sql
SELECT b.title, count(r.review_id) AS five_stars
FROM books AS b
LEFT JOIN reviews AS r ON r.book_id = b.book_id
                      AND r.rating = 5
WHERE b.book_id <= 4
GROUP BY b.book_id
ORDER BY b.book_id;
```

```text
          title          | five_stars
-------------------------+------------
 The Silent Harbour      |          1
 Queries in Practice     |          1
 A Winter in Kyoto       |          0
 Designing Small Systems |          1
(4 rows)
```

With `r.rating = 5` in `WHERE`, book 3 would be missing. An alternative is to join all reviews and use `count(*) FILTER (WHERE r.rating = 5)`.

</details>

## Summary

- A left join keeps every row of the first table and fills missing partners with `NULL`.
- Conditions on the optional table go in `ON`. In `WHERE` they turn the join into an inner join.
- Count a column of the optional table, not `*`.
- A full join is the tool for comparing two lists.
- Use an outer join when a partner can be missing, not by default.

---

Previous: [Inner Joins](01-inner-joins.md) | [Module 7 contents](README.md) | Next: [Self and Cross Joins](03-self-and-cross-joins.md)
