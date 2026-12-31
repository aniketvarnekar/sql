# MERGE

Previous: [Upsert with ON CONFLICT](04-upsert-with-on-conflict.md) | [Module 12 contents](README.md) | Next: [Bulk Loading with COPY](06-bulk-loading-with-copy.md)

Every night a supplier sends a complete list of products. New ones must be inserted, changed ones updated, and those no longer on the list removed. `MERGE` compares two tables and does all of this in one statement. It is part of the SQL standard, and has been available in PostgreSQL since version 15.

**You will learn to:**

- synchronise a table with a list
- order and combine the `WHEN` clauses
- see what was done to each row
- decide between `MERGE` and `ON CONFLICT`

## The four cases

![MERGE compares the source with the target. Rows are updated, left alone, inserted or deleted.](images/merge.svg)

*Figure 1. Each row of the source or target falls into one case.*

```sql
BEGIN;
CREATE TEMP TABLE stock (book_id int PRIMARY KEY, amount int NOT NULL);
CREATE TEMP TABLE delivery (book_id int PRIMARY KEY, amount int NOT NULL);
INSERT INTO stock VALUES (1, 5), (2, 2), (3, 12);
INSERT INTO delivery VALUES (2, 20), (3, 12), (4, 40);

MERGE INTO stock AS s
USING delivery AS d ON d.book_id = s.book_id
WHEN MATCHED AND s.amount IS DISTINCT FROM d.amount THEN
    UPDATE SET amount = d.amount
WHEN MATCHED THEN
    DO NOTHING
WHEN NOT MATCHED THEN
    INSERT (book_id, amount) VALUES (d.book_id, d.amount)
WHEN NOT MATCHED BY SOURCE THEN
    DELETE;

SELECT * FROM stock ORDER BY book_id;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
INSERT 0 3
INSERT 0 3
MERGE 3
 book_id | amount
---------+--------
       2 |     20
       3 |     12
       4 |     40
(3 rows)

ROLLBACK
```

Some of the later examples leave out the column list after `INSERT` to stay short. In real code, always write it.

- The **target** follows `MERGE INTO`. It is the table that changes.
- The **source** follows `USING`. It can be a table, a query or a `VALUES` list.
- `ON` states when two rows belong together.
- `MERGE 3` counts the rows that were inserted, updated or deleted. Book 3 is not included.

| Clause | The row exists | Allowed actions |
|---|---|---|
| `WHEN MATCHED` | in both | `UPDATE`, `DELETE`, `DO NOTHING` |
| `WHEN NOT MATCHED` | only in the source | `INSERT`, `DO NOTHING` |
| `WHEN NOT MATCHED BY SOURCE` | only in the target | `UPDATE`, `DELETE`, `DO NOTHING` |

`WHEN NOT MATCHED BY SOURCE` is available from version 17. You can use any combination of clauses, and each kind several times with different conditions.

**The first matching clause wins.** For each row, the clauses are tested from top to bottom, as in a `CASE`. Place special cases before general ones. A row for which no clause applies is left alone, so `WHEN MATCHED THEN DO NOTHING` above is optional. It is there to make the intention clear.

## Seeing what happened

From version 17, `MERGE` supports `RETURNING`, with the function `merge_action()`. With `old` and `new` from version 18, you get a complete record of the changes:

```sql
\pset null '(null)'
BEGIN;
CREATE TEMP TABLE stock (book_id int PRIMARY KEY, amount int NOT NULL);
INSERT INTO stock VALUES (1, 5), (2, 2), (3, 12);

MERGE INTO stock AS s
USING (VALUES (2, 20), (3, 12), (4, 40)) AS d (book_id, amount) ON d.book_id = s.book_id
WHEN MATCHED AND s.amount IS DISTINCT FROM d.amount THEN UPDATE SET amount = d.amount
WHEN NOT MATCHED THEN INSERT VALUES (d.book_id, d.amount)
WHEN NOT MATCHED BY SOURCE THEN DELETE
RETURNING merge_action() AS action, coalesce(new.book_id, old.book_id) AS book_id,
          old.amount AS before, new.amount AS after;
ROLLBACK;
```

```text
Null display is "(null)".
BEGIN
CREATE TABLE
INSERT 0 3
 action | book_id | before | after
--------+---------+--------+--------
 DELETE |       1 |      5 | (null)
 UPDATE |       2 |      2 |     20
 INSERT |       4 | (null) |     40
(3 rows)

MERGE 3
ROLLBACK
```

In a CTE, this result can be written straight into a log table.

## Several conditions

Different rules for different rows are the strength of `MERGE`. Here, stock movements are applied to a warehouse, and items that reach zero are removed:

