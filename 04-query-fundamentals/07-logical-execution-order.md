# Logical Execution Order

Previous: [LIMIT, OFFSET and Keyset Pagination](06-limit-offset-and-keyset-pagination.md) | [Module 4 contents](README.md) | Next: [String Functions](../05-functions-and-expressions/01-string-functions.md)

You write `SELECT` first, but it is one of the last things to happen. Many of SQL's puzzling errors have this one cause: "column does not exist" for an alias you can see on the line above, or "aggregate functions are not allowed in WHERE". Learn the order once, and you can predict them all.

**You will learn to:**

- list the steps of a query in the order in which they take effect
- explain which names and values each clause can use
- fix the errors that come from using something too early
- distinguish the logical order from what the database really does

## The order

| Step | Clause | What it does |
|---|---|---|
| 1 | `FROM` and `JOIN` | Finds and combines the tables |
| 2 | `WHERE` | Keeps the rows that pass |
| 3 | `GROUP BY` | Collects rows into groups |
| 4 | `HAVING` | Keeps the groups that pass |
| 5 | `SELECT` | Calculates the output columns, including window functions |
| 6 | `DISTINCT` | Removes duplicate rows |
| 7 | `UNION` and similar | Combines the results of several queries |
| 8 | `ORDER BY` | Sorts |
| 9 | `LIMIT` and `OFFSET` | Cuts off the result |

Grouping is covered in [Module 6](../06-aggregation/02-group-by.md) and window functions in [Module 9](../09-window-functions/01-over-and-partition-by.md). They are listed here so that the picture is complete, and you can come back to it.

Here is a query that uses most of the steps. Which status is the most common among orders from registered customers, leaving out statuses with only one order?

```sql
SELECT status, count(*) AS orders
FROM orders
WHERE customer_id IS NOT NULL
GROUP BY status
HAVING count(*) >= 2
ORDER BY orders DESC
LIMIT 1;
```

```text
  status   | orders
-----------+--------
 delivered |      7
(1 row)
```

![Fourteen rows pass through seven steps: WHERE leaves 12, GROUP BY forms 4 groups, HAVING leaves 2, and LIMIT returns one row.](images/execution-order.svg)

*Figure 1. Fourteen orders become one row.*

## What each clause can see

Each step works on what the previous one produced. This explains the rules.

### WHERE cannot use an alias

```sql
SELECT title, price * stock AS stock_value
FROM books
WHERE stock_value > 700;
```

```text
ERROR:  column "stock_value" does not exist
LINE 3: WHERE stock_value > 700;
              ^
```

`WHERE` is step 2 and the alias is created in step 5. There are two solutions. Repeat the expression:

```sql
SELECT title, price * stock AS stock_value
FROM books
WHERE price * stock > 700
ORDER BY stock_value DESC;
```

```text
          title          | stock_value
-------------------------+-------------
 The Quiet Algorithm     |     1450.00
 Queries in Practice     |      862.50
 Designing Small Systems |      756.00
(3 rows)
```

Or calculate it in a subquery, which is better when the expression is long:

```sql
SELECT title, stock_value
FROM (
    SELECT title, price * stock AS stock_value
    FROM books
) AS b
WHERE stock_value > 700
ORDER BY stock_value DESC;
```

```text
          title          | stock_value
-------------------------+-------------
 The Quiet Algorithm     |     1450.00
 Queries in Practice     |      862.50
 Designing Small Systems |      756.00
(3 rows)
```

The inner query is complete before the outer `WHERE` applies, so the name exists. This does not make it slower. The planner merges the two into one, and calculates nothing extra.

### An alias cannot refer to its neighbour

All items in the `SELECT` list are calculated in the same step, so none can use another's alias:

```sql
SELECT price * stock AS stock_value,
       stock_value * 0.2 AS tax
FROM books;
```

```text
ERROR:  column "stock_value" does not exist
LINE 2:        stock_value * 0.2 AS tax
               ^
```

The solutions are the same: repeat the expression, or use a subquery.

### WHERE cannot use an aggregate

```sql
SELECT customer_id, count(*)
FROM orders
WHERE count(*) > 1
GROUP BY customer_id;
```

```text
ERROR:  aggregate functions are not allowed in WHERE
LINE 3: WHERE count(*) > 1
              ^
```

When `WHERE` runs, there are no groups to count yet. Conditions on groups go in `HAVING`:

```sql
SELECT customer_id, count(*) AS orders
FROM orders
WHERE customer_id IS NOT NULL
GROUP BY customer_id
HAVING count(*) > 1
ORDER BY customer_id;
```

```text
 customer_id | orders
-------------+--------
           1 |      3
           2 |      2
           4 |      2
(3 rows)
```

The two filters do different jobs. `WHERE` removes *rows* before grouping, and `HAVING` removes *groups* after it.

### WHERE cannot use a window function

