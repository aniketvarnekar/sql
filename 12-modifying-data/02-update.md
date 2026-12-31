# UPDATE

Previous: [INSERT and RETURNING](01-insert-and-returning.md) | [Module 12 contents](README.md) | Next: [DELETE and TRUNCATE](03-delete-and-truncate.md)

`UPDATE` looks harmless, and has caused more damage than any other statement: a forgotten `WHERE` changes every row in the table. Less well known, and more frequent, are two other problems. A join can match several rows, and two users can overwrite each other's changes. This chapter covers how to update correctly, and how to notice a mistake before it is permanent.

**You will learn to:**

- change rows with expressions, and see old and new values
- update a table using data from another
- avoid lost updates when several users work at the same time
- work safely with production data

## The basics

```sql
BEGIN;
UPDATE books
SET price = round(price * 1.10, 2),
    stock = stock + 5
WHERE category_id = 4
RETURNING title, old.price AS old_price, new.price AS new_price, new.stock;
ROLLBACK;
```

```text
BEGIN
         title         | old_price | new_price | stock
-----------------------+-----------+-----------+-------
 The Last Cartographer |     14.50 |     15.95 |     5
 The Glass Orchard     |     12.99 |     14.29 |    27
(2 rows)

UPDATE 2
ROLLBACK
```

`old` and `new` in `RETURNING` are available from PostgreSQL 18. In earlier versions, `RETURNING` shows only the new values.

All expressions on the right see the row **as it was before** the update. The order of the assignments does not matter, and two columns can be swapped without a temporary variable:

```sql
BEGIN;
CREATE TEMP TABLE points (x int, y int);
INSERT INTO points VALUES (1, 2);
UPDATE points SET x = y, y = x RETURNING x, y;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
 x | y
---+---
 2 | 1
(1 row)

UPDATE 1
ROLLBACK
```

## Updating from another table

New prices arrive as a list. `UPDATE ... FROM` joins the table with it:

```sql
BEGIN;
CREATE TEMP TABLE new_prices (book_id int PRIMARY KEY, price numeric(8, 2) NOT NULL);
INSERT INTO new_prices VALUES (1, 13.99), (4, 45.00), (999, 10.00);

UPDATE books AS b
SET price = n.price
FROM new_prices AS n
WHERE n.book_id = b.book_id
RETURNING b.title, old.price AS old_price, new.price AS new_price;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 3
          title          | old_price | new_price
-------------------------+-----------+-----------
 The Silent Harbour      |     12.99 |     13.99
 Designing Small Systems |     42.00 |     45.00
(2 rows)

UPDATE 2
ROLLBACK
```

Three rules:

- The table to be changed is named only once, after `UPDATE`. Do not repeat it in `FROM`.
- The join condition goes into `WHERE`. If you forget it, *every* book is combined with the list, and all of them are changed.
- On the left of `=`, write the column without the table name.

Book 999 does not exist, and is ignored without a message. If that would be an error, check for it separately with an anti join.

### When several rows match

What if the list contains two prices for a book?

```sql
BEGIN;
CREATE TEMP TABLE new_prices (book_id int, price numeric(8, 2));
INSERT INTO new_prices VALUES (1, 13.99), (1, 15.99);
UPDATE books AS b
SET price = n.price
FROM new_prices AS n
WHERE n.book_id = b.book_id;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 2
UPDATE 1
ROLLBACK
```

There is no error. PostgreSQL updates the row once, with *one* of the two prices, and does not say which. The result can change with the execution plan. Make sure that the source has only one row per key: with a primary key as in the first example, or by reducing it with `DISTINCT ON`. `MERGE` reports an error in this case ([MERGE](05-merge.md)).

### With a subquery

The standard form, which works in every database, uses a correlated subquery. It has a trap of its own:

```sql
\pset null '(null)'
BEGIN;
CREATE TEMP TABLE items (id int PRIMARY KEY, price numeric);
CREATE TEMP TABLE changes (id int PRIMARY KEY, price numeric);
INSERT INTO items VALUES (1, 10), (2, 20);
INSERT INTO changes VALUES (1, 11);

UPDATE items AS i
SET price = (SELECT c.price FROM changes AS c WHERE c.id = i.id);
SELECT * FROM items ORDER BY id;
ROLLBACK;
```

```text
Null display is "(null)".
BEGIN
CREATE TABLE
CREATE TABLE
INSERT 0 2
INSERT 0 1
UPDATE 2
 id | price
----+--------
  1 |     11
  2 | (null)
(2 rows)

ROLLBACK
```

Item 2 has lost its price. For it, the subquery found nothing and returned `NULL`. The statement also needs `WHERE EXISTS (SELECT 1 FROM changes AS c WHERE c.id = i.id)`. With `UPDATE ... FROM`, rows without a match are left alone.

## Lost updates

Two people buy the same book at the same moment. The application reads the stock, subtracts one, and writes the result:

