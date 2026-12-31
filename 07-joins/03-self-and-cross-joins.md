# Self and Cross Joins

Previous: [Outer Joins](02-outer-joins.md) | [Module 7 contents](README.md) | Next: [Multi-Table Joins](04-multi-table-joins.md)

Nothing says that the two tables in a join must be different, or that there must be a condition. Joining a table to itself compares its rows with one another. Joining without a condition produces every possible combination. Both look odd at first, and both solve problems that are hard to solve otherwise.

**You will learn to:**

- follow a reference from a table to itself, such as an employee's manager
- compare the rows of one table with each other
- create every combination of two lists, and know when that is useful

## Self joins

There is no special syntax. Use the same table twice, with **different aliases**, and think of them as two separate copies.

### Following a hierarchy

Each employee has a `manager_id`, which refers to another row of the same table:

```mermaid
flowchart TD
    P["1 Priya"] --> M["2 Marcus"]
    P --> S["3 Sofia"]
    M --> T["4 Tomas"]
    M --> Y["5 Yuki"]
    M --> A["6 Amara"]
    S --> N["7 Nina"]
    S --> C["10 Callum"]
    N --> L["8 Leo"]
    N --> F["9 Fatima"]
```

```sql
SELECT e.first_name AS employee,
       e.job_title,
       coalesce(m.first_name, 'nobody') AS reports_to
FROM employees AS e
LEFT JOIN employees AS m ON m.employee_id = e.manager_id
WHERE e.employee_id <= 5
ORDER BY e.employee_id;
```

```text
 employee |      job_title      | reports_to
----------+---------------------+------------
 Priya    | Chief Executive     | nobody
 Marcus   | Head of Engineering | Priya
 Sofia    | Head of Operations  | Priya
 Tomas    | Senior Developer    | Marcus
 Yuki     | Developer           | Marcus
(5 rows)
```

Choose aliases that describe the *role*: `e` for the employee and `m` for the manager. With `a` and `b`, it is easy to write the condition the wrong way round and list each person's subordinates as their managers.

The left join keeps Priya, who has no manager.

Each self join goes up one level. For the manager's manager, add the table a third time. When the number of levels is not known, you need a recursive query ([Module 8](../08-subqueries-ctes-and-set-operations/06-recursive-ctes.md)).

### Comparing rows

Which books have the same price? Compare each book with every other:

```sql
SELECT a.title AS first_book, b.title AS second_book, a.price
FROM books AS a
JOIN books AS b ON b.price = a.price
               AND b.book_id > a.book_id
ORDER BY a.price;
```

```text
     first_book     |    second_book    | price
--------------------+-------------------+-------
 The Silent Harbour | The Glass Orchard | 12.99
 A Winter in Kyoto  | Rivers of Lagos   | 18.00
(2 rows)
```

The second condition does two jobs. `b.book_id <> a.book_id` would prevent a book from being paired with itself, but would list each pair twice, once in each order. With `>`, every pair appears once.

Another example: which employees earn more than their manager?

```sql
SELECT e.first_name AS employee, e.salary, m.first_name AS manager, m.salary AS manager_salary
FROM employees AS e
JOIN employees AS m ON m.employee_id = e.manager_id
WHERE e.salary > m.salary;
```

```text
 employee | salary | manager | manager_salary
----------+--------+---------+----------------
(0 rows)
```

Nobody does. An empty result is an answer too, but check that the query *can* find something. Here, changing `>` to `<` returns the nine employees who have a manager.

### Finding pairs that occur together

Which books are bought in the same order? Join `order_items` to itself on the order:

```sql
SELECT a.book_id AS book, b.book_id AS bought_with, count(*) AS orders
FROM order_items AS a
JOIN order_items AS b ON b.order_id = a.order_id
                     AND b.book_id > a.book_id
GROUP BY a.book_id, b.book_id
HAVING count(*) > 1
ORDER BY orders DESC, book;
```

```text
 book | bought_with | orders
------+-------------+--------
    3 |          10 |      2
(1 row)
```

