# DISTINCT and DISTINCT ON

Previous: [Sorting](04-sorting.md) | [Module 4 contents](README.md) | Next: [LIMIT, OFFSET and Keyset Pagination](06-limit-offset-and-keyset-pagination.md)

`DISTINCT` removes duplicate rows from a result. It is easy to use, and easy to misuse: when a query returns unexpected duplicates, adding `DISTINCT` makes them disappear without fixing the reason. PostgreSQL also has `DISTINCT ON`, which answers a different and very common question: "give me the latest one of each".

**You will learn to:**

- list the different values in one or more columns
- recognise when `DISTINCT` hides a mistake
- pick one row per group with `DISTINCT ON`

## Removing duplicates

Which departments does the company have?

```sql
SELECT DISTINCT department
FROM employees
ORDER BY department;
```

```text
 department
-------------
 Engineering
 Executive
 Operations
(3 rows)
```

`DISTINCT` compares **whole rows of the result**. It is not a function, and does not belong to the first column. With two columns, it returns each different *combination*:

```sql
SELECT DISTINCT department, job_title
FROM employees
WHERE department <> 'Executive'
ORDER BY department, job_title;
```

```text
 department  |      job_title
-------------+---------------------
 Engineering | Developer
 Engineering | Head of Engineering
 Engineering | Senior Developer
 Operations  | Head of Operations
 Operations  | Support Agent
 Operations  | Warehouse Assistant
 Operations  | Warehouse Manager
(7 rows)
```

Two developers and two warehouse assistants have each been reduced to one row. Writing `SELECT DISTINCT (department), job_title` changes nothing. The parentheses are just parentheses around a column.

### NULL counts as one value

Two `NULL` values are not equal in a comparison, but `DISTINCT` treats them as duplicates. `count(DISTINCT ...)` ignores `NULL`, as most aggregates do:

```sql
SELECT count(*) AS customers,
       count(DISTINCT city) AS known_cities
FROM customers;
SELECT count(*) AS distinct_rows
FROM (SELECT DISTINCT city FROM customers) AS c;
```

```text
 customers | known_cities
-----------+--------------
        10 |            7
(1 row)

 distinct_rows
---------------
             8
(1 row)
```

There are seven known cities. The second query counts eight, because "no city" is one of its rows.

## Sorting a distinct result

After duplicates are removed, a row of the result may stand for several rows of the table. You can therefore sort only by columns that are in the result:

```sql
SELECT DISTINCT department
FROM employees
ORDER BY hired_on;
```

```text
ERROR:  for SELECT DISTINCT, ORDER BY expressions must appear in select list
LINE 3: ORDER BY hired_on;
                 ^
```

"Engineering" stands for four people hired on four dates, so which date should be used? To sort departments by their first hire, say so with a group ([Module 6](../06-aggregation/02-group-by.md)):

```sql
SELECT department
FROM employees
GROUP BY department
ORDER BY min(hired_on);
```

```text
 department
-------------
 Executive
 Engineering
 Operations
(3 rows)
```

> [!NOTE]
> `DISTINCT` sometimes returns sorted rows, because sorting is one way to find duplicates. At other times PostgreSQL uses a hash table, and the order looks random. Always add `ORDER BY` if you need one.

## When DISTINCT hides a problem

Which customers have placed an order? Joining to `orders` gives one row per *order*, so Asha appears three times:

```sql
SELECT c.first_name
FROM customers AS c
JOIN orders AS o ON o.customer_id = c.customer_id
WHERE c.customer_id <= 3
ORDER BY c.first_name;
```

```text
 first_name
------------
 Asha
 Asha
 Asha
 Ben
 Ben
 Chloe
(6 rows)
```

`SELECT DISTINCT c.first_name` would remove the repeats, and introduce a new fault: two customers who share a first name would become one. It also makes the database produce every duplicate and then remove them.

The question is really "for which customers does an order exist?", and SQL can say exactly that:

```sql
SELECT c.customer_id, c.first_name
FROM customers AS c
WHERE c.customer_id <= 3
  AND EXISTS (SELECT 1 FROM orders AS o WHERE o.customer_id = c.customer_id)
ORDER BY c.customer_id;
```

```text
 customer_id | first_name
-------------+------------
           1 | Asha
           2 | Ben
           3 | Chloe
(3 rows)
```

[Module 8](../08-subqueries-ctes-and-set-operations/03-exists-in-any-and-all.md) covers `EXISTS`. For now, remember the principle: **if duplicates surprise you, find out where they come from before removing them.** Most come from a join that matches more rows than you expected. In a query with `sum` or `count`, the totals will be wrong too, and `DISTINCT` will not correct them.

