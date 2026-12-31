# Traversing Hierarchies and Graphs

Previous: [Cohorts and Funnels](05-cohorts-and-funnels.md) | [Module 10 contents](README.md) | Next: [Creating, Altering and Dropping Tables](../11-tables-and-constraints/01-creating-altering-and-dropping-tables.md)

[Recursive CTEs](../08-subqueries-ctes-and-set-operations/06-recursive-ctes.md) showed how to walk through a tree. Here you use them for real tasks: totals for every level, lists of parts, dependencies and shortest routes. You will also see where SQL reaches its limits, and what to use beyond that.

**You will learn to:**

- answer typical questions about trees
- multiply quantities along a path
- find routes in a network, by number of stages or by cost
- work out an order for tasks that depend on each other

## Trees, graphs and how they are stored

In a **tree**, every element has at most one parent, and there is exactly one path from the top to each element. Categories and employees are trees, stored with a `parent_id` in the same table.

In a **graph**, elements can be connected in any way: a part is used in several products, and cities are linked by many roads. The connections are stored in a table of their own, one row for each, often called *edges*. Two things become possible that cannot happen in a tree: an element may be reached by several paths, and a path may return to where it began.

## Questions about trees

### Totals for every node

How many people work below each manager, and what do they earn? Collect all pairs of a person and someone at or below them, then group:

```sql
WITH RECURSIVE pairs AS (
    SELECT employee_id AS top_id, employee_id
    FROM employees
    UNION ALL
    SELECT p.top_id, e.employee_id
    FROM pairs AS p
    JOIN employees AS e ON e.manager_id = p.employee_id
)
SELECT t.first_name,
       count(*) - 1 AS people_below,
       sum(e.salary) AS salaries_including_self
FROM pairs AS p
JOIN employees AS t ON t.employee_id = p.top_id
JOIN employees AS e ON e.employee_id = p.employee_id
GROUP BY t.employee_id
HAVING count(*) > 1
ORDER BY people_below DESC, t.first_name;
```

```text
 first_name | people_below | salaries_including_self
------------+--------------+-------------------------
 Priya      |            9 |               809500.00
 Sofia      |            4 |               288500.00
 Marcus     |            3 |               371000.00
 Nina       |            2 |               141500.00
(4 rows)
```

The starting query pairs everyone with themselves, so each person's own salary is part of the sum. The CTE `pairs` is known as the **transitive closure** of the tree. It answers "is X somewhere below Y?" for all pairs at once. [Module 13](../13-data-modelling/06-hierarchies-and-polymorphic-relationships.md#closure-table) discusses storing it as a table.

### The lowest common manager

Who is the closest manager responsible for both Leo (8) and Callum (10)? Walk up from each, and take the shared person who is reached first:

```sql
WITH RECURSIVE up AS (
    SELECT employee_id AS start_id, employee_id, manager_id, 0 AS distance
    FROM employees
    WHERE employee_id IN (8, 10)
    UNION ALL
    SELECT u.start_id, m.employee_id, m.manager_id, u.distance + 1
    FROM up AS u
    JOIN employees AS m ON m.employee_id = u.manager_id
)
SELECT e.first_name, e.job_title
FROM up AS u
JOIN employees AS e ON e.employee_id = u.employee_id
GROUP BY e.employee_id
HAVING count(DISTINCT u.start_id) = 2
ORDER BY sum(u.distance)
LIMIT 1;
```

```text
 first_name |     job_title
------------+--------------------
 Sofia      | Head of Operations
(1 row)
```

### Other common questions

