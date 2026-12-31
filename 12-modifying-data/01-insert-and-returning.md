# INSERT and RETURNING

Previous: [Identity, Sequences and Generated Columns](../11-tables-and-constraints/06-identity-sequences-and-generated-columns.md) | [Module 12 contents](README.md) | Next: [UPDATE](02-update.md)

`INSERT` is the simplest of the statements that change data, and the one an application runs most often. This chapter shows how to insert many rows at once, how to fill a table from a query, and how to get generated values back. The last part stores an order with all its items in a single statement.

**You will learn to:**

- insert one row, many rows, and the result of a query
- get generated ids and defaults back with `RETURNING`
- insert a parent and its children together
- predict what remains when one row of many is invalid

> [!IMPORTANT]
> The examples in this module change data. Each one runs between `BEGIN` and `ROLLBACK`, so that your sample data stays as it is. In an application, you would end with `COMMIT`.

## Inserting rows

```sql
BEGIN;
INSERT INTO categories (name, parent_id)
VALUES ('Biography', 2),
       ('Science', 2),
       ('Fairy tales', 1);
SELECT name, parent_id FROM categories WHERE parent_id IS NOT NULL ORDER BY name;
ROLLBACK;
```

```text
BEGIN
INSERT 0 3
      name       | parent_id
-----------------+-----------
 Algorithms      |         5
 Biography       |         2
 Cooking         |         2
 Databases       |         5
 Fairy tales     |         1
 History         |         2
 Literary        |         1
 Mystery         |         1
 Poetry          |         1
 Science         |         2
 Software Design |         5
 Technology      |         2
 Travel          |         2
(13 rows)

ROLLBACK
```

`INSERT 0 3` reports three new rows. The zero is a leftover from old versions, and is always 0.

Two habits are worth forming at once:

- **Always list the columns.** Without the list, the values are assigned by position. The statement breaks, or worse, fills the wrong columns, when somebody adds a column to the table.
- **Insert several rows in one statement.** It is much faster than one statement per row. [Bulk Loading with COPY](06-bulk-loading-with-copy.md) has measurements.

Columns that you leave out get their default, or `NULL` if they have none. The word `DEFAULT` can also stand in place of a value.

## All or nothing

If one row is invalid, the statement inserts none:

```sql
BEGIN;
CREATE TEMP TABLE ratings (book_id int NOT NULL, stars int CHECK (stars BETWEEN 1 AND 5));
SAVEPOINT s;
INSERT INTO ratings VALUES (1, 5), (2, 4), (3, 9);
ROLLBACK TO s;
SELECT count(*) AS stored FROM ratings;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
SAVEPOINT
ERROR:  new row for relation "ratings" violates check constraint "ratings_stars_check"
DETAIL:  Failing row contains (3, 9).
ROLLBACK
 stored
--------
      0
(1 row)

ROLLBACK
```

