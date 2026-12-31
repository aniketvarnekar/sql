# DELETE and TRUNCATE

Previous: [UPDATE](02-update.md) | [Module 12 contents](README.md) | Next: [Upsert with ON CONFLICT](04-upsert-with-on-conflict.md)

Deleting is easy to write and hard to undo. This chapter shows how to remove exactly the right rows, how to keep a copy of them, and why a table does not become smaller after a large `DELETE`.

**You will learn to:**

- delete rows with conditions that involve other tables
- move rows to an archive in a single step
- choose between `DELETE` and `TRUNCATE`
- delete very large numbers of rows without blocking the system

## The basics

```sql
BEGIN;
DELETE FROM reviews WHERE rating <= 2 RETURNING review_id, book_id, rating;
ROLLBACK;
```

```text
BEGIN
 review_id | book_id | rating
-----------+---------+--------
        12 |       3 |      2
(1 row)

DELETE 1
ROLLBACK
```

Without `WHERE`, *all* rows are deleted. The procedure from the [previous chapter](02-update.md#working-safely) applies here too: `SELECT` first, then a transaction, compare the numbers, then commit.

`DELETE` removes whole rows. To empty a single column, use `UPDATE ... SET column = NULL`.

## Conditions with other tables

"Delete all reviews by customers from London." There are two ways:

```sql
BEGIN;
SAVEPOINT s;
DELETE FROM reviews AS r
USING customers AS c
WHERE c.customer_id = r.customer_id AND c.city = 'London';
ROLLBACK TO s;

DELETE FROM reviews AS r
WHERE EXISTS (
    SELECT 1 FROM customers AS c
    WHERE c.customer_id = r.customer_id AND c.city = 'London'
);
ROLLBACK;
```

```text
BEGIN
SAVEPOINT
DELETE 4
ROLLBACK
DELETE 4
ROLLBACK
```

`USING` is a join, like `FROM` in an `UPDATE`. If several rows match, the row is still deleted only once, so there is no trap as with `UPDATE`. `EXISTS` works in every database.

For "rows that have *no* match", use `NOT EXISTS`. Be especially careful with `NOT IN`: a single `NULL` in the subquery means that nothing is deleted ([Semi and Anti Joins](../07-joins/05-semi-and-anti-joins.md)).

## Rows that others depend on

A foreign key prevents you from deleting a row that is still referenced. The [referential action](../11-tables-and-constraints/03-foreign-keys-and-referential-actions.md) decides what happens. With the default, delete the children first:

```sql
BEGIN;
DELETE FROM stock_movements WHERE order_id = 14;
DELETE FROM payments WHERE order_id = 14;
DELETE FROM order_items WHERE order_id = 14;
DELETE FROM orders WHERE order_id = 14;
ROLLBACK;
```

```text
BEGIN
DELETE 2
DELETE 0
DELETE 2
DELETE 1
ROLLBACK
```

`DELETE 0` for the payments is correct. Order 14 has not been paid.

## Archiving

To keep deleted rows, combine both steps in one statement:

```sql
BEGIN;
CREATE TEMP TABLE stock_movements_archive (LIKE stock_movements);
WITH moved AS (
    DELETE FROM stock_movements
    WHERE moved_at < '2025-04-01 00:00+00' AND reason = 'sale'
    RETURNING *
)
INSERT INTO stock_movements_archive
SELECT * FROM moved;
SELECT count(*) AS archived FROM stock_movements_archive;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 4
 archived
----------
        4
(1 row)

ROLLBACK
```

With a separate `INSERT ... SELECT` followed by a `DELETE`, a row that is added between the two could be deleted without having been archived. Here, exactly the deleted rows are copied.

## TRUNCATE

`TRUNCATE` empties a whole table. It does not look at the rows at all:

![DELETE marks the rows, and the file keeps its size. TRUNCATE replaces the file with an empty one.](images/delete-and-truncate.svg)

*Figure 1. What happens to the file of a table.*

In a test with one million rows and three indexes, the difference was as follows:

| | Time | Size afterwards |
|---|---|---|
| `DELETE FROM t` | 512 ms | 199 MB, unchanged |
| `TRUNCATE t` | 14 ms | 32 kB |

`DELETE` leaves the old row versions in the file, because other transactions may still need them. The process `autovacuum` later makes the space available for new rows of *this* table. The file usually does not shrink. That is normal, and only a problem if the table will never grow again ([Module 18](../18-storage-internals/03-vacuum-bloat-and-wraparound.md#bloat)).

| | `DELETE` | `TRUNCATE` |
|---|---|---|
| `WHERE` | Yes | No, always everything |
| Speed | Depends on the number of rows | Nearly constant |
| Row triggers | Fire | Do not fire |
| Foreign keys | Checked for each row | Refused if another table refers to it, even an empty one, unless that table is emptied in the same statement |
| Lock | Only the deleted rows | Whole table, including readers |
| Identity | Continues | Can restart with `RESTART IDENTITY` |
| Can be rolled back | Yes | Yes, in PostgreSQL |

```sql
BEGIN;
SAVEPOINT s;
TRUNCATE orders;
ROLLBACK TO s;
TRUNCATE orders, order_items, payments, stock_movements;
SELECT count(*) AS orders FROM orders;
ROLLBACK;
SELECT count(*) AS orders_after_rollback FROM orders;
```

```text
BEGIN
SAVEPOINT
ERROR:  cannot truncate a table referenced in a foreign key constraint
DETAIL:  Table "order_items" references "orders".
HINT:  Truncate table "order_items" at the same time, or use TRUNCATE ... CASCADE.
ROLLBACK
TRUNCATE TABLE
 orders
--------
      0
(1 row)

ROLLBACK
 orders_after_rollback
-----------------------
                    14
(1 row)
```

> [!WARNING]
> `TRUNCATE orders CASCADE` would empty all tables that refer to `orders`, and all that refer to those. Unlike `ON DELETE CASCADE`, it removes *all* their rows, even those with no connection to an order. In the bookstore, this includes stock movements of purchases. Name the tables yourself, as above.

Use `TRUNCATE` for staging tables and test data. Avoid it for tables that others are reading, because of the lock.

## Deleting in batches

A `DELETE` of 50 million rows runs for a long time in one transaction. It holds its locks until the end, produces a flood of log records, and has to start again from zero after an error. Delete in portions. PostgreSQL has no `LIMIT` for `DELETE`, so select the ids first:

```sql
BEGIN;
CREATE TEMP TABLE logs AS
SELECT n AS log_id, date '2025-01-01' + n / 10 AS day FROM generate_series(1, 1000) AS n;

DELETE FROM logs
WHERE log_id IN (
    SELECT log_id FROM logs WHERE day < '2025-02-01' ORDER BY log_id LIMIT 200
);
DELETE FROM logs
WHERE log_id IN (
    SELECT log_id FROM logs WHERE day < '2025-02-01' ORDER BY log_id LIMIT 200
);
DELETE FROM logs
WHERE log_id IN (
    SELECT log_id FROM logs WHERE day < '2025-02-01' ORDER BY log_id LIMIT 200
);
ROLLBACK;
```

```text
BEGIN
SELECT 1000
DELETE 200
DELETE 109
DELETE 0
ROLLBACK
```

A program repeats this, with a commit after each batch, until the number of rows is 0. Typical batches have between 1,000 and 10,000 rows. [Module 14](../14-schema-migrations/04-backfilling-large-tables.md#deleting-in-batches) describes the procedure in more detail.

Two alternatives are often better:

- **Keep little, delete much.** If 95% of the rows are to go, copy the rest into a new table and swap the tables.
- **Delete by age, regularly.** Divide the table into partitions, for example by month. Dropping an old partition takes milliseconds ([Module 21](../21-query-tuning/05-table-partitioning.md)).

## Delete, or mark as deleted?

Many applications do not delete, but set a column such as `deleted_at`. This makes it possible to restore the data, but every query then has to exclude those rows, and unique constraints need a condition. Personal data may have to be really deleted, by law. [Module 13](../13-data-modelling/07-history-auditing-and-soft-deletes.md#soft-deletes) weighs up the options.

## Differences in other databases

- In **MySQL** and **Oracle**, `TRUNCATE` commits immediately and cannot be rolled back. In **SQL Server**, it can.
- **MySQL** has `DELETE ... LIMIT` and **SQL Server** `DELETE TOP (n)`.
- **MySQL** writes joins differently: `DELETE r FROM reviews AS r JOIN customers AS c ...`.
- **SQLite** has no `TRUNCATE`, but recognises a `DELETE` without `WHERE` and executes it quickly.

## Common mistakes

- **Running a `DELETE` with only part of the text selected** in a database tool, so that `WHERE` is missing. Begin with `BEGIN`.
- **`NOT IN` with a subquery that can contain `NULL`.**
- **Expecting the disk to have free space** after a `DELETE`.
- **`TRUNCATE ... CASCADE`** without knowing all dependent tables.
- **Deleting millions of rows in one transaction.**
- **Missing indexes on foreign keys**, which make every deletion of a parent slow.

## Interview questions

<details>
<summary><strong>1. Compare <code>DELETE</code> and <code>TRUNCATE</code>.</strong></summary>

`DELETE` removes selected rows one by one, fires row triggers, checks foreign keys and leaves space to be reused later. `TRUNCATE` removes all rows by replacing the file, which is fast and frees the space at once, but it locks the entire table, does not fire row triggers, and is refused if other tables refer to it. In PostgreSQL both are transactional.

</details>

<details>
<summary><strong>2. After deleting half of a table, its file is as large as before. Why?</strong></summary>

PostgreSQL only marks rows as deleted, since other transactions may still see them. `VACUUM` later makes the space reusable for the same table, but returns it to the operating system only if whole pages at the end of the file are empty. `VACUUM FULL` or `pg_repack` rewrites the table to make it smaller.

</details>

<details>
<summary><strong>3. How would you delete 100 million old rows from a busy table?</strong></summary>

In small batches by primary key, with a commit after each, a short pause, and an eye on replication lag and vacuum. If most rows are to be deleted, copy the remaining ones into a new table. If it happens regularly, partition the table by time and drop old partitions.

</details>

<details>
<summary><strong>4. How do you move rows to another table without losing any?</strong></summary>

With one statement: `WITH moved AS (DELETE FROM a WHERE ... RETURNING *) INSERT INTO b SELECT * FROM moved`. Exactly the deleted rows are inserted, and both happen or neither does. Two separate statements could treat different sets of rows at the default isolation level.

</details>

## Exercises

**1.** Delete all categories that have neither books nor subcategories. Which are they?

<details>
<summary>Show answer</summary>

```sql
BEGIN;
DELETE FROM categories AS c
WHERE NOT EXISTS (SELECT 1 FROM books AS b WHERE b.category_id = c.category_id)
  AND NOT EXISTS (SELECT 1 FROM categories AS sub WHERE sub.parent_id = c.category_id)
RETURNING c.name;
ROLLBACK;
```

```text
BEGIN
  name
--------
 Poetry
(1 row)

DELETE 1
ROLLBACK
```

</details>

**2.** Two colleagues want to delete the authors who have no books. One writes `WHERE author_id NOT IN (SELECT author_id FROM book_authors)`. Is that safe here? What about `DELETE FROM customers WHERE customer_id NOT IN (SELECT customer_id FROM orders)`? Test the second.

<details>
<summary>Show answer</summary>

The first is safe, since `book_authors.author_id` is part of a primary key and cannot be `NULL`. The second deletes nothing:

```sql
BEGIN;
DELETE FROM customers WHERE customer_id NOT IN (SELECT customer_id FROM orders);
DELETE FROM customers AS c
WHERE NOT EXISTS (SELECT 1 FROM orders AS o WHERE o.customer_id = c.customer_id);
ROLLBACK;
```

```text
BEGIN
DELETE 0
DELETE 2
ROLLBACK
```

Guest orders have `customer_id` `NULL`, so `NOT IN` is never true. `NOT EXISTS` finds the two customers without orders.

</details>

**3.** A test suite should start each test with empty tables and ids beginning at 1. Which statement do you use?

<details>
<summary>Show answer</summary>

`TRUNCATE table_a, table_b, ... RESTART IDENTITY`, naming all tables that refer to one another. In many cases it is faster still to run each test in a transaction and end it with `ROLLBACK`, although the sequences then continue counting.

</details>

## Summary

- `DELETE` with `USING` or `EXISTS` can take other tables into account. Avoid `NOT IN`.
- `DELETE ... RETURNING` in a CTE archives exactly the deleted rows.
- `DELETE` leaves reusable space, and `TRUNCATE` frees it at once but locks the table.
- Delete large quantities in batches, or by dropping partitions.

---

Previous: [UPDATE](02-update.md) | [Module 12 contents](README.md) | Next: [Upsert with ON CONFLICT](04-upsert-with-on-conflict.md)
