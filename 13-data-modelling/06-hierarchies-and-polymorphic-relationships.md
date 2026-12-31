# Hierarchies and Polymorphic Relationships

Previous: [Denormalisation](05-denormalisation.md) | [Module 13 contents](README.md) | Next: [History, Auditing and Soft Deletes](07-history-auditing-and-soft-deletes.md)

Some structures do not fit into tables without a decision. Trees of any depth. Comments that can belong to a book, an author or an order. Products of which each kind has different properties. For each there are several well-known patterns. This chapter compares them, with measurements where they matter.

**You will learn to:**

- choose among four ways to store a tree
- link a table to one of several others without losing foreign keys
- store subtypes, such as different kinds of payment
- avoid the "entity-attribute-value" trap

## Storing trees

![The same tree as adjacency list, path, nested sets and closure table.](images/storing-trees.svg)

*Figure 1. Four ways to store the same tree. The highlighted rows answer "what is in Tech?"*

### Adjacency list

Each row knows its parent, as in `categories.parent_id` and `employees.manager_id`. It is simple, has a real foreign key, and moving a branch changes a single row. Questions across several levels need a [recursive query](../08-subqueries-ctes-and-set-operations/06-recursive-ctes.md).

### Path

Each row stores its complete path from the root. The extension `ltree`, which is included with PostgreSQL, has a type and operators for this:

```sql
BEGIN;
CREATE EXTENSION ltree;
CREATE TEMP TABLE topics (name text NOT NULL, path ltree PRIMARY KEY);
INSERT INTO topics VALUES
    ('Books', 'books'), ('Tech', 'books.tech'), ('SQL', 'books.tech.sql'),
    ('Joins', 'books.tech.sql.joins'), ('Travel', 'books.travel');

SELECT name, nlevel(path) AS level FROM topics WHERE path <@ 'books.tech' ORDER BY path;
SELECT string_agg(name, ' > ' ORDER BY path) AS breadcrumb FROM topics WHERE path @> 'books.tech.sql.joins';

UPDATE topics
SET path = 'books.travel' || subpath(path, nlevel('books.tech.sql') - 1)
WHERE path <@ 'books.tech.sql'
RETURNING name, path;
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE TABLE
INSERT 0 5
 name  | level
-------+-------
 Tech  |     2
 SQL   |     3
 Joins |     4
(3 rows)

         breadcrumb
----------------------------
 Books > Tech > SQL > Joins
(1 row)

 name  |          path
-------+------------------------
 SQL   | books.travel.sql
 Joins | books.travel.sql.joins
(2 rows)

UPDATE 2
ROLLBACK
```

`<@` means "is below or equal to", and `@>` "is above or equal to". The last statement moves the branch `sql` below `travel`. It has to change every row of the branch. The path contains no foreign key, so nothing guarantees that `books.tech` exists.

### Nested sets

Each node gets two numbers from a walk around the tree. Everything below it lies between them. Reading is fast, but inserting a node changes the numbers of every row to the right of it, on average about half of the table. This pattern dates from the time before recursive queries, and is rarely a good choice for new designs.

### Closure table

An additional table contains *every* pair of ancestor and descendant, including each node with itself:

```sql
BEGIN;
CREATE TEMP TABLE category_paths AS
WITH RECURSIVE pairs AS (
    SELECT category_id AS ancestor_id, category_id AS descendant_id, 0 AS depth
    FROM categories
    UNION ALL
    SELECT p.ancestor_id, c.category_id, p.depth + 1
    FROM pairs AS p
    JOIN categories AS c ON c.parent_id = p.descendant_id
)
SELECT * FROM pairs;

SELECT c.name, p.depth
FROM category_paths AS p
JOIN categories AS c ON c.category_id = p.descendant_id
WHERE p.ancestor_id = 5
ORDER BY p.depth, c.name;

INSERT INTO category_paths
SELECT ancestor_id, 99, depth + 1 FROM category_paths WHERE descendant_id = 9
UNION ALL
SELECT 99, 99, 0;
SELECT ancestor_id, depth FROM category_paths WHERE descendant_id = 99 ORDER BY depth;
ROLLBACK;
```