This is true of every SQL statement, and is called *atomicity*. You never have to work out how far a failed statement got. If you want to keep the valid rows, filter the bad ones out beforehand, as shown in the chapter on [`COPY`](06-bulk-loading-with-copy.md#staging-tables).

## Inserting the result of a query

In place of `VALUES`, you can use any query:

```sql
BEGIN;
CREATE TEMP TABLE mailing_list (
    entry_id    int GENERATED ALWAYS AS IDENTITY,
    customer_id int NOT NULL,
    email       text NOT NULL,
    added_on    date NOT NULL DEFAULT '2025-08-01'
);
INSERT INTO mailing_list (customer_id, email)
SELECT c.customer_id, c.email
FROM customers AS c
WHERE NOT EXISTS (SELECT 1 FROM orders AS o WHERE o.customer_id = c.customer_id)
ORDER BY c.customer_id;
SELECT * FROM mailing_list;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 2
 entry_id | customer_id |           email           |  added_on
----------+-------------+---------------------------+------------
        1 |           9 | isabel.santos@example.com | 2025-08-01
        2 |          10 | jack.wilson@example.com   | 2025-08-01
(2 rows)

ROLLBACK
```

The data never leaves the database. That makes `INSERT ... SELECT` far more efficient than reading rows into a program and writing them back. The columns are matched by *position*, not by name, so compare the two lists carefully.

`ORDER BY` determines the order in which ids are assigned. It does not determine the order in which later queries return the rows.

## RETURNING

After an insert, you often need the new id. `RETURNING` makes the statement deliver rows, like a `SELECT`:

```sql
BEGIN;
CREATE TEMP TABLE tickets (
    ticket_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    title     text NOT NULL,
    status    text NOT NULL DEFAULT 'open'
);
INSERT INTO tickets (title) VALUES ('Printer is offline'), ('New laptop')
RETURNING ticket_id, title, status;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
 ticket_id |       title        | status
-----------+--------------------+--------
         1 | Printer is offline | open
         2 | New laptop         | open
(2 rows)

INSERT 0 2
ROLLBACK
```

It returns the values as they were *stored*, including defaults, generated columns and changes by triggers. The application needs no second query. In code, you read the result as you would for a query. For example, in Java with JDBC:

```java
String sql = "INSERT INTO tickets (title) VALUES (?) RETURNING ticket_id";
try (PreparedStatement statement = connection.prepareStatement(sql)) {
    statement.setString(1, title);
    try (ResultSet rows = statement.executeQuery()) {
        rows.next();
        ticketId = rows.getLong("ticket_id");
    }
}
```

`RETURNING` also works with `UPDATE`, `DELETE` and, from version 17, `MERGE`. From PostgreSQL 18, it can show the values before *and* after the change, as `old` and `new`. The next chapter uses this.

> [!WARNING]
> Do not rely on `RETURNING` to deliver several rows in the order of your `VALUES` list. In practice it does for simple statements, but the documentation makes no such promise. Return a column that identifies each row, and match by that.

## Inserting a parent with its children

An order consists of a row in `orders` and rows in `order_items`, which need the new `order_id`. The usual way is a transaction with two statements: insert the order, read its id, insert the items.

A data-changing CTE does it in one:

```sql
BEGIN;
WITH new_order AS (
    INSERT INTO orders (customer_id, ordered_at, status)
    VALUES (3, '2025-08-01 10:00+00', 'pending')
    RETURNING order_id
),
basket (book_id, quantity) AS (
    VALUES (3, 1), (8, 2)
)
INSERT INTO order_items (order_id, book_id, quantity, unit_price)
SELECT n.order_id, b.book_id, basket.quantity, b.price
FROM new_order AS n
CROSS JOIN basket
JOIN books AS b ON b.book_id = basket.book_id
RETURNING book_id, quantity, unit_price;
ROLLBACK;
```

```text
BEGIN
 book_id | quantity | unit_price
---------+----------+------------
       3 |        1 |      18.00
       8 |        2 |      12.99
(2 rows)

INSERT 0 2
ROLLBACK
```

```mermaid
flowchart LR
    A["basket<br/>book and quantity"] --> D["INSERT INTO order_items"]
    B["INSERT INTO orders<br/>RETURNING order_id"] -->|"order_id"| D
    C["books<br/>current price"] -->|"price"| D
```

Note where the price comes from. It is read from `books` in the same statement, not sent by the browser, where it could have been manipulated. The order and its items are stored together or not at all.

A join also *hides* errors. If the basket contained book 999, the join would drop that row without a message. An application should compare the number of rows returned with the number in the basket.

> [!NOTE]
> All parts of such a statement see the data as it was at the *start* of the statement. A final `SELECT ... FROM orders` would not find the new order. Only `RETURNING` passes data from one part to the next.

## What else happens on an insert

For every row, PostgreSQL checks `NOT NULL` and `CHECK`, adds an entry to each index, checks uniqueness while doing so, looks up foreign keys, and runs triggers. So the more indexes and constraints a table has, the slower its inserts are. This is usually a price worth paying, but it is a reason not to create indexes that nobody uses ([Module 19](../19-indexes/01-b-tree-structure.md#the-price)).

## Differences in other databases

- `RETURNING` also exists in **SQLite** and **MariaDB**. **SQL Server** has `OUTPUT`, and **Oracle** has `RETURNING ... INTO` for variables. **MySQL** has nothing similar for `INSERT`. There, use `LAST_INSERT_ID()`.
- Data-changing statements inside `WITH` are a PostgreSQL feature.
- **Oracle** accepts several rows in `VALUES` only from version 23.

## Common mistakes

- **Leaving out the column list.**
- **One statement per row in a loop.**
- **Fetching the new id with `max(id)`**, which may return another session's row.
- **Taking prices or other trusted values from the client.**
- **Building the statement by joining strings.** Use parameters, as in the Java example. [Module 23](../23-application-integration/01-parameterised-queries-and-sql-injection.md) explains SQL injection.

## Interview questions

<details>
<summary><strong>1. How do you get the generated id after an insert?</strong></summary>

With `INSERT ... RETURNING id`. It is one round trip and refers precisely to the inserted rows. `SELECT max(id)` is wrong with concurrent sessions. `currval` is correct within a session, but needs a second query.

</details>

<details>
<summary><strong>2. An insert of 1,000 rows contains one that violates a constraint. How many are stored?</strong></summary>

None. A statement is atomic. To keep the valid ones, load into a staging table without constraints and move only the valid rows, or for unique conflicts use `ON CONFLICT DO NOTHING`.

</details>

<details>
<summary><strong>3. How do you insert an order and its items safely?</strong></summary>

In one transaction: insert the order with `RETURNING order_id`, then insert the items with that id. In PostgreSQL, both can be combined in a single statement with a data-changing CTE. Either way, no order without items can remain after an error.

</details>

<details>
<summary><strong>4. Why should an <code>INSERT</code> always name its columns?</strong></summary>

Without names, values are assigned by position. Adding or reordering columns then breaks the statement, or puts values into the wrong column if the types match. Named columns also make it possible to leave out those with defaults.

</details>

## Exercises

**1.** Copy all books that are out of stock into a temporary table `reorder` with the columns `book_id`, `title` and `quantity`, where the quantity is always 20.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE TEMP TABLE reorder (book_id int, title text, quantity int);
INSERT INTO reorder (book_id, title, quantity)
SELECT book_id, title, 20
FROM books
WHERE stock = 0
RETURNING *;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
 book_id |         title         | quantity
---------+-----------------------+----------
       5 | The Last Cartographer |       20
(1 row)

INSERT 0 1
ROLLBACK
```

</details>

**2.** Insert the author Nadia Haddad together with a new book, *Letters from Beirut* (category 6, price 17.50), and link the two in `book_authors`. Use a single statement.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
WITH new_author AS (
    INSERT INTO authors (name) VALUES ('Nadia Haddad') RETURNING author_id, name
),
new_book AS (
    INSERT INTO books (title, category_id, price)
    VALUES ('Letters from Beirut', 6, 17.50)
    RETURNING book_id, title
),
link AS (
    INSERT INTO book_authors (book_id, author_id)
    SELECT b.book_id, a.author_id
    FROM new_book AS b
    CROSS JOIN new_author AS a
    RETURNING book_id, author_id
)
SELECT b.title, a.name
FROM link AS l
JOIN new_book AS b ON b.book_id = l.book_id
JOIN new_author AS a ON a.author_id = l.author_id;
ROLLBACK;
```

```text
BEGIN
        title        |     name
---------------------+--------------
 Letters from Beirut | Nadia Haddad
(1 row)

ROLLBACK
```

The final `SELECT` reads the CTEs, not the tables, because the new rows are not yet visible there.

</details>

**3.** What does this return, and why? `INSERT INTO mailing_list (customer_id, email) SELECT email, customer_id FROM customers;`

<details>
<summary>Show answer</summary>

An error, because `email` is a `text` and does not fit the `int` column `customer_id`. The columns of the query are assigned by position. This mistake was lucky. If both columns had the same type, the values would have been swapped without any message.

</details>

## Summary

- Name the columns, and insert several rows per statement.
- A statement inserts all of its rows or none.
- `INSERT ... SELECT` copies data without taking it out of the database.
- `RETURNING` delivers ids, defaults and generated values.
- A data-changing CTE inserts parent and children in one step.

---

Previous: [Identity, Sequences and Generated Columns](../11-tables-and-constraints/06-identity-sequences-and-generated-columns.md) | [Module 12 contents](README.md) | Next: [UPDATE](02-update.md)
