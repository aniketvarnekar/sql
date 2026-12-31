# UNIQUE, CHECK and NOT NULL

Previous: [Foreign Keys and Referential Actions](03-foreign-keys-and-referential-actions.md) | [Module 11 contents](README.md) | Next: [Exclusion Constraints](05-exclusion-constraints.md)

A negative price, two accounts with the same email address, an order without a date. Each is a bug somewhere, and each is cheap to prevent and expensive to clean up. These three constraints are the everyday tools for that. They are simple, except where `NULL` is involved, and there they regularly surprise people.

**You will learn to:**

- write checks on one or several columns, and know what they cannot do
- control how `UNIQUE` treats `NULL`
- enforce a rule for only some of the rows
- give constraints useful names, and handle their errors in an application

```mermaid
flowchart TD
    Q["What must be true?"] --> A["The value must be present"] --> A1["NOT NULL"]
    Q --> B["The values of one row must fit together"] --> B1["CHECK"]
    Q --> C["No two rows may be equal"] --> C1["UNIQUE"]
    Q --> D["The value must exist in another table"] --> D1["FOREIGN KEY"]
    Q --> E["No two rows may overlap or conflict"] --> E1["EXCLUDE"]
```

## NOT NULL

`NOT NULL` is the most valuable constraint of all. Each column that cannot be `NULL` saves you a special case in every query, and prevents the traps of [three-valued logic](../02-relational-model/03-null-and-three-valued-logic.md).

Note that an empty string is not `NULL`. For text columns, `NOT NULL` alone does not stop an empty name. Add a check, such as `CHECK (trim(name) <> '')`.

## CHECK

A check constraint is a condition that every row must satisfy:

```sql
BEGIN;
CREATE TEMP TABLE discounts (
    code      text PRIMARY KEY,
    percent   int CONSTRAINT percent_in_range CHECK (percent BETWEEN 1 AND 100),
    amount    numeric(8, 2) CHECK (amount > 0),
    starts_on date NOT NULL,
    ends_on   date NOT NULL,
    CONSTRAINT ends_after_start CHECK (ends_on >= starts_on),
    CONSTRAINT percent_or_amount CHECK (num_nonnulls(percent, amount) = 1)
);
INSERT INTO discounts VALUES ('SUMMER', 10, NULL, '2025-06-01', '2025-08-31');
SAVEPOINT s;
INSERT INTO discounts VALUES ('WRONG1', 10, NULL, '2025-06-01', '2025-05-31');
ROLLBACK TO s;
INSERT INTO discounts VALUES ('WRONG2', 10, 5.00, '2025-06-01', '2025-06-30');
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
SAVEPOINT
ERROR:  new row for relation "discounts" violates check constraint "ends_after_start"
DETAIL:  Failing row contains (WRONG1, 10, null, 2025-06-01, 2025-05-31).
ROLLBACK
ERROR:  new row for relation "discounts" violates check constraint "percent_or_amount"
DETAIL:  Failing row contains (WRONG2, 10, 5.00, 2025-06-01, 2025-06-30).
ROLLBACK
```

`num_nonnulls` counts the arguments that are not `NULL`. It is an elegant way to say "exactly one of these columns must be filled".

### NULL passes every check

A row is rejected only if the condition is **false**. If the result is unknown, the row is accepted:

```sql
BEGIN;
CREATE TEMP TABLE items (price numeric CHECK (price > 0));
INSERT INTO items VALUES (NULL);
SELECT count(*) AS accepted FROM items;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
 accepted
----------
        1
(1 row)

ROLLBACK
```

This is the opposite of `WHERE`, which keeps a row only if the condition is *true*. A check therefore does not replace `NOT NULL`. If the value is required, write both.

### What a check cannot do

A check sees **only the row that is being written**. It cannot look at other rows or tables:

```sql
BEGIN;
CREATE TEMP TABLE items (
    category_id int CHECK (category_id IN (SELECT category_id FROM categories))
);
ROLLBACK;
```

```text
BEGIN
ERROR:  cannot use subquery in check constraint
LINE 2:     category_id int CHECK (category_id IN (SELECT category_i...
                                               ^
ROLLBACK
```

A foreign key is the right tool here. Do not try to get round the restriction with a function that contains a query. PostgreSQL would accept it, but it checks only when *this* row changes, not when the other table does. The rule would then be broken without an error, and restoring a backup could fail.

The same applies to `current_date`. `CHECK (birth_date <= current_date)` is accepted. But a check should depend on nothing except the row, because PostgreSQL assumes that a row that was valid stays valid. A condition such as `CHECK (valid_until >= current_date)` would be true today and false tomorrow, and a backup from last year could not be restored.

## UNIQUE

A unique constraint forbids two rows with the same value, or the same *combination* of values. In the bookstore, `UNIQUE (book_id, customer_id)` in `reviews` allows each customer one review per book.

Think carefully about which columns belong together. `UNIQUE (a, b)` is much weaker than `UNIQUE (a), UNIQUE (b)`.

### NULLs are not equal

By default, any number of rows may contain `NULL`, since two unknown values are not considered equal:

