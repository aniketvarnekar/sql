# Functional Dependencies

Previous: [Entity-Relationship Modelling](01-entity-relationship-modelling.md) | [Module 13 contents](README.md) | Next: [First to Third Normal Form](03-first-to-third-normal-form.md)

"If I know the order number, I know the customer." Statements of this kind are called **functional dependencies**. They are the only theory you need for judging whether a table is well designed, and the normal forms in the next two chapters are built entirely on them. The idea is simple, and takes ten minutes to learn.

**You will learn to:**

- write down the dependencies of a table
- test an assumption against existing data, and know the limits of such a test
- calculate which columns a key determines
- find all candidate keys of a table

## The idea

`X → Y` is read as "X determines Y". It means: **two rows that agree in X must also agree in Y.** X is called the *determinant*.

Suppose that sales are kept in a single sheet:

| order_id | customer_id | city | book_id | title | quantity |
|---|---|---|---|---|---|
| 1 | 1 | Mumbai | 1 | The Silent Harbour | 1 |
| 1 | 1 | Mumbai | 2 | Queries in Practice | 1 |
| 3 | 1 | Mumbai | 8 | The Glass Orchard | 2 |

These dependencies hold:

- `order_id → customer_id`: each order has one customer
- `customer_id → city`: each customer lives in one city
- `book_id → title`: each book has one title
- `(order_id, book_id) → quantity`: the quantity depends on both together

```mermaid
flowchart LR
    O[order_id] --> C[customer_id] --> CI[city]
    B[book_id] --> T[title]
    K["order_id + book_id"] --> Q[quantity]
```

And these do *not* hold:

- `city → customer_id`: several customers can live in the same city. A dependency has a direction.
- `book_id → quantity`: the same book is ordered in different quantities.

## A rule about the world

A functional dependency is a statement about what *may* happen, not about what the table contains at the moment. In the sheet above, `quantity → book_id` is violated, but `title → book_id` looks true. Is it a rule? No. Two books can have the same title.

So you cannot discover dependencies by looking at data. You must know the subject, or ask. But data can **disprove** an assumption. This query looks for cities with more than one customer:

```sql
SELECT city, count(DISTINCT customer_id) AS customers
FROM customers
GROUP BY city
HAVING count(DISTINCT customer_id) > 1 AND city IS NOT NULL;
```

```text
  city  | customers
--------+-----------
 London |         2
(1 row)
```

One such row is enough, and `city → customer_id` is false. If the query returns nothing, the rule is *not* proven. It has merely not been violated so far.

This test is most useful for a table that someone else designed. Does each book have the same price in every order?

```sql
SELECT book_id, count(DISTINCT unit_price) AS prices, min(unit_price), max(unit_price)
FROM order_items
GROUP BY book_id
HAVING count(DISTINCT unit_price) > 1;
```

```text
 book_id | prices |  min  |  max
---------+--------+-------+-------
       2 |      2 | 29.99 | 34.50
(1 row)
```

It does not. `book_id → unit_price` is not a rule in `order_items`, so the column is not redundant there. It records the price at the time of the sale.

## Kinds of dependency

| Name | Meaning | Example, with the key `(order_id, book_id)` |
|---|---|---|
| Trivial | Y is part of X | `(order_id, book_id) → order_id` |
| Full | Y needs all of X | `(order_id, book_id) → quantity` |
| Partial | Y depends on only a part of the key | `book_id → title` |
| Transitive | Y depends on the key through another column | `order_id → customer_id → city` |

Partial and transitive dependencies are the ones that cause trouble. They mean that a fact is stored more often than once. The city of customer 1 appears in every row of each of their orders.

## Calculating with dependencies

Three rules, known as *Armstrong's axioms*, are sufficient to derive all dependencies from a given set:

1. **Reflexivity.** If Y is part of X, then X → Y.
2. **Augmentation.** If X → Y, then (X, Z) → (Y, Z).
3. **Transitivity.** If X → Y and Y → Z, then X → Z.

