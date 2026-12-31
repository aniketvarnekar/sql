# Enums and Domains

Previous: [Boolean, UUID and Binary](04-boolean-uuid-and-binary.md) | [Module 3 contents](README.md) | Next: [Arrays and Composite Types](06-arrays-and-composite-types.md)

An order can be pending, shipped, delivered or cancelled, and nothing else. Columns with a short, fixed list of allowed values appear in nearly every schema. PostgreSQL offers several ways to define them, and the most obvious, an enum, is not always the best. This chapter also covers domains, which let you name a rule once and use it in many tables.

**You will learn to:**

- restrict a column to a fixed list in three different ways
- choose between them by asking how the list will change
- define reusable types with domains

## The problem

With plain `text`, nothing prevents `'shipped'`, `'Shipped'` and `'shiped'` from appearing in the same column. Each misspelling quietly drops out of every report. The list has to be enforced by the database.

## Option 1: a CHECK constraint

This is what the bookstore uses for `orders.status`:

```sql
INSERT INTO orders (order_id, customer_id, ordered_at, status)
VALUES (100, 1, '2025-08-01 10:00+00', 'shiped');
```

```text
ERROR:  new row for relation "orders" violates check constraint "orders_status_check"
DETAIL:  Failing row contains (100, 1, 2025-08-01 10:00:00+00, shiped).
```

The column is ordinary text, which every tool and language understands. To change the list, you replace the constraint:

```sql
BEGIN;
ALTER TABLE orders DROP CONSTRAINT orders_status_check;
ALTER TABLE orders ADD CONSTRAINT orders_status_check
    CHECK (status IN ('pending', 'shipped', 'delivered', 'cancelled', 'returned'));
ROLLBACK;
```

```text
BEGIN
ALTER TABLE
ALTER TABLE
ROLLBACK
```

