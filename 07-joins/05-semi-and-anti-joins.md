# Semi and Anti Joins

Previous: [Multi-Table Joins](04-multi-table-joins.md) | [Module 7 contents](README.md) | Next: [Lateral Joins](06-lateral-joins.md)

Sometimes you do not want anything *from* the other table. You only want to know whether a match exists: customers who have ordered, books that were never reviewed. Using an ordinary join for this creates duplicates that you then have to remove. A **semi join** keeps rows that have a match, and an **anti join** keeps rows that have none. Neither ever repeats a row.

**You will learn to:**

- test for a match with `EXISTS` and `IN`
- test for the absence of a match with `NOT EXISTS`
- choose between these and the join-based alternatives

There is no `SEMI JOIN` keyword in PostgreSQL. These are names for operations, which you request with `EXISTS`, `IN` or their opposites. [Module 8](../08-subqueries-ctes-and-set-operations/03-exists-in-any-and-all.md) looks at them again as subqueries. Here we treat them as joins.

## Semi join: does a match exist?

Which customers have bought a travel book (category 6)? With a join:

```sql
SELECT c.customer_id, c.first_name
FROM customers AS c
JOIN orders AS o ON o.customer_id = c.customer_id
JOIN order_items AS oi ON oi.order_id = o.order_id
JOIN books AS b ON b.book_id = oi.book_id
WHERE b.category_id = 6
ORDER BY c.customer_id;
```

```text
 customer_id | first_name
-------------+------------
           1 | Asha
           3 | Chloe
           3 | Chloe
           8 | Hiro
           8 | Hiro
(5 rows)
```

Chloe and Hiro each bought two travel books, so they are listed twice. With `EXISTS`, the question is asked once per customer:

```sql
SELECT c.customer_id, c.first_name
FROM customers AS c
WHERE EXISTS (
    SELECT 1
    FROM orders AS o
    JOIN order_items AS oi ON oi.order_id = o.order_id
    JOIN books AS b ON b.book_id = oi.book_id
    WHERE o.customer_id = c.customer_id
      AND b.category_id = 6
)
ORDER BY c.customer_id;
```

```text
 customer_id | first_name
-------------+------------
           1 | Asha
           3 | Chloe
           8 | Hiro
(3 rows)
```

The subquery refers to `c.customer_id` from the outer query. For each customer, `EXISTS` is true if the subquery would return at least one row. What it returns does not matter, which is why people write `SELECT 1`.

### Why not DISTINCT?

`SELECT DISTINCT` on the first query gives the same list. It is still the weaker choice:

- It creates all the duplicates first and then removes them, while a semi join can stop at the first match.
- It breaks as soon as you add an aggregate, or a column that differs between the duplicates.
- It hides the intention. `EXISTS` says "has bought", and a join says "with everything they bought".

### IN

`IN` with a subquery is the other way to write a semi join:

```sql
SELECT title
FROM books
WHERE book_id IN (SELECT book_id FROM reviews WHERE rating = 5)
ORDER BY title;
```

```text
          title
-------------------------
 Bread and Salt
 Designing Small Systems
 Queries in Practice
 The Silent Harbour
(4 rows)
```

Each book appears once, however many five-star reviews it has. PostgreSQL treats `IN` and `EXISTS` alike, and normally produces the same plan. Use `IN` for a simple list of values, and `EXISTS` when the condition involves several columns or tables.

## Anti join: does no match exist?

Which customers have never ordered?

```sql
SELECT c.customer_id, c.first_name
FROM customers AS c
WHERE NOT EXISTS (
    SELECT 1
    FROM orders AS o
    WHERE o.customer_id = c.customer_id
)
ORDER BY c.customer_id;
```

```text
 customer_id | first_name
-------------+------------
           9 | Isabel
          10 | Jack
(2 rows)
```

There are two other ways to express this, and one of them is dangerous.

### LEFT JOIN with IS NULL

```sql
SELECT c.customer_id, c.first_name
FROM customers AS c
LEFT JOIN orders AS o ON o.customer_id = c.customer_id
WHERE o.order_id IS NULL
ORDER BY c.customer_id;
```

```text
 customer_id | first_name
-------------+------------
           9 | Isabel
          10 | Jack
(2 rows)
```

This is correct, and common in older code and in MySQL. It asks the reader to work out that a missing partner is being tested, and goes wrong if you test a column that can be `NULL` in a real row.

