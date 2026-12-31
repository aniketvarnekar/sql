# Recursive CTEs

Previous: [Common Table Expressions](05-common-table-expressions.md) | [Module 8 contents](README.md) | Next: [OVER and PARTITION BY](../09-window-functions/01-over-and-partition-by.md)

Categories contain categories, employees report to employees, and parts consist of parts. A join goes one level up or down. When you do not know how many levels there are, you need a query that repeats itself until there is nothing left to find. That is a **recursive CTE**.

**You will learn to:**

- understand how a recursive query runs, step by step
- walk down and up a hierarchy, with the depth and path of each row
- add up values over a whole tree
- protect a query against endless loops

## How it works

A recursive CTE has two parts, joined by `UNION ALL`:

```sql
WITH RECURSIVE counter (n) AS (
    SELECT 1
    UNION ALL
    SELECT n + 1 FROM counter WHERE n < 5
)
SELECT n FROM counter;
```

```text
 n
---
 1
 2
 3
 4
 5
(5 rows)
```

- The **starting query** (`SELECT 1`) runs once.
- The **recursive query** refers to the CTE itself. It runs again and again, and each time it sees only the rows found in the *previous* step.
- It ends when a step returns **no rows**. The result consists of the rows of all steps.

Despite the name, this is a loop. In a program, you would write:

```text
result = working = run the starting query
while working is not empty:
    working = run the recursive query on working
    result = result + working
```

## Walking down a tree

All categories below Non-fiction (category 2), at any depth:

```sql
WITH RECURSIVE tree AS (
    SELECT category_id, name
    FROM categories
    WHERE category_id = 2
    UNION ALL
    SELECT c.category_id, c.name
    FROM categories AS c
    JOIN tree AS t ON c.parent_id = t.category_id
)
SELECT category_id, name
FROM tree;
```

```text
 category_id |      name
-------------+-----------------
           2 | Non-fiction
           5 | Technology
           6 | Travel
           7 | Cooking
           8 | History
           9 | Databases
          10 | Software Design
          11 | Algorithms
(8 rows)
```

The join says: find the categories whose parent was found in the last step.

![Starting from Non-fiction, the second step finds four children, the third finds the three children of Technology, and the fourth finds none.](images/recursive-steps.svg)

*Figure 1. Each step works on the rows of the step before.*

With this list, you can find all books in Non-fiction, however deep they are: `WHERE category_id IN (SELECT category_id FROM tree)`.

### Depth and path

A recursive query can carry values along. Two are almost always useful: the depth, and the path from the start.

```sql
WITH RECURSIVE tree AS (
    SELECT category_id, name, 0 AS depth, name AS path
    FROM categories
    WHERE parent_id IS NULL
    UNION ALL
    SELECT c.category_id, c.name, t.depth + 1, t.path || ' > ' || c.name
    FROM categories AS c
    JOIN tree AS t ON c.parent_id = t.category_id
)
SELECT repeat('    ', depth) || name AS category, path
FROM tree
ORDER BY path;
```

```text
        category         |                    path
-------------------------+--------------------------------------------
 Fiction                 | Fiction
     Literary            | Fiction > Literary
     Mystery             | Fiction > Mystery
     Poetry              | Fiction > Poetry
 Non-fiction             | Non-fiction
     Cooking             | Non-fiction > Cooking
     History             | Non-fiction > History
     Technology          | Non-fiction > Technology
         Algorithms      | Non-fiction > Technology > Algorithms
         Databases       | Non-fiction > Technology > Databases
         Software Design | Non-fiction > Technology > Software Design
     Travel              | Non-fiction > Travel
(12 rows)
```

Ordering by the path places each category directly below its parent. This works for display as long as names do not contain unusual characters. For a dependable order, build the path as an array of ids or names, or use `SEARCH DEPTH FIRST`, shown below.

The types of both parts must agree. If a column starts as `varchar(20)` and the recursive part makes it longer with `||`, PostgreSQL raises an error, because the result no longer has that type. Cast it in the starting query, as in `name::text`.

## Walking up

To go from a row to the top, turn the join around. Who are the managers above Leo (employee 8)?

