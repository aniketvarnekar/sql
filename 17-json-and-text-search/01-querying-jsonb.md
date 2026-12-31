# Querying JSONB

Previous: [Where to Put Business Logic](../16-functions-procedures-and-triggers/05-where-to-put-business-logic.md) | [Module 17 contents](README.md) | Next: [JSON Path and JSON_TABLE](02-json-path-and-json-table.md)

A payment service sends a message with 60 fields. A lamp has a wattage, a mug has a volume. Not all data fits into fixed columns. PostgreSQL can store JSON documents in a column, look inside them and change them, next to ordinary tables and in the same transaction. This chapter covers the tools for it. Whether you *should* use them for a particular case is the subject of [chapter 3](03-modelling-and-indexing-jsonb.md).

**You will learn to:**

- choose between `json` and `jsonb`
- read values from documents, and convert them to the right type
- search for documents by their content
- change parts of a document
- turn rows into JSON, and JSON into rows

## json and jsonb

| | `json` | `jsonb` |
|---|---|---|
| Stored as | The original text | A decomposed binary form |
| Order of keys, spaces, duplicate keys | Preserved | Lost. The last value of a duplicate key wins |
| Reading a value | Has to parse the text each time | Fast |
| Can be searched and indexed | Hardly | Yes |

```sql
SELECT '{"b": 1,   "a": 2, "b": 3}'::json AS json_type,
       '{"b": 1,   "a": 2, "b": 3}'::jsonb AS jsonb_type;
SELECT '{"a": 1,}'::jsonb;
```

```text
         json_type          |    jsonb_type
----------------------------+------------------
 {"b": 1,   "a": 2, "b": 3} | {"a": 2, "b": 3}
(1 row)

ERROR:  invalid input syntax for type json
LINE 1: SELECT '{"a": 1,}'::jsonb;
               ^
DETAIL:  Expected string, but found "}".
CONTEXT:  JSON data, line 1: {"a": 1,}
```

Use `jsonb`. The only reason for `json` is when you need the exact original text, for example to check a signature. Even then, `text` is often the more honest choice. Both types reject invalid JSON.

## Reading values

![One arrow returns JSON, two arrows return text.](images/json-access.svg)

*Figure 1. The operators for access to a document.*

```sql
WITH d (doc) AS (
    VALUES ('{"colour": "black", "watts": 7, "size": {"width": 38, "height": 42}, "tags": ["bag", "cotton"]}'::jsonb)
)
SELECT doc -> 'colour' AS as_json,
       doc ->> 'colour' AS as_text,
       doc -> 'size' ->> 'width' AS nested,
       doc #>> '{tags,1}' AS by_path,
       doc['tags'][0] AS subscript,
       (doc ->> 'watts')::int * 2 AS calculated
FROM d;
```

```text
 as_json | as_text | nested | by_path | subscript | calculated
---------+---------+--------+---------+-----------+------------
 "black" | black   | 38     | cotton  | "bag"     |         14
(1 row)
```

`->` returns `jsonb`, so that you can go further. `->>` returns `text`, for display, comparison and conversion. For calculations, convert it with a cast. The brackets around `doc ->> 'watts'` are necessary, because `::` binds more tightly.

> [!WARNING]
> Compare numbers as numbers. `doc ->> 'watts' > '10'` compares text, and in text, `'7'` is greater than `'10'`.

### Missing is not null