It may also be slower. PostgreSQL 18 turns this form into a true anti join only if the tested column is the one used in the join, here `o.customer_id`. With `o.order_id`, it joins every pair first and then filters the result. `NOT EXISTS` avoids the question altogether.

### NOT IN

```sql
SELECT customer_id, first_name
FROM customers
WHERE customer_id NOT IN (SELECT customer_id FROM orders);
```

```text
 customer_id | first_name
-------------+------------
(0 rows)
```

No rows at all. Guest orders have a `NULL` customer, and `9 NOT IN (1, 2, NULL)` is unknown, never true. [Module 2](../02-relational-model/03-null-and-three-valued-logic.md) explains this in detail. **Do not use `NOT IN` with a subquery.** Even if the column is `NOT NULL` today, `NOT EXISTS` is as easy to write and stays correct.

## Seeing it in the plan

`EXPLAIN` confirms that these are joins, with methods of their own:

```sql
EXPLAIN (COSTS OFF)
SELECT c.first_name FROM customers AS c
WHERE EXISTS (SELECT 1 FROM orders AS o WHERE o.customer_id = c.customer_id);

EXPLAIN (COSTS OFF)
SELECT c.first_name FROM customers AS c
WHERE NOT EXISTS (SELECT 1 FROM orders AS o WHERE o.customer_id = c.customer_id);

EXPLAIN (COSTS OFF)
SELECT first_name FROM customers
WHERE customer_id NOT IN (SELECT customer_id FROM orders);
```

```text
                  QUERY PLAN
----------------------------------------------
 Hash Right Semi Join
   Hash Cond: (o.customer_id = c.customer_id)
   ->  Seq Scan on orders o
   ->  Hash
         ->  Seq Scan on customers c
(5 rows)

                  QUERY PLAN
----------------------------------------------
 Hash Anti Join
   Hash Cond: (c.customer_id = o.customer_id)
   ->  Seq Scan on customers c
   ->  Hash
         ->  Seq Scan on orders o
(5 rows)

                          QUERY PLAN
---------------------------------------------------------------
 Seq Scan on customers
   Filter: (NOT (ANY (customer_id = (hashed SubPlan 1).col1)))
   SubPlan 1
     ->  Seq Scan on orders
(4 rows)
```

The first is a semi join and the second an anti join. The third, with `NOT IN`, is no join at all: the subquery's result is built first, and every row is then checked against it. With small lists this is fast. When the list no longer fits into the memory allowed for it, PostgreSQL falls back to searching the entire list for each row, and the query may take hours. That is a second reason to avoid it.

## Choosing a form

| Question | Write |
|---|---|
| Does a match exist? | `EXISTS`, or `IN` for a simple list |
| Does no match exist? | `NOT EXISTS` |
| I need columns from the match | `JOIN` |
| I need *how many* matches | Join and `GROUP BY`, or a subquery with `count` |
| I need *one particular* match, such as the latest | [Lateral join](06-lateral-joins.md) |

Do not test for existence by counting. `WHERE (SELECT count(*) FROM orders ...) > 0` has to find every match before it can answer, and `EXISTS` can stop at the first.

## Combining conditions

`EXISTS` conditions combine like any others. Who has ordered, but never written a review?

```sql
SELECT c.first_name
FROM customers AS c
WHERE EXISTS (SELECT 1 FROM orders AS o WHERE o.customer_id = c.customer_id)
  AND NOT EXISTS (SELECT 1 FROM reviews AS r WHERE r.customer_id = c.customer_id)
ORDER BY c.first_name;
```

```text
 first_name
------------
 Daniel
(1 row)
```

With ordinary joins, this would require a join, a left join, a null test and `DISTINCT`.

### All of them: a double negative

"Which books were reviewed by *every* customer from London?" SQL has no "for all". Turn it round: books for which *no* London customer exists who has *not* reviewed them:

```sql
SELECT b.title
FROM books AS b
WHERE NOT EXISTS (
    SELECT 1
    FROM customers AS c
    WHERE c.city = 'London'
      AND NOT EXISTS (
          SELECT 1
          FROM reviews AS r
          WHERE r.customer_id = c.customer_id
            AND r.book_id = b.book_id
      )
);
```

```text
        title
---------------------
 Queries in Practice
(1 row)
```

