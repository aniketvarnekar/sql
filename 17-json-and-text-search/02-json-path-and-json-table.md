# JSON Path and JSON_TABLE

Previous: [Querying JSONB](01-querying-jsonb.md) | [Module 17 contents](README.md) | Next: [Modelling and Indexing JSONB](03-modelling-and-indexing-jsonb.md)

"Which orders contain an item that costs more than 30?" With arrows alone, you have to expand the array, filter it and combine the result again. **JSON path** is a small language for such questions *inside* a document. And with `JSON_TABLE`, a nested document becomes an ordinary table in one step. Both are part of the SQL standard.

**You will learn to:**

- read and write JSON path expressions with filters
- use the standard functions `JSON_EXISTS`, `JSON_VALUE` and `JSON_QUERY`
- turn nested documents into rows and columns with `JSON_TABLE`
- import data from an interface safely

## The path language

A path describes the way from the root of the document, `$`, to the values:

| Path | Meaning |
|---|---|
| `$.status` | The key `status` |
| `$.items[0]` | First element of the array |
| `$.items[*].price` | The prices of all elements |
| `$.items[last]` | Last element |
| `$.items[*] ? (@.price > 30)` | Only elements that meet the condition. `@` is the current element |
| `strict $.**.price` | All prices, at any depth. Without `strict` ([see below](#lax-and-strict)), prices inside arrays are returned twice |
| `$.items.size()` | Number of elements |

```sql
CREATE TEMP TABLE incoming (id int, doc jsonb);
INSERT INTO incoming VALUES
    (1, '{"status": "paid", "items": [{"sku": "B2", "price": 34.5, "qty": 1}, {"sku": "B9", "price": 38, "qty": 2}]}'),
    (2, '{"status": "open", "items": [{"sku": "B1", "price": 12.99, "qty": 1}]}');

SELECT id, jsonb_path_query(doc, '$.items[*] ? (@.price > 30).sku') AS expensive FROM incoming;
SELECT id, jsonb_path_query_array(doc, '$.items[*].price') AS prices FROM incoming;
SELECT id, jsonb_path_query_first(doc, '$.items[*] ? (@.qty >= 2)') AS first_match FROM incoming;
SELECT id FROM incoming WHERE doc @? '$.items[*] ? (@.price > 30 && @.qty > 1)';
SELECT id FROM incoming WHERE doc @@ '$.status == "paid"';
```

```text
CREATE TABLE
INSERT 0 2
 id | expensive
----+-----------
  1 | "B2"
  1 | "B9"
(2 rows)

 id |   prices
----+------------
  1 | [34.5, 38]
  2 | [12.99]
(2 rows)

 id |             first_match
----+--------------------------------------
  1 | {"qty": 2, "sku": "B9", "price": 38}
  2 |
(2 rows)

 id
----
  1
(1 row)

 id
----
  1
(1 row)
```

| Function or operator | Returns |
|---|---|
| `jsonb_path_query` | One row per match |
| `jsonb_path_query_array` | All matches as an array |
| `jsonb_path_query_first` | The first match, or `NULL` |
| `jsonb_path_exists`, operator `@?` | Whether there is any match |
| `jsonb_path_match`, operator `@@` | The result of a condition |

Order 2 is missing in the first result, because `jsonb_path_query` returns no row if nothing matches. The two operators can use a [GIN index](03-modelling-and-indexing-jsonb.md#indexes), but the functions cannot.

Inside a path, equality is written `==`, and conditions are combined with `&&` (and), `||` (or) and `!` (not). Texts are in double quotes. `like_regex` and `starts with` search in texts.

### Passing values

Never insert values into the path as text. Pass them as variables:

```sql
SELECT jsonb_path_query(
           '{"items": [{"sku": "B2", "price": 34.5}, {"sku": "B1", "price": 12.99}]}',
           '$.items[*] ? (@.price < $limit).sku',
           '{"limit": 20}'
       ) AS cheap;
```

```text
 cheap
-------
 "B1"
(1 row)
```

### Lax and strict

By default, a path is tolerant (*lax*). Missing keys give an empty result, and a single value is treated as an array with one element where necessary. With `strict`, both are errors:

```sql
SELECT jsonb_path_query_array('{"tags": "new"}', '$.tags[*]') AS lax;
SELECT jsonb_path_query_array('{"tags": "new"}', 'strict $.tags[*]') AS strict;
```

```text
   lax
---------
 ["new"]
(1 row)

ERROR:  jsonpath wildcard array accessor can only be applied to an array
```

Lax is practical for data that is not quite uniform. Use strict if a deviation should be noticed.

## The standard functions

Since version 17, PostgreSQL has the functions of the SQL standard. They are more readable than arrows as soon as types and error handling are involved:

| Function | Returns |
|---|---|
| `JSON_EXISTS(doc, path)` | `true` or `false` |
| `JSON_VALUE(doc, path RETURNING type)` | A single value with an SQL type |
| `JSON_QUERY(doc, path)` | Part of the document as `jsonb` |

```sql
\pset null '(null)'
WITH d (doc) AS (VALUES ('{"total": "42.50", "paid_at": "2025-07-01", "note": null, "items": [1, 2]}'::jsonb))
SELECT JSON_VALUE(doc, '$.total' RETURNING numeric) + 1 AS total,
       JSON_VALUE(doc, '$.paid_at' RETURNING date) AS paid_at,
       JSON_VALUE(doc, '$.currency' DEFAULT 'EUR' ON EMPTY) AS currency,
       JSON_VALUE(doc, '$.paid_at' RETURNING int DEFAULT -1 ON ERROR) AS not_a_number,
       JSON_QUERY(doc, '$.items') AS items,
       JSON_EXISTS(doc, '$.discount') AS has_discount
FROM d;
```

```text
Null display is "(null)".
 total |  paid_at   | currency | not_a_number | items  | has_discount
-------+------------+----------+--------------+--------+--------------
 43.50 | 2025-07-01 | EUR      |           -1 | [1, 2] | f
(1 row)
```

`ON EMPTY` applies if the path finds nothing, and `ON ERROR` if the value cannot be converted. The default for both is `NULL`.

> [!WARNING]
> `NULL ON ERROR` hides mistakes. If you write `JSON_VALUE(doc, '$.items')`, although `items` is an array, you receive `NULL` and no message. During an import, use `ERROR ON ERROR`, or check for `NULL` afterwards as in the [example below](#importing-data-from-an-interface), so that bad data is noticed.

```sql
\pset null '(null)'
SELECT JSON_VALUE('{"items": [1, 2]}', '$.items') AS silent;
SELECT JSON_VALUE('{"items": [1, 2]}', '$.items' ERROR ON ERROR) AS loud;
```

```text
Null display is "(null)".
 silent
--------
 (null)
(1 row)

ERROR:  JSON path expression in JSON_VALUE must return single scalar item
```

## JSON_TABLE

`JSON_TABLE` describes how a document becomes a table, with one path for the rows and one for each column:

```sql
SELECT t.*
FROM JSON_TABLE(
    '{"order": "W-17", "customer": {"email": "ivy@example.com"},
      "items": [{"sku": "B2", "price": 34.5, "qty": 1}, {"sku": "B9", "price": 38, "qty": 2}, {"sku": "GIFT"}]}'::jsonb,
    '$.items[*]'
    COLUMNS (
        line     FOR ORDINALITY,
        sku      text          PATH '$.sku',
        quantity int           PATH '$.qty' DEFAULT 1 ON EMPTY,
        price    numeric(8, 2) PATH '$.price' DEFAULT 0 ON EMPTY,
        is_book  boolean       EXISTS PATH '$.price'
    )
) AS t;
```

```text
 line | sku  | quantity | price | is_book
------+------+----------+-------+---------
    1 | B2   |        1 | 34.50 | t
    2 | B9   |        2 | 38.00 | t
    3 | GIFT |        1 |  0.00 | f
(3 rows)
```

`FOR ORDINALITY` numbers the rows. If you leave out `PATH`, the column name is taken as the key.

With `NESTED PATH`, you can combine several levels. Values of the outer level are repeated for each inner row, as in a join:

```sql
SELECT t.*
FROM JSON_TABLE(
    '[{"order": "W-17", "email": "ivy@example.com", "items": [{"sku": "B2", "qty": 1}, {"sku": "B9", "qty": 2}]},
      {"order": "W-18", "email": "omar@example.com", "items": []}]'::jsonb,
    '$[*]'
    COLUMNS (
        order_no text PATH '$.order',
        email    text,
        NESTED PATH '$.items[*]' COLUMNS (
            sku      text,
            quantity int PATH '$.qty'
        )
    )
) AS t;
```

```text
 order_no |      email       | sku | quantity
----------+------------------+-----+----------
 W-17     | ivy@example.com  | B2  |        1
 W-17     | ivy@example.com  | B9  |        2
 W-18     | omar@example.com |     |
(3 rows)
```

The order without items is kept, as in a left join.

If the documents are in a table, `JSON_TABLE` stands in `FROM` after it, and can access its columns: `FROM incoming, JSON_TABLE(incoming.doc, '$.items[*]' COLUMNS (...)) AS t`.

### Before version 17

`jsonb_to_recordset` does something similar for a flat array of objects. The columns then have the same names as the keys:

```sql
SELECT sku, qty, price * qty AS total
FROM jsonb_to_recordset('[{"sku": "B2", "price": 34.5, "qty": 1}, {"sku": "B9", "price": 38, "qty": 2}]')
    AS t (sku text, price numeric, qty int);
```

```text
 sku | qty | total
-----+-----+-------
 B2  |   1 |  34.5
 B9  |   2 |    76
(2 rows)
```

This is also a good way to pass many rows to a query as **one** parameter.

## Importing data from an interface

External data should first be stored unchanged, and then transferred to proper tables:

```mermaid
flowchart LR
    A["Webhook or file"] --> B["Raw table:<br/>doc jsonb, received_at"]
    B --> C["JSON_TABLE:<br/>types and columns"]
    C --> D{"Valid?"}
    D -->|yes| E["Tables with constraints"]
    D -->|no| F["Mark as faulty,<br/>with the reason"]
    F -.->|"correct and repeat"| C
```

```sql
BEGIN;
CREATE TEMP TABLE raw_orders (raw_id int GENERATED ALWAYS AS IDENTITY, doc jsonb NOT NULL);
CREATE TEMP TABLE imported_items (order_no text, sku text, quantity int NOT NULL CHECK (quantity > 0), PRIMARY KEY (order_no, sku));
INSERT INTO raw_orders (doc) VALUES
    ('{"order": "W-17", "items": [{"sku": "B2", "qty": 1}, {"sku": "B9", "qty": 2}]}'),
    ('{"order": "W-18", "items": [{"sku": "B1", "qty": "three"}]}');

INSERT INTO imported_items (order_no, sku, quantity)
SELECT t.order_no, t.sku, t.quantity
FROM raw_orders AS r
CROSS JOIN JSON_TABLE(r.doc, '$' COLUMNS (
    order_no text PATH '$.order',
    NESTED PATH '$.items[*]' COLUMNS (sku text, quantity int PATH '$.qty')
)) AS t
WHERE t.quantity IS NOT NULL
ON CONFLICT DO NOTHING;

SELECT * FROM imported_items ORDER BY sku;

SELECT r.raw_id, r.doc ->> 'order' AS order_no
FROM raw_orders AS r
WHERE EXISTS (
    SELECT 1 FROM JSON_TABLE(r.doc, '$.items[*]' COLUMNS (quantity int PATH '$.qty')) AS t
    WHERE t.quantity IS NULL
);
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
INSERT 0 2
INSERT 0 2
 order_no | sku | quantity
----------+-----+----------
 W-17     | B2  |        1
 W-17     | B9  |        2
(2 rows)

 raw_id | order_no
--------+----------
      2 | W-18
(1 row)

ROLLBACK
```

The advantage of the raw table: if you discover a mistake in the transfer, or need another field later, you still have the original. And if the service sends the same message twice, `ON CONFLICT` takes care of it.

To check whether a text is valid JSON before converting it, use `IS JSON`:

```sql
SELECT input, input IS JSON AS valid, input IS JSON OBJECT AS is_object
FROM (VALUES ('{"a": 1}'), ('[1, 2]'), ('{a: 1}')) AS v (input);
```

```text
  input   | valid | is_object
----------+-------+-----------
 {"a": 1} | t     | t
 [1, 2]   | t     | f
 {a: 1}   | f     | f
(3 rows)
```

## Which tool for what?

| Task | Tool |
|---|---|
| Read a known key | `->>` or `JSON_VALUE` |
| Search documents for a value, with an index | `@>` |
| Condition with greater, less or a pattern inside arrays | `@?` with a path |
| Array of objects as rows | `JSON_TABLE` |
| Change a document | `\|\|`, `jsonb_set`. Paths can only read |

## Differences in other databases

`JSON_TABLE`, `JSON_VALUE` and `JSON_QUERY` are part of the SQL standard, and also exist in **Oracle** and **MySQL** (`JSON_QUERY` is missing there). **SQL Server** has `JSON_VALUE` and `JSON_QUERY`, and `OPENJSON` in place of `JSON_TABLE`. The path language is the same in its basic features, but filters are not supported everywhere.

## Common mistakes

- **Writing `=` in place of `==`** in a path.
- **Building a path from user input** with `||`, in place of variables.
- **Expecting an error** when a path finds nothing.
- **Overlooking `NULL ON ERROR`** during an import.
- **Discarding the original document** after the import.

## Interview questions

<details>
<summary><strong>1. What does <code>JSON_TABLE</code> do?</strong></summary>

It converts a JSON document into rows and typed columns, directly in `FROM`. One path determines the rows, further paths the columns, and `NESTED PATH` resolves nested arrays. For missing or faulty values, a default or an error can be specified.

</details>

<details>
<summary><strong>2. What is the difference between <code>@></code> and <code>@?</code>?</strong></summary>

`@>` checks whether a document contains another one, that is, for equality of values. `@?` checks whether a JSON path finds something, and therefore also permits conditions such as greater, less and regular expressions. Both can use a GIN index, but for range conditions the index hardly helps.

</details>

<details>
<summary><strong>3. How would you import data from an external interface?</strong></summary>

Store the original document in a raw table with the time of receipt. Then convert it into typed rows with `JSON_TABLE`, write them to tables with constraints, and mark faulty documents. The import should be repeatable, for example with `ON CONFLICT`.

</details>

<details>
<summary><strong>4. What does the lax mode of a JSON path mean?</strong></summary>

Structural errors are tolerated: missing keys give no match, and single values and arrays are adapted to each other. In strict mode, this leads to an error. Lax is the default, and can hide mistakes in the data or the path.

</details>

## Exercises

**1.** From `{"readings": [{"t": "08:00", "c": 19.5}, {"t": "12:00", "c": 24.1}, {"t": "18:00", "c": 22.8}]}`, return all times at which it was warmer than 20 degrees, as an array.

<details>
<summary>Show answer</summary>

```sql
SELECT jsonb_path_query_array(
           '{"readings": [{"t": "08:00", "c": 19.5}, {"t": "12:00", "c": 24.1}, {"t": "18:00", "c": 22.8}]}',
           '$.readings[*] ? (@.c > 20).t'
       ) AS warm;
```

```text
        warm
--------------------
 ["12:00", "18:00"]
(1 row)
```

</details>

**2.** Calculate the average temperature from the same document with `JSON_TABLE`.

<details>
<summary>Show answer</summary>

```sql
SELECT round(avg(c), 1) AS average, max(t) FILTER (WHERE c = 24.1) AS warmest_at
FROM JSON_TABLE(
    '{"readings": [{"t": "08:00", "c": 19.5}, {"t": "12:00", "c": 24.1}, {"t": "18:00", "c": 22.8}]}'::jsonb,
    '$.readings[*]' COLUMNS (t time, c numeric)
) AS r;
```

```text
 average | warmest_at
---------+------------
    22.1 | 12:00:00
(1 row)
```

</details>

**3.** What do these return, and why? `JSON_VALUE('{"a": {"b": 1}}', '$.a')` and `JSON_QUERY('{"a": {"b": 1}}', '$.a')`

<details>
<summary>Show answer</summary>

```sql
\pset null '(null)'
SELECT JSON_VALUE('{"a": {"b": 1}}', '$.a') AS json_value, JSON_QUERY('{"a": {"b": 1}}', '$.a') AS json_query;
```

```text
Null display is "(null)".
 json_value | json_query
------------+------------
 (null)     | {"b": 1}
(1 row)
```

`JSON_VALUE` can only return a single value. An object is an error, and by default an error becomes `NULL`. `JSON_QUERY` returns objects and arrays.

</details>

## Summary

- JSON path describes values and conditions inside a document. `@` stands for the current element.
- `@?` searches with a path, and passes conditions on to the index where possible.
- `JSON_VALUE`, `JSON_QUERY` and `JSON_EXISTS` are the standard functions, with types and error handling.
- `JSON_TABLE` turns nested documents into rows and columns.
- Store external data in its original form, convert it, and do not hide errors.

---

Previous: [Querying JSONB](01-querying-jsonb.md) | [Module 17 contents](README.md) | Next: [Modelling and Indexing JSONB](03-modelling-and-indexing-jsonb.md)