```sql
WITH RECURSIVE chain AS (
    SELECT employee_id, first_name, job_title, manager_id, 0 AS level
    FROM employees
    WHERE employee_id = 8
    UNION ALL
    SELECT m.employee_id, m.first_name, m.job_title, m.manager_id, c.level + 1
    FROM employees AS m
    JOIN chain AS c ON m.employee_id = c.manager_id
)
SELECT level, first_name, job_title
FROM chain
ORDER BY level;
```

```text
 level | first_name |      job_title
-------+------------+---------------------
     0 | Leo        | Warehouse Assistant
     1 | Nina       | Warehouse Manager
     2 | Sofia      | Head of Operations
     3 | Priya      | Chief Executive
(4 rows)
```

| Direction | Join condition | Index needed on |
|---|---|---|
| Down, to the children | `child.parent_id = found.id` | `parent_id` |
| Up, to the parents | `parent.id = found.parent_id` | `id`, the primary key |

PostgreSQL does not create an index on a foreign key such as `parent_id` by itself. Without it, each step down reads the entire table.

## Adding up a tree

What are the sales of each main category, including everything below it? Start one walk from *each* main category, and carry its name along:

```sql
WITH RECURSIVE tree AS (
    SELECT category_id AS root_id, name AS root_name, category_id
    FROM categories
    WHERE parent_id IS NULL
    UNION ALL
    SELECT t.root_id, t.root_name, c.category_id
    FROM categories AS c
    JOIN tree AS t ON c.parent_id = t.category_id
)
SELECT t.root_name AS main_category,
       sum(oi.quantity * oi.unit_price) AS sales
FROM tree AS t
JOIN books AS b ON b.category_id = t.category_id
JOIN order_items AS oi ON oi.book_id = b.book_id
JOIN orders AS o ON o.order_id = oi.order_id
WHERE o.status <> 'cancelled'
GROUP BY t.root_id, t.root_name
ORDER BY sales DESC;
```

```text
 main_category | sales
---------------+--------
 Non-fiction   | 479.49
 Fiction       | 109.42
(2 rows)
```

This is the same result as in the exercise of [Multi-Table Joins](../07-joins/04-multi-table-joins.md), but it no longer matters how deep the tree is. If you remove the condition `WHERE parent_id IS NULL`, every category becomes a root, and you get the total of *each* category with all its descendants.

A row has one path in a tree, so nothing is counted twice. In a structure where a row can be reached by several paths, you would have to remove repeats first.

## Endless loops

If the data contains a cycle, the working table never becomes empty, and the query runs until it fills the disk or someone stops it. A mistake in the data is enough: A reports to B, and B reports to A.

Here, three pages link to each other in a circle. The `CYCLE` clause detects this:

```sql
WITH RECURSIVE links (source, target) AS (
    VALUES ('home', 'shop'), ('shop', 'help'), ('help', 'home')
),
walk AS (
    SELECT 'home' AS page, 0 AS clicks
    UNION ALL
    SELECT l.target, w.clicks + 1
    FROM links AS l
    JOIN walk AS w ON l.source = w.page
) CYCLE page SET is_cycle USING visited
SELECT page, clicks, is_cycle, visited
FROM walk
ORDER BY clicks;
```

```text
 page | clicks | is_cycle |            visited
------+--------+----------+-------------------------------
 home |      0 | f        | {(home)}
 shop |      1 | f        | {(home),(shop)}
 help |      2 | f        | {(home),(shop),(help)}
 home |      3 | t        | {(home),(shop),(help),(home)}
(4 rows)
```

`CYCLE page` compares the pages on the current path. When one appears for the second time, the row is marked and not followed any further. Add `WHERE NOT is_cycle` to leave it out.

There are three ways to protect a query:

| Protection | Notes |
|---|---|
| `CYCLE ... SET ... USING ...` | The clearest, and safe with extra columns such as depth. From PostgreSQL 14 |
| `UNION` in place of `UNION ALL` | Drops rows that were already found. Works only if the rows contain nothing that changes with each round, so not with a depth |
| A limit, such as `WHERE depth < 20` | A simple safety net, also useful against unexpected data |

