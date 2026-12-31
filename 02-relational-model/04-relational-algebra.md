# Relational Algebra

Previous: [NULL and Three-Valued Logic](03-null-and-three-valued-logic.md) | [Module 2 contents](README.md) | Next: [Numeric Types](../03-data-types/01-numeric-types.md)

Arithmetic has numbers and operators such as `+` and `×`. Relational algebra has relations and operators that work on whole tables at once. Every SQL query can be broken down into a handful of these operators, and the query planner does something very close to that. Knowing them helps you in two ways: complex queries become a sequence of simple steps, and execution plans become readable.

This chapter uses the traditional symbols because textbooks and exams do. You will not need to write them in practice.

**You will learn to:**

- name the basic operators and write each one in SQL
- break a question into a sequence of operators
- explain how the planner can rewrite a query without changing its result
- solve "for all" questions, such as "customers who bought *every* travel book"

## Relations in, relations out

Each operator takes one or two relations and produces a new relation. The output of one can therefore be the input of the next. This property is called **closure**, and it is why SQL lets you put a query inside another query.

![Six operators. Selection keeps rows, projection keeps columns, join combines matching rows, union keeps rows in either input, intersection rows in both, and difference rows in the first only.](images/algebra-operators.svg)

*Figure 1. The operators you will use most.*

| Operator | Symbol | Result | SQL |
|---|---|---|---|
| **Selection** | σ | The rows that satisfy a condition | `WHERE` |
| **Projection** | π | Some of the columns | `SELECT DISTINCT a, b` |
| **Rename** | ρ | The same data under new names | `AS` |
| **Cartesian product** | × | Every row of one with every row of the other | `CROSS JOIN` |
| **Union** | ∪ | The rows in either | `UNION` |
| **Difference** | − | The rows in the first but not the second | `EXCEPT` |

These six are enough to build everything else. The most useful combinations have their own names:

| Operator | Symbol | Built from | SQL |
|---|---|---|---|
| **Join** | ⋈ | Product, then selection | `JOIN ... ON` |
| **Intersection** | ∩ | Two differences | `INTERSECT` |
| **Semi join** | ⋉ | Join, then projection | `EXISTS` |
| **Anti join** | ▷ | Difference | `NOT EXISTS` |
| **Division** | ÷ | Products and differences | Double `NOT EXISTS` |

> [!WARNING]
> The names mislead. *Selection* corresponds to `WHERE`, not to `SELECT`. The `SELECT` list performs the *projection*.

## One operator at a time

### Selection and projection

"The titles of books that cost more than 30" needs both. In algebra:

```text
π title ( σ price > 30 ( books ) )
```

Read it from the inside out: take `books`, keep the rows with a price over 30, then keep only the title.

```sql
SELECT title
FROM books
WHERE price > 30
ORDER BY title;
```

```text
            title
-----------------------------
 Data Structures Illustrated
 Designing Small Systems
 Queries in Practice
(3 rows)
```

(`ORDER BY` is not part of the algebra, because relations have no order. It is applied at the very end, for presentation.)

### Projection and duplicates

A relation is a set, so algebraic projection removes duplicates. SQL's `SELECT` does not:

```sql
SELECT count(city) AS plain_select,
       count(DISTINCT city) AS algebraic_projection
FROM customers;
```

```text
 plain_select | algebraic_projection
--------------+----------------------
            8 |                    7
(1 row)
```

Two customers live in London. Plain SQL keeps both, and adding `DISTINCT` gives the result the algebra defines. (`count(city)` ignores the two customers with no city.)

### Product and join

The Cartesian product pairs every row with every row. With 14 orders and 10 customers, that makes 140 pairs, most of them meaningless. A selection keeps those that belong together:

```sql
SELECT (SELECT count(*)
        FROM orders CROSS JOIN customers) AS product,
       (SELECT count(*)
        FROM orders AS o CROSS JOIN customers AS c
        WHERE o.customer_id = c.customer_id) AS product_then_selection,
       (SELECT count(*)
        FROM orders AS o JOIN customers AS c
             ON o.customer_id = c.customer_id) AS join_result;
```