```mermaid
sequenceDiagram
    participant A as Session A
    participant D as Database
    participant B as Session B
    A->>D: SELECT stock
    D-->>A: 10
    B->>D: SELECT stock
    D-->>B: 10
    A->>D: UPDATE SET stock = 9
    B->>D: UPDATE SET stock = 9
    Note over D: Two books sold, stock reduced by one
```

This is a **lost update**, and it happens easily. I tested it with eight sessions that together increased a counter 4,000 times:

| Method | Final value |
|---|---|
| Read the value, calculate in the program, write the result | 520 |
| `SET n = n + 1` | 4,000 |

**Let the database do the calculation.** With `SET stock = stock - 1`, PostgreSQL locks the row. The second session waits, and then calculates with the new value.

You can combine the change with a condition, so that the check and the change are one step:

```sql
BEGIN;
UPDATE books SET stock = stock - 2 WHERE book_id = 7 AND stock >= 2 RETURNING stock;
UPDATE books SET stock = stock - 2 WHERE book_id = 5 AND stock >= 2 RETURNING stock;
ROLLBACK;
```

```text
BEGIN
 stock
-------
     7
(1 row)

UPDATE 1
 stock
-------
(0 rows)

UPDATE 0
ROLLBACK
```

The first succeeds. For the second, no row satisfies the condition, because the book is sold out. `UPDATE 0` is not an error. The application must look at the number of rows and tell the customer. Even without the condition, the constraint `CHECK (stock >= 0)` would prevent a negative stock.

### When a person edits a form

Sometimes the change cannot be written as an expression. Someone opens a form, thinks for five minutes, and saves. In the meantime, a colleague has changed the same record. A **version number** detects this:

```sql
BEGIN;
CREATE TEMP TABLE articles (id int PRIMARY KEY, body text, version int NOT NULL DEFAULT 1);
INSERT INTO articles VALUES (1, 'original text');

UPDATE articles SET body = 'text by Asha', version = version + 1 WHERE id = 1 AND version = 1;
UPDATE articles SET body = 'text by Ben', version = version + 1 WHERE id = 1 AND version = 1;
SELECT * FROM articles;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
UPDATE 1
UPDATE 0
 id |     body     | version
----+--------------+---------
  1 | text by Asha |       2
(1 row)

ROLLBACK
```

Both had loaded version 1. The second update finds no row with that version any more. The application can then show a message such as "This article has been changed by someone else". The technique is called **optimistic locking**, and many ORMs have it built in. [Module 22](../22-transactions-and-concurrency/README.md) treats concurrency in full.

## Do not update what has not changed

An update writes a new version of the row even if the new value equals the old one. In a test with one million rows, `SET b = b` took more than a second, although nothing changed. It also enlarges the table, writes to the log, and fires triggers. Exclude such rows:

```sql
\pset null '(null)'
BEGIN;
CREATE TEMP TABLE imported (customer_id int, city text);
INSERT INTO imported VALUES (1, 'Mumbai'), (2, 'Leeds'), (5, 'Sofia'), (9, NULL);

UPDATE customers AS c
SET city = i.city
FROM imported AS i
WHERE i.customer_id = c.customer_id
  AND c.city IS DISTINCT FROM i.city
RETURNING c.first_name, old.city AS before, new.city AS after;
ROLLBACK;
```

```text
Null display is "(null)".
BEGIN
CREATE TABLE
INSERT 0 4
 first_name | before | after
------------+--------+--------
 Ben        | London | Leeds
 Elena      | (null) | Sofia
 Isabel     | Lisbon | (null)
(3 rows)

UPDATE 3
ROLLBACK
```

Asha's city is the same, and was skipped. `IS DISTINCT FROM` treats `NULL` as an ordinary value. With `<>`, Elena and Isabel would have been left out, because a comparison with `NULL` is never true.

## Working safely

When you change data by hand, follow this procedure:

1. Write the condition as a `SELECT` first, and look at the rows and their number.
2. `BEGIN`.
3. Run the `UPDATE` with the same condition. Compare the number it reports with step 1.
4. Check the result with another `SELECT`.
5. `COMMIT`, or `ROLLBACK` if anything looks wrong.

Do not leave the transaction open while you go for a coffee. The changed rows are locked, and other sessions that want to change them have to wait.

> [!TIP]
> In `psql`, `\set AUTOCOMMIT off` starts a transaction automatically. Some database tools offer a "safe mode" that rejects updates without `WHERE`.

A change to very many rows should be divided into batches, so that locks are short and the space of old row versions can be reused. [Module 14](../14-schema-migrations/04-backfilling-large-tables.md) shows how.

## Differences in other databases

- `UPDATE ... FROM` also exists in **SQL Server** and **SQLite**, with small differences. In SQL Server you repeat the table in `FROM`.
- **MySQL** writes the join before `SET`: `UPDATE books JOIN new_prices USING (book_id) SET ...`. It evaluates assignments from left to right, so swapping two columns as shown above does not work there.
- **Oracle** supports `UPDATE ... FROM` from version 23. Before, one used `MERGE` or a subquery.

## Common mistakes