If all you want is the set of reachable rows, `UNION` is short and efficient:

```sql
WITH RECURSIVE links (source, target) AS (
    VALUES ('home', 'shop'), ('shop', 'help'), ('help', 'home')
),
reachable (page) AS (
    SELECT 'home'
    UNION
    SELECT l.target
    FROM links AS l
    JOIN reachable AS r ON l.source = r.page
)
SELECT page FROM reachable;
```

```text
 page
------
 home
 shop
 help
(3 rows)
```

While you develop a recursive query, set `statement_timeout`, for example to `'5s'`. It ends any query that gets out of hand.

## Order of the rows

Without `ORDER BY`, the order is not guaranteed. `SEARCH` creates a column to sort by. `DEPTH FIRST` lists each branch completely before the next one, and `BREADTH FIRST` lists level by level:

```sql
WITH RECURSIVE team AS (
    SELECT employee_id, first_name, 0 AS level
    FROM employees
    WHERE manager_id IS NULL
    UNION ALL
    SELECT e.employee_id, e.first_name, t.level + 1
    FROM employees AS e
    JOIN team AS t ON e.manager_id = t.employee_id
) SEARCH DEPTH FIRST BY first_name SET position
SELECT repeat('  ', level) || first_name AS employee
FROM team
ORDER BY position;
```

```text
   employee
--------------
 Priya
   Marcus
     Amara
     Tomas
     Yuki
   Sofia
     Callum
     Nina
       Fatima
       Leo
(10 rows)
```

## Restrictions

The recursive part must refer to the CTE exactly once, and cannot use an aggregate on it:

```sql
WITH RECURSIVE t AS (
    SELECT 1 AS n
    UNION ALL
    SELECT max(n) + 1 FROM t WHERE n < 5
)
SELECT * FROM t;
```

```text
ERROR:  aggregate functions are not allowed in a recursive query's recursive term
LINE 4:     SELECT max(n) + 1 FROM t WHERE n < 5
                   ^
```

It also cannot stand on the optional side of an outer join, or inside a subquery in `WHERE` or `SELECT`, such as `IN (SELECT ... FROM t)`. A subquery in `FROM` is allowed. Aggregate in the *main* query, or in another CTE.

## When not to use one

