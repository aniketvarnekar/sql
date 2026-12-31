# HAVING

Previous: [GROUP BY](02-group-by.md) | [Module 6 contents](README.md) | Next: [FILTER and Conditional Aggregation](04-filter-and-conditional-aggregation.md)

`WHERE` chooses rows. `HAVING` chooses *groups*, after the aggregates have been calculated. The syntax takes a minute to learn. What makes the clause worth a chapter is the kind of question it can answer: customers who bought *both* of two books, orders in which *every* item meets a condition, values that occur *more than once*.

**You will learn to:**

- filter groups by their aggregates
- decide which condition belongs in `WHERE` and which in `HAVING`
- find rows that satisfy "both", "all" and "none" conditions
- find duplicates and inconsistencies in data

## Filtering groups

Which books have at least two reviews, with an average rating of 4 or more?

```sql
SELECT book_id,
       count(*) AS reviews,
       round(avg(rating), 2) AS average_rating
FROM reviews
GROUP BY book_id
HAVING count(*) >= 2
   AND avg(rating) >= 4
ORDER BY average_rating DESC, book_id;
```

```text
 book_id | reviews | average_rating
---------+---------+----------------
       2 |       3 |           4.33
       1 |       2 |           4.00
(2 rows)
```

The aggregates in `HAVING` do not need to appear in the `SELECT` list. Aliases cannot be used, because `HAVING` is evaluated before `SELECT` ([Logical Execution Order](../04-query-fundamentals/07-logical-execution-order.md)). Repeat the aggregate. PostgreSQL calculates it only once.

## WHERE or HAVING?

```mermaid
flowchart LR
    A["All rows"] --> B["WHERE<br/>is this row wanted?"]
    B --> C["GROUP BY<br/>form groups"]
    C --> D["HAVING<br/>is this group wanted?"]
    D --> E["Result"]
```

Ask what the condition is about:

| The condition concerns | Example | Clause |
|---|---|---|
| One row by itself | The payment's status is `paid` | `WHERE` |
| The group as a whole | The customer has more than three payments | `HAVING` |

Many queries need both. Which payment methods brought in more than 50 in *successful* payments?

```sql
SELECT method, count(*) AS payments, sum(amount) AS total
FROM payments
WHERE status = 'paid'
GROUP BY method
HAVING sum(amount) > 50
ORDER BY total DESC;
```

```text
 method | payments | total
--------+----------+--------
 card   |        7 | 353.46
 wallet |        4 | 115.98
(2 rows)
```

Moving a condition between the two clauses can change the *meaning*. Compare these:

```sql
SELECT customer_id, count(*) AS orders
FROM orders
WHERE status = 'delivered'
GROUP BY customer_id
HAVING count(*) >= 2
ORDER BY customer_id;

SELECT customer_id, count(*) AS orders
FROM orders
WHERE customer_id IS NOT NULL
GROUP BY customer_id
HAVING count(*) >= 2 AND bool_or(status = 'delivered')
ORDER BY customer_id;
```

```text
 customer_id | orders
-------------+--------
           1 |      2
           2 |      2
(2 rows)

 customer_id | orders
-------------+--------
           1 |      3
           2 |      2
(2 rows)
```

The first finds customers with at least two *delivered* orders, and counts only those. The second finds customers with at least two orders of any kind, of which at least one was delivered. Asha (customer 1) has 2 in the first and 3 in the second. Neither is wrong. They answer different questions, and the words "with two orders" do not say which one is meant.

A condition on a grouped column, such as `HAVING method = 'card'`, is allowed. It gives the same result as in `WHERE`, and PostgreSQL even moves it there by itself. Write it in `WHERE` anyway, where readers expect it.

## Both, all and none

These questions look difficult because they concern several rows at once. The pattern is always the same: group by the thing you are looking for, and test the group.

### Customers who bought both books