Adding a constraint scans the whole table to check existing rows, and blocks both reads and writes while it does. On a large table, add it as `NOT VALID` first and validate it separately ([Module 14](../14-schema-migrations/02-ddl-locks-and-safe-changes.md#constraints-in-two-steps)).

## Option 2: an enum

An **enum** is a type of your own with an ordered list of labels:

```sql
BEGIN;
CREATE TYPE priority AS ENUM ('low', 'normal', 'high', 'urgent');
CREATE TEMP TABLE tickets (id integer, level priority NOT NULL);
INSERT INTO tickets VALUES (1, 'high'), (2, 'low'), (3, 'urgent'), (4, 'normal');
SELECT * FROM tickets WHERE level >= 'high' ORDER BY level;
INSERT INTO tickets VALUES (5, 'critical');
ROLLBACK;
```

```text
BEGIN
CREATE TYPE
CREATE TABLE
INSERT 0 4
 id | level
----+--------
  1 | high
  3 | urgent
(2 rows)

ERROR:  invalid input value for enum priority: "critical"
LINE 1: INSERT INTO tickets VALUES (5, 'critical');
                                       ^
ROLLBACK
```

Two things distinguish an enum from text:

- **It has an order**, the order in which you declared the labels. `ORDER BY level` puts low before high, and `level >= 'high'` works. As text, "high" would sort before "low", and "urgent" last by luck.
- **It is compact.** Each value takes 4 bytes, however long the label is.

### Changing an enum

Adding or renaming a label is easy:

```sql
BEGIN;
CREATE TYPE priority AS ENUM ('low', 'normal', 'high');
ALTER TYPE priority ADD VALUE 'urgent' AFTER 'high';
ALTER TYPE priority RENAME VALUE 'normal' TO 'medium';
SELECT enum_range(NULL::priority) AS labels;
ROLLBACK;
```

```text
BEGIN
CREATE TYPE
ALTER TYPE
ALTER TYPE
          labels
--------------------------
 {low,medium,high,urgent}
(1 row)

ROLLBACK
```

Removing a label, or changing the order, is not possible. You have to create a new type, convert every column that uses the old one, and drop the old type. On a large table, that conversion rewrites the table.

There is one more trap. A label added to an *existing* enum cannot be used until the transaction that added it has committed. (The example above could use its new label only because the type itself was created in the same transaction.)

```sql
CREATE TYPE demo_priority AS ENUM ('low', 'high');
BEGIN;
ALTER TYPE demo_priority ADD VALUE 'urgent';
SELECT 'urgent'::demo_priority;
ROLLBACK;
DROP TYPE demo_priority;
```

```text
CREATE TYPE
BEGIN
ALTER TYPE
ERROR:  unsafe use of new value "urgent" of enum type demo_priority
LINE 1: SELECT 'urgent'::demo_priority;
               ^
HINT:  New enum values must be committed before they can be used.
ROLLBACK
DROP TYPE
```

Migration tools often run a whole file in one transaction. Put the `ADD VALUE` in one migration and the statements that use it in the next.

## Option 3: a lookup table

The third option is to treat the list as data:

```sql
BEGIN;
CREATE TABLE order_statuses (
    status      text PRIMARY KEY,
    description text NOT NULL,
    sort_order  integer NOT NULL UNIQUE,
    is_final    boolean NOT NULL
);
INSERT INTO order_statuses VALUES
    ('pending',   'Waiting for payment',    1, false),
    ('shipped',   'On its way',             2, false),
    ('delivered', 'Received by customer',   3, true),
    ('cancelled', 'Cancelled and refunded', 4, true);
ALTER TABLE orders ADD FOREIGN KEY (status) REFERENCES order_statuses (status);

SELECT o.order_id, s.description
FROM orders AS o
JOIN order_statuses AS s ON s.status = o.status
WHERE NOT s.is_final
ORDER BY o.order_id;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 4
ALTER TABLE
 order_id |     description
----------+---------------------
       10 | On its way
       11 | On its way
       12 | On its way
       13 | Waiting for payment
       14 | Waiting for payment
(5 rows)

ROLLBACK
```

The allowed values are now rows. Adding one is an `INSERT`, which needs no change to the schema. Each value can carry extra information, such as a description, a display order, a translation or whether it is still in use. The foreign key does the enforcing.

Using the readable text as the key, as here, means that most queries need no join at all. With a numeric key such as `status_id = 3`, every query needs the lookup table to be understood.

## Choosing between them

```mermaid
flowchart TD
    A{"Do values need extra details,<br/>or change without a release?"} -->|Yes| B["Lookup table"]
    A -->|No| C{"Does the order of<br/>the values matter?"}
    C -->|"Yes, and values will<br/>never be removed"| D["Enum"]
    C -->|No| E["text with CHECK"]
```

| | `text` with `CHECK` | Enum | Lookup table |
|---|---|---|---|
| **Add a value** | Replace the constraint | `ADD VALUE`, quick | `INSERT` |
| **Remove a value** | Replace the constraint | Not possible directly | `DELETE`, or mark as retired |
| **Built-in order** | No | Yes | With a column for it |
| **Extra details per value** | No | No | Yes |
| **Users can edit the list** | No | No | Yes |
| **Shared by several tables** | Repeat it, or use a domain | Yes | Yes |
| **Storage** | The text | 4 bytes | The text or a number |

When unsure, use `text` with a `CHECK`. It is the easiest to change into either of the others.

An enum is a poor fit for anything that belongs to the business and not to the code, such as product categories, countries or departments. Those lists grow, change and need descriptions.

## Domains

A **domain** is an existing type with a name and rules of its own. It answers the question "where else did we write this check?"

```sql
BEGIN;
CREATE DOMAIN email_address AS text
    CHECK (VALUE ~ '^[^@\s]+@[^@\s]+\.[^@\s]+$');
CREATE DOMAIN star_rating AS integer
    CHECK (VALUE BETWEEN 1 AND 5);

CREATE TEMP TABLE feedback (email email_address NOT NULL, rating star_rating);
INSERT INTO feedback VALUES ('asha.rao@example.com', 5);
INSERT INTO feedback VALUES ('not an email', 4);
ROLLBACK;
```

```text
BEGIN
CREATE DOMAIN
CREATE DOMAIN
CREATE TABLE
INSERT 0 1
ERROR:  value for domain email_address violates check constraint "email_address_check"
ROLLBACK
```

`VALUE` stands for the value being checked. A domain behaves like its underlying type in expressions, so `rating + 1` is an ordinary integer calculation.

**Use a domain** when the same rule applies in several tables: email addresses, percentages, currency codes, positive amounts. The rule then has one definition and a meaningful name.

**Keep these points in mind:**

- **`NULL` passes the check**, as it does with any `CHECK`. Put `NOT NULL` on the column and not in the domain. PostgreSQL's documentation warns that a `NOT NULL` domain can still produce `NULL`, for example from an outer join.
- **Changing the rule affects every column that uses it.** `ALTER DOMAIN ... ADD CONSTRAINT` checks them all, and `NOT VALID` lets you postpone that check.
- **Some tools show the domain as its base type**, or do not recognise it. Test your ORM and reporting tools before relying on domains widely.

> [!NOTE]
> The email pattern here only checks for something, an `@`, something, a dot and something. Fully correct patterns are very long and still cannot tell you whether an address exists. The only real test is to send a message to it.

## Differences in other databases

- **MySQL** has `ENUM` as a column type instead of a separate named type. It sorts by position, like PostgreSQL.
- **SQL Server**, **SQLite** and **Oracle** before version 23ai have no enum type. Use a `CHECK` constraint or a lookup table.
- Domains are in the SQL standard, but few systems implement them. Oracle added them in version 23ai, including domains that list their values like an enum. SQL Server's alias types are similar without the checks.

## Common mistakes

- **Leaving the list to the application.** Scripts, imports and a second service will write other values.
- **Using an enum for a list that changes often**, or whose values will need removing.
- **Adding and using an enum label in one migration.**
- **Storing unexplained numbers**, such as `status = 3`, with the meaning only in the source code.
- **Putting `NOT NULL` in a domain.**

## Interview questions

<details>
<summary><strong>1. How would you restrict a status column to certain values?</strong></summary>

With a `CHECK` constraint on a text column, an enum type, or a foreign key to a lookup table. `CHECK` is simple and easy to change. An enum adds ordering and compact storage, but labels cannot be removed. A lookup table allows extra attributes and changes without altering the schema. The right choice depends mainly on how often the list changes, and who changes it.

</details>

<details>
<summary><strong>2. What are the drawbacks of enums in PostgreSQL?</strong></summary>

You cannot remove a label or reorder labels without creating a new type and converting the columns. A label added inside a transaction cannot be used until it commits. Labels cannot have attributes such as a description, and the application usually needs its own matching definition, which must be kept in step.

</details>

<details>
<summary><strong>3. What is a domain, and how does it differ from a <code>CHECK</code> constraint?</strong></summary>

A domain is a named type based on an existing type, with constraints attached. A `CHECK` constraint belongs to one table. A domain can be used by columns in many tables, so the rule is defined once. A table's `CHECK` can compare several columns, while a domain's can only examine the one value.

</details>

<details>
<summary><strong>4. Why might you use text as the primary key of a lookup table?</strong></summary>

Because the referring rows are then readable without a join, and filters such as `status = 'shipped'` are clear. The cost is slightly more storage, and renaming a value means updating the referring rows, which `ON UPDATE CASCADE` can do. For short, stable codes this is a good trade.

</details>

## Exercises

**1.** Choose an approach for each: (a) the days of the week, (b) the countries you deliver to, (c) T-shirt sizes from XS to XXL, sorted correctly, (d) the state of a background job in your own code.

<details>
<summary>Show answer</summary>

(a) An enum works, since the list and its order will never change. Many people simply store 1 to 7, as `extract(isodow ...)` does. (b) A lookup table: it changes with the business, and needs names and probably delivery costs. (c) An enum gives the right order, but a lookup table with a sort column is safer, since shops do add sizes. (d) `text` with a `CHECK`: it belongs to the code and will change with releases.

</details>

**2.** Create a domain for percentages from 0 to 100 with up to two decimal places. Test it with 12.345 and with 101.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE DOMAIN percentage AS numeric(5, 2) CHECK (VALUE BETWEEN 0 AND 100);
SELECT 12.345::percentage AS rounded;
SELECT 101::percentage AS too_large;
ROLLBACK;
```

```text
BEGIN
CREATE DOMAIN
 rounded
---------
   12.35
(1 row)

ERROR:  value for domain percentage violates check constraint "percentage_check"
ROLLBACK
```

12.345 is rounded to two places by `numeric(5, 2)`, not rejected. To refuse it, you would base the domain on plain `numeric` and add `CHECK (VALUE = round(VALUE, 2))`.

</details>

**3.** The shop wants a new order status, "returned". List what has to change under each of the three approaches.

<details>
<summary>Show answer</summary>

With `CHECK`: replace the constraint, which scans the table. With an enum: `ALTER TYPE ... ADD VALUE`, committed before it is used. With a lookup table: insert one row. In every case, look for application code and reports that list the statuses, because a new value may fall through them unnoticed. That is usually the larger part of the work.

</details>

## Summary

- Enforce fixed lists in the database, not only in the application.
- `text` with `CHECK` is a good default. Enums add order, and lookup tables add details and flexibility.
- Enum labels can be added and renamed, but not removed or reordered.
- Domains give a name and a single definition to a rule used in several tables.
- Put `NOT NULL` on the column, not in the domain.

---

Previous: [Boolean, UUID and Binary](04-boolean-uuid-and-binary.md) | [Module 3 contents](README.md) | Next: [Arrays and Composite Types](06-arrays-and-composite-types.md)