Good uses of `DISTINCT` are listing the values of a column that naturally repeats, and counting different things, as in "how many customers ordered this month?"

## DISTINCT ON: one row per group

Now a question that plain `DISTINCT` cannot answer. What is the latest order of each customer? You want one row per customer, but the *whole* row.

`DISTINCT ON (columns)` keeps the first row for each value of the columns in parentheses. "First" is decided by `ORDER BY`:

```sql
SELECT DISTINCT ON (customer_id)
       customer_id, order_id, ordered_at, status
FROM orders
WHERE customer_id <= 3
ORDER BY customer_id, ordered_at DESC;
```

```text
 customer_id | order_id |       ordered_at       |  status
-------------+----------+------------------------+-----------
           1 |       11 | 2025-07-04 19:25:00+00 | shipped
           2 |        6 | 2025-05-06 20:10:00+00 | delivered
           3 |        4 | 2025-04-03 14:30:00+00 | delivered
(3 rows)
```

![Orders are sorted by customer and newest first, and the first row of each customer is kept.](images/distinct-on.svg)

*Figure 1. Sort, then keep the first of each group.*

Read the two parts together. `DISTINCT ON (customer_id)` says *one row per customer*. The rest of `ORDER BY` says *which one*.

### The rules

**1. `ORDER BY` must begin with the columns in the parentheses:**

```sql
SELECT DISTINCT ON (customer_id) customer_id, order_id
FROM orders
ORDER BY ordered_at DESC;
```

```text
ERROR:  SELECT DISTINCT ON expressions must match initial ORDER BY expressions
LINE 1: SELECT DISTINCT ON (customer_id) customer_id, order_id
                            ^
```

**2. Without `ORDER BY`, the row that is kept is arbitrary.** There is no error, which makes this the more dangerous mistake.