```sql
BEGIN;
CREATE TEMP TABLE seats (
    hall text NOT NULL,
    seat text,
    UNIQUE (hall, seat)
);
INSERT INTO seats VALUES ('A', NULL), ('A', NULL);
SELECT count(*) AS rows_with_default FROM seats;

CREATE TEMP TABLE seats_strict (
    hall text NOT NULL,
    seat text,
    UNIQUE NULLS NOT DISTINCT (hall, seat)
);
INSERT INTO seats_strict VALUES ('A', NULL), ('A', NULL);
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 2
 rows_with_default
-------------------
                 2
(1 row)

CREATE TABLE
ERROR:  duplicate key value violates unique constraint "seats_strict_hall_seat_key"
DETAIL:  Key (hall, seat)=(A, null) already exists.
ROLLBACK
```

For a single optional column, such as a tax number, the default is right: many customers have none. For a combination in which one part is optional, it is often a hole in the rule. `NULLS NOT DISTINCT`, available from version 15, closes it.

### Unique for some of the rows

"A customer may have many addresses, but only one main address." The rule applies to part of the table. A **partial unique index** expresses it:

```sql
BEGIN;
CREATE TEMP TABLE addresses (customer_id int NOT NULL, street text NOT NULL, is_main boolean NOT NULL);
CREATE UNIQUE INDEX one_main_address ON addresses (customer_id) WHERE is_main;
INSERT INTO addresses VALUES (1, 'Hill Road', true), (1, 'Lake Street', false), (1, 'Park Lane', false);
INSERT INTO addresses VALUES (1, 'New Street', true);
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE INDEX
INSERT 0 3
ERROR:  duplicate key value violates unique constraint "one_main_address"
DETAIL:  Key (customer_id)=(1) already exists.
ROLLBACK
```

The index contains only the rows with `is_main`, so only they have to be unique. The same technique serves for "only one open cart per user", and for unique names among records that have not been marked as deleted.

Such conditions, and expressions such as `lower(email)`, are possible only with `CREATE UNIQUE INDEX`, not with the `UNIQUE` constraint. The effect is the same, except that a foreign key cannot refer to such an index, and it cannot be deferred.

### Swapping two values

A unique constraint is checked for each row as it is written. Exchanging two positions in one statement therefore fails, although the end result would be valid. A constraint that is `DEFERRABLE` is checked at the end of the statement:

```sql
BEGIN;
CREATE TEMP TABLE chapters (title text, position int UNIQUE DEFERRABLE);
INSERT INTO chapters VALUES ('Joins', 1), ('Queries', 2);
UPDATE chapters SET position = 3 - position;
SELECT * FROM chapters ORDER BY position;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 2
UPDATE 2
  title  | position
---------+----------
 Queries |        1
 Joins   |        2
(2 rows)

ROLLBACK
```

## A fixed list of values

There are three ways to allow only certain values, such as an order status:

| Way | Advantage | Drawback |
|---|---|---|
| `CHECK (status IN (...))` | Simple, visible in the definition | A new value needs a changed constraint |
| Enum type | Compact, has an order | Values can be added, but not removed ([Module 3](../03-data-types/05-enums-and-domains.md)) |
| Lookup table with a foreign key | New values are just rows, and may have a description | One more table |

Use a check or enum if the program must be changed for each new value anyway. Use a table if users can add values themselves.

## Names and errors

If you do not name a constraint, PostgreSQL invents a name such as `discounts_amount_check`. For important rules, choose one that explains the rule, because users of the database will see it in error messages.

An application should let the database do the check, and translate the error. Each kind has a fixed code, the `SQLSTATE`:

| Code | Violation |
|---|---|
| `23502` | `NOT NULL` |
| `23503` | Foreign key (`23001` for `RESTRICT`, from version 18) |
| `23505` | Unique |
| `23514` | Check |
| `23P01` | Exclusion |

PostgreSQL drivers provide the code and the name of the constraint. In Java, `SQLException.getSQLState()` returns the code. So `23505` on `customers_email_key` can become "This email address is already registered". Do not search the text of the message, because it depends on the language and version.

## Validation in the application as well

Constraints do not replace validation in the application, which can give friendly messages for a whole form at once. But the application is not the only one that writes: there are imports, scripts, other services and bugs. The application *informs*, and the database *guarantees*.

Complicated rules that change often, such as who gets which discount, belong in the application. Rules that must hold for as long as the data exists belong in the database.

## Adding a constraint to existing data

`ALTER TABLE ... ADD CONSTRAINT` checks all rows, and fails if one of them breaks the rule:

```sql
BEGIN;
ALTER TABLE books ADD CONSTRAINT year_required CHECK (published_year IS NOT NULL);
ROLLBACK;
```

```text
BEGIN
ERROR:  check constraint "year_required" of relation "books" is violated by some row
ROLLBACK
```