```text
BEGIN
SELECT 25
      name       | depth
-----------------+-------
 Technology      |     0
 Algorithms      |     1
 Databases       |     1
 Software Design |     1
(4 rows)

INSERT 0 4
 ancestor_id | depth
-------------+-------
          99 |     0
           9 |     1
           5 |     2
           2 |     3
(4 rows)

ROLLBACK
```

The second part adds a new category 99 below category 9 (Databases). It takes over all ancestors of its parent, one level deeper, plus itself. With foreign keys on both columns, every pair refers to categories that exist. That the pairs agree with the tree must be ensured by the program or by a trigger.

### Comparison

For a tree with 200,000 nodes and eight children each, I measured the question "how many nodes are below this one?", for a node with 37,000 below it:

| | Size with indexes | Time | Move a branch | Foreign key |
|---|---|---|---|---|
| Adjacency list | 13 MB | 20 ms | One row | Yes |
| Path (`ltree`) | 73 MB | 16 ms | All rows of the branch | No |
| Closure table | 101 MB, in addition | 2 ms | Many rows | Yes |

The simple solution does better than its reputation. **Start with the adjacency list.** Recursive queries are fast if `parent_id` has an index. Use `ltree` if you mostly need breadcrumbs or searches by path. A closure table is worthwhile for very frequent questions about large branches in a tree that changes little.

## A reference to one of several tables

Notes should be possible for books, authors and orders. A frequent solution, which some frameworks produce automatically, looks like this:

| note_id | target_type | target_id | body |
|---|---|---|---|
| 1 | book | 3 | Order more copies |
| 2 | author | 6 | Invite to an event |

This is called a **polymorphic association**. `target_id` refers to different tables, depending on `target_type`. The database cannot check that, because a foreign key always has exactly one target. When a book is deleted, its notes remain as orphans. Joins become awkward, and misspelled types go unnoticed.

Three better solutions:

**1. A separate foreign key for each target**, with the rule that exactly one is filled in:

```sql
BEGIN;
CREATE TEMP TABLE t_books (book_id int PRIMARY KEY);
CREATE TEMP TABLE t_authors (author_id int PRIMARY KEY);
INSERT INTO t_books VALUES (3);
INSERT INTO t_authors VALUES (6);

CREATE TEMP TABLE notes (
    note_id   int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    book_id   int REFERENCES t_books ON DELETE CASCADE,
    author_id int REFERENCES t_authors ON DELETE CASCADE,
    body      text NOT NULL,
    CONSTRAINT exactly_one_target CHECK (num_nonnulls(book_id, author_id) = 1)
);
INSERT INTO notes (book_id, body) VALUES (3, 'Order more copies');
INSERT INTO notes (author_id, body) VALUES (6, 'Invite to an event');
SAVEPOINT s;
INSERT INTO notes (book_id, author_id, body) VALUES (3, 6, 'Which one?');
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
INSERT 0 1
INSERT 0 1
CREATE TABLE
INSERT 0 1
INSERT 0 1
SAVEPOINT
ERROR:  new row for relation "notes" violates check constraint "exactly_one_target"
DETAIL:  Failing row contains (3, 3, 6, Which one?).
ROLLBACK
```

This is the best choice for up to about five targets. The empty columns take practically no space.

**2. A separate table for each target**: `book_notes`, `author_notes`. Suitable if notes on different things are never displayed together.

**3. A common parent.** All things that can have notes get a row in a table `subjects`, and `books` and `authors` refer to it. The notes then have a single, real foreign key. This suits systems in which many kinds of object share comments, files and permissions.

## Subtypes

All payments have an amount and a date. Card payments also have the last four digits, and bank transfers an account number. There are three patterns:

| | One table for all | A table per subtype, plus a common one | Separate tables |
|---|---|---|---|
| Structure | All columns, many empty | `payments` and `card_payments`, `transfer_payments` | `card_payments`, `transfer_payments` |
| Query across all kinds | Simple | Simple for common columns | `UNION ALL` |
| Rules per subtype | `CHECK` | `NOT NULL` in the subtable | `NOT NULL` |
| References from other tables | One foreign key | One foreign key | Not possible for all |
| Suits | Few differences | Many differences | Kinds with little in common |