**3. Add a tiebreaker.** If two rows of a group could be equal, finish with a unique column, as explained in [Sorting](04-sorting.md#ties-and-repeatable-results).

**4. To sort the final result differently, wrap the query.** Here are the customers' latest orders, with the most recent at the top:

```sql
SELECT *
FROM (
    SELECT DISTINCT ON (customer_id)
           customer_id, order_id, ordered_at::date AS day
    FROM orders
    WHERE customer_id IS NOT NULL
    ORDER BY customer_id, ordered_at DESC
) AS latest
ORDER BY day DESC
LIMIT 4;
```

```text
 customer_id | order_id |    day
-------------+----------+------------
           4 |       14 | 2025-07-22
           8 |       12 | 2025-07-15
           1 |       11 | 2025-07-04
           7 |       10 | 2025-06-21
(4 rows)
```

The filter on `customer_id IS NOT NULL` matters. `DISTINCT ON` treats all `NULL` values as one group, so without it, two unrelated guests would be treated as one customer.

### Typical uses

- The latest status, price or measurement of each item
- The first order of each customer
- The cheapest offer for each product
- Keeping one copy when cleaning up duplicates ([Module 10](../10-query-patterns/02-finding-and-removing-duplicates.md))

`DISTINCT ON` gives exactly *one* row per group. For the best *three*, or for every row that ties for first place, use window functions ([Modules 9](../09-window-functions/02-ranking-functions.md) and [10](../10-query-patterns/01-top-n-per-group.md)).

## DISTINCT or GROUP BY?

Without aggregate functions, these two are equivalent:

```text
SELECT DISTINCT department FROM employees;
SELECT department FROM employees GROUP BY department;
```

PostgreSQL usually plans them in the same way. Use `DISTINCT` when you want different values, and `GROUP BY` when you want to calculate something for each group.

## Differences in other databases

`DISTINCT` works the same everywhere. `DISTINCT ON` is specific to PostgreSQL, although a few related systems such as DuckDB have adopted it. The portable alternative is the window function `row_number()`:

```sql
SELECT customer_id, order_id, status
FROM (
    SELECT customer_id, order_id, status,
           row_number() OVER (PARTITION BY customer_id ORDER BY ordered_at DESC) AS position
    FROM orders
    WHERE customer_id <= 3
) AS ranked
WHERE position = 1
ORDER BY customer_id;
```

```text
 customer_id | order_id |  status
-------------+----------+-----------
           1 |       11 | shipped
           2 |        6 | delivered
           3 |        4 | delivered
(3 rows)
```

## Common mistakes

- **Adding `DISTINCT` to make unexpected duplicates go away.**
- **Believing that `DISTINCT (a), b` applies only to `a`.** You may be thinking of `DISTINCT ON (a)`.
- **Using `DISTINCT ON` without a matching `ORDER BY`.**
- **Listing people by name with `DISTINCT`.** Different people can share a name. Include the key.
- **Putting `DISTINCT` in every query as a precaution.** It costs a sort or a hash of the whole result, and hides errors.

## Interview questions

<details>
<summary><strong>1. What is the difference between <code>DISTINCT</code> and <code>GROUP BY</code>?</strong></summary>

`DISTINCT` removes duplicate rows from the result. `GROUP BY` forms groups, for which you can calculate aggregates and filter with `HAVING`. Without aggregates they give the same result and usually the same plan. `DISTINCT` is applied after the `SELECT` list has been calculated, including window functions, while grouping happens before it.

</details>

<details>
<summary><strong>2. How do you get the most recent order for each customer?</strong></summary>

In PostgreSQL: `SELECT DISTINCT ON (customer_id) * FROM orders ORDER BY customer_id, ordered_at DESC, order_id DESC`. Portably: number the rows with `row_number() OVER (PARTITION BY customer_id ORDER BY ordered_at DESC)` in a subquery, and keep number 1. With few customers and many orders each, a lateral join with `LIMIT 1` and an index on `(customer_id, ordered_at)` can be faster.

</details>

<details>
<summary><strong>3. A query returns duplicate rows. Why might adding <code>DISTINCT</code> be the wrong fix?</strong></summary>

The duplicates usually mean that a join matches several rows, or that a join condition is incomplete. `DISTINCT` hides this at extra cost, can merge rows that are truly different but look the same in the selected columns, and does nothing for aggregates that have already counted the repeated rows. Correct the join, or use `EXISTS` if you only need to know whether a match exists.

</details>

<details>
<summary><strong>4. How does <code>DISTINCT</code> treat <code>NULL</code>?</strong></summary>

It considers two `NULL` values to be the same, so at most one appears in a single-column result. This differs from `=`, for which the comparison is unknown. `count(DISTINCT column)` does not count `NULL` at all.

</details>

## Exercises

**1.** In how many different years were the bookshop's titles published? Give the number of known years.

<details>
<summary>Show answer</summary>

```sql
SELECT count(DISTINCT published_year) AS years
FROM books;
```

```text
 years
-------
     9
(1 row)
```

Twelve books, two pairs from the same year, and one with an unknown year.

</details>

**2.** Show the best-paid employee of each department. How would you make the result repeatable if two people earned the same?

<details>
<summary>Show answer</summary>

```sql
SELECT DISTINCT ON (department)
       department, last_name, salary
FROM employees
ORDER BY department, salary DESC, employee_id;
```

```text
 department  | last_name |  salary
-------------+-----------+-----------
 Engineering | Bell      | 120000.00
 Executive   | Menon     | 150000.00
 Operations  | Lindgren  | 105000.00
(3 rows)
```

The final `employee_id` breaks ties. It makes the result repeatable, but still shows only one of the two people. To show both, use `rank()` ([Module 9](../09-window-functions/02-ranking-functions.md)).

</details>

**3.** Show the most recent review of each book that has a comment, for books 1 to 3.

<details>
<summary>Show answer</summary>

```sql
SELECT DISTINCT ON (book_id)
       book_id, rating, comment, created_on
FROM reviews
WHERE comment IS NOT NULL
  AND book_id <= 3
ORDER BY book_id, created_on DESC, review_id DESC;
```

```text
 book_id | rating |          comment           | created_on
---------+--------+----------------------------+------------
       1 |      3 | Slow start, strong ending. | 2025-06-12
       2 |      4 | Helpful exercises.         | 2025-07-08
       3 |      2 | Too few maps.              | 2025-07-28
(3 rows)
```

`WHERE` is applied first. This gives the latest review *among those with a comment*, which may not be the latest of all.

</details>

## Summary

- `DISTINCT` compares whole rows of the result, and treats `NULL` values as equal.
- Unexpected duplicates point to a join problem. Fix the cause.
- `DISTINCT ON (x)` with `ORDER BY x, y` keeps the first row for each `x`.
- Without a matching `ORDER BY`, `DISTINCT ON` keeps an arbitrary row.
- `row_number()` is the portable alternative.

---

Previous: [Sorting](04-sorting.md) | [Module 4 contents](README.md) | Next: [LIMIT, OFFSET and Keyset Pagination](06-limit-offset-and-keyset-pagination.md)