- **Forgetting `WHERE`**, or the join condition in `UPDATE ... FROM`.
- **A source with several rows per key.**
- **A subquery that returns `NULL`** for rows without a match.
- **Calculating in the application** with a value read earlier.
- **Ignoring `UPDATE 0`.** The number of rows is part of the result.
- **Comparing with `<>`** when the column can contain `NULL`.

## Interview questions

<details>
<summary><strong>1. What is a lost update, and how do you prevent it?</strong></summary>

Two sessions read the same value, calculate, and write. The second overwrites the change of the first. Remedies: calculate in the statement (`SET n = n + 1`), lock the row when reading (`SELECT ... FOR UPDATE`), check a version number when writing (optimistic locking), or use an isolation level that detects the conflict.

</details>

<details>
<summary><strong>2. What happens in <code>UPDATE ... FROM</code> if several rows of the source match?</strong></summary>

PostgreSQL updates the row once, with the values of an unspecified matching row, and reports no error. The source must therefore be unique in the join column. `MERGE` raises an error in this situation.

</details>

<details>
<summary><strong>3. How do you sell the last item exactly once?</strong></summary>

With a conditional update: `UPDATE books SET stock = stock - 1 WHERE book_id = $1 AND stock > 0`. The row lock makes concurrent sessions take turns, and each re-evaluates the condition. If the statement reports 0 rows, the item is sold out. A check constraint gives additional protection.

</details>

<details>
<summary><strong>4. What are optimistic and pessimistic locking?</strong></summary>

Optimistic: nobody is blocked, and when saving you check whether a version number is unchanged. If not, the user has to resolve the conflict. It suits forms and rare conflicts. Pessimistic: the row is locked when it is read, with `SELECT ... FOR UPDATE`, and others wait. It suits short transactions with frequent conflicts.

</details>

## Exercises

**1.** Raise the salary of everyone in the Operations department by 3%, but by at least 1,500. Show the name, old salary and new salary.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
UPDATE employees
SET salary = salary + greatest(salary * 0.03, 1500)
WHERE department = 'Operations'
RETURNING first_name, old.salary AS old_salary, new.salary AS new_salary;
ROLLBACK;
```

```text
BEGIN
 first_name | old_salary | new_salary
------------+------------+------------
 Sofia      |  105000.00 |  108150.00
 Nina       |   64000.00 |   65920.00
 Leo        |   38000.00 |   39500.00
 Fatima     |   39500.00 |   41000.00
 Callum     |   42000.00 |   43500.00
(5 rows)

UPDATE 5
ROLLBACK
```

</details>

**2.** The stock of each book in order 9 must be reduced by the quantity ordered. Write the statement.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
UPDATE books AS b
SET stock = b.stock - oi.quantity
FROM order_items AS oi
WHERE oi.book_id = b.book_id
  AND oi.order_id = 9
RETURNING b.title, oi.quantity, old.stock AS before, new.stock AS after;
ROLLBACK;
```

```text
BEGIN
      title      | quantity | before | after
-----------------+----------+--------+-------
 Bread and Salt  |        2 |     30 |    28
 Rivers of Lagos |        1 |      9 |     8
(2 rows)

UPDATE 2
ROLLBACK
```

For a *single* order, each book occurs only once, because `(order_id, book_id)` is the primary key. For several orders at once, a book could match more than one row, and only one of them would be used. You would first have to add up the quantities with `GROUP BY book_id`.

</details>

**3.** Try the mistake described in the previous answer. Book 3 occurs in orders 4, 11 and 12, with four copies in total. What does the simple statement do for these three orders, and how is it corrected?

<details>
<summary>Show answer</summary>

```sql
BEGIN;
SAVEPOINT s;
UPDATE books AS b
SET stock = b.stock - oi.quantity
FROM order_items AS oi
WHERE oi.book_id = b.book_id AND oi.order_id IN (4, 11, 12) AND b.book_id = 3
RETURNING old.stock - new.stock AS subtracted_wrong;
ROLLBACK TO s;

UPDATE books AS b
SET stock = b.stock - t.quantity
FROM (
    SELECT book_id, sum(quantity) AS quantity
    FROM order_items
    WHERE order_id IN (4, 11, 12)
    GROUP BY book_id
) AS t
WHERE t.book_id = b.book_id AND b.book_id = 3
RETURNING old.stock - new.stock AS subtracted_right;
ROLLBACK;
```

```text
BEGIN
SAVEPOINT
 subtracted_wrong
------------------
                1
(1 row)

UPDATE 1
ROLLBACK
 subtracted_right
------------------
                4
(1 row)

UPDATE 1
ROLLBACK
```

The first statement used just one of the three rows, without any warning.

</details>

## Summary

- Expressions see the old row. `RETURNING old.x, new.x` shows both sides.
- In `UPDATE ... FROM`, the source must have at most one row per key.
- Calculate in the statement, not in the application, to avoid lost updates.
- Use a version number when a person edits data for a longer time.
- `IS DISTINCT FROM` avoids useless updates. The reported number of rows is worth checking.

---

Previous: [INSERT and RETURNING](01-insert-and-returning.md) | [Module 12 contents](README.md) | Next: [DELETE and TRUNCATE](03-delete-and-truncate.md)
