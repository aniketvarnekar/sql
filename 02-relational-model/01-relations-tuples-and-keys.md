# Relations, Tuples and Keys

Previous: [The Life of a Query](../01-introduction/05-life-of-a-query.md) | [Module 2 contents](README.md) | Next: [Schemas and the Search Path](02-schemas-and-search-path.md)

Relational databases rest on a small mathematical idea that Edgar F. Codd published in 1970. You can write SQL without knowing it, but it explains several things that otherwise look arbitrary: why rows have no order, why every table needs a key, and why data is split across tables in the first place.

**You will learn to:**

- describe a table using the terms of the relational model
- say where SQL departs from the model, and what that costs you
- tell superkeys, candidate keys, primary keys and foreign keys apart
- choose where to put a foreign key for each kind of relationship

## The problem Codd was solving

Databases of the 1960s stored records linked by physical pointers. To find a customer's orders, a program started at the customer record and followed a chain from one order to the next. Programs had to know how the data was laid out. If someone reorganised the storage, or added a faster access path, programs broke.

Codd proposed separating *what the data means* from *how it is stored*:

- Data is presented only as tables of values. There are no pointers for a program to follow.
- Rows are connected by matching values, such as a customer number.
- Programs state what they want, and the system finds a way to get it.

This separation is called **data independence**. It is the reason you can add an index to a live system without touching a single query.

## The vocabulary

![The books relation, with a heading of four attributes and a body of three tuples. The price attribute has a domain, and book_id is the key.](images/relation-anatomy.svg)

*Figure 1. The parts of a relation.*

| Formal term | Everyday SQL term | Meaning |
|---|---|---|
| **Relation** | Table | A heading together with a set of tuples |
| **Attribute** | Column | A named property |
| **Tuple** | Row | One value for each attribute |
| **Domain** | Data type plus constraints | The values an attribute may take |
| **Degree** | Number of columns | |
| **Cardinality** | Number of rows | |

"Relation" does not mean "relationship". A relation is a single table. The name comes from mathematics, where a relation is a set of tuples. PostgreSQL uses the term too, which is why a misspelled table name gives the error `relation "bokks" does not exist`.

A row can be read as a statement of fact. The heading of `books` stands for the sentence "Book *book_id* is called *title* and costs *price*", and each row fills in the blanks with something true. This is a useful test when you design a table: if you cannot say the sentence, the table is probably mixing several ideas.

## Four properties of a relation

### 1. Tuples have no order

A set has no first element, so asking for "the third row" of a table has no meaning. In practice PostgreSQL returns rows in whatever order is convenient. Here a single update changes it:

```sql
BEGIN;
CREATE TEMP TABLE shelf (label text, copies integer);
INSERT INTO shelf VALUES ('A', 1), ('B', 1), ('C', 1);
SELECT * FROM shelf;
UPDATE shelf SET copies = 5 WHERE label = 'A';
SELECT * FROM shelf;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 3
 label | copies
-------+--------
 A     |      1
 B     |      1
 C     |      1
(3 rows)

UPDATE 1
 label | copies
-------+--------
 B     |      1
 C     |      1
 A     |      5
(3 rows)

ROLLBACK
```

PostgreSQL stores an updated row as a new version, and here it landed after the others. If you need an order, ask for it with `ORDER BY`. A query without one may appear to work for months, and then change when the table grows or the plan changes.

### 2. Tuples are not repeated

A set cannot contain the same element twice. SQL is looser: a table without a key accepts exact duplicates, and then none of their values lets you refer to just one of them.

```sql
BEGIN;
CREATE TEMP TABLE visits (city text, visited_on date);
INSERT INTO visits VALUES ('Paris', '2025-05-01'), ('Paris', '2025-05-01');
DELETE FROM visits WHERE city = 'Paris' AND visited_on = '2025-05-01';
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 2
DELETE 2
ROLLBACK
```

`DELETE 2` means both rows went. No condition on the columns can match one copy and not the other. Were there two visits, or was one recorded twice by mistake? The table cannot tell you. A key prevents the question from arising.

### 3. Attributes have no order

