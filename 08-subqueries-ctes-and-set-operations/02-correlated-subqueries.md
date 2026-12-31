# Correlated Subqueries

Previous: [Scalar Subqueries and Derived Tables](01-scalar-subqueries-and-derived-tables.md) | [Module 8 contents](README.md) | Next: [EXISTS, IN, ANY and ALL](03-exists-in-any-and-all.md)

The subqueries of the previous chapter could be run on their own. A **correlated** subquery cannot, because it uses a column of the outer query. Its answer may be different for every row. That makes it expressive, and sometimes slow. It is also behind one of the most dangerous silent mistakes in SQL.

**You will learn to:**

- compare each row with its own group
- understand how a column name is resolved inside a subquery
- recognise a correlated subquery that is too slow, and rewrite it

## One answer per row

Which books cost more than the average *of their own category*? The average to compare with depends on the book:

```sql
SELECT b.title, b.category_id, b.price
FROM books AS b
WHERE b.price > (
    SELECT avg(x.price)
    FROM books AS x
    WHERE x.category_id = b.category_id
)
ORDER BY b.title;
```

```text
         title         | category_id | price
-----------------------+-------------+-------
 A Winter in Kyoto     |           6 | 18.00
 The Last Cartographer |           4 | 14.50
(2 rows)
```

The condition `x.category_id = b.category_id` is the correlation. `b` belongs to the outer query and `x` to the inner one. Both refer to `books`, so the aliases are essential.

![For each book, the subquery calculates the average of its category, and the book is kept if it costs more.](images/correlated-subquery.svg)

*Figure 1. The subquery is evaluated with the values of each outer row.*

In a programming language, this would be a loop with a function call inside:

```text
for each book b:
    average = average price of books where category_id = b.category_id
    if b.price > average: output b
```

## In the SELECT list

A correlated subquery is a compact way to add one figure from another table:

```sql
SELECT c.first_name,
       (SELECT count(*) FROM orders AS o WHERE o.customer_id = c.customer_id) AS orders,
       (SELECT count(*) FROM reviews AS r WHERE r.customer_id = c.customer_id) AS reviews
FROM customers AS c
WHERE c.customer_id IN (1, 2, 9)
ORDER BY c.customer_id;
```

```text
 first_name | orders | reviews
------------+--------+---------
 Asha       |      3 |       2
 Ben        |      2 |       3
 Isabel     |      0 |       0
(3 rows)
```

This has two advantages over joins. The two counts cannot multiply each other, and Isabel is kept with 0, since `count` over no rows is 0. Other aggregates, such as `sum`, give `NULL` in that case and need `coalesce`.

Each subquery can return only one value. For more columns or rows, use a [lateral join](../07-joins/06-lateral-joins.md).

## The latest row of each group

Show the last order of each customer. "Last" means that its time equals the maximum for the same customer:

```sql
SELECT o.customer_id, o.order_id, o.status
FROM orders AS o
WHERE o.ordered_at = (
    SELECT max(x.ordered_at)
    FROM orders AS x
    WHERE x.customer_id = o.customer_id
)
ORDER BY o.customer_id;
```

```text
 customer_id | order_id |  status
-------------+----------+-----------
           1 |       11 | shipped
           2 |        6 | delivered
           3 |        4 | delivered
           4 |       14 | pending
           5 |        8 | delivered
           6 |        9 | delivered
           7 |       10 | shipped
           8 |       12 | shipped
(8 rows)
```

Two details are worth noticing. If a customer had two orders at exactly the same time, both would be listed. And guest orders are missing, because `NULL = NULL` is unknown. You now know several solutions to this problem, and [Module 10](../10-query-patterns/01-top-n-per-group.md) compares them.

## The name trap

Which customers have a book in the table `books`? The question makes no sense, because `books` has no column `customer_id`. This query ought to fail:

```sql
SELECT count(*) AS customers
FROM customers
WHERE customer_id IN (SELECT customer_id FROM books);
```

```text
 customers
-----------
        10
(1 row)
```

It returns all ten customers. When a name is not found in the subquery's own tables, SQL looks in the **outer query**. `customer_id` therefore means `customers.customer_id`, and the condition asks whether a value is in a list of copies of itself. That is always true.

In a `SELECT`, the result is wrong. In a `DELETE`, such a mistake empties the table. The protection is simple. **In every subquery, put the table alias in front of every column:**