Window functions, such as `row_number()`, are calculated in step 5. To filter on one, wrap the query, as shown at the end of [DISTINCT and DISTINCT ON](05-distinct-and-distinct-on.md#differences-in-other-databases).

### After GROUP BY, single rows are gone

```sql
SELECT department, last_name, count(*)
FROM employees
GROUP BY department;
```

```text
ERROR:  column "employees.last_name" must appear in the GROUP BY clause or be used in an aggregate function
LINE 1: SELECT department, last_name, count(*)
                           ^
```

Each output row now stands for a whole department, which has many last names. Everything in `SELECT` must be the same for the whole group, or be combined by an aggregate.

### ORDER BY can use almost anything

`ORDER BY` runs after `SELECT`, so aliases are available. So are the original columns, unless `DISTINCT`, `GROUP BY` or `UNION` has merged the rows.

## Summary of names

| Clause | Table columns | `SELECT` aliases | Aggregates | Window functions |
|---|---|---|---|---|
| `WHERE` | Yes | No | No | No |
| `GROUP BY` | Yes | Yes, as an extension | No | No |
| `HAVING` | Grouped ones | No | Yes | No |
| `SELECT` | Yes, or grouped ones | No | Yes | Yes |
| `ORDER BY` | Yes, or grouped ones | Yes, on their own | Yes | Yes |

PostgreSQL allows an alias in `GROUP BY` for convenience. If a table column has the same name as the alias, `GROUP BY` uses the *table column*, while `ORDER BY` uses the *alias*. To stay out of trouble, do not give a calculated column the name of an existing one:

```sql
SELECT book_id, -price AS price
FROM books
WHERE book_id IN (1, 4, 11)
ORDER BY price;
```

```text
 book_id | price
---------+--------
       4 | -42.00
       1 | -12.99
      11 |  -9.99
(3 rows)
```

Sorted by the original price, book 11 would be first. The alias won, so the rows are sorted by the negative values.

## Logical order is not physical order

The nine steps define *what the result must be*. PostgreSQL is free to do the work differently, as long as the result is the same:

- A filter is often applied while the table is being read, or by an index, not as a separate step.
- With an index in the right order, `ORDER BY` needs no work, and `LIMIT` stops the reading early.
- Joins are carried out in whichever order is cheapest, not the order you wrote.
- A condition in an outer query can be moved into a subquery.

You can see this with `EXPLAIN`. The filter is written in the outer query, and is applied during the scan of the table:

```sql
EXPLAIN (COSTS OFF)
SELECT title, stock_value
FROM (
    SELECT title, price * stock AS stock_value
    FROM books
) AS b
WHERE stock_value > 700;
```

```text
                       QUERY PLAN
---------------------------------------------------------
 Seq Scan on books
   Filter: ((price * (stock)::numeric) > '700'::numeric)
(2 rows)
```

So use the logical order to work out whether a query is *correct*, and the execution plan to work out whether it is *fast*. [Module 20](../20-query-planner/02-reading-explain-analyze.md) covers plans.

> [!WARNING]
> The freedom to rearrange has one visible effect: errors. A query such as `SELECT 1 / x FROM (SELECT x FROM t WHERE x <> 0) AS s` is safe, because `SELECT` works only on rows that pass `WHERE`. But the order of two *conditions* is not defined, even if one is in a subquery. See [Filtering with WHERE](02-filtering-with-where.md#the-order-of-conditions-is-not-guaranteed).

## A method for writing queries

The logical order is also a good order for writing and debugging:

1. Start with `FROM`. Which tables hold the data?
2. Add `WHERE`. Look at the rows with `SELECT *` and `LIMIT`. Are they the right ones?
3. Add `GROUP BY` and `HAVING` if you need totals.
4. Write the `SELECT` list.
5. Add `ORDER BY` and `LIMIT` last.

When a result is wrong, go back and check the row count after each step. The step at which the number stops making sense contains the mistake.

## Differences in other databases

The logical order is part of the SQL standard and the same everywhere. The conveniences differ:

- **MySQL** and **SQLite** allow aliases in `HAVING`. SQLite even allows them in `WHERE`.
- **SQL Server** and **Oracle** (before 23ai) do not allow aliases in `GROUP BY`.
- **Snowflake**, **BigQuery** and **DuckDB** have a `QUALIFY` clause that filters on window functions, which PostgreSQL lacks.

## Common mistakes

- **Using an alias in `WHERE` or `HAVING`.**
- **Putting a row condition in `HAVING`.** `HAVING status = 'paid'` works if `status` is a grouped column, and PostgreSQL moves it to `WHERE` by itself. Readers will still look for it in `WHERE`, so put it there.
- **Giving a calculated column the name of an existing column.**
- **Treating the logical order as a performance rule.** Moving a condition into a subquery "so that it runs first" usually changes nothing.

## Interview questions

<details>
<summary><strong>1. In what order are the clauses of a <code>SELECT</code> statement processed?</strong></summary>

`FROM` and joins, `WHERE`, `GROUP BY`, `HAVING`, `SELECT` with window functions, `DISTINCT`, set operations such as `UNION`, `ORDER BY`, and finally `LIMIT` and `OFFSET`. This is the logical order that defines the result. The planner may carry out the work in another way.

</details>

<details>
<summary><strong>2. Why can you use a column alias in <code>ORDER BY</code> but not in <code>WHERE</code>?</strong></summary>

`WHERE` is evaluated before the `SELECT` list, so the alias does not exist yet. `ORDER BY` is evaluated after it. In PostgreSQL the alias must stand alone in `ORDER BY`, and cannot be part of a larger expression.

</details>

<details>
<summary><strong>3. What is the difference between <code>WHERE</code> and <code>HAVING</code>?</strong></summary>

`WHERE` filters individual rows before they are grouped, and cannot use aggregates. `HAVING` filters groups afterwards, and normally uses aggregates. A condition on a grouped column could go in either, and belongs in `WHERE`, where readers expect it. PostgreSQL treats both forms the same.

</details>

<details>
<summary><strong>4. How do you filter on the result of a window function?</strong></summary>

Calculate it in a subquery or common table expression, and filter in the outer query. Window functions are evaluated in the `SELECT` step, after `WHERE` and `HAVING`. Some other systems provide `QUALIFY` for this.

</details>

<details>
<summary><strong>5. Does a subquery always run before the outer query?</strong></summary>

Logically, a subquery in `FROM` provides its result to the outer query. Physically, PostgreSQL usually merges simple subqueries into the outer query and plans them together, so an outer filter can be applied during the innermost scan. Some constructs prevent merging, such as `LIMIT`, `DISTINCT` or aggregates in the subquery.

</details>

## Exercises

**1.** Without running it, say why this fails and correct it: `SELECT first_name, joined_on AS joined FROM customers WHERE joined > '2025-05-01';`

<details>
<summary>Show answer</summary>

`joined` is an alias, and does not exist when `WHERE` is evaluated. Use the original column:

```sql
SELECT first_name, joined_on AS joined
FROM customers
WHERE joined_on > '2025-05-01'
ORDER BY joined;
```

```text
 first_name |   joined
------------+------------
 Isabel     | 2025-05-09
 Jack       | 2025-06-30
(2 rows)
```

</details>

**2.** Find the departments in which at least two people earn more than 70,000. State which conditions belong in `WHERE` and which in `HAVING`.

<details>
<summary>Show answer</summary>

The salary is a property of one row, so it goes in `WHERE`. "At least two" is a property of the group, so it goes in `HAVING`.

```sql
SELECT department, count(*) AS well_paid
FROM employees
WHERE salary > 70000
GROUP BY department
HAVING count(*) >= 2;
```

```text
 department  | well_paid
-------------+-----------
 Engineering |         4
(1 row)
```

</details>

**3.** What does this return, and in which order do `DISTINCT` and `LIMIT` apply? `SELECT DISTINCT department FROM employees ORDER BY department LIMIT 2;`

<details>
<summary>Show answer</summary>

```sql
SELECT DISTINCT department
FROM employees
ORDER BY department
LIMIT 2;
```

```text
 department
-------------
 Engineering
 Executive
(2 rows)
```

Duplicates are removed first, then the rows are sorted, and finally two are kept. If `LIMIT` came first, both rows could be the same department, and the result would have only one row.

</details>

**4.** Rewrite this so that the expression is written only once: `SELECT title, round(price * 1.2, 2) AS gross FROM books WHERE round(price * 1.2, 2) > 40 ORDER BY round(price * 1.2, 2);`

<details>
<summary>Show answer</summary>

```sql
SELECT title, gross
FROM (
    SELECT title, round(price * 1.2, 2) AS gross
    FROM books
) AS b
WHERE gross > 40
ORDER BY gross;
```

```text
            title            | gross
-----------------------------+-------
 Queries in Practice         | 41.40
 Data Structures Illustrated | 45.60
 Designing Small Systems     | 50.40
(3 rows)
```

`ORDER BY gross` would have worked in the original too. Only `WHERE` needs the subquery.

</details>

## Summary

- The logical order is `FROM`, `WHERE`, `GROUP BY`, `HAVING`, `SELECT`, `DISTINCT`, `UNION`, `ORDER BY`, `LIMIT`.
- Each clause sees only what earlier steps have produced.
- Use a subquery to filter on an alias or a window function.
- `WHERE` filters rows, and `HAVING` filters groups.
- The planner may work in a different order, but the result must be the same.

---

Previous: [LIMIT, OFFSET and Keyset Pagination](06-limit-offset-and-keyset-pagination.md) | [Module 4 contents](README.md) | Next: [String Functions](../05-functions-and-expressions/01-string-functions.md)