```sql
SELECT o.customer_id
FROM orders AS o
JOIN order_items AS oi ON oi.order_id = o.order_id
WHERE oi.book_id IN (2, 4)
  AND o.customer_id IS NOT NULL
GROUP BY o.customer_id
HAVING count(DISTINCT oi.book_id) = 2
ORDER BY o.customer_id;
```

```text
 customer_id
-------------
           2
           7
(2 rows)
```

`WHERE` keeps only purchases of books 2 and 4, and `HAVING` requires that both occur. `DISTINCT` is essential. Without it, someone who bought book 2 twice would qualify.

The tempting `WHERE book_id = 2 AND book_id = 4` returns nothing. It asks for a *single row* with two different values.

### Groups in which every row qualifies

Which books received only ratings of 4 or higher?

```sql
SELECT book_id, array_agg(rating ORDER BY rating) AS ratings
FROM reviews
GROUP BY book_id
HAVING min(rating) >= 4
ORDER BY book_id;
```

```text
 book_id | ratings
---------+---------
       2 | {4,4,5}
       4 | {5}
       6 | {5}
       7 | {4}
       9 | {4}
(5 rows)
```

If the lowest is at least 4, all are. `bool_and(rating >= 4)` expresses the same directly, and works for any condition. A `WHERE rating >= 4` would be wrong: it would remove the bad reviews, and then report the book as having only good ones.

### Groups in which no row qualifies

Which customers bought books, but never book 2?

```sql
SELECT o.customer_id
FROM orders AS o
JOIN order_items AS oi ON oi.order_id = o.order_id
WHERE o.customer_id IS NOT NULL
GROUP BY o.customer_id
HAVING count(*) FILTER (WHERE oi.book_id = 2) = 0
ORDER BY o.customer_id;
```

```text
 customer_id
-------------
           3
           5
           6
           8
(4 rows)
```

