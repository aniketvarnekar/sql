# Foreign Keys and Referential Actions

Previous: [Primary Keys and Key Choice](02-primary-keys-and-key-choice.md) | [Module 11 contents](README.md) | Next: [UNIQUE, CHECK and NOT NULL](04-unique-check-and-not-null.md)

An order for a customer who does not exist. A payment for a deleted order. Such *orphaned* rows appear in every database in which only the application takes care of relationships. A **foreign key** makes them impossible. It also forces you to answer a question that is easily forgotten: what should happen to the orders when a customer is deleted?

**You will learn to:**

- predict which statements a foreign key rejects
- choose what happens when the referenced row is deleted
- find foreign keys that lack an index, and know what that costs
- handle composite and circular references

## What a foreign key checks

A foreign key says that the value in this column must exist in another table. It is checked from both sides:

```sql
BEGIN;
SAVEPOINT s;
INSERT INTO reviews (book_id, customer_id, rating, created_on) VALUES (999, 1, 5, '2025-08-01');
ROLLBACK TO s;
DELETE FROM books WHERE book_id = 1;
ROLLBACK;
```

```text
BEGIN
SAVEPOINT
ERROR:  insert or update on table "reviews" violates foreign key constraint "reviews_book_id_fkey"
DETAIL:  Key (book_id)=(999) is not present in table "books".
ROLLBACK
ERROR:  update or delete on table "books" violates foreign key constraint "book_authors_book_id_fkey" on table "book_authors"
DETAIL:  Key (book_id)=(1) is still referenced from table "book_authors".
ROLLBACK
```

The first statement would have created a review of a book that does not exist. The second would have left reviews, prices and sales without their book.

The table with the foreign key is called the *child* or *referencing* table, and the other one the *parent* or *referenced* table. The referenced columns must have a primary key or unique constraint, so that the reference is unambiguous.

A `NULL` in the foreign key is not checked. It means "no reference", like the guest orders in the bookstore. If every child must have a parent, add `NOT NULL`.

## What happens on deletion

![NO ACTION and RESTRICT reject the deletion. CASCADE deletes the orders. SET NULL empties the reference.](images/referential-actions.svg)

*Figure 1. Three answers to the same deletion.*

| Action | Effect on the child rows | Suits |
|---|---|---|
| `NO ACTION` (default) | Error if any exist | Most references |
| `RESTRICT` | Error if any exist. The check cannot be postponed | The same, more strictly |
| `CASCADE` | They are deleted too | Parts that make no sense without the whole |
| `SET NULL` | The reference is emptied | Optional references |
| `SET DEFAULT` | The reference gets its default value | Rare |

```sql
BEGIN;
CREATE TEMP TABLE albums (album_id int PRIMARY KEY, title text);
CREATE TEMP TABLE tracks (
    track_id int PRIMARY KEY,
    album_id int NOT NULL REFERENCES albums ON DELETE CASCADE,
    name     text
);
CREATE TEMP TABLE playlists (
    playlist_id int PRIMARY KEY,
    cover_album int REFERENCES albums ON DELETE SET NULL
);
INSERT INTO albums VALUES (1, 'First'), (2, 'Second');
INSERT INTO tracks VALUES (10, 1, 'Intro'), (11, 1, 'Finale'), (20, 2, 'Solo');
INSERT INTO playlists VALUES (100, 1), (101, 2);

DELETE FROM albums WHERE album_id = 1;

SELECT * FROM tracks;
SELECT * FROM playlists ORDER BY playlist_id;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
CREATE TABLE
INSERT 0 2
INSERT 0 3
INSERT 0 2
DELETE 1
 track_id | album_id | name
----------+----------+------
       20 |        2 | Solo
(1 row)

 playlist_id | cover_album
-------------+-------------
         100 |
         101 |           2
(2 rows)

ROLLBACK
```

`DELETE 1` reports only the album. The two deleted tracks are not mentioned, which is why `CASCADE` deserves respect.

How to decide: ask whether the child is a **part of** the parent, or merely **refers to** it.