This is the basis of "customers also bought". The number of pairs grows quickly: an order with 100 items has 4,950 of them. On real data, limit the period or the size of the orders.

### When a window function is better

To compare each row with the *previous* one, such as this month with last month, a self join on `month - 1` works, but it is clumsy and fails when a month is missing. `lag()` does this directly ([Module 9](../09-window-functions/03-lag-lead-and-value-functions.md#lag-and-lead)).

## Cross joins

`CROSS JOIN` has no condition. It pairs every row of one table with every row of the other, a result also called the **Cartesian product**. The number of rows is the *product* of the two sizes:

```sql
SELECT s.size, c.colour
FROM (VALUES ('S'), ('M'), ('L')) AS s (size)
CROSS JOIN (VALUES ('red'), ('blue')) AS c (colour)
ORDER BY c.colour, s.size;
```

```text
 size | colour
------+--------
 L    | blue
 M    | blue
 S    | blue
 L    | red
 M    | red
 S    | red
(6 rows)
```

Three sizes and two colours give six products.

### A complete grid for a report

The most useful application is a report without holes. How many payments of each method were made in each month? Some combinations did not occur, and `GROUP BY` alone would leave them out. Build the grid first, then attach the data:

```sql
SELECT to_char(m.month, 'YYYY-MM') AS month,
       t.method,
       count(p.payment_id) AS payments
FROM generate_series(timestamp '2025-05-01', '2025-07-01', '1 month') AS m (month)
CROSS JOIN (SELECT DISTINCT method FROM payments) AS t
LEFT JOIN payments AS p
       ON p.method = t.method
      AND date_trunc('month', p.processed_at AT TIME ZONE 'UTC') = m.month
GROUP BY m.month, t.method
ORDER BY m.month, t.method;
```

```text
  month  |    method     | payments
---------+---------------+----------
 2025-05 | bank_transfer |        1
 2025-05 | card          |        2
 2025-05 | wallet        |        1
 2025-06 | bank_transfer |        0
 2025-06 | card          |        2
 2025-06 | wallet        |        1
 2025-07 | bank_transfer |        0
 2025-07 | card          |        2
 2025-07 | wallet        |        1
(9 rows)
```

Three months and three methods give nine rows, including the zeros. The pattern is worth remembering: **cross join for all combinations, then left join for the facts.**

### Attaching a single row

A cross join with a one-row subquery adds the same values to every row. It is a simple way to compare each row with a total:

```sql
SELECT b.title, b.price, round(b.price - s.average, 2) AS above_average
FROM books AS b
CROSS JOIN (SELECT avg(price) AS average FROM books) AS s
WHERE b.price > s.average
ORDER BY above_average DESC;
```

```text
            title            | price | above_average
-----------------------------+-------+---------------
 Designing Small Systems     | 42.00 |         19.61
 Data Structures Illustrated | 38.00 |         15.61
 Queries in Practice         | 34.50 |         12.11
 The Quiet Algorithm         | 29.00 |          6.61
(4 rows)
```

Since the subquery always returns exactly one row, nothing is multiplied.

### Accidental cross joins

Most cross joins in the wild are mistakes: a forgotten condition in the old comma syntax, or a condition that does not connect the tables. The signs are a query that never ends, and a result with far too many rows. Two tables of 100,000 rows each make 10 billion combinations.

This is a good reason to write `CROSS JOIN` when you mean it. The next reader will know it was intended.

## Differences in other databases

Both kinds of join work the same everywhere. MySQL treats `JOIN`, `INNER JOIN` and `CROSS JOIN` as the same thing, so a missing `ON` silently gives a cross join.

## Common mistakes

- **Forgetting aliases in a self join**, which gives the error "table name specified more than once".
- **Confusing the two roles** in the condition.
- **Using `<>` instead of `<` or `>` for pairs**, and getting each one twice.
- **Using an inner join for a hierarchy** and losing the top.
- **Cross joining something larger than you thought.**

## Interview questions

<details>
<summary><strong>1. What is a self join, and when is it used?</strong></summary>

A join of a table with itself, using two aliases. Uses include following a reference within a table, such as employee to manager, and comparing rows with one another, for example to find duplicates, overlapping periods or items bought together.

</details>

<details>
<summary><strong>2. How do you find employees who earn more than their manager?</strong></summary>

`SELECT e.name FROM employees e JOIN employees m ON m.employee_id = e.manager_id WHERE e.salary > m.salary`. An inner join is right, because someone without a manager cannot earn more than one.

</details>

<details>
<summary><strong>3. What is a cross join good for?</strong></summary>

For generating combinations: every product in every size, or every shop on every day. Combined with a left join, it produces reports in which missing combinations are shown as zero. It is also handy for attaching a one-row result, such as an overall average, to every row.

</details>

<details>
<summary><strong>4. How would you find overlapping bookings for the same room?</strong></summary>

Join the table to itself on the room, with `b.id > a.id` so that each pair appears once, and the overlap condition `a.starts < b.ends AND b.starts < a.ends`. In PostgreSQL the last part can be `a.period && b.period` on range values, and an exclusion constraint prevents the problem in the first place.

</details>

## Exercises

**1.** List each manager with the number of people who report directly to them.

<details>
<summary>Show answer</summary>

```sql
SELECT m.first_name AS manager, count(*) AS direct_reports
FROM employees AS e
JOIN employees AS m ON m.employee_id = e.manager_id
GROUP BY m.employee_id
ORDER BY direct_reports DESC, manager;
```

```text
 manager | direct_reports
---------+----------------
 Marcus  |              3
 Nina    |              2
 Priya   |              2
 Sofia   |              2
(4 rows)
```

`count(*)` is right here because this is an inner join, so each row is a real report.

</details>

**2.** Show each category with the name of its parent category. Main categories should appear with an empty parent.

<details>
<summary>Show answer</summary>

```sql
SELECT c.name AS category, p.name AS parent
FROM categories AS c
LEFT JOIN categories AS p ON p.category_id = c.parent_id
ORDER BY p.name NULLS FIRST, c.name;
```

```text
    category     |   parent
-----------------+-------------
 Fiction         |
 Non-fiction     |
 Literary        | Fiction
 Mystery         | Fiction
 Poetry          | Fiction
 Cooking         | Non-fiction
 History         | Non-fiction
 Technology      | Non-fiction
 Travel          | Non-fiction
 Algorithms      | Technology
 Databases       | Technology
 Software Design | Technology
(12 rows)
```

</details>

**3.** Find pairs of customers who live in the same city.

<details>
<summary>Show answer</summary>

```sql
SELECT a.first_name, b.first_name AS neighbour, a.city
FROM customers AS a
JOIN customers AS b ON b.city = a.city
                   AND b.customer_id > a.customer_id;
```

```text
 first_name | neighbour |  city
------------+-----------+--------
 Ben        | Grace     | London
(1 row)
```

Elena and Jack both have no city. They are not listed, because `NULL = NULL` is not true. That is the right outcome, since we do not know whether they live in the same place.

</details>

**4.** A shop has 40 branches and 2,000 products, and wants a report of sales per branch, product and day for a year. How many rows would a complete grid have? What would you suggest?

<details>
<summary>Show answer</summary>

40 × 2,000 × 365 = 29,200,000 rows, nearly all of them zero. Return only the combinations with sales, and let the report treat missing ones as zero. A complete grid makes sense for small dimensions, or after grouping, for example by month and product group.

</details>

## Summary

- A self join uses one table twice with two aliases. Name them by role.
- Use `>` on the key to list each pair once.
- A cross join returns every combination, and the sizes multiply.
- Cross join, then left join, gives a report with no missing combinations.
- Write `CROSS JOIN` explicitly, so that nobody takes it for a mistake.

---

Previous: [Outer Joins](02-outer-joins.md) | [Module 7 contents](README.md) | Next: [Multi-Table Joins](04-multi-table-joins.md)