Find the rows that violate the rule with `WHERE NOT (condition)`, or `WHERE (condition) IS NOT TRUE` to include unknown results, and correct them first. With `NOT VALID`, the rule applies to new rows only, until you validate the old ones ([Module 14](../14-schema-migrations/02-ddl-locks-and-safe-changes.md#constraints-in-two-steps)). From version 18, this also works for `NOT NULL`.

## Differences in other databases

- **MySQL** ignored `CHECK` without a word before version 8.0.16.
- **SQL Server** treats two `NULL`s as equal in a unique constraint, so only one is allowed. A filtered index gives the behaviour of PostgreSQL.
- **Oracle** treats the empty string as `NULL`.
- Partial unique indexes exist in PostgreSQL, SQLite and SQL Server, but not in MySQL.

## Common mistakes

- **Assuming that `CHECK` rejects `NULL`.**
- **Assuming that `UNIQUE` allows only one `NULL`.**
- **Calling a function with a query inside a check.**
- **Using the current date in a check.**
- **Checking for duplicates only in the application** ([Finding and Removing Duplicates](../10-query-patterns/02-finding-and-removing-duplicates.md)).
- **Leaving out constraints "for now".** By the time you want to add them, the data already breaks them.

## Interview questions

<details>
<summary><strong>1. Why does <code>CHECK (price > 0)</code> accept <code>NULL</code>?</strong></summary>

A check fails only if its condition is false. With `NULL`, the comparison is unknown, and the row passes. Combine it with `NOT NULL` if a value is required.

</details>

<details>
<summary><strong>2. How many <code>NULL</code>s can a unique column contain?</strong></summary>

In PostgreSQL any number, because `NULL`s are treated as different. From version 15, `UNIQUE NULLS NOT DISTINCT` allows only one. In SQL Server, only one is allowed by default.

</details>

<details>
<summary><strong>3. How do you ensure that each user has at most one active subscription?</strong></summary>

With a partial unique index: `CREATE UNIQUE INDEX ON subscriptions (user_id) WHERE status = 'active'`. It is safe with concurrent requests, unlike a check in the application, and it does not restrict ended subscriptions.

</details>

<details>
<summary><strong>4. Should validation be in the database or in the application?</strong></summary>

In both, for different purposes. The application gives quick, helpful feedback. The database guarantees the basic rules for all programs, imports and manual changes, also when several transactions run at the same time. Rules about uniqueness and references can only be enforced reliably in the database.

</details>

## Exercises

**1.** Write a table `memberships` with a member id, a level (`basic` or `gold`), a start date, and an optional end date that must be later than the start. Test that a wrong end date is rejected, and an empty one accepted.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE TEMP TABLE memberships (
    member_id int NOT NULL,
    level     text NOT NULL CHECK (level IN ('basic', 'gold')),
    starts_on date NOT NULL,
    ends_on   date,
    CONSTRAINT ends_after_start CHECK (ends_on > starts_on)
);
INSERT INTO memberships VALUES (1, 'gold', '2025-01-01', NULL);
INSERT INTO memberships VALUES (2, 'gold', '2025-01-01', '2024-12-31');
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
ERROR:  new row for relation "memberships" violates check constraint "ends_after_start"
DETAIL:  Failing row contains (2, gold, 2025-01-01, 2024-12-31).
ROLLBACK
```

The rule that `NULL` passes a check is useful here. No special case for the empty end date is needed.

</details>

**2.** Extend the table with the rule that each member has at most one membership without an end date.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE TEMP TABLE memberships (member_id int NOT NULL, starts_on date NOT NULL, ends_on date);
CREATE UNIQUE INDEX one_open_membership ON memberships (member_id) WHERE ends_on IS NULL;
INSERT INTO memberships VALUES (1, '2024-01-01', '2024-12-31'), (1, '2025-01-01', NULL);
INSERT INTO memberships VALUES (1, '2025-06-01', NULL);
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE INDEX
INSERT 0 2
ERROR:  duplicate key value violates unique constraint "one_open_membership"
DETAIL:  Key (member_id)=(1) already exists.
ROLLBACK
```

This does not yet prevent *overlapping* periods with an end date. The next chapter solves that.

</details>

**3.** Which existing rows of `books` would violate the rule "books cheaper than 10.00 must have at least 30 in stock"? Write the query, and decide whether the constraint could be added.

<details>
<summary>Show answer</summary>

```sql
SELECT count(*) AS violations
FROM books
WHERE (price >= 10 OR stock >= 30) IS NOT TRUE;
```

```text
 violations
------------
          0
(1 row)
```

"If A then B" is written as "not A, or B". There are no violations, so the constraint could be added. It would be a bad idea all the same: the next sale could take the stock below 30, and the order would fail. This is a goal for the purchasing department, not a rule for valid data.

</details>

## Summary

- `NOT NULL` is the default choice. An empty string still passes it.
- A check sees one row, and accepts it if the result is unknown.
- `UNIQUE` ignores `NULL` unless you write `NULLS NOT DISTINCT`.
- A partial unique index enforces a rule for part of the rows.
- Name important constraints, and let the application translate the error codes.

---

Previous: [Foreign Keys and Referential Actions](03-foreign-keys-and-referential-actions.md) | [Module 11 contents](README.md) | Next: [Exclusion Constraints](05-exclusion-constraints.md)