- Order items are part of an order. `CASCADE` is reasonable.
- Orders refer to a customer, but are business records in their own right. They must not vanish because a customer account is closed. Use the default, and decide deliberately what to do.
- For a review whose author closes the account, `SET NULL` would keep the review and lose the person.

> [!WARNING]
> Cascades continue through any number of tables. Deleting one customer could remove orders, items, payments and stock movements. If in doubt, use the default, and delete explicitly. An error is easier to repair than lost data.

There is also `ON UPDATE`, with the same options, for changes to the referenced key. With surrogate keys, which never change, it is not needed.

`NO ACTION` and `RESTRICT` differ in one detail. With `NO ACTION`, the check can be deferred to the end of the transaction, as shown [below](#circular-references). You may then delete the parent first and the children afterwards. With `RESTRICT`, the deletion of the parent fails at once, even if the constraint is deferred.

## Index your foreign keys

PostgreSQL creates an index for a primary key, but **not** for a foreign key. When a parent row is deleted, the database has to search the child table for references. Without an index, it reads the whole table, once for each deleted row.

I measured this with a child table of one million rows, deleting 100 parent rows that had no children:

| | Time |
|---|---|
| No index on the foreign key | 3,600 ms |
| With an index | about 1 ms |

The index also speeds up joins from parent to child, such as all orders of a customer. This query finds foreign keys whose first column does not lead any index:

```sql
SELECT c.conrelid::regclass::text AS table_name, a.attname::text AS column_name
FROM pg_constraint AS c
JOIN pg_attribute AS a ON a.attrelid = c.conrelid AND a.attnum = c.conkey[1]
WHERE c.contype = 'f'
  AND c.connamespace = 'public'::regnamespace
  AND NOT EXISTS (
      SELECT 1
      FROM pg_index AS i
      WHERE i.indrelid = c.conrelid AND i.indkey[0] = c.conkey[1]
  )
ORDER BY table_name, column_name;
```

```text
   table_name    | column_name
-----------------+-------------
 book_authors    | author_id
 books           | category_id
 categories      | parent_id
 employees       | manager_id
 order_items     | book_id
 orders          | customer_id
 payments        | order_id
 reviews         | customer_id
 stock_movements | book_id
 stock_movements | order_id
(10 rows)
```

The bookstore is so small that it makes no difference. In a real system, you would create most of these indexes. You can do without one if parent rows are never deleted and nobody searches by the column.

## Composite foreign keys

A foreign key can span several columns. This can enforce rules that a simple key cannot. In an application with several tenants, an order must belong to a customer *of the same tenant*:

```sql
BEGIN;
CREATE TEMP TABLE clients (tenant_id int, client_id int, name text, PRIMARY KEY (tenant_id, client_id));
CREATE TEMP TABLE invoices (
    tenant_id  int NOT NULL,
    invoice_id int NOT NULL,
    client_id  int,
    PRIMARY KEY (tenant_id, invoice_id),
    FOREIGN KEY (tenant_id, client_id) REFERENCES clients (tenant_id, client_id)
        ON DELETE SET NULL (client_id)
);
INSERT INTO clients VALUES (1, 7, 'Client of tenant 1');
INSERT INTO invoices VALUES (1, 500, 7);
SAVEPOINT s;
INSERT INTO invoices VALUES (2, 501, 7);
ROLLBACK TO s;
DELETE FROM clients;
SELECT * FROM invoices;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
INSERT 0 1
INSERT 0 1
SAVEPOINT
ERROR:  insert or update on table "invoices" violates foreign key constraint "invoices_tenant_id_client_id_fkey"
DETAIL:  Key (tenant_id, client_id)=(2, 7) is not present in table "clients".
ROLLBACK
DELETE 1
 tenant_id | invoice_id | client_id
-----------+------------+-----------
         1 |        500 |
(1 row)

ROLLBACK
```

Tenant 2 cannot refer to a client of tenant 1, whatever the application does. `SET NULL (client_id)` empties only that column. Without the list, `tenant_id` would also be set to `NULL`, which `NOT NULL` forbids.

If *one* of the columns is `NULL`, the whole foreign key is not checked. The pair `(99, NULL)` is accepted, even if there is no tenant 99. `MATCH FULL` changes this: either all columns are `NULL`, or none.

## Circular references

Each department has a head, who is an employee, and each employee belongs to a department. Which row do you insert first? Neither can go first, if both references are `NOT NULL`. A **deferred** constraint is checked only at `COMMIT`:

```sql
BEGIN;
CREATE TEMP TABLE teams (team_id int PRIMARY KEY, lead_id int NOT NULL);
CREATE TEMP TABLE members (member_id int PRIMARY KEY, team_id int NOT NULL REFERENCES teams);
ALTER TABLE teams
    ADD CONSTRAINT teams_lead_fkey FOREIGN KEY (lead_id) REFERENCES members
    DEFERRABLE INITIALLY DEFERRED;

INSERT INTO teams VALUES (1, 100);
INSERT INTO members VALUES (100, 1);
SET CONSTRAINTS ALL IMMEDIATE;
SELECT 'both rows are valid' AS result;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
ALTER TABLE
INSERT 0 1
INSERT 0 1
SET CONSTRAINTS
       result
---------------------
 both rows are valid
(1 row)

ROLLBACK
```

`SET CONSTRAINTS ALL IMMEDIATE` performs the check at once, as `COMMIT` would. Before you use deferred constraints, consider whether the circle is necessary. Often one of the two references can be optional, or can move to a table of its own.

A reference to the *same* table, as in `employees.manager_id`, is not a problem of this kind. The head of the company simply has `NULL`.

## Adding a foreign key later

`ALTER TABLE ... ADD FOREIGN KEY` checks all existing rows, and fails if there are orphans. Find them first with an anti join:

```sql
SELECT count(*) AS orphans
FROM payments AS p
WHERE NOT EXISTS (SELECT 1 FROM orders AS o WHERE o.order_id = p.order_id);
```

```text
 orphans
---------
       0
(1 row)
```

On a large table, the check takes a while and blocks writes to both tables. `NOT VALID` followed by `VALIDATE CONSTRAINT` splits it into two gentler steps ([Module 14](../14-schema-migrations/02-ddl-locks-and-safe-changes.md#constraints-in-two-steps)).

PostgreSQL 18 can also declare a constraint `NOT ENFORCED`. It then documents the relationship, but checks nothing.

## Are foreign keys worth the cost?

Each insert into a child table looks up the parent through its index, and locks it against deletion until the transaction ends. That is a small cost for each row, but it adds up in very large loads. Some teams drop foreign keys for that reason. In return, they get orphaned rows, and every query has to allow for them. For ordinary applications, keep them. Exceptions are:

- data spread over several databases or services, where a foreign key cannot work
- bulk loads, where you may add the constraint after loading
- log and staging tables that must accept incomplete data

## Differences in other databases

- **SQLite** ignores foreign keys unless each connection runs `PRAGMA foreign_keys = ON`.
- **MySQL** (InnoDB) creates the index on the foreign key automatically. Its `NO ACTION` behaves like `RESTRICT`, and constraints cannot be deferred.
- **SQL Server** cannot defer constraints, and rejects definitions in which cascades could reach a table by several paths.
- **Oracle** has `CASCADE` and `SET NULL`, but no `ON UPDATE`.

## Common mistakes

- **Forgetting the index** on the foreign key.
- **Using `CASCADE` everywhere** because it makes deletions "just work".
- **Different types** in the two columns, such as `integer` and `bigint`. It works, but the smaller one will overflow first.
- **Forgetting `NOT NULL`** on a required reference.
- **Storing several ids in one column**, separated by commas. No foreign key can check them. Use a junction table.

## Interview questions

<details>
<summary><strong>1. What is referential integrity, and how is it enforced?</strong></summary>

It means that every reference points to an existing row. A foreign key constraint enforces it on inserts and updates of the child, and on updates and deletions of the parent. The database can do this reliably even with concurrent transactions, which a check in application code cannot.

</details>

<details>
<summary><strong>2. When would you use <code>ON DELETE CASCADE</code>, and when not?</strong></summary>

For rows that are part of the parent and have no meaning without it, such as order items or the tags of an article. Not for independent business records such as orders or invoices, where a deletion should be refused or handled explicitly. Cascades can spread through many tables and remove more than expected.

</details>

<details>
<summary><strong>3. Deleting a single row takes several seconds. What might be the cause?</strong></summary>

Other tables refer to it, and at least one of these foreign keys has no index, so the database scans the entire child table. `EXPLAIN ANALYZE DELETE ...` lists the time spent in the constraint triggers. An index on the referencing column fixes it. Other possible causes are cascades, triggers, or waiting for a lock.

</details>

<details>
<summary><strong>4. Can a foreign key refer to a column that is not the primary key?</strong></summary>

Yes, if the column has a unique constraint or a unique index that is not partial. This can be useful for a natural key such as a currency code. The reference must be to complete sets of columns, not to part of a composite key.

</details>

## Exercises

**1.** For each foreign key, choose an action on deletion and give your reason: photos of a product, invoices of a customer, the optional "recommended by" customer of another customer.

<details>
<summary>Show answer</summary>

Photos: `CASCADE`, since they belong to the product. Invoices: the default, because they must usually be kept for years by law. "Recommended by": `SET NULL`, because the information is optional and the recommended customer must stay.

</details>

**2.** Try to delete customer 9, who has no orders, and customer 1, who has. Explain the difference.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
DELETE FROM customers WHERE customer_id = 9;
DELETE FROM customers WHERE customer_id = 1;
ROLLBACK;
```

```text
BEGIN
DELETE 1
ERROR:  update or delete on table "customers" violates foreign key constraint "orders_customer_id_fkey" on table "orders"
DETAIL:  Key (customer_id)=(1) is still referenced from table "orders".
ROLLBACK
```

Nothing refers to customer 9. For customer 1, the first foreign key that finds a reference raises the error. There may be more in other tables.

</details>

**3.** An order must be deletable together with its items, but not if it has payments. How would you define the two foreign keys? Test it.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE TEMP TABLE o (id int PRIMARY KEY);
CREATE TEMP TABLE o_items (o_id int NOT NULL REFERENCES o ON DELETE CASCADE, item text);
CREATE TEMP TABLE o_payments (o_id int NOT NULL REFERENCES o, amount numeric);
INSERT INTO o VALUES (1), (2);
INSERT INTO o_items VALUES (1, 'a'), (1, 'b'), (2, 'c');
INSERT INTO o_payments VALUES (2, 10);
DELETE FROM o WHERE id = 1;
SELECT * FROM o_items;
DELETE FROM o WHERE id = 2;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
CREATE TABLE
INSERT 0 2
INSERT 0 3
INSERT 0 1
DELETE 1
 o_id | item
------+------
    2 | c
(1 row)

ERROR:  update or delete on table "o" violates foreign key constraint "o_payments_o_id_fkey" on table "o_payments"
DETAIL:  Key (id)=(2) is still referenced from table "o_payments".
ROLLBACK
```

The second deletion fails as a whole. The items of order 2 are kept as well, because a statement either succeeds completely or has no effect.

</details>

## Summary

- A foreign key checks inserts into the child and deletions from the parent. `NULL` is not checked.
- Choose `CASCADE` for parts, `SET NULL` for optional references, and the default for everything else.
- Create an index on the foreign key yourself.
- Composite keys can enforce that both rows belong to the same tenant.
- Deferred constraints solve circular references, but first ask whether you need the circle.

---

Previous: [Primary Keys and Key Choice](02-primary-keys-and-key-choice.md) | [Module 11 contents](README.md) | Next: [UNIQUE, CHECK and NOT NULL](04-unique-check-and-not-null.md)