For the first pattern, checks ensure that each kind has the right columns. For the second, a trick prevents a card payment from getting a row in the wrong subtable. The type is part of the key:

```sql
BEGIN;
CREATE TEMP TABLE pay (
    payment_id int PRIMARY KEY,
    kind       text NOT NULL CHECK (kind IN ('card', 'transfer')),
    amount     numeric(10, 2) NOT NULL,
    UNIQUE (payment_id, kind)
);
CREATE TEMP TABLE card_pay (
    payment_id  int PRIMARY KEY,
    kind        text NOT NULL DEFAULT 'card' CHECK (kind = 'card'),
    last_digits char(4) NOT NULL,
    FOREIGN KEY (payment_id, kind) REFERENCES pay (payment_id, kind)
);
INSERT INTO pay VALUES (1, 'card', 20.00), (2, 'transfer', 35.00);
INSERT INTO card_pay (payment_id, last_digits) VALUES (1, '4242');
INSERT INTO card_pay (payment_id, last_digits) VALUES (2, '1111');
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
INSERT 0 2
INSERT 0 1
ERROR:  insert or update on table "card_pay" violates foreign key constraint "card_pay_payment_id_kind_fkey"
DETAIL:  Key (payment_id, kind)=(2, card) is not present in table "pay".
ROLLBACK
```

Payment 2 is a transfer, and cannot receive card details.

PostgreSQL also has table inheritance (`INHERITS`). Avoid it for this purpose. Unique constraints and foreign keys do not apply across the child tables.

## Flexible attributes

Books have a number of pages, posters a size, and gift cards an expiry date. New kinds of product should be possible without changing the schema. A tempting idea is one row for each property:

| product_id | attribute | value |
|---|---|---|
| 1 | pages | 320 |
| 1 | language | en |
| 2 | width_cm | 60 |

This is **entity-attribute-value**, or EAV. It is flexible, and gives up nearly everything a database can do:

- `value` is text. Nothing prevents `pages = 'blue'`.
- No property can be required.
- To show a product, you must [pivot](../10-query-patterns/04-pivoting-and-unpivoting.md) the rows.
- Each condition needs another join.

A `jsonb` column is a better way to store properties that vary:

```sql
BEGIN;
CREATE TEMP TABLE products (
    product_id int PRIMARY KEY,
    kind       text NOT NULL,
    price      numeric(8, 2) NOT NULL,
    details    jsonb NOT NULL DEFAULT '{}',
    CHECK (kind <> 'book' OR jsonb_typeof(details -> 'pages') = 'number')
);
INSERT INTO products VALUES
    (1, 'book', 18.00, '{"pages": 320, "language": "en"}'),
    (2, 'poster', 9.50, '{"width_cm": 60}');
SELECT product_id, price, details ->> 'language' AS language
FROM products
WHERE (details ->> 'pages')::int > 300;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 2
 product_id | price | language
------------+-------+----------
          1 | 18.00 | en
(1 row)

ROLLBACK
```

I compared the three for 200,000 products with five properties each, and a search with three conditions:

| | Size with indexes | Search |
|---|---|---|
| Ordinary columns | 16 MB | 7 ms |
| `jsonb` | 32 MB | 17 ms |
| EAV | 82 MB | 41 ms |

A good rule: properties that all products have, or by which you often search, become ordinary columns. The rest goes into `jsonb`. Module 17 covers [querying](../17-json-and-text-search/01-querying-jsonb.md) and [indexing](../17-json-and-text-search/03-modelling-and-indexing-jsonb.md) it.

> [!WARNING]
> There is a catch in the `CHECK` above. If `pages` is missing altogether, `jsonb_typeof` returns `NULL`, and the check passes. For a required property, add `details ? 'pages'` to the condition.

## Differences in other databases