JSON has a `null` value of its own. A missing key and a JSON `null` are different things, but `->>` turns both into an SQL `NULL`. The operator `?` in this example asks whether a key exists (see [Searching](#searching)):

```sql
\pset null '(null)'
SELECT doc,
       doc -> 'colour' AS one_arrow,
       doc ->> 'colour' AS two_arrows,
       doc ? 'colour' AS key_exists,
       jsonb_typeof(doc -> 'colour') AS type
FROM (VALUES ('{"colour": "red"}'::jsonb), ('{"colour": null}'), ('{}')) AS v (doc);
```

```text
Null display is "(null)".
        doc        | one_arrow | two_arrows | key_exists |  type
-------------------+-----------+------------+------------+--------
 {"colour": "red"} | "red"     | red        | t          | string
 {"colour": null}  | null      | (null)     | t          | null
 {}                | (null)    | (null)     | f          | (null)
(3 rows)
```

A typing mistake in a key is therefore not an error. `doc ->> 'color'` simply returns `NULL`. This is the most common source of mistakes with JSON.

## Searching

| Operator | Question |
|---|---|
| `@>` | Does the document contain this one? |
| `<@` | Is it contained in the other? |
| `?` | Does this key exist (or this text in an array)? |
| `?\|` | Does at least one of these keys exist? |
| `?&` | Do all of these keys exist? |

```sql
CREATE TEMP TABLE products (product_id int, name text, attributes jsonb);
INSERT INTO products VALUES
    (1, 'Reading lamp', '{"colour": "black", "watts": 7, "tags": ["light", "desk"]}'),
    (2, 'Mug',          '{"colour": "blue", "volume_ml": 350, "tags": ["kitchen"]}'),
    (3, 'Tote bag',     '{"colour": "black", "size": {"width": 38, "height": 42}, "tags": ["bag"]}');

SELECT name FROM products WHERE attributes @> '{"colour": "black"}';
SELECT name FROM products WHERE attributes @> '{"tags": ["desk"], "watts": 7}';
SELECT name FROM products WHERE attributes @> '{"size": {"width": 38}}';
SELECT name FROM products WHERE attributes ? 'volume_ml';
SELECT name, attributes ->> 'watts' AS watts FROM products WHERE (attributes ->> 'watts')::int < 10;
```

```text
CREATE TABLE
INSERT 0 3
     name
--------------
 Reading lamp
 Tote bag
(2 rows)

     name
--------------
 Reading lamp
(1 row)

   name
----------
 Tote bag
(1 row)

 name
------
 Mug
(1 row)

     name     | watts
--------------+-------
 Reading lamp | 7
(1 row)
```

`@>` is the most important operator. It compares nested structures and arrays, distinguishes numbers from text, and can use an [index](03-modelling-and-indexing-jsonb.md#indexes). For arrays, the order does not matter. `?` checks only the top level.

## Expanding documents into rows

As soon as an array or the keys of a document become rows, you can use all of SQL:

```sql
CREATE TEMP TABLE products (product_id int, name text, attributes jsonb);
INSERT INTO products VALUES
    (1, 'Reading lamp', '{"colour": "black", "tags": ["light", "desk"]}'),
    (2, 'Mug',          '{"colour": "blue", "tags": ["kitchen", "desk"]}'),
    (3, 'Gift card',    '{"value": 20}');

SELECT p.name, t.tag
FROM products AS p
CROSS JOIN LATERAL jsonb_array_elements_text(p.attributes -> 'tags') AS t (tag)
ORDER BY p.product_id, t.tag;

SELECT a.key, count(*) AS products
FROM products AS p
CROSS JOIN LATERAL jsonb_each(p.attributes) AS a
GROUP BY a.key
ORDER BY products DESC, a.key;
```

```text
CREATE TABLE
INSERT 0 3
     name     |   tag
--------------+---------
 Reading lamp | desk
 Reading lamp | light
 Mug          | desk
 Mug          | kitchen
(4 rows)

  key   | products
--------+----------
 colour |        2
 tags   |        2
 value  |        1
(3 rows)
```

| Function | Returns |
|---|---|
| `jsonb_array_elements`, `..._text` | One row per element of an array |
| `jsonb_each`, `..._text` | One row per key, with key and value |
| `jsonb_object_keys` | Only the keys |
| `jsonb_array_length` | The number of elements |
| `jsonb_to_recordset` | One row per object in an array, with typed columns |

The gift card is missing in the first result, because it has no tags. If you want to keep it, use `LEFT JOIN LATERAL ... ON true`, as with every [lateral join](../07-joins/06-lateral-joins.md).

The second query is useful for data that you do not know. It shows which keys occur at all, and how often. This is how typing mistakes such as `color` next to `colour` come to light.

## Creating JSON from rows

An interface often needs a nested document. The database can build it in a single query:

```sql
SELECT jsonb_pretty(jsonb_build_object(
           'order', o.order_id,
           'status', o.status,
           'items', jsonb_agg(
               jsonb_build_object('title', b.title, 'quantity', oi.quantity, 'price', oi.unit_price)
               ORDER BY b.title
           )
       )) AS document
FROM orders AS o
JOIN order_items AS oi ON oi.order_id = o.order_id
JOIN books AS b ON b.book_id = oi.book_id
WHERE o.order_id = 6
GROUP BY o.order_id;
```

```text
                      document
-----------------------------------------------------
 {                                                  +
     "items": [                                     +
         {                                          +
             "price": 9.99,                         +
             "title": "Collected Folk Tales",       +
             "quantity": 2                          +
         },                                         +
         {                                          +
             "price": 38.00,                        +
             "title": "Data Structures Illustrated",+
             "quantity": 1                          +
         },                                         +
         {                                          +
             "price": 34.50,                        +
             "title": "Queries in Practice",        +
             "quantity": 1                          +
         }                                          +
     ],                                             +
     "order": 6,                                    +
     "status": "delivered"                          +
 }
(1 row)
```

`jsonb_build_object` takes pairs of key and value, and `jsonb_agg` collects rows into an array. `to_jsonb(row)` converts a complete row. The standard names `JSON_OBJECT`, `JSON_ARRAY` and `JSON_ARRAYAGG` exist as well.

This saves the application from [multiplied rows](../07-joins/07-join-pitfalls-and-row-multiplication.md) and from many single queries. If there may be no items, `jsonb_agg` returns `NULL`. Use `coalesce(jsonb_agg(...), '[]')`.

## Changing documents

| Goal | Expression |
|---|---|
| Add or replace keys at the top level | `doc \|\| '{"colour": "red"}'` |
| Change a value in depth | `jsonb_set(doc, '{size,width}', '40')` or `doc['size']['width'] = '40'` |
| Remove a key | `doc - 'colour'` |
| Remove in depth | `doc #- '{size,width}'` |
| Remove all keys with `null` | `jsonb_strip_nulls(doc)` |

```sql
CREATE TEMP TABLE products (product_id int, attributes jsonb);
INSERT INTO products VALUES (3, '{"colour": "black", "size": {"width": 38, "height": 42}}');

UPDATE products
SET attributes = attributes || '{"colour": "green", "washable": true}'
WHERE product_id = 3
RETURNING attributes;

UPDATE products
SET attributes['size']['width'] = '40'
WHERE product_id = 3
RETURNING attributes;

UPDATE products
SET attributes = (attributes - 'washable') #- '{size,height}'
WHERE product_id = 3
RETURNING attributes;

SELECT attributes || '{"size": {"depth": 10}}' AS replaced_not_merged FROM products;
```

```text
CREATE TABLE
INSERT 0 1
                                 attributes
----------------------------------------------------------------------------
 {"size": {"width": 38, "height": 42}, "colour": "green", "washable": true}
(1 row)

UPDATE 1
                                 attributes
----------------------------------------------------------------------------
 {"size": {"width": 40, "height": 42}, "colour": "green", "washable": true}
(1 row)

UPDATE 1
                 attributes
--------------------------------------------
 {"size": {"width": 40}, "colour": "green"}
(1 row)

UPDATE 1
            replaced_not_merged
--------------------------------------------
 {"size": {"depth": 10}, "colour": "green"}
(1 row)
```

The last result shows a trap. `||` merges only the top level. The whole object `size` was replaced, and the width is gone.

> [!WARNING]
> `jsonb_set(doc, path, NULL)` returns `NULL`, and with an `UPDATE` the **entire document** is lost. This happens easily when the new value comes from a query that finds nothing. Use `jsonb_set_lax`, or `coalesce(..., 'null'::jsonb)`.

```sql
\pset null '(null)'
SELECT jsonb_set('{"a": 1, "b": 2}', '{a}', NULL) AS everything_gone,
       jsonb_set_lax('{"a": 1, "b": 2}', '{a}', NULL) AS json_null,
       jsonb_set('{"a": 1}', '{x,y}', '5') AS path_missing;
```

```text
Null display is "(null)".
 everything_gone |      json_null      | path_missing
-----------------+---------------------+--------------
 (null)          | {"a": null, "b": 2} | {"a": 1}
(1 row)
```

The third column shows that `jsonb_set` does not create missing levels in between, and does not report this either. An assignment with brackets, `SET doc['x']['y'] = '5'`, does create them.

Whatever you change, PostgreSQL always writes the complete document again. Changing a counter inside a document of 100 kB is therefore expensive.

## Differences in other databases

- **MySQL** has a type `JSON` in binary form, and uses `->` and `->>` with paths such as `'$.colour'`.
- **SQL Server** traditionally stores JSON as text, with functions such as `JSON_VALUE` and `OPENJSON`. Newer versions have a type of their own.
- **SQLite** has JSON functions, and also understands `->` and `->>`.
- **Oracle** has a type `JSON`, and access with dots.

## Common mistakes

- **`json` in place of `jsonb`.**
- **Comparing `->` with text.** `doc -> 'colour' = 'black'` is an error. It would have to be `'"black"'`.
- **Comparing numbers as text.**
- **Not noticing misspelled keys.**
- **`||` for nested changes.**
- **`jsonb_set` with a possible `NULL`.**

## Interview questions

<details>
<summary><strong>1. What is the difference between <code>json</code> and <code>jsonb</code>?</strong></summary>

`json` stores the text unchanged, and has to parse it at each access. `jsonb` stores a binary structure without spaces, original key order or duplicates. It is faster to read, has more operators and can be indexed. `jsonb` is the default choice.

</details>

<details>
<summary><strong>2. What is the difference between <code>-></code> and <code>->></code>?</strong></summary>

`->` returns the value as `jsonb`, so that you can access deeper levels. `->>` returns it as text. For comparisons with numbers or dates, the text must be converted.

</details>

<details>
<summary><strong>3. How do you find all rows whose JSON array contains a certain value?</strong></summary>

With containment: `doc @> '{"tags": ["desk"]}'`, or `doc -> 'tags' ? 'desk'` for text elements. The first can use a GIN index on the whole column. Expanding with `jsonb_array_elements` also works, but reads all rows.

</details>

<details>
<summary><strong>4. How do you return an order with its items as a single JSON document?</strong></summary>

Join, group by order, and use `jsonb_build_object` with `jsonb_agg` for the items. For an empty list, add `coalesce(..., '[]')`. This needs one query and one round trip.

</details>

## Exercises

**1.** From the document `{"user": {"name": "Asha", "phones": ["111", "222"]}}`, return the name, the second phone number and the number of phone numbers.

<details>
<summary>Show answer</summary>

```sql
WITH d (doc) AS (VALUES ('{"user": {"name": "Asha", "phones": ["111", "222"]}}'::jsonb))
SELECT doc -> 'user' ->> 'name' AS name,
       doc #>> '{user,phones,1}' AS second_phone,
       jsonb_array_length(doc #> '{user,phones}') AS phones
FROM d;
```

```text
 name | second_phone | phones
------+--------------+--------
 Asha | 222          |      2
(1 row)
```

</details>

**2.** Create a JSON array of all customers from London, with the keys `id` and `name`.

<details>
<summary>Show answer</summary>

```sql
SELECT jsonb_agg(jsonb_build_object('id', customer_id, 'name', first_name || ' ' || last_name) ORDER BY customer_id) AS customers
FROM customers
WHERE city = 'London';
```

```text
                              customers
----------------------------------------------------------------------
 [{"id": 2, "name": "Ben Carter"}, {"id": 7, "name": "Grace Miller"}]
(1 row)
```

</details>

**3.** A table contains `{"prices": {"eu": 10, "us": 12}}`. Add a price for `uk` without losing the others.

<details>
<summary>Show answer</summary>

```sql
SELECT jsonb_set('{"prices": {"eu": 10, "us": 12}}'::jsonb, '{prices,uk}', '9') AS with_jsonb_set,
       '{"prices": {"eu": 10, "us": 12}}'::jsonb || '{"prices": {"uk": 9}}' AS wrong;
```

```text
              with_jsonb_set               |         wrong
-------------------------------------------+-----------------------
 {"prices": {"eu": 10, "uk": 9, "us": 12}} | {"prices": {"uk": 9}}
(1 row)
```

`||` replaces the whole object `prices`. `jsonb_set` adds only the missing key.

</details>

## Summary

- Use `jsonb`. It is fast to read, and can be searched and indexed.
- `->` returns JSON and `->>` text. Convert before you calculate or compare.
- `@>` searches by content, and is the operator for which indexes are made.
- `jsonb_array_elements` and `jsonb_each` create rows, and `jsonb_agg` and `jsonb_build_object` create documents.
- `||` merges only the top level, and `jsonb_set` with `NULL` deletes the document.

---

Previous: [Where to Put Business Logic](../16-functions-procedures-and-triggers/05-where-to-put-business-logic.md) | [Module 17 contents](README.md) | Next: [JSON Path and JSON_TABLE](02-json-path-and-json-table.md)