It takes a moment to read, but handles any number of customers. The alternative is to count, as in [HAVING](../06-aggregation/03-having.md#both-all-and-none). Be aware that if there were no customers in London, the double negative would return *every* book.

## Differences in other databases

`EXISTS` and `IN` are standard. Some analytical systems, such as DuckDB, Spark and ClickHouse, also have explicit `SEMI JOIN` and `ANTI JOIN` keywords. Old advice that `EXISTS` is faster than `IN`, or the reverse, came from systems that planned them differently. In current PostgreSQL, it does not apply to the positive forms.

## Common mistakes

- **Joining and then adding `DISTINCT`** when no column of the joined table is needed.
- **Using `NOT IN` with a subquery.**
- **Forgetting the link to the outer query.** `EXISTS (SELECT 1 FROM orders)` is true for everyone as soon as there is a single order.
- **Counting to test for existence.**
- **Testing a nullable column** in the left join form.

## Interview questions

<details>
<summary><strong>1. What is the difference between a semi join and an inner join?</strong></summary>

An inner join returns every matching pair, with columns from both tables, and repeats a row that has several partners. A semi join returns each row of the first table at most once, if at least one partner exists, and gives access only to that table's columns.

</details>

<details>
<summary><strong>2. Name three ways to find customers without orders. Which do you prefer?</strong></summary>

`NOT EXISTS` with a correlated subquery, `LEFT JOIN` with `WHERE o.order_id IS NULL`, and `NOT IN`. I prefer `NOT EXISTS`: it states the intention, is safe with `NULL`, and is planned as an anti join. `NOT IN` returns nothing if the subquery contains a `NULL`, and is planned less well.

</details>

<details>
<summary><strong>3. Is <code>EXISTS</code> faster than <code>IN</code>?</strong></summary>

In PostgreSQL, for the positive forms, generally not: both are turned into the same semi join. The difference lies between `NOT EXISTS`, which becomes an anti join, and `NOT IN`, which usually cannot because of its rules for `NULL`.

</details>

<details>
<summary><strong>4. Does it matter what you select inside <code>EXISTS</code>?</strong></summary>

No. Only the existence of a row matters. `SELECT 1`, `SELECT *` and even `SELECT` with an empty list are equivalent, and nothing is transferred.

</details>

## Exercises

**1.** Find books that have been sold but never reviewed.

<details>
<summary>Show answer</summary>

```sql
SELECT b.title
FROM books AS b
WHERE EXISTS (SELECT 1 FROM order_items AS oi WHERE oi.book_id = b.book_id)
  AND NOT EXISTS (SELECT 1 FROM reviews AS r WHERE r.book_id = b.book_id)
ORDER BY b.title;
```

```text
         title
-----------------------
 Collected Folk Tales
 The Glass Orchard
 The Last Cartographer
(3 rows)
```

</details>

**2.** Find reviews written by customers who never bought the book in question.

<details>
<summary>Show answer</summary>

```sql
SELECT r.review_id, r.customer_id, r.book_id
FROM reviews AS r
WHERE NOT EXISTS (
    SELECT 1
    FROM orders AS o
    JOIN order_items AS oi ON oi.order_id = o.order_id
    WHERE o.customer_id = r.customer_id
      AND oi.book_id = r.book_id
);
```

```text
 review_id | customer_id | book_id
-----------+-------------+---------
(0 rows)
```

None: every reviewer bought the book. This makes a good regular check on the data.

</details>

**3.** What does this return, and what did the author probably mean? `SELECT title FROM books WHERE EXISTS (SELECT 1 FROM reviews WHERE rating = 1);`

<details>
<summary>Show answer</summary>

The subquery does not mention `books`, so its answer is the same for every row: all books if any one-star review exists, and otherwise none. The author probably wanted books with a one-star review, which needs `AND reviews.book_id = books.book_id` inside the subquery.

</details>

## Summary

- A semi join keeps rows that have a match, and an anti join those that have none. Neither repeats rows.
- Use `EXISTS` or `IN` for the first, and `NOT EXISTS` for the second.
- Avoid `NOT IN` with a subquery, for correctness and for speed.
- "All" can be expressed as "none that does not".
- If you add `DISTINCT` to a join, ask whether you wanted `EXISTS`.

---

Previous: [Multi-Table Joins](04-multi-table-joins.md) | [Module 7 contents](README.md) | Next: [Lateral Joins](06-lateral-joins.md)