- `ltree` and `jsonb` are specific to PostgreSQL. **SQL Server** has the type `hierarchyid`, and **Oracle** the clause `CONNECT BY`.
- **MySQL** has recursive queries from version 8.0, and a type `JSON`.

## Common mistakes

- **Choosing a complicated tree model** without having measured the simple one.
- **`target_type` and `target_id` without a foreign key.**
- **EAV for properties that are known.**
- **A table for each customer or year.** Tables should not differ only in their data.
- **Forgetting the index on `parent_id`.**

## Interview questions

<details>
<summary><strong>1. How can you store a hierarchy in a relational database?</strong></summary>

As an adjacency list with `parent_id` and recursive queries, as a stored path, as nested sets, or with a closure table. The adjacency list is the simplest, and sufficient in most cases. Path and closure table speed up reading at the price of more effort on changes and more space. Nested sets are expensive to change.

</details>

<details>
<summary><strong>2. What is wrong with a polymorphic association, and what are the alternatives?</strong></summary>

With `target_type` and `target_id`, no foreign key is possible, so orphans and wrong references can arise. Alternatives: a nullable foreign key for each target with a check that exactly one is set, a separate table per target, or a common parent table.

</details>

<details>
<summary><strong>3. Why is EAV considered an anti-pattern?</strong></summary>

Data types, required values and foreign keys are lost. Queries need a join per property or a pivot, and are slow. It is more sensible to use ordinary columns for known properties and `jsonb` for those that vary. EAV can be justified if the properties are defined by users at run time and are described in tables of their own.

</details>

<details>
<summary><strong>4. How do you model subtypes?</strong></summary>

One table for all if the subtypes differ little, a common table with one additional table per subtype if they differ considerably, or completely separate tables if they are hardly ever used together. With a common table, a composite foreign key on id and type can guarantee that each row is in the right subtable.

</details>

## Exercises

**1.** Use the closure table from above to find the main category (the root) of each category that contains books.

<details>
<summary>Show answer</summary>

```sql
WITH RECURSIVE pairs AS (
    SELECT category_id AS ancestor_id, category_id AS descendant_id FROM categories
    UNION ALL
    SELECT p.ancestor_id, c.category_id
    FROM pairs AS p
    JOIN categories AS c ON c.parent_id = p.descendant_id
)
SELECT root.name AS main_category, count(*) AS books
FROM pairs AS p
JOIN categories AS root ON root.category_id = p.ancestor_id AND root.parent_id IS NULL
JOIN books AS b ON b.category_id = p.descendant_id
GROUP BY root.name
ORDER BY root.name;
```

```text
 main_category | books
---------------+-------
 Fiction       |     4
 Non-fiction   |     8
(2 rows)
```

Here the pairs are calculated. With a stored closure table, only the last part would remain.

</details>

**2.** Images can belong to a product, a shop or an event. There will be no other kinds. Which model do you choose?

<details>
<summary>Show answer</summary>

One table `images` with `product_id`, `shop_id` and `event_id`, each a foreign key, and `CHECK (num_nonnulls(product_id, shop_id, event_id) = 1)`. There are three fixed targets, so the few empty columns do no harm, and all references are checked.

</details>

**3.** A colleague suggests a table `settings (user_id, name, value)` for user settings such as theme and language. Is this EAV? Is it a problem?

<details>
<summary>Show answer</summary>

It is the same form, but often acceptable. Settings are read as a whole for one user, are optional, and nobody searches for all users with a certain combination. A `jsonb` column in `users` would be a good alternative, needing only one row. If a setting is used in queries, for example `language` for sending emails, it should become an ordinary column.

</details>

## Summary

- Trees: start with `parent_id` and a recursive query. Path and closure tables speed up reading, and make changes more expensive.
- For references to one of several tables, use one foreign key each and `num_nonnulls(...) = 1`.
- For subtypes, include the type in the key.
- Known properties belong in columns, and varying ones in `jsonb`. Avoid EAV.

---

Previous: [Denormalisation](05-denormalisation.md) | [Module 13 contents](README.md) | Next: [History, Auditing and Soft Deletes](07-history-auditing-and-soft-deletes.md)