```sql
BEGIN;
CREATE TEMP TABLE warehouse (item text PRIMARY KEY, amount int NOT NULL);
INSERT INTO warehouse VALUES ('pens', 10), ('paper', 5), ('ink', 3);

MERGE INTO warehouse AS w
USING (VALUES ('pens', -4), ('paper', -5), ('glue', 8), ('tape', -1)) AS m (item, change)
ON m.item = w.item
WHEN MATCHED AND w.amount + m.change <= 0 THEN DELETE
WHEN MATCHED THEN UPDATE SET amount = w.amount + m.change
WHEN NOT MATCHED AND m.change > 0 THEN INSERT VALUES (m.item, m.change)
RETURNING merge_action() AS action, m.item, new.amount;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 3
 action | item  | amount
--------+-------+--------
 UPDATE | pens  |      6
 DELETE | paper |
 INSERT | glue  |      8
(3 rows)

MERGE 3
ROLLBACK
```

Tape is not in the warehouse and cannot be taken from it, so no clause applies. In a real system, you would want to know about such a row. `MERGE` has no action that raises an error, so look for such rows beforehand.

## The dangers of a complete comparison

`WHEN NOT MATCHED BY SOURCE THEN DELETE` deletes everything that is not in the source. If the file is empty or was cut off during transfer, it deletes most of your table. Protect yourself:

- Load the list into a staging table first, and compare the number of rows with the last one.
- Run the `MERGE` in a transaction, count the actions with `RETURNING`, and roll back if more than a few per cent would be deleted.
- Mark rows as inactive with `UPDATE` rather than deleting them.

**Do not put filters into `ON`.** The condition should only say which rows belong together. Suppose that only active products should be updated:

```sql
BEGIN;
CREATE TEMP TABLE products (code text, active boolean, price int);
INSERT INTO products VALUES ('A', false, 10);

MERGE INTO products AS p
USING (VALUES ('A', 12)) AS n (code, price)
ON n.code = p.code AND p.active
WHEN MATCHED THEN UPDATE SET price = n.price
WHEN NOT MATCHED THEN INSERT VALUES (n.code, true, n.price);

SELECT * FROM products ORDER BY price;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
MERGE 1
 code | active | price
------+--------+-------
 A    | f      |    10
 A    | t      |    12
(2 rows)

ROLLBACK
```

Product A now exists twice. The inactive row did not match, so a new one was inserted. (A primary key on `code` would have produced an error instead, which is another reason to have one.) The correct form is `ON n.code = p.code`, with `WHEN MATCHED AND p.active THEN UPDATE`.

## Duplicates in the source

If several source rows match the same target row, `MERGE` reports an error, unlike `UPDATE ... FROM`:

```sql
BEGIN;
CREATE TEMP TABLE stock (book_id int PRIMARY KEY, amount int);
INSERT INTO stock VALUES (1, 5);
MERGE INTO stock AS s
USING (VALUES (1, 10), (1, 20)) AS d (book_id, amount) ON d.book_id = s.book_id
WHEN MATCHED THEN UPDATE SET amount = d.amount;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
ERROR:  MERGE command cannot affect row a second time
HINT:  Ensure that not more than one source row matches any one target row.
ROLLBACK
```

This is helpful, because it reveals a problem in the data. If you expect duplicates, reduce the source in the `USING` clause with `DISTINCT ON` or `GROUP BY`.

## MERGE or ON CONFLICT?

Both can insert or update. The difference shows when several sessions work at the same time.

`MERGE` first joins the two tables, and then acts. If another session inserts the same key after the join, the `INSERT` fails. I let eight sessions upsert the same keys for four seconds:

| Statement | Result |
|---|---|
| `INSERT ... ON CONFLICT DO UPDATE` | No errors |
| `MERGE` with `UPDATE` and `INSERT` | Seven of the eight sessions stopped with `duplicate key value violates unique constraint` |

| | `ON CONFLICT` | `MERGE` |
|---|---|---|
| Needs a unique constraint | Yes | No, any condition |
| Safe for concurrent inserts of the same key | Yes | No, be prepared to repeat it |
| Can delete | No | Yes |
| Different rules for different rows | Limited | Yes |
| Standard SQL | No | Yes |
| Typical use | Requests from an application | Nightly synchronisation, data warehouse |

A rule of thumb: `ON CONFLICT` for many small, simultaneous writes, and `MERGE` for one job that processes many rows.

## Differences in other databases

- **Oracle**, **SQL Server** and **Db2** have had `MERGE` for a long time, with small differences in syntax. SQL Server also has `WHEN NOT MATCHED BY SOURCE`, and requires a semicolon at the end.
- **MySQL** and **SQLite** have no `MERGE`.
- In SQL Server, `MERGE` has the same problem with simultaneous inserts. The hint `HOLDLOCK` is used against it.