```sql
SELECT count(*) AS customers
FROM customers AS c
WHERE c.customer_id IN (SELECT b.customer_id FROM books AS b);
```

```text
ERROR:  column b.customer_id does not exist
LINE 3: WHERE c.customer_id IN (SELECT b.customer_id FROM books AS b...
                                       ^
HINT:  Perhaps you meant to reference the column "c.customer_id".
```

Now the mistake is reported. Running the subquery on its own would have revealed it as well.

## Performance

An uncorrelated subquery runs once. A correlated one may run once **per outer row**, and the plan shows how often:

```sql
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT b.title
FROM books AS b
WHERE b.price > (SELECT avg(x.price) FROM books AS x WHERE x.category_id = b.category_id);
```

```text
                          QUERY PLAN
---------------------------------------------------------------
 Seq Scan on books b (actual rows=2.00 loops=1)
   Filter: (price > (SubPlan 1))
   Rows Removed by Filter: 10
   SubPlan 1
     ->  Aggregate (actual rows=1.00 loops=12)
           ->  Seq Scan on books x (actual rows=1.33 loops=12)
                 Filter: (category_id = b.category_id)
                 Rows Removed by Filter: 11
(8 rows)
```

`loops=12` means that `books` was scanned 12 times, once for each of its 12 rows. The work grows with the *square* of the table's size: 10,000 rows need 10,000 scans of 10,000 rows, or 100 million row visits.

There are two remedies:

**1. An index on the correlated column.** With an index on `category_id`, each run reads only the rows of one category. This is the best solution when the outer query returns few rows.

**2. Calculate all groups once, and join.** This is better when the outer query returns many rows:

```sql
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT b.title
FROM books AS b
JOIN (
    SELECT category_id, avg(price) AS average
    FROM books
    GROUP BY category_id
) AS a ON a.category_id = b.category_id
WHERE b.price > a.average;
```

```text
                           QUERY PLAN
-----------------------------------------------------------------
 Hash Join (actual rows=2.00 loops=1)
   Hash Cond: (b.category_id = books.category_id)
   Join Filter: (b.price > (avg(books.price)))
   Rows Removed by Join Filter: 10
   ->  Seq Scan on books b (actual rows=12.00 loops=1)
   ->  Hash (actual rows=10.00 loops=1)
         Buckets: 1024  Batches: 1  Memory Usage: 9kB
         ->  HashAggregate (actual rows=10.00 loops=1)
               Group Key: books.category_id
               Batches: 1  Memory Usage: 32kB
               ->  Seq Scan on books (actual rows=12.00 loops=1)
(11 rows)
```

Now `books` is scanned twice, however many rows it has. The planner does not make this change for you. It turns `EXISTS` and `IN` into joins, but leaves correlated *scalar* subqueries as they are.

| Correlated subquery in | Runs |
|---|---|
| `EXISTS`, `IN` | Normally converted to a semi join |
| `NOT EXISTS` | Normally converted to an anti join |
| `= (SELECT ...)`, `> (SELECT ...)` | Once for each row that reaches the condition |
| The `SELECT` list | Once for each row that passes `WHERE`. With `LIMIT`, normally only for the rows returned, unless you sort by the subquery itself |

## Choosing between the forms