`FILTER` limits what one aggregate counts, and is the subject of the next chapter. This lists only customers with at least one order. Customers who never bought *anything* have no group. If they should be included, use `NOT EXISTS` ([Module 7](../07-joins/05-semi-and-anti-joins.md#anti-join-does-no-match-exist)).

## Checking data

`HAVING` is the standard tool for finding what should not exist.

**Duplicates.** Are there books with the same price?

```sql
SELECT price, count(*) AS books, string_agg(title, ', ' ORDER BY title) AS titles
FROM books
GROUP BY price
HAVING count(*) > 1
ORDER BY price;
```

```text
 price | books |                titles
-------+-------+---------------------------------------
 12.99 |     2 | The Glass Orchard, The Silent Harbour
 18.00 |     2 | A Winter in Kyoto, Rivers of Lagos
(2 rows)
```

**Totals that disagree.** Does the stock of each book match the sum of its movements?

```sql
SELECT b.book_id, b.stock, sum(m.change) AS movements
FROM books AS b
JOIN stock_movements AS m ON m.book_id = b.book_id
GROUP BY b.book_id
HAVING b.stock <> sum(m.change);
```

```text
 book_id | stock | movements
---------+-------+-----------
(0 rows)
```

No rows means no differences. (A book without any movements would be missed by this join. A left join with `coalesce(sum(m.change), 0)` covers that case too.) Queries of this kind are worth running regularly, as automatic checks on the health of your data.

## HAVING without GROUP BY

Without `GROUP BY`, the whole table is one group, which `HAVING` keeps or discards. The result has one row or none:

```sql
SELECT count(*) AS sold_out
FROM books
WHERE stock = 0
HAVING count(*) > 5;
```

```text
 sold_out
----------
(0 rows)
```

Occasionally this is useful for alerts: a scheduled query that returns a row only when something needs attention.

## Differences in other databases

`HAVING` is standard. MySQL and SQLite accept aliases in it. MySQL also accepts `HAVING` on ordinary columns without any grouping, as a second `WHERE`. This does not work elsewhere.

## Common mistakes

- **Using an alias in `HAVING`.**
- **Filtering rows in `WHERE` when the question is about all of them**, as in "only good ratings".
- **Writing `x = 1 AND x = 2`** to find something that has both.
- **Forgetting `DISTINCT` when counting matches for "both".**
- **Forgetting that groups with no rows never reach `HAVING`.** `HAVING count(*) = 0` finds nothing.

## Interview questions

<details>
<summary><strong>1. What is the difference between <code>WHERE</code> and <code>HAVING</code>?</strong></summary>

`WHERE` is applied to rows before grouping and cannot contain aggregates. `HAVING` is applied to groups after aggregation. A condition on individual rows belongs in `WHERE`, which reduces the work of grouping and makes the intention clear.

</details>

<details>
<summary><strong>2. How do you find customers who bought both product A and product B?</strong></summary>

Filter to the two products, group by customer, and require `count(DISTINCT product_id) = 2`. Alternatives are two `EXISTS` conditions, or an `INTERSECT` of two queries. The grouped form extends easily to a longer list. This type of problem is known as relational division.

</details>

<details>
<summary><strong>3. Why does <code>HAVING count(*) = 0</code> never return anything?</strong></summary>

A group exists only because at least one row belongs to it, so its count is at least 1. To find items without related rows, use `NOT EXISTS`, or a left join with `HAVING count(child.id) = 0`.

</details>

<details>
<summary><strong>4. Can <code>HAVING</code> be used without <code>GROUP BY</code>?</strong></summary>

Yes. The entire result of `WHERE` is then one group, and the query returns one row if the condition holds and none otherwise.

</details>

## Exercises

**1.** Find orders with more than one kind of book and a total of more than 50.

<details>
<summary>Show answer</summary>

```sql
SELECT order_id,
       count(*) AS kinds,
       sum(quantity * unit_price) AS total
FROM order_items
GROUP BY order_id
HAVING count(*) > 1
   AND sum(quantity * unit_price) > 50
ORDER BY total DESC;
```

```text
 order_id | kinds | total
----------+-------+-------
        6 |     3 | 92.48
       14 |     2 | 81.99
       10 |     2 | 76.50
        9 |     2 | 62.00
       12 |     2 | 52.75
(5 rows)
```

The primary key is `(order_id, book_id)`, so each row of an order is a different book, and `count(*)` is enough.

</details>

**2.** Which orders have a failed payment *and* a successful one? Which have only failed ones?

<details>
<summary>Show answer</summary>

```sql
SELECT order_id,
       bool_or(status = 'paid') AS eventually_paid
FROM payments
GROUP BY order_id
HAVING bool_or(status = 'failed')
ORDER BY order_id;
```

```text
 order_id | eventually_paid
----------+-----------------
        6 | t
       13 | f
(2 rows)
```

Order 6 failed and was then paid. Order 13 has only failed, so somebody should contact the customer.

</details>

**3.** Find customers who bought books 3 and 10 and nothing else.

<details>
<summary>Show answer</summary>

```sql
SELECT o.customer_id
FROM orders AS o
JOIN order_items AS oi ON oi.order_id = o.order_id
WHERE o.customer_id IS NOT NULL
GROUP BY o.customer_id
HAVING count(DISTINCT oi.book_id) = 2
   AND bool_and(oi.book_id IN (3, 10))
ORDER BY o.customer_id;
```

```text
 customer_id
-------------
           3
           8
(2 rows)
```

There is no `WHERE` on the book this time. Filtering to 3 and 10 first would hide the other purchases that should disqualify someone.

</details>

## Summary

- `WHERE` filters rows before grouping, and `HAVING` filters groups after it.
- For "both", filter to the candidates and count distinct matches.
- For "all", use `bool_and` or `min`, and do not remove the failing rows first.
- For "none", use a filtered count of 0. Groups without rows need `NOT EXISTS`.
- `HAVING` is ideal for finding duplicates and inconsistencies.

---

Previous: [GROUP BY](02-group-by.md) | [Module 6 contents](README.md) | Next: [FILTER and Conditional Aggregation](04-filter-and-conditional-aggregation.md)