Columns are identified by name, not position. SQL does keep a column order, used by `SELECT *` and by `INSERT` without a column list. Relying on it is fragile, because adding a column can break the code. Name the columns you want.

### 4. Each value is atomic

Every cell holds one value from its domain, not a list or a nested table. Storing `'Databases, Algorithms'` in one text column breaks this. The database can no longer check the parts, index them properly or join on them.

"Atomic" depends on how you use the value. A date has a year, month and day inside it, but you treat it as one value. PostgreSQL also offers arrays and JSON, which bend the rule deliberately. [Module 3](../03-data-types/06-arrays-and-composite-types.md#array-or-separate-table) and [Module 17](../17-json-and-text-search/03-modelling-and-indexing-jsonb.md) discuss when that is worthwhile.

## Where SQL departs from the model

| Relational model | SQL | Consequence |
|---|---|---|
| No duplicate tuples | Duplicates allowed in tables and results | Declare keys, and use `DISTINCT` when you need a set |
| Attributes have no order | Columns have a position | Avoid `SELECT *` in application code |
| Attribute names are unique | A result may repeat a name | Give calculated and joined columns an alias |
| Two-valued logic in the 1970 paper | `NULL` and three-valued logic | A source of subtle bugs, covered in [chapter 3](03-null-and-three-valued-logic.md) |

A collection that allows duplicates is called a **bag** or **multiset**. SQL works on bags mainly for speed, since removing duplicates from every intermediate result would be expensive.

## Keys

A key identifies a row. There are several kinds. The first three below narrow the choice step by step.

![Superkeys contain candidate keys, which contain the primary key. For customers, customer_id is the primary key and email is an alternate key.](images/key-types.svg)

*Figure 2. The keys of the `customers` table.*

- A **superkey** is any set of columns whose values can never repeat. `{customer_id}` is one, and so is `{customer_id, city}`, because adding columns to something unique keeps it unique.
- A **candidate key** is a superkey with nothing to spare: remove any column and it stops being unique. For `customers`, these are `{customer_id}` and `{email}`.
- The **primary key** is the candidate key you choose as the main identifier. It cannot be `NULL`.
- An **alternate key** is a candidate key you did not choose. Protect it with a `UNIQUE` constraint, as `customers.email` is.
- A **composite key** consists of several columns. In `order_items` it is `{order_id, book_id}`: an order can contain many books and a book can be in many orders, but each pair appears once.

### A key is a rule, not an observation

Look at the first names of the customers:

```sql
SELECT count(*) AS customers,
       count(DISTINCT first_name) AS different_first_names
FROM customers;
```

```text
 customers | different_first_names
-----------+-----------------------
        10 |                    10
(1 row)
```

Every first name is different, but `first_name` is not a key. Nothing stops a second Asha from registering tomorrow. Whether something is a key depends on what is *possible* in the real world, not on what the table holds today. Data can prove that something is not a key. It can never prove that it is.

To check whether a set of columns is already repeated, group by it:

```sql
SELECT price, count(*) AS books
FROM books
GROUP BY price
HAVING count(*) > 1
ORDER BY price;
```

```text
 price | books
-------+-------
 12.99 |     2
 18.00 |     2
(2 rows)
```

### Keys are enforced

Once declared, a key is a guarantee. A second account with Asha's email address is refused:

```sql
INSERT INTO customers (customer_id, first_name, last_name, email, joined_on)
VALUES (100, 'Asha', 'Iyer', 'asha.rao@example.com', '2025-08-01');
```

```text
ERROR:  duplicate key value violates unique constraint "customers_email_key"
DETAIL:  Key (email)=(asha.rao@example.com) already exists.
```

This holds even when two sign-ups arrive at the same instant. Checking in application code first ("does this email exist?") cannot promise that, because another request may insert the row between your check and your insert.

### Natural and surrogate keys

A **natural key** has meaning outside the database, such as an email address or an ISBN. A **surrogate key** is generated only to identify the row, such as `customer_id`.

| | Natural key | Surrogate key |
|---|---|---|
| **For** | Meaningful, no extra column, prevents real duplicates | Never changes, compact, no privacy concerns |
| **Against** | Can change, can be long, may turn out not to be unique | Says nothing about duplicates in the real world |

A common and sound choice is to use both: a surrogate primary key, plus a `UNIQUE` constraint on the natural key. The `customers` table does this. Forgetting the second part is a frequent mistake, and results in the same customer stored several times under different numbers. [Module 11](../11-tables-and-constraints/02-primary-keys-and-key-choice.md) looks at the choice in depth, including UUIDs.

## Foreign keys

A **foreign key** is a column, or set of columns, whose value must match a key in another table. It is how relational data is connected.

`order_items.order_id` refers to `orders.order_id`, so an item cannot belong to an order that does not exist:

```sql
INSERT INTO order_items (order_id, book_id, quantity, unit_price)
VALUES (99, 1, 1, 12.99);
```

```text
ERROR:  insert or update on table "order_items" violates foreign key constraint "order_items_order_id_fkey"
DETAIL:  Key (order_id)=(99) is not present in table "orders".
```

The rule works in the other direction as well. You cannot remove a customer while orders still refer to them:

```sql
DELETE FROM customers WHERE customer_id = 1;
```

```text
ERROR:  update or delete on table "customers" violates foreign key constraint "orders_customer_id_fkey" on table "orders"
DETAIL:  Key (customer_id)=(1) is still referenced from table "orders".
```

This guarantee is called **referential integrity**: every reference leads somewhere. Without it, databases slowly collect *orphans*, such as items from deleted orders, which quietly distort reports.

Three details matter in practice:

- **A foreign key can be `NULL`**, unless you also declare it `NOT NULL`. In `orders.customer_id`, `NULL` marks a guest order.
- **It can point to its own table.** `employees.manager_id` refers to `employees.employee_id`.
- **PostgreSQL does not index it automatically.** The key it *points to* always has an index, but the foreign key column itself does not. [Module 19](../19-indexes/01-b-tree-structure.md#which-columns) explains when to add one.

## Three kinds of relationship

```mermaid
erDiagram
    customers |o--o{ orders : "one to many"
    books ||--o{ book_authors : "many to many"
    authors ||--o{ book_authors : "through a third table"
    employees ||--o| parking_permits : "one to one"
```

| Relationship | Example | Where the foreign key goes |
|---|---|---|
| **One to many** | A customer places many orders | On the "many" side: `orders.customer_id` |
| **Many to many** | A book has many authors, and an author many books | In a third table with two foreign keys: `book_authors` |
| **One to one** | An employee has at most one parking permit | On the optional side, with a `UNIQUE` constraint |

(`parking_permits` is an invented example and is not in the sample database.)

For one to many, the key must go on the "many" side because each cell holds a single value. An order has one customer, so one column is enough. A customer has any number of orders, which would not fit in one.

The third table in a many-to-many relationship is called a **junction table**, among other names. It often gains columns of its own: `order_items` links orders and books, and also records the quantity and price.

## Codd's rules, briefly

In 1985 Codd published a list of rules, known as his twelve rules, for judging whether a product was truly relational. No product meets them all, but four describe what you rely on every day:

| Rule | In PostgreSQL |
|---|---|
| All information is held as values in tables | Even the description of the database is, in the system catalogs |
| Every value can be reached by table name, primary key and column name | No positions or pointers are needed |
| Physical data independence | Adding an index or moving files does not change any query |
| Integrity rules are defined in the database, not in applications | Keys, foreign keys and checks |

## Common mistakes

- **Creating a table without a primary key.** Duplicates become hard to separate ([Module 10](../10-query-patterns/02-finding-and-removing-duplicates.md#tables-without-a-key) shows the emergency solution), and logical replication cannot identify rows to update or delete without extra configuration.
- **Relying on row order without `ORDER BY`.**
- **Adding a surrogate key and stopping there.** Also declare the natural key as `UNIQUE`.
- **Inferring a key from today's data.** Ask what could happen, not what has happened.
- **Leaving out foreign keys "for performance".** The cost is a lookup by key for each inserted row. Repairing orphaned data costs much more.

## Interview questions

<details>
<summary><strong>1. What is the difference between a superkey, a candidate key and a primary key?</strong></summary>

A superkey is any set of columns that uniquely identifies a row. A candidate key is a minimal superkey, meaning that no column can be removed without losing uniqueness. The primary key is the one candidate key chosen as the main identifier. The remaining candidate keys are alternate keys.

</details>

<details>
<summary><strong>2. What is the difference between a primary key and a unique constraint?</strong></summary>

Both guarantee uniqueness and both create an index in PostgreSQL. A table can have only one primary key, whose columns cannot be `NULL`. It can have many unique constraints, and by default their columns may contain `NULL` several times, because `NULL`s are not considered equal. A foreign key can refer to either.

</details>

<details>
<summary><strong>3. How do you model a many-to-many relationship?</strong></summary>

With a junction table that has a foreign key to each side, usually with both columns together as its primary key. That prevents the same pair from being stored twice. Facts about the relationship itself, such as the quantity in an order, belong in the junction table.

</details>

<details>
<summary><strong>4. Can a foreign key contain <code>NULL</code>? Can it refer to a column that is not a primary key?</strong></summary>

Yes to both. `NULL` means there is no related row, and the check is skipped. The referenced columns must be covered by a primary key or a unique constraint, so that a reference can lead to only one row.

</details>

<details>
<summary><strong>5. How does a table differ from a relation in the mathematical sense?</strong></summary>

A relation is a set of tuples: it has no duplicates, and neither tuples nor attributes have an order. A SQL table without a key can contain duplicate rows, its columns have positions, and its cells can be `NULL`. Declaring a primary key brings a table closest to a true relation.

</details>

## Exercises

**1.** List all the candidate keys of `reviews` (look at `\d reviews`). Which columns are foreign keys?

<details>
<summary>Show answer</summary>

`{review_id}` and `{book_id, customer_id}`. The second is declared with a `UNIQUE` constraint, and means that each customer can review a book only once. The foreign keys are `book_id` and `customer_id`.

</details>

**2.** Is `{book_id, valid_from}` a candidate key of `price_history`? Is `{book_id, valid_from, price}`?

<details>
<summary>Show answer</summary>

The first is a candidate key, and is in fact the primary key: a book cannot have two prices that start on the same day, and neither column is unique alone. The second is a superkey but not a candidate key, because `price` can be removed without losing uniqueness.

</details>

**3.** The shop wants customers to keep wish lists. A customer can add many books, a book can be on many lists, and the date each book was added matters. Design the table.

<details>
<summary>Show answer</summary>

This is a many-to-many relationship, so it needs a junction table. The date describes the pairing and belongs there too:

```sql
BEGIN;
CREATE TABLE wishlist_items (
    customer_id integer NOT NULL REFERENCES customers (customer_id),
    book_id     integer NOT NULL REFERENCES books (book_id),
    added_on    date NOT NULL DEFAULT current_date,
    PRIMARY KEY (customer_id, book_id)
);
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
ROLLBACK
```

The composite primary key stops a book from being added twice to one list. If customers could have several named lists, you would need a `wishlists` table as well, and the items would refer to a list.

</details>

**4.** Someone proposes adding a column `author_names text` to `books`, to avoid joining two more tables. What problems would it cause?

<details>
<summary>Show answer</summary>

The value would not be atomic for books with several authors. Finding every book by Kenji Mori would mean searching inside text. Correcting a name would mean changing several rows, and missing one would leave the data inconsistent. Nothing would stop misspelled or non-existent authors. If the joins ever became a proven performance problem, the names could be stored as a *copy* while `book_authors` remained the source of truth. [Module 13](../13-data-modelling/05-denormalisation.md) covers that trade-off.

</details>

## Summary

- A relation is a set of tuples that share the same attributes. Rows are identified by their values, not by position.
- SQL allows duplicates and column order, so declare a primary key on every table and use `ORDER BY` when order matters.
- Superkeys are unique, candidate keys are minimal, and the primary key is the one you choose.
- A key is a rule about what is possible. Data can disprove it but never prove it.
- Foreign keys connect tables and guarantee that every reference leads to a real row.

---

Previous: [The Life of a Query](../01-introduction/05-life-of-a-query.md) | [Module 2 contents](README.md) | Next: [Schemas and the Search Path](02-schemas-and-search-path.md)