In practice you need only one procedure based on them, the **closure**. It answers the question: *which columns does X determine in total?* It is written X⁺.

1. Start with the columns of X.
2. Look for a dependency whose left side is contained in the set. Add its right side.
3. Repeat until nothing changes.

What does `order_id` determine?

| Step | Dependency used | Set |
|---|---|---|
| Start | | order_id |
| 1 | order_id → customer_id | order_id, customer_id |
| 2 | customer_id → city | order_id, customer_id, city |
| End | nothing else applies | |

`title`, `book_id` and `quantity` are missing, so `order_id` is not a key of the sheet. And `(order_id, book_id)`?

| Step | Dependency used | Set |
|---|---|---|
| Start | | order_id, book_id |
| 1 | order_id → customer_id | + customer_id |
| 2 | customer_id → city | + city |
| 3 | book_id → title | + title |
| 4 | (order_id, book_id) → quantity | + quantity |

This gives all columns. `(order_id, book_id)` is therefore a **superkey**. As neither part would be enough on its own, it is also a **candidate key**.

## Finding all candidate keys

A table can have several. Follow this procedure:

1. **Columns that never appear on a right side** must be part of every key, since nothing determines them.
2. Calculate the closure of these columns. If it contains everything, this is the only candidate key.
3. If not, add one further column, then two, and so on, and check each combination. Skip those that already contain a key.

Example: a timetable with the columns `teacher`, `room`, `time` and `course`, and these rules:

- `(teacher, time) → room`: a teacher cannot be in two places at once
- `(room, time) → teacher`: a room can have only one teacher at a time
- `(teacher, time) → course`

`time` is not on any right side, so it belongs to every key. Alone, it determines nothing. Adding one column gives:

| Set | Closure | Key? |
|---|---|---|
| time, teacher | time, teacher, room, course | Yes |
| time, room | time, room, teacher, course | Yes |
| time, course | time, course | No |

There are two candidate keys. Both deserve a constraint. One becomes the primary key, and the other gets `UNIQUE`:

```sql
BEGIN;
CREATE TABLE timetable (
    teacher text NOT NULL,
    room    text NOT NULL,
    time    text NOT NULL,
    course  text NOT NULL,
    PRIMARY KEY (teacher, time),
    UNIQUE (room, time)
);
INSERT INTO timetable VALUES ('Reed', 'R1', 'Mon 9', 'SQL');
INSERT INTO timetable VALUES ('Weiss', 'R1', 'Mon 9', 'Java');
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
ERROR:  duplicate key value violates unique constraint "timetable_room_time_key"
DETAIL:  Key (room, "time")=(R1, Mon 9) already exists.
ROLLBACK
```