## Common mistakes

- **Using `MERGE` for concurrent upserts.**
- **Filters in the `ON` condition.**
- **Clauses in the wrong order**, so that the general one takes everything.
- **`NOT MATCHED BY SOURCE THEN DELETE` with an incomplete source.**
- **Updating all matched rows**, including those that have not changed.

## Interview questions

<details>
<summary><strong>1. What does <code>MERGE</code> do?</strong></summary>

It joins a target table with a source, and for each row performs an insert, update, delete or nothing, depending on whether it exists in both, only in the source, or only in the target, and on additional conditions. It is used to synchronise a table with a list.

</details>

<details>
<summary><strong>2. When would you choose <code>ON CONFLICT</code> rather than <code>MERGE</code>?</strong></summary>

When several sessions can write the same key at the same time. `ON CONFLICT` guarantees either an insert or an update. `MERGE` can fail with a unique violation, because the decision is made before the insertion. `MERGE` is better for complex rules, deletions and conditions without a unique constraint.

</details>

<details>
<summary><strong>3. What happens if two source rows match one target row?</strong></summary>

PostgreSQL raises the error "MERGE command cannot affect row a second time" if both would change the row. The source must have at most one row per target row, which you can ensure with `DISTINCT ON` or `GROUP BY`.

</details>

<details>
<summary><strong>4. In which order are the <code>WHEN</code> clauses evaluated?</strong></summary>

In the order written, and separately for each row. The first clause whose kind and condition apply is executed, and the rest are ignored. If none applies, nothing happens to the row.

</details>

## Exercises

**1.** A supplier sends prices for three books: 1 at 12.99, 3 at 19.50 and 6 at 21.00. Update only those that have changed, and show the old and new price.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
MERGE INTO books AS b
USING (VALUES (1, 12.99), (3, 19.50), (6, 21.00)) AS n (book_id, price) ON n.book_id = b.book_id
WHEN MATCHED AND b.price IS DISTINCT FROM n.price THEN UPDATE SET price = n.price
RETURNING b.title, old.price AS old_price, new.price AS new_price;
ROLLBACK;
```

```text
BEGIN
       title       | old_price | new_price
-------------------+-----------+-----------
 A Winter in Kyoto |     18.00 |     19.50
 Bread and Salt    |     22.00 |     21.00
(2 rows)

MERGE 2
ROLLBACK
```

With a single action, `UPDATE ... FROM` would do just as well.

</details>

**2.** Synchronise a table of members with a list. Those missing from the list should not be deleted, but receive `active = false`. Members who are already inactive and missing should not be touched.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE TEMP TABLE members (name text PRIMARY KEY, active boolean NOT NULL);
INSERT INTO members VALUES ('Asha', true), ('Ben', true), ('Chloe', false), ('Daniel', false);

MERGE INTO members AS m
USING (VALUES ('Asha'), ('Daniel'), ('Elena')) AS list (name) ON list.name = m.name
WHEN MATCHED AND NOT m.active THEN UPDATE SET active = true
WHEN NOT MATCHED THEN INSERT VALUES (list.name, true)
WHEN NOT MATCHED BY SOURCE AND m.active THEN UPDATE SET active = false
RETURNING merge_action() AS action, m.name, m.active;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 4
 action |  name  | active
--------+--------+--------
 UPDATE | Ben    | f
 UPDATE | Daniel | t
 INSERT | Elena  | t
(3 rows)

MERGE 3
ROLLBACK
```

Daniel is active again, Elena is new, Ben has been deactivated. Asha and Chloe did not change.

</details>

**3.** An import runs `MERGE` once an hour. Occasionally it fails with a unique violation, and only when a user registers at the same moment. What are your options?

<details>
<summary>Show answer</summary>

The user's row was inserted after the join and before the insertion by `MERGE`. You could repeat the statement after this error, since on the second attempt the row matches. Or, if nothing needs to be deleted, use `INSERT ... SELECT ... ON CONFLICT DO UPDATE`. Locking the entire table would also work, but blocks registrations during the import.

</details>

## Summary

- `MERGE` compares a target with a source, and inserts, updates or deletes.
- The first matching `WHEN` clause wins.
- `ON` contains only the comparison of the keys. Filters belong in the `WHEN` clauses.
- Check the source for completeness before you delete what is missing.
- For simultaneous upserts of the same key, use `ON CONFLICT`.

---

Previous: [Upsert with ON CONFLICT](04-upsert-with-on-conflict.md) | [Module 12 contents](README.md) | Next: [Bulk Loading with COPY](06-bulk-loading-with-copy.md)