| Situation | Good choice |
|---|---|
| Does a related row exist? | `EXISTS` |
| One figure for a few rows, such as one page of a list | Correlated subquery with an index |
| Figures for all rows, as in a report | Derived table with `GROUP BY`, and a join |
| Several columns or rows of the related table | Lateral join |
| Comparing a row with its group | Join to a derived table, or a window function ([Module 9](../09-window-functions/01-over-and-partition-by.md#comparing-a-row-with-its-group)) |

## Differences in other databases

Correlated subqueries are standard, and so is the rule for resolving names, with its trap. SQL Server and Oracle can often convert correlated scalar subqueries into joins by themselves. A query that was fast there may need rewriting for PostgreSQL.

## Common mistakes

- **Leaving columns in the subquery without an alias.**
- **Using the same alias inside and outside.** The inner one hides the outer, and the condition compares a column with itself.
- **Running a correlated subquery for every row of a large table** without an index.
- **Expecting groups with a `NULL` key to match.**

## Interview questions

<details>
<summary><strong>1. What is the difference between a correlated and an uncorrelated subquery?</strong></summary>

An uncorrelated subquery is independent. It can be run alone, and is evaluated once. A correlated subquery refers to a column of the outer query, so its result depends on the outer row, and it is logically evaluated for each one. The planner may convert it to a join.

</details>

<details>
<summary><strong>2. Find employees who earn more than the average of their department.</strong></summary>

`SELECT e.name FROM employees e WHERE e.salary > (SELECT avg(x.salary) FROM employees x WHERE x.department = e.department)`. For a large table, calculate the averages once with `GROUP BY department` and join, or use `avg(salary) OVER (PARTITION BY department)`.

</details>

<details>
<summary><strong>3. <code>DELETE FROM a WHERE id IN (SELECT id FROM b)</code> deleted everything, although <code>b</code> was nearly empty. Why?</strong></summary>

Table `b` probably has no column `id`. The name then refers to `a.id`, and the condition is true for every row of `a`, provided that `b` has at least one row. Writing `SELECT b.id FROM b` would have caused an error instead. It is also wise to run the condition in a `SELECT` first, and to delete inside a transaction.

</details>

<details>
<summary><strong>4. How do you recognise a correlated subquery as the cause of a slow query?</strong></summary>

`EXPLAIN ANALYZE` shows a `SubPlan` with a high `loops` value. Its total time is roughly the time per loop multiplied by the loops. If it contains a sequential scan, the table is read completely each time. Add an index on the correlated column, or rewrite the query to calculate all groups once.

</details>

## Exercises

**1.** For each customer from London, show the date of their latest review with a correlated subquery.

<details>
<summary>Show answer</summary>

```sql
SELECT c.first_name,
       (SELECT max(r.created_on) FROM reviews AS r WHERE r.customer_id = c.customer_id) AS latest_review
FROM customers AS c
WHERE c.city = 'London'
ORDER BY c.first_name;
```

```text
 first_name | latest_review
------------+---------------
 Ben        | 2025-05-27
 Grace      | 2025-07-08
(2 rows)
```

</details>

**2.** Which employees earn the most in their department? Show the department, name and salary.

<details>
<summary>Show answer</summary>

```sql
SELECT e.department, e.first_name, e.salary
FROM employees AS e
WHERE e.salary = (
    SELECT max(x.salary)
    FROM employees AS x
    WHERE x.department = e.department
)
ORDER BY e.department;
```

```text
 department  | first_name |  salary
-------------+------------+-----------
 Engineering | Marcus     | 120000.00
 Executive   | Priya      | 150000.00
 Operations  | Sofia      | 105000.00
(3 rows)
```

If two people shared the highest salary, both would be listed.

</details>

**3.** Rewrite the query from exercise 2 with a derived table.

<details>
<summary>Show answer</summary>

```sql
SELECT e.department, e.first_name, e.salary
FROM employees AS e
JOIN (
    SELECT department, max(salary) AS top_salary
    FROM employees
    GROUP BY department
) AS t ON t.department = e.department
      AND t.top_salary = e.salary
ORDER BY e.department;
```

```text
 department  | first_name |  salary
-------------+------------+-----------
 Engineering | Marcus     | 120000.00
 Executive   | Priya      | 150000.00
 Operations  | Sofia      | 105000.00
(3 rows)
```

</details>

**4.** What is wrong here? `SELECT title FROM books AS b WHERE EXISTS (SELECT 1 FROM reviews AS b WHERE b.book_id = b.book_id);`

<details>
<summary>Show answer</summary>

Both tables have the alias `b`. Inside the subquery, `b` means `reviews`, so the condition compares a column with itself. It is true for any review, and all books are returned. Use different aliases.

</details>

## Summary

- A correlated subquery uses the outer row, and may give a different answer for each.
- Names not found inside are looked up outside. Put an alias in front of every column.
- `loops` in the plan shows how often it ran. PostgreSQL does not convert correlated scalar subqueries into joins.
- For few rows, use an index. For many, calculate the groups once and join.

---

Previous: [Scalar Subqueries and Derived Tables](01-scalar-subqueries-and-derived-tables.md) | [Module 8 contents](README.md) | Next: [EXISTS, IN, ANY and ALL](03-exists-in-any-and-all.md)