This is the practical use of the theory: **every dependency that you find is a rule, and a primary key or unique constraint can enforce it only if the left side is a key.** For `customer_id → city` in the sheet, that is not possible. An [exclusion constraint](../11-tables-and-constraints/05-exclusion-constraints.md#other-kinds-of-conflict) could prevent contradictions, but the city would still be stored many times. The proper solution is a second table, in which `customer_id` is the key.

## Splitting without loss

If a table is split, joining the parts must give exactly the original rows. Fewer would be bad, but the usual fault is *more*. Split the sheet into `(customer_id, city)` and `(city, book_id)`, and join by city: two customers in London would each appear to have bought the books of both.

The rule: a split into two tables is **lossless** if the columns they share are a key of at least one of them. `(order_id, customer_id)` and `(customer_id, city)` share `customer_id`, which is the key of the second. That split is safe.

```sql
WITH sheet (customer_id, city, book_id) AS (
    VALUES (2, 'London', 4), (7, 'London', 2)
),
customer_city AS (SELECT DISTINCT customer_id, city FROM sheet),
city_book AS (SELECT DISTINCT city, book_id FROM sheet)
SELECT cc.customer_id, city, cb.book_id
FROM customer_city AS cc
JOIN city_book AS cb USING (city)
ORDER BY cc.customer_id, cb.book_id;
```

```text
 customer_id |  city  | book_id
-------------+--------+---------
           2 | London |       2
           2 | London |       4
           7 | London |       2
           7 | London |       4
(4 rows)
```

Two rows became four. Nobody can tell which of them are true, so information has been lost, although there are more rows.

## Differences in other databases

The theory applies to every relational database. PostgreSQL uses dependencies in one place that you have seen. After `GROUP BY customer_id`, it lets you select other columns of `customers`, because it knows that the primary key determines them. It also offers statistics on dependencies between columns (`CREATE STATISTICS`), which help the planner with its estimates ([Module 20](../20-query-planner/05-statistics-and-row-estimates.md#cause-1-dependent-columns)).

## Common mistakes

- **Reading rules from sample data.** Data can disprove, but not prove.
- **Confusing the direction.**
- **Overlooking dependencies that change over time.** `book_id → price` holds for the current price, but not for sales.
- **Finding only one candidate key** and leaving the other rules unprotected.

## Interview questions

<details>
<summary><strong>1. What is a functional dependency?</strong></summary>

X → Y means that rows with the same value of X always have the same value of Y. It is a rule of the subject, not a property of the current data. A key is a set of columns that determines all others.

</details>

<details>
<summary><strong>2. What are partial and transitive dependencies?</strong></summary>

Partial: a non-key column depends on only part of a composite key, such as `title` on `book_id` within the key `(order_id, book_id)`. Transitive: it depends on the key through another non-key column, such as `order_id → customer_id → city`. Both cause redundancy, and are removed by second and third normal form.

</details>

<details>
<summary><strong>3. How do you find the candidate keys of a table?</strong></summary>

Write down the dependencies. Columns that appear on no right side belong to every key. Compute the closure, and add columns until it contains all of them. Each minimal set with this property is a candidate key.

</details>

<details>
<summary><strong>4. When is a decomposition lossless?</strong></summary>

When joining the parts gives exactly the original table. For two parts, this is ensured if the shared columns determine all columns of at least one part, that is, if they are a key there. Otherwise the join can produce rows that never existed.

</details>

## Exercises

**1.** A table for car hire has the columns `rental_id`, `car_plate`, `car_model`, `customer_id`, `customer_phone` and `rented_on`. List the dependencies that you would expect, and the key.

<details>
<summary>Show answer</summary>

- `rental_id → car_plate, customer_id, rented_on`
- `car_plate → car_model`
- `customer_id → customer_phone`

`rental_id` determines everything, partly by transitivity, and is the key. If a car can be hired only once a day, `(car_plate, rented_on) → rental_id` also applies, and there is a second candidate key.

</details>

**2.** Given the columns A, B, C, D and E with `A → B`, `B → C` and `(C, D) → E`. Which candidate keys are there?

<details>
<summary>Show answer</summary>

A and D appear on no right side, so both belong to every key. The closure of (A, D) is A, D, then B, then C, and with (C, D) also E. That is everything, so `(A, D)` is the only candidate key.

</details>

**3.** Use the data to check whether `customer_id → status` holds in `orders`. Would it be a rule if the query returned nothing?

<details>
<summary>Show answer</summary>

```sql
SELECT customer_id, count(DISTINCT status) AS statuses
FROM orders
WHERE customer_id IS NOT NULL
GROUP BY customer_id
HAVING count(DISTINCT status) > 1
ORDER BY customer_id;
```

```text
 customer_id | statuses
-------------+----------
           1 |        2
           4 |        2
(2 rows)
```

It does not hold. Even with an empty result, it would not be a rule, because a customer can obviously have orders in different states.

</details>

## Summary

- `X → Y`: the same X always goes with the same Y.
- Dependencies are rules of the subject. Data can only disprove them.
- The closure shows what a set of columns determines. If it is everything, the set is a superkey.
- Partial and transitive dependencies are signs of redundancy.
- A split is lossless if the shared columns are a key of one part.

---

Previous: [Entity-Relationship Modelling](01-entity-relationship-modelling.md) | [Module 13 contents](README.md) | Next: [First to Third Normal Form](03-first-to-third-normal-form.md)