```text
 product | product_then_selection | join_result
---------+------------------------+-------------
     140 |                     12 |          12
(1 row)
```

The last two are the same by definition: `orders ⋈ customers` *means* `σ (orders × customers)`. No database computes the full product to get there, as [Module 20](../20-query-planner/04-join-algorithms.md) shows, but it is always a correct way to *think* about a join.

### Union, intersection and difference

These combine two relations that have the same number of columns with compatible types. They work well for questions about membership:

```sql
SELECT customer_id FROM customers
EXCEPT
SELECT customer_id FROM orders
ORDER BY customer_id;
```

```text
 customer_id
-------------
           9
          10
(2 rows)
```

These are the customers who have never ordered. Compare this with `NOT IN` in the [previous chapter](03-null-and-three-valued-logic.md#trap-2-not-in-returns-nothing), which failed on the same data. Set operations treat `NULL`s as equal to each other, so the guest orders do no harm.

`INTERSECT` finds customers who have both ordered and written a review:

```sql
SELECT count(*) AS ordered_and_reviewed
FROM (
    SELECT customer_id FROM orders
    INTERSECT
    SELECT customer_id FROM reviews
) AS both_groups;
```

```text
 ordered_and_reviewed
----------------------
                    7
(1 row)
```

`UNION`, `INTERSECT` and `EXCEPT` remove duplicates, as the algebra requires. Adding `ALL`, as in `UNION ALL`, keeps them and is faster when duplicates are impossible or welcome.

## Building a query from operators

Take the question: *what are the names of authors of technology books that cost more than 30?* Breaking it down gives:

1. **Select** the books that cost more than 30.
2. **Join** them to `categories`, and **select** the technology categories. In the sample data these are category 5 and those whose parent is 5.
3. **Join** to `book_authors`, then to `authors`.
4. **Project** the author's name.

```sql
SELECT DISTINCT a.name
FROM books AS b
JOIN categories AS c     ON c.category_id = b.category_id
JOIN book_authors AS ba  ON ba.book_id = b.book_id
JOIN authors AS a        ON a.author_id = ba.author_id
WHERE b.price > 30
  AND (c.category_id = 5 OR c.parent_id = 5)
ORDER BY a.name;
```

```text
     name
--------------
 Hannah Weiss
 Kenji Mori
 Olivia Grant
 Thomas Reed
(4 rows)
```

`DISTINCT` matters: Thomas Reed is an author of two of these books and would otherwise appear twice.

When a query feels too large, write down the steps like this first. Each step is one operator, and you can run and check each one separately.

## Why the planner cares

Algebra has laws. In arithmetic, `a × (b + c)` equals `a × b + a × c`, and you may use whichever is easier. The same holds for relations:

| Law | Meaning |
|---|---|
| σ₁(σ₂(R)) = σ₂(σ₁(R)) = σ₁ ∧ ₂(R) | Filters can be applied in any order, or together |
| R ⋈ S = S ⋈ R | Inner joins can be swapped |
| (R ⋈ S) ⋈ T = R ⋈ (S ⋈ T) | Inner joins can be regrouped |
| σ(R ⋈ S) = σ(R) ⋈ S, if the condition uses only R | A filter can move inside a join |

The planner uses such laws to generate equivalent plans, and then picks the cheapest. The last law is the most valuable, and is called **predicate pushdown**. Compare two ways of finding the orders of London customers:

```mermaid
flowchart BT
    subgraph late["Filter late"]
        direction BT
        o1["orders<br/>14 rows"] --> j1["join<br/>12 rows"]
        c1["customers<br/>10 rows"] --> j1
        j1 --> s1["keep London<br/>3 rows"]
    end
    subgraph early["Filter early"]
        direction BT
        c2["customers<br/>10 rows"] --> s2["keep London<br/>2 rows"]
        s2 --> j2["join<br/>3 rows"]
        o2["orders<br/>14 rows"] --> j2
    end
```

The results are identical, but filtering early gives the join fewer rows to handle. On large tables the difference can be enormous.

You do not have to do this by hand. Here the filter is deliberately written *outside* a subquery that joins everything:

```sql
EXPLAIN (COSTS OFF)
SELECT order_id
FROM (
    SELECT o.order_id, c.city
    FROM orders AS o
    JOIN customers AS c ON c.customer_id = o.customer_id
) AS all_orders
WHERE city = 'London';
```

```text
                  QUERY PLAN
-----------------------------------------------
 Hash Join
   Hash Cond: (o.customer_id = c.customer_id)
   ->  Seq Scan on orders o
   ->  Hash
         ->  Seq Scan on customers c
               Filter: (city = 'London'::text)
(6 rows)
```

The `Filter` line sits at the very bottom, on the scan of `customers`. The planner moved it there, and also removed the subquery altogether. Both forms of the query produce the same plan, so write the one that is easier to read.

### Where the laws stop

Not everything can be rearranged. Outer joins are the main exception, because moving a filter can change which rows count as unmatched:

```sql
SELECT count(*) AS filter_after_join
FROM customers AS c
LEFT JOIN orders AS o ON o.customer_id = c.customer_id
WHERE o.status = 'shipped';

SELECT count(*) AS filter_inside_join
FROM customers AS c
LEFT JOIN orders AS o ON o.customer_id = c.customer_id
                     AND o.status = 'shipped';
```

```text
 filter_after_join
-------------------
                 3
(1 row)

 filter_inside_join
--------------------
                 10
(1 row)
```

These are different questions. The first asks for shipped orders with their customers. The second asks for every customer, with their shipped order if they have one. [Module 7](../07-joins/02-outer-joins.md#the-condition-trap) returns to this.

A query can also block the planner from moving a filter. `LIMIT`, for example, must see its input exactly as written, so a condition outside a subquery with a `LIMIT` stays outside.

## Division: questions with "every"

*Which customers have bought every travel book?* This is the operator that SQL has no keyword for, and a popular interview question. There are two travel books in the sample data, *A Winter in Kyoto* and *Mountains Without Maps*.

The first approach rephrases "bought every one" as "there is **no** travel book that they have **not** bought":

```sql
SELECT c.first_name
FROM customers AS c
WHERE NOT EXISTS (                       -- there is no ...
    SELECT 1
    FROM books AS b
    WHERE b.category_id = 6              -- ... travel book ...
      AND NOT EXISTS (                   -- ... that they have not bought
          SELECT 1
          FROM orders AS o
          JOIN order_items AS oi ON oi.order_id = o.order_id
          WHERE o.customer_id = c.customer_id
            AND oi.book_id = b.book_id
      )
)
ORDER BY c.first_name;
```

```text
 first_name
------------
 Chloe
 Hiro
(2 rows)
```

The second counts. If a customer has bought as many *different* travel books as exist, they have bought them all:

```sql
SELECT c.first_name
FROM customers AS c
JOIN orders AS o       ON o.customer_id = c.customer_id
JOIN order_items AS oi ON oi.order_id = o.order_id
JOIN books AS b        ON b.book_id = oi.book_id
WHERE b.category_id = 6
GROUP BY c.customer_id, c.first_name
HAVING count(DISTINCT oi.book_id) = (SELECT count(*) FROM books WHERE category_id = 6)
ORDER BY c.first_name;
```

```text
 first_name
------------
 Chloe
 Hiro
(2 rows)
```

Most people find counting easier to read. `DISTINCT` is essential, because buying the same book twice must not count as two books.

The two differ when there is nothing to buy. If the category had no books, the first query would return *every* customer, since nobody has missed anything, while the second would return nobody. Decide which is right for your case. An empty set is worth testing whenever a question contains "every" or "all".

## Common mistakes

- **Confusing selection with `SELECT`.** Selection filters rows and is written `WHERE`.
- **Forgetting that SQL keeps duplicates.** Use `DISTINCT`, or a set operation without `ALL`, when you need a set.
- **Rewriting inner joins to "help" the planner.** It already considers different orders. Improve the statistics or indexes instead.
- **Moving conditions between `ON` and `WHERE` in an outer join** as if it made no difference.
- **Leaving out `DISTINCT` when counting for division.**

## Interview questions

<details>
<summary><strong>1. What are selection and projection, and how do they appear in SQL?</strong></summary>

Selection (σ) keeps the rows that satisfy a condition, and corresponds to `WHERE`. Projection (π) keeps certain columns, and corresponds to the `SELECT` list. Algebraic projection also removes duplicates, so its exact equivalent is `SELECT DISTINCT`.

</details>

<details>
<summary><strong>2. How is a join defined in relational algebra?</strong></summary>

As a Cartesian product followed by a selection: pair every row of one relation with every row of the other, then keep the pairs that satisfy the join condition. Databases produce the same result more efficiently, using nested loops, hash joins or merge joins.

</details>

<details>
<summary><strong>3. What is predicate pushdown?</strong></summary>

An optimisation in which filters are applied as early as possible, before joins and aggregations, so that later steps handle fewer rows. It is valid because of algebraic equivalences. It cannot always be applied: for example, a filter on the optional side of an outer join, or one outside a subquery with `LIMIT`, may not be moved.

</details>

<details>
<summary><strong>4. How would you find the students who have passed every required course?</strong></summary>

This is relational division. Either use a double `NOT EXISTS`, "there is no required course that the student has not passed", or join, group by student, and compare `count(DISTINCT course_id)` with the number of required courses. Mention how each treats an empty list of required courses.

</details>

<details>
<summary><strong>5. Is SQL based on relational algebra?</strong></summary>

Partly. SQL is a declarative language, closer in style to *relational calculus*, which describes a result by its properties. Databases translate it into a tree of algebra-like operators in order to optimise and run it. SQL also goes beyond both, with duplicates, `NULL`, ordering, grouping and recursion.

</details>

## Exercises

**1.** Write this expression in SQL: `π name ( σ country = 'United States' ( authors ) )`.

<details>
<summary>Show answer</summary>

```sql
SELECT DISTINCT name
FROM authors
WHERE country = 'United States'
ORDER BY name;
```

```text
     name
--------------
 Olivia Grant
 Ruth Adler
(2 rows)
```

`DISTINCT` makes it exact, although the names in this table happen not to repeat.

</details>

**2.** Using a set operation, find the authors (by `author_id`) who have no books.

<details>
<summary>Show answer</summary>

```sql
SELECT author_id FROM authors
EXCEPT
SELECT author_id FROM book_authors;
```

```text
 author_id
-----------
         9
(1 row)
```

Author 9 is Ruth Adler. In algebra this is `π author_id (authors) − π author_id (book_authors)`.

</details>

**3.** Express intersection using only `EXCEPT`, and test it on the customers who have both ordered and reviewed.

<details>
<summary>Show answer</summary>

`A ∩ B` equals `A − (A − B)`: start with A, and remove everything that is in A but not in B.

```sql
SELECT customer_id FROM orders
EXCEPT
(
    SELECT customer_id FROM orders
    EXCEPT
    SELECT customer_id FROM reviews
)
ORDER BY customer_id;
```

```text
 customer_id
-------------
           1
           2
           3
           5
           6
           7
           8
(7 rows)
```

The seven customers match the count found earlier in this chapter with `INTERSECT`.

</details>

**4.** Which books have been reviewed by every customer who lives in London?

<details>
<summary>Show answer</summary>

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
)
ORDER BY b.title;
```

```text
        title
---------------------
 Queries in Practice
(1 row)
```

Read it as "there is no London customer who has not reviewed this book". The London customers are Ben and Grace, and this is the only book that both of them have reviewed.

</details>

## Summary

- Relational algebra operators take relations and return relations, so they can be combined freely.
- Selection is `WHERE`, projection is the `SELECT` list, and a join is a product followed by a selection.
- Algebraic laws let the planner reorder joins and move filters without changing the result. Outer joins limit this.
- Write queries for clarity, as a sequence of simple steps, and let the planner find an efficient order.
- "Every" questions are relational division: use a double `NOT EXISTS`, or compare counts.

---

Previous: [NULL and Three-Valued Logic](03-null-and-three-valued-logic.md) | [Module 2 contents](README.md) | Next: [Numeric Types](../03-data-types/01-numeric-types.md)