| Question | Approach |
|---|---|
| Which elements have no children? | `NOT EXISTS (SELECT 1 FROM t AS c WHERE c.parent_id = t.id)`, no recursion needed |
| Only the first two levels? | Carry a depth, and add `WHERE depth < 2` to the *recursive* part |
| May node A be moved below node B? | Only if B is not at or below A. Otherwise a cycle would arise |
| The path as text, for navigation | Carry the path along, as in [Module 8](../08-subqueries-ctes-and-set-operations/06-recursive-ctes.md#depth-and-path) |

## Multiplying along the path

A **bill of materials** lists the parts of a product. Parts consist of other parts, and the same part may be used in several places:

```mermaid
flowchart TD
    B["Bicycle"] -->|2| W["Wheel"]
    B -->|1| F["Frame"]
    W -->|1| R["Rim"]
    W -->|32| S["Spoke"]
    W -->|2| K["Bolt"]
    F -->|4| K
```

How many of each basic part are needed for one bicycle? Multiply the quantities on the way down, then add up:

```sql
WITH RECURSIVE parts (product, part, quantity) AS (
    VALUES ('Bicycle', 'Wheel', 2), ('Bicycle', 'Frame', 1), ('Wheel', 'Rim', 1),
           ('Wheel', 'Spoke', 32), ('Wheel', 'Bolt', 2), ('Frame', 'Bolt', 4)
),
needed AS (
    SELECT part, quantity
    FROM parts
    WHERE product = 'Bicycle'
    UNION ALL
    SELECT p.part, n.quantity * p.quantity
    FROM needed AS n
    JOIN parts AS p ON p.product = n.part
)
SELECT part, sum(quantity) AS total
FROM needed AS n
WHERE NOT EXISTS (SELECT 1 FROM parts AS p WHERE p.product = n.part)
GROUP BY part
ORDER BY part;
```

```text
 part  | total
-------+-------
 Bolt  |     8
 Rim   |     2
 Spoke |    64
(3 rows)
```

The bolts are reached by two paths: 2 wheels × 2 bolts, and 4 in the frame, which makes 8. This is a case where `UNION` in place of `UNION ALL` would be wrong. It removes equal rows, and two different uses of a part with the same quantity would be counted only once.

The reverse question, "in which products is this bolt used?", follows the same table upwards.

## Routes through a network

These are delivery routes between cities, with their duration in hours:

![Six cities connected by seven routes. The fastest way from Lisbon to Vienna leads through Madrid, Paris and Berlin.](images/routes.svg)

*Figure 1. The fastest route is not the one with the fewest stages.*

The routes can be used in both directions, but each is stored once. The CTE `edges` adds the opposite direction. The path is kept in an array, and a city that is already on it is not visited again:

```sql
WITH RECURSIVE routes (a, b, hours) AS (
    VALUES ('Lisbon', 'Madrid', 6), ('Madrid', 'Paris', 10), ('Lisbon', 'Paris', 17), ('Paris', 'London', 5),
           ('Paris', 'Berlin', 10), ('London', 'Berlin', 12), ('Berlin', 'Vienna', 7)
),
edges AS (
    SELECT a AS origin, b AS destination, hours FROM routes
    UNION ALL
    SELECT b, a, hours FROM routes
),
walk AS (
    SELECT 'Lisbon' AS city, 0 AS hours, ARRAY['Lisbon'] AS path
    UNION ALL
    SELECT e.destination, w.hours + e.hours, w.path || e.destination
    FROM walk AS w
    JOIN edges AS e ON e.origin = w.city
    WHERE e.destination <> ALL (w.path)
)
SELECT cardinality(path) - 1 AS stages, hours, array_to_string(path, ' > ') AS route
FROM walk
WHERE city = 'Vienna'
ORDER BY hours;
```

```text
 stages | hours |                       route
--------+-------+----------------------------------------------------
      4 |    33 | Lisbon > Madrid > Paris > Berlin > Vienna
      3 |    34 | Lisbon > Paris > Berlin > Vienna
      5 |    40 | Lisbon > Madrid > Paris > London > Berlin > Vienna
      4 |    41 | Lisbon > Paris > London > Berlin > Vienna
(4 rows)
```

The result contains *every* route that visits no city twice. Sort by `hours` for the fastest, or by `stages` for the one with the fewest stops.

To find the shortest time to each city, group the walk by city. Only the last part of the query changes:

```sql
WITH RECURSIVE routes (a, b, hours) AS (
    VALUES ('Lisbon', 'Madrid', 6), ('Madrid', 'Paris', 10), ('Lisbon', 'Paris', 17), ('Paris', 'London', 5),
           ('Paris', 'Berlin', 10), ('London', 'Berlin', 12), ('Berlin', 'Vienna', 7)
),
edges AS (
    SELECT a AS origin, b AS destination, hours FROM routes
    UNION ALL
    SELECT b, a, hours FROM routes
),
walk AS (
    SELECT 'Lisbon' AS city, 0 AS hours, ARRAY['Lisbon'] AS path
    UNION ALL
    SELECT e.destination, w.hours + e.hours, w.path || e.destination
    FROM walk AS w
    JOIN edges AS e ON e.origin = w.city
    WHERE e.destination <> ALL (w.path)
)
SELECT DISTINCT ON (city) city, hours, array_to_string(path, ' > ') AS fastest_route
FROM walk
ORDER BY city, hours;
```

```text
  city  | hours |               fastest_route
--------+-------+-------------------------------------------
 Berlin |    26 | Lisbon > Madrid > Paris > Berlin
 Lisbon |     0 | Lisbon
 London |    21 | Lisbon > Madrid > Paris > London
 Madrid |     6 | Lisbon > Madrid
 Paris  |    16 | Lisbon > Madrid > Paris
 Vienna |    33 | Lisbon > Madrid > Paris > Berlin > Vienna
(6 rows)
```

### The limits

This works well for small networks. The number of possible paths, however, grows explosively. In a network of 20 cities in which each is connected to all others, there are more than a quadrillion paths between two of them.

Real shortest-path algorithms, such as Dijkstra's, drop a path as soon as a better one to the same place is known. A recursive CTE cannot do that, because each step sees only the rows of the previous step, and not all results so far. Your options:

| Situation | Solution |
|---|---|
| Small network, or few stages | Recursive CTE with a limit, such as `cardinality(path) <= 5` |
| Only reachability, no paths | `UNION` with the bare ids, which visits each node once |
| Road networks | The extension `pgRouting` |
| Medium-sized graphs, custom rules | A PL/pgSQL function with a table of the best results so far, or the application |
| Graph analysis is the core of the product | A graph database, or the extension Apache AGE |

Many "graph" questions need no recursion at all. Friends of friends, for example, are two steps away, and two joins find them.

## Dependencies

Tasks depend on other tasks. In which order can they be done? Give each task a level: 0 if it needs nothing, and otherwise one more than the highest level it depends on:

```sql
WITH RECURSIVE needs (task, needed) AS (
    VALUES ('test', 'build'), ('build', 'download'), ('deploy', 'test'), ('deploy', 'backup')
),
tasks AS (
    SELECT task FROM needs
    UNION
    SELECT needed FROM needs
),
levels AS (
    SELECT t.task, 0 AS level
    FROM tasks AS t
    WHERE NOT EXISTS (SELECT 1 FROM needs AS n WHERE n.task = t.task)
    UNION ALL
    SELECT n.task, l.level + 1
    FROM levels AS l
    JOIN needs AS n ON n.needed = l.task
)
SELECT max(level) AS level, task
FROM levels
GROUP BY task
ORDER BY level, task;
```

```text
 level |   task
-------+----------
     0 | backup
     0 | download
     1 | build
     2 | test
     3 | deploy
(5 rows)
```

Tasks with the same level can run at the same time. "deploy" is reached twice, at level 1 through "backup" and at level 3 through "test". The maximum counts, because it has to wait for both. This is called a **topological order**.

If the dependencies contain a cycle, no order exists. If a task of the cycle also depends on a task of level 0, directly or indirectly, this query never ends. If not, the cycle and everything that depends on it are silently missing from the result. Use the [`CYCLE` clause](../08-subqueries-ctes-and-set-operations/06-recursive-ctes.md#endless-loops) to find it:

```sql
WITH RECURSIVE needs (task, needed) AS (
    VALUES ('a', 'b'), ('b', 'c'), ('c', 'a'), ('d', 'a')
),
walk AS (
    SELECT task AS start, needed FROM needs
    UNION ALL
    SELECT w.start, n.needed
    FROM walk AS w
    JOIN needs AS n ON n.task = w.needed
) CYCLE needed SET is_cycle USING path
SELECT DISTINCT start AS part_of_a_cycle
FROM walk
WHERE needed = start
ORDER BY start;
```

```text
 part_of_a_cycle
-----------------
 a
 b
 c
(3 rows)
```

"d" depends on the cycle but is not part of it, since no path leads back to it.

## Performance

- Index the column by which you search: `parent_id` for trees, and `(origin, destination)` for graphs. For both directions, you need a second index with the columns exchanged.
- Limit the depth in the recursive part, not in the main query.
- Carry only ids and paths through the recursion, and join names and other details at the end.
- PostgreSQL has no statistics for the result of a recursion, and its estimates are often far off. For large results, store them in a temporary table, run `ANALYZE` on it, and continue from there.

## Differences in other databases

- Recursive CTEs exist in all major systems, but arrays do not. Elsewhere, the path is kept as text, and a city is searched for in it with `LIKE` or `INSTR`.
- **Oracle** has `CONNECT BY` with `SYS_CONNECT_BY_PATH` and `CONNECT_BY_ISCYCLE`. **SQL Server** has the type `hierarchyid` and graph tables with `MATCH`.
- The standard SQL:2023 defines graph queries (SQL/PGQ) with `GRAPH_TABLE`. Oracle 23ai supports them, and PostgreSQL 18 does not.

## Common mistakes

- **Using `UNION` when quantities have to be added up.**
- **Forgetting that a node can be reached by several paths**, and counting it several times.
- **Listing all paths in a dense network.**
- **Checking the depth only in the main query.**
- **Assuming that there are no cycles**, because there "should not" be any.

## Interview questions

<details>
<summary><strong>1. What is the difference between a tree and a graph in a database?</strong></summary>

In a tree, each node has at most one parent, so a `parent_id` column is sufficient, and each node is reached by exactly one path. A graph needs a separate table of connections. Nodes can be reached by several paths and cycles can occur, so queries must handle repeats and endless loops.

</details>

<details>
<summary><strong>2. How do you find the shortest path between two nodes in SQL?</strong></summary>

With a recursive CTE that carries the current node, the accumulated cost and the path as an array, excludes nodes already on the path, and is sorted by cost at the end. It lists all paths, so it suits only small graphs or limited depth. For larger ones, use `pgRouting`, a procedural implementation of Dijkstra's algorithm, or a graph database.

</details>

<details>
<summary><strong>3. How do you calculate the total quantity of each part in a product?</strong></summary>

Walk down the bill of materials, multiply the quantity at each level by that of the parent, and add up per part at the end. Use `UNION ALL`, because the same part can be needed in several places in equal quantity.

</details>

<details>
<summary><strong>4. How do you prevent an element from being moved below one of its own descendants?</strong></summary>

Before the change, walk up from the new parent. If the element to be moved is found on the way, reject the change. Do this in a transaction that first takes a lock for the whole tree, so that two simultaneous moves cannot create a cycle together. A trigger can carry out the check, but it needs the lock as well.

</details>

## Exercises

**1.** Which categories have no sub-categories *and* contain no books?

<details>
<summary>Show answer</summary>

```sql
SELECT c.name
FROM categories AS c
WHERE NOT EXISTS (SELECT 1 FROM categories AS s WHERE s.parent_id = c.category_id)
  AND NOT EXISTS (SELECT 1 FROM books AS b WHERE b.category_id = c.category_id);
```

```text
  name
--------
 Poetry
(1 row)
```

No recursion is necessary.

</details>

**2.** For every category, show the number of books in it *including all categories below*. Show only categories with at least two books.

<details>
<summary>Show answer</summary>

```sql
WITH RECURSIVE pairs AS (
    SELECT category_id AS top_id, category_id
    FROM categories
    UNION ALL
    SELECT p.top_id, c.category_id
    FROM pairs AS p
    JOIN categories AS c ON c.parent_id = p.category_id
)
SELECT t.name, count(*) AS books
FROM pairs AS p
JOIN categories AS t ON t.category_id = p.top_id
JOIN books AS b ON b.category_id = p.category_id
GROUP BY t.category_id
HAVING count(*) >= 2
ORDER BY books DESC, t.name;
```

```text
    name     | books
-------------+-------
 Non-fiction |     8
 Fiction     |     4
 Technology  |     4
 Literary    |     2
 Travel      |     2
(5 rows)
```

</details>

**3.** Use the list of parts from this chapter to find all products in which "Bolt" is used, directly or indirectly.

<details>
<summary>Show answer</summary>

```sql
WITH RECURSIVE parts (product, part, quantity) AS (
    VALUES ('Bicycle', 'Wheel', 2), ('Bicycle', 'Frame', 1), ('Wheel', 'Rim', 1),
           ('Wheel', 'Spoke', 32), ('Wheel', 'Bolt', 2), ('Frame', 'Bolt', 4)
),
used_in AS (
    SELECT product FROM parts WHERE part = 'Bolt'
    UNION
    SELECT p.product
    FROM used_in AS u
    JOIN parts AS p ON p.part = u.product
)
SELECT product FROM used_in ORDER BY product;
```

```text
 product
---------
 Bicycle
 Frame
 Wheel
(3 rows)
```

Here `UNION` is the right choice. Only the names matter, and the bicycle is reached through both the wheel and the frame.

</details>

**4.** A table `friendships (person_id, friend_id)` stores each friendship in both directions. Describe a query that suggests people to person 1: friends of friends who are not yet friends, ordered by the number of shared friends.

<details>
<summary>Show answer</summary>

```text
SELECT ff.friend_id, count(*) AS shared_friends
FROM friendships AS f
JOIN friendships AS ff ON ff.person_id = f.friend_id
WHERE f.person_id = 1
  AND ff.friend_id <> 1
  AND NOT EXISTS (
      SELECT 1 FROM friendships AS x
      WHERE x.person_id = 1 AND x.friend_id = ff.friend_id
  )
GROUP BY ff.friend_id
ORDER BY shared_friends DESC;
```

Two steps need one self join and no recursion. Each row of the join is one shared friend, so `count(*)` gives their number.

</details>

## Summary

- A tree has one path to each node, while a graph may have many, and cycles.
- Pairs of each node and its descendants give totals for every level.
- Multiply quantities along the path, and add them up with `UNION ALL`.
- Keep the path in an array to avoid repeats. Listing all paths works only for small networks.
- Dependencies are ordered by the longest path to each task.

---

Previous: [Cohorts and Funnels](05-cohorts-and-funnels.md) | [Module 10 contents](README.md) | Next: [Creating, Altering and Dropping Tables](../11-tables-and-constraints/01-creating-altering-and-dropping-tables.md)
