# Modelling and Indexing JSONB

Previous: [JSON Path and JSON_TABLE](02-json-path-and-json-table.md) | [Module 17 contents](README.md) | Next: [Full-Text Search](04-full-text-search.md)

With `jsonb`, you never again have to plan columns or write migrations. This is a tempting thought, and a mistake. The structure does not disappear, it only moves from the database into the heads of the developers. But used in the right place, `jsonb` avoids fifty empty columns. This chapter helps you to find the boundary, and makes searching in documents fast.

**You will learn to:**

- decide what becomes a column, and what goes into a document
- protect documents with constraints
- choose the right index, and measure its effect
- recognise the hidden costs of large documents

## Column, table or document?

| Property of the data | Best form |
|---|---|
| Every row has it, and you filter or join by it | Column |
| Refers to another table | Column with a foreign key |
| Must have a certain type, or be unique | Column |
| Changes often and independently | Column or table |
| A list with its own properties, which you query | Table |
| Differs from row to row, and is rarely queried | `jsonb` |
| Is always read and written as a whole | `jsonb` |
| Comes from outside, and its structure is not under your control | `jsonb`, for the original |

Good candidates are attributes of very different products, user settings, original messages from interfaces, the configuration of forms, and snapshots for an [audit log](../16-functions-procedures-and-triggers/04-triggers.md#an-audit-log-for-any-table).

In practice, a **mixture** is usually right: fixed columns for the common properties, and one document for the rest:

```mermaid
flowchart LR
    subgraph P["products"]
        A["product_id, name, price, category_id"]
        B["attributes jsonb"]
    end
    A --> C["Constraints, foreign keys,<br/>B-tree indexes, statistics"]
    B --> D["Flexible content,<br/>GIN index"]
```

If you notice that you are using a key in every second query, turn it into a column.

### What you give up

- **Types and required fields.** `"price": "12,99"` is valid JSON.
- **Foreign keys.** An id in a document can point to nothing.
- **Good estimates.** PostgreSQL keeps no statistics on the individual keys (see below).
- **Space.** The names of the keys are stored in every row.
- **Cheap changes.** Each change writes the whole document.

In a test with 500,000 products, the documents with five keys needed 58 MB. The two of these values that I stored as columns for comparison, brand and weight, needed 6.6 MB together.

## Protecting documents

You do not have to give up all control. `CHECK` works with documents too:

```sql
BEGIN;
CREATE TEMP TABLE products (
    product_id int PRIMARY KEY,
    attributes jsonb NOT NULL DEFAULT '{}'
        CONSTRAINT attributes_is_object CHECK (jsonb_typeof(attributes) = 'object')
        CONSTRAINT watts_is_number CHECK (
            NOT attributes ? 'watts' OR jsonb_typeof(attributes -> 'watts') = 'number'
        )
);
INSERT INTO products VALUES (1, '{"watts": 7}'), (2, '{"colour": "blue"}');
SAVEPOINT s;
INSERT INTO products VALUES (3, '{"watts": "seven"}');
ROLLBACK TO s;
INSERT INTO products VALUES (4, '[1, 2]');
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 2
SAVEPOINT
ERROR:  new row for relation "products" violates check constraint "watts_is_number"
DETAIL:  Failing row contains (3, {"watts": "seven"}).
ROLLBACK
ERROR:  new row for relation "products" violates check constraint "attributes_is_object"
DETAIL:  Failing row contains (4, [1, 2]).
ROLLBACK
```

For complete schemas, there are extensions such as `pg_jsonschema`. In most cases, it is better to check the document in the application, and to protect only the most important points in the database.

If the structure changes over time, store a version number in the document or in a column. Then the application knows how to read old documents.

### A key as a column

With a [generated column](../11-tables-and-constraints/06-identity-sequences-and-generated-columns.md#generated-columns), a key becomes visible as a typed column, without being maintained twice:

```sql
BEGIN;
CREATE TEMP TABLE products (
    product_id int PRIMARY KEY,
    attributes jsonb NOT NULL,
    watts int GENERATED ALWAYS AS ((attributes ->> 'watts')::int) STORED
);
CREATE INDEX products_watts_idx ON products (watts);
INSERT INTO products (product_id, attributes) VALUES (1, '{"watts": 7}'), (2, '{"colour": "blue"}');
\pset null '(null)'
SELECT * FROM products;
INSERT INTO products (product_id, attributes) VALUES (3, '{"watts": "seven"}');
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE INDEX
INSERT 0 2
Null display is "(null)".
 product_id |     attributes     | watts
------------+--------------------+--------
          1 | {"watts": 7}       |      7
          2 | {"colour": "blue"} | (null)
(2 rows)

ERROR:  invalid input syntax for type integer: "seven"
ROLLBACK
```

As a side effect, wrong types are rejected. The column has statistics like any other, and can have constraints and indexes.

## Indexes

Without an index, every search in documents reads the whole table. There are two kinds of help.

### GIN: for searches by any key

![A GIN index lists for each path and value the rows that contain it.](images/gin-jsonb.svg)

*Figure 1. The index works like the index of a book: for each term, the places where it occurs.*

```sql
BEGIN;
CREATE TEMP TABLE products AS
SELECT n AS product_id,
       jsonb_build_object('colour', (ARRAY['red', 'blue', 'green'])[1 + n % 3], 'sku', 'SKU' || n) AS attributes
FROM generate_series(1, 20000) AS n;
CREATE INDEX products_attributes_idx ON products USING gin (attributes jsonb_path_ops);
ANALYZE products;

EXPLAIN (COSTS OFF) SELECT product_id FROM products WHERE attributes @> '{"sku": "SKU777"}';
EXPLAIN (COSTS OFF) SELECT product_id FROM products WHERE attributes ->> 'sku' = 'SKU777';
ROLLBACK;
```

```text
BEGIN
SELECT 20000
CREATE INDEX
ANALYZE
                           QUERY PLAN
----------------------------------------------------------------
 Bitmap Heap Scan on products
   Recheck Cond: (attributes @> '{"sku": "SKU777"}'::jsonb)
   ->  Bitmap Index Scan on products_attributes_idx
         Index Cond: (attributes @> '{"sku": "SKU777"}'::jsonb)
(4 rows)

                        QUERY PLAN
-----------------------------------------------------------
 Seq Scan on products
   Filter: ((attributes ->> 'sku'::text) = 'SKU777'::text)
(2 rows)

ROLLBACK
```

The second query asks for the same thing, but does **not** use the index. This is the most common mistake with JSON. A GIN index helps only for certain operators:

| | `jsonb_ops` (default) | `jsonb_path_ops` |
|---|---|---|
| `@>`, `@?`, `@@` | Yes | Yes |
| `?`, `?\|`, `?&` | Yes | No |
| `->>` with `=`, `<`, `>` | No | No |
| Stores | Keys and values separately | A hash of path and value together |
| Size in the test | 46 MB | 34 MB |

If you search only with `@>`, choose `jsonb_path_ops`. It is smaller, and usually more precise.

### B-tree: for one particular key

If it is always the same key, an index on the expression is best:

```sql
BEGIN;
CREATE TEMP TABLE products AS
SELECT n AS product_id, jsonb_build_object('sku', 'SKU' || n, 'weight', n % 5000) AS attributes
FROM generate_series(1, 20000) AS n;
CREATE INDEX products_sku_idx ON products ((attributes ->> 'sku'));
CREATE INDEX products_weight_idx ON products (((attributes ->> 'weight')::int));
ANALYZE products;

EXPLAIN (COSTS OFF) SELECT product_id FROM products WHERE attributes ->> 'sku' = 'SKU777';
EXPLAIN (COSTS OFF) SELECT product_id FROM products WHERE (attributes ->> 'weight')::int < 3;
ROLLBACK;
```

```text
BEGIN
SELECT 20000
CREATE INDEX
CREATE INDEX
ANALYZE
                          QUERY PLAN
---------------------------------------------------------------
 Index Scan using products_sku_idx on products
   Index Cond: ((attributes ->> 'sku'::text) = 'SKU777'::text)
(2 rows)

                              QUERY PLAN
----------------------------------------------------------------------
 Bitmap Heap Scan on products
   Recheck Cond: (((attributes ->> 'weight'::text))::integer < 3)
   ->  Bitmap Index Scan on products_weight_idx
         Index Cond: (((attributes ->> 'weight'::text))::integer < 3)
(4 rows)

ROLLBACK
```

It also supports ranges and sorting, which GIN cannot do. The query must use **exactly** the same expression as the index, including the cast. A unique index on an expression makes a key unique.

### Measured

I looked for one product by its `sku` among 500,000 (table size 87 MB):

| Search | Index | Time | Size of the index | Time to create |
|---|---|---|---|---|
| `@>` | None | 58 ms | | |
| `->>` with `=` | None | 38 ms | | |
| `@>` | GIN `jsonb_ops` | 0.1 ms | 46 MB | 3.0 s |
| `->>` with `=` | The same GIN index, not used | 37 ms | | |
| `->>` with `=` | B-tree on the expression | 0.1 ms | 15 MB | 1.1 s |

Both indexes are equally fast. The GIN index covers *all* keys, but at more than half the size of the table, and makes each insertion and change more expensive. Module 19 covers both types in detail: [B-tree](../19-indexes/01-b-tree-structure.md) and [GIN](../19-indexes/05-gin-indexes.md).

```mermaid
flowchart TD
    A["Search in jsonb"] --> B{"Always the same<br/>few keys?"}
    B -->|yes| C{"Is it used<br/>all over the place?"}
    C -->|yes| D["Make it a column"]
    C -->|no| E["B-tree on the expression"]
    B -->|no| F{"Is @> or @?<br/>enough?"}
    F -->|yes| G["GIN with jsonb_path_ops"]
    F -->|no| H["GIN with jsonb_ops"]
```

## Wrong estimates

PostgreSQL plans on the basis of statistics on columns. It has none for individual keys. In the test, each brand occurred in exactly 250 rows:

| Condition | Estimated rows | Actual |
|---|---|---|
| `brand = 'brand7'` (column) | 249 | 250 |
| `attributes ->> 'brand' = 'brand7'` | 2,500 | 250 |
| `attributes @> '{"brand": "brand7"}'` | 50 | 250 |

For `->>` with `=`, PostgreSQL always assumes 0.5% of the rows. For `@>`, it tries out the condition on a small sample of documents in the statistics. If none of them matches, as here, it assumes 0.01%. For a simple search, a wrong estimate does no harm. In a query with several joins, it can lead to a very slow plan ([Module 20](../20-query-planner/05-statistics-and-row-estimates.md#cause-2-expressions)). An index on the expression helps, as `ANALYZE` then collects statistics on it. So does `CREATE STATISTICS` on the expression, without an index.

## Large documents

If a row is larger than about 2 kB, its large values are compressed and, if necessary, stored outside the row ([TOAST, Module 18](../18-storage-internals/05-toast-and-large-values.md)). The consequences:

- Reading a single key from a document of 1 MB means loading and unpacking the whole megabyte.
- `SELECT *` transfers it even if you do not need it.
- Changing one value writes the whole document again, including to the write-ahead log.
- Two processes that change different keys of the same document must wait for each other, since they change the same row.

Keep documents small, a few kilobytes. Split off parts that change often. Lists that grow without limit, such as "all events of this user", belong in a table.

## The entity-attribute-value table

Before JSON, flexible attributes were often stored in a table with the columns `product_id`, `attribute` and `value`. This is called EAV. Each property needs a join of its own, all values are text, and one product consists of 20 rows. `jsonb` is almost always better. The exception: if attributes are managed by users and have properties of their own, such as unit and translation, separate tables may be right.

## Differences in other databases

- **MySQL** indexes JSON through generated columns, and arrays with multi-valued indexes.
- **SQL Server** traditionally uses computed columns with an index.
- **MongoDB** stores only documents, and has indexes on fields in them. The same questions arise there: embed or refer, and how large a document may become.

## Common mistakes

- **Putting everything into one column `data`**, including name, price and date.
- **A GIN index, but queries with `->>`.**
- **Ids of other tables in documents**, without a foreign key.
- **Lists that grow for ever.**
- **No check at all** of the content.
- **`jsonb` to avoid a migration.** The migration comes later, and is then more difficult.

## Interview questions

<details>
<summary><strong>1. When would you use <code>jsonb</code>, and when normal columns?</strong></summary>

Columns for everything that every row has, that is filtered, joined or checked. `jsonb` for optional properties that differ from row to row, for original data from outside, and for structures that are always read as a whole. Often a mixture of both. Keys that turn out to be important are turned into columns.

</details>

<details>
<summary><strong>2. A query with <code>attributes ->> 'sku' = 'X'</code> is slow despite a GIN index. Why?</strong></summary>

GIN supports operators such as `@>` and `?`, but not `->>` with a comparison. Either rewrite the condition as `attributes @> '{"sku": "X"}'`, or create a B-tree index on the expression `(attributes ->> 'sku')`.

</details>

<details>
<summary><strong>3. What is the difference between <code>jsonb_ops</code> and <code>jsonb_path_ops</code>?</strong></summary>

`jsonb_ops` indexes keys and values individually, and also supports the search for keys with `?`. `jsonb_path_ops` indexes a hash of path and value, is smaller and usually faster for `@>`, but cannot search for keys alone.

</details>

<details>
<summary><strong>4. What are the disadvantages of large JSON documents in a relational database?</strong></summary>

Each access unpacks the whole document, each change writes it completely, and changes to different parts block each other. There are no foreign keys, few checks and only rough estimates for the planner. Key names are stored repeatedly.

</details>

## Exercises

**1.** A colleague wants to store orders as documents: `{"customer_id": 7, "date": "...", "items": [...]}` in a single column. Which arguments do you give against it, and what could remain JSON?

<details>
<summary>Show answer</summary>

`customer_id` would have no foreign key, the prices no type, and "how often was book 3 sold?" would have to expand all orders. Customer, date, status and items belong in columns and tables. JSON may be suitable for the original message of the payment service, or for optional gift wishes.

</details>

**2.** Create a table with documents in which the key `email` must be present and unique, regardless of upper and lower case.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE TEMP TABLE contacts (
    contact_id int PRIMARY KEY,
    doc jsonb NOT NULL CONSTRAINT email_required CHECK (jsonb_typeof(doc -> 'email') IS NOT DISTINCT FROM 'string')
);
CREATE UNIQUE INDEX contacts_email_key ON contacts (lower(doc ->> 'email'));
INSERT INTO contacts VALUES (1, '{"email": "asha@example.com"}');
SAVEPOINT s;
INSERT INTO contacts VALUES (2, '{"email": "Asha@example.com"}');
ROLLBACK TO s;
INSERT INTO contacts VALUES (3, '{"name": "Ben"}');
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE INDEX
INSERT 0 1
SAVEPOINT
ERROR:  duplicate key value violates unique constraint "contacts_email_key"
DETAIL:  Key (lower(doc ->> 'email'::text))=(asha@example.com) already exists.
ROLLBACK
ERROR:  new row for relation "contacts" violates check constraint "email_required"
DETAIL:  Failing row contains (3, {"name": "Ben"}).
ROLLBACK
```

`IS NOT DISTINCT FROM` is important. If the key is missing, `jsonb_typeof` returns `NULL`, and a `CHECK` that results in `NULL` is considered to be satisfied. A column `email` would be simpler, and better.

</details>

**3.** Which index suits which query? (a) `doc @> '{"type": "click"}'`, (b) `(doc ->> 'amount')::numeric > 100`, (c) `doc ? 'error'`, (d) `doc ->> 'country' = 'IN' ORDER BY doc ->> 'city'`

<details>
<summary>Show answer</summary>

- (a) GIN with `jsonb_path_ops`. If nearly all events are clicks, no index helps.
- (b) B-tree on `((doc ->> 'amount')::numeric)`.
- (c) GIN with `jsonb_ops`, or a partial index `WHERE doc ? 'error'` if errors are rare.
- (d) B-tree on both expressions: `((doc ->> 'country'), (doc ->> 'city'))`. At this point, you should think about columns.

</details>

## Summary

- Common, important and checked properties are columns. Rare and variable ones can go into `jsonb`.
- Protect documents with `CHECK`, and make important keys visible as generated columns.
- GIN supports `@>`, but not `->>`. For individual keys, use a B-tree on the expression.
- The planner knows little about the content of documents.
- Keep documents small. They are always read and written as a whole.

---

Previous: [JSON Path and JSON_TABLE](02-json-path-and-json-table.md) | [Module 17 contents](README.md) | Next: [Full-Text Search](04-full-text-search.md)