- **For a series of numbers or dates**, use `generate_series`. It is shorter and faster.
- **For a fixed number of levels**, a few self joins may be easier to read.
- **For very frequent reads of large trees**, other ways of storing the hierarchy can be faster. [Module 13](../13-data-modelling/06-hierarchies-and-polymorphic-relationships.md#storing-trees) compares them, and [Module 10](../10-query-patterns/06-traversing-hierarchies-and-graphs.md) continues with graphs and shortest paths.

A recursive query is still far better than running one query per level from an application, which costs a network round trip each time.

## Differences in other databases

- **SQL Server** and **Oracle** omit the word `RECURSIVE`. SQL Server stops with an error after 100 steps unless `MAXRECURSION` is set. Oracle also has the older `CONNECT BY`.
- **MySQL** (from 8.0) stops with an error after 1,000 steps by default (`cte_max_recursion_depth`).
- **PostgreSQL** has no limit on the number of steps.
- `SEARCH` and `CYCLE` are standard. Apart from PostgreSQL, Oracle supports them.

## Common mistakes

- **Forgetting `RECURSIVE`**, which gives the error that the relation does not exist.
- **Turning the join round** and walking in the wrong direction.
- **Trusting the data to be free of cycles.**
- **Using `UNION` with a depth column** and expecting it to stop a loop.
- **Filtering in the main query instead of in the recursion.** `WHERE depth <= 2` at the end still walks the whole tree.

## Interview questions

<details>
<summary><strong>1. How does a recursive CTE work?</strong></summary>

It consists of a starting query and a recursive query, joined by `UNION` or `UNION ALL`. The starting query fills a working table. The recursive query then runs repeatedly on the working table, and its output becomes the next one. When a step returns no rows, the query ends, and the result is the combination of all steps.

</details>

<details>
<summary><strong>2. How do you find all people who report to a manager, directly or indirectly?</strong></summary>

Start with the manager's row, or with their direct reports. In the recursive part, join `employees` to the CTE on `e.manager_id = team.employee_id`. Add a depth to know the distance, and exclude the manager in the main query if they should not be in the list.

</details>

<details>
<summary><strong>3. How do you prevent an endless loop?</strong></summary>

With the `CYCLE` clause, or by keeping an array of visited ids and testing each new id against it. `UNION` is sufficient if the rows contain only the ids. A maximum depth and a `statement_timeout` are useful as additional safety nets. It is best to prevent cycles from being stored as well, for example with a trigger.

</details>

<details>
<summary><strong>4. What is the difference between <code>UNION</code> and <code>UNION ALL</code> in a recursive CTE?</strong></summary>

`UNION` compares each new row with all rows found so far, and drops those that already exist. This stops cycles if the rows are identical, but costs time. `UNION ALL` keeps everything, and is the normal choice for trees.

</details>

## Exercises

**1.** List everyone below Sofia (employee 3), with the number of levels between them.

<details>
<summary>Show answer</summary>

```sql
WITH RECURSIVE team AS (
    SELECT employee_id, first_name, 1 AS levels
    FROM employees
    WHERE manager_id = 3
    UNION ALL
    SELECT e.employee_id, e.first_name, t.levels + 1
    FROM employees AS e
    JOIN team AS t ON e.manager_id = t.employee_id
)
SELECT first_name, levels
FROM team
ORDER BY levels, first_name;
```

```text
 first_name | levels
------------+--------
 Callum     |      1
 Nina       |      1
 Fatima     |      2
 Leo        |      2
(4 rows)
```

Starting with the direct reports leaves Sofia out of the list.

</details>

**2.** For each manager, show the number of people below them at any depth, and the sum of their salaries.

<details>
<summary>Show answer</summary>

```sql
WITH RECURSIVE below AS (
    SELECT manager_id AS boss_id, employee_id, salary
    FROM employees
    WHERE manager_id IS NOT NULL
    UNION ALL
    SELECT b.boss_id, e.employee_id, e.salary
    FROM employees AS e
    JOIN below AS b ON e.manager_id = b.employee_id
)
SELECT m.first_name AS manager, count(*) AS people, sum(below.salary) AS salaries
FROM below
JOIN employees AS m ON m.employee_id = below.boss_id
GROUP BY m.employee_id
ORDER BY people DESC, manager;
```

```text
 manager | people | salaries
---------+--------+-----------
 Priya   |      9 | 659500.00
 Sofia   |      4 | 183500.00
 Marcus  |      3 | 251000.00
 Nina    |      2 |  77500.00
(4 rows)
```

The CTE contains one row for each pair of a boss and a person somewhere below them.

</details>

**3.** Show the full path of the category of book 2, such as "Non-fiction > ... > ...", by walking up from its category.

<details>
<summary>Show answer</summary>

```sql
WITH RECURSIVE up AS (
    SELECT c.category_id, c.parent_id, c.name AS path
    FROM books AS b
    JOIN categories AS c ON c.category_id = b.category_id
    WHERE b.book_id = 2
    UNION ALL
    SELECT p.category_id, p.parent_id, p.name || ' > ' || up.path
    FROM categories AS p
    JOIN up ON p.category_id = up.parent_id
)
SELECT path
FROM up
WHERE parent_id IS NULL;
```

```text
                 path
--------------------------------------
 Non-fiction > Technology > Databases
(1 row)
```

Each step puts the parent's name in front. The row without a parent has the complete path.

</details>

## Summary

- A recursive CTE has a starting part and a repeated part, and ends when a step finds nothing.
- Each step sees only the rows of the previous one.
- Carry the depth, path or root along as columns.
- Index the parent column for walking down.
- Protect against cycles with `CYCLE`, `UNION` or a limit on the depth.

---

Previous: [Common Table Expressions](05-common-table-expressions.md) | [Module 8 contents](README.md) | Next: [OVER and PARTITION BY](../09-window-functions/01-over-and-partition-by.md)
