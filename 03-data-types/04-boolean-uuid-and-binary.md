# Boolean, UUID and Binary

Previous: [Dates, Times and Time Zones](03-dates-times-and-time-zones.md) | [Module 3 contents](README.md) | Next: [Enums and Domains](05-enums-and-domains.md)

This chapter covers three smaller types that each involve a design decision: whether a yes-or-no column is really what you need, how to generate identifiers without a central counter, and whether files belong in a database.

**You will learn to:**

- use booleans cleanly, and spot when a boolean hides something richer
- choose between integer keys, random UUIDs and time-ordered UUIDs
- store binary data, and decide when not to

## Boolean

A `boolean` is `true`, `false` or `NULL`. `psql` shows the values as `t` and `f`. Several spellings are accepted as input, including `'yes'`, `'on'` and `'1'`, but use the keywords `true` and `false` in your own SQL.

Any condition is a boolean expression, so you can select one directly:

```sql
SELECT title, stock, stock > 0 AS in_stock
FROM books
WHERE book_id IN (4, 5, 6)
ORDER BY book_id;
```

```text
          title          | stock | in_stock
-------------------------+-------+----------
 Designing Small Systems |    18 | t
 The Last Cartographer   |     0 | f
 Bread and Salt          |    30 | t
(3 rows)
```

A boolean needs no comparison. Write `WHERE is_active` and `WHERE NOT is_active` instead of `WHERE is_active = true`.

Two aggregate functions answer "any?" and "all?" questions:

```sql
SELECT order_id,
       bool_or(status = 'failed') AS any_failed,
       bool_and(status = 'paid') AS all_paid
FROM payments
WHERE order_id IN (6, 9, 13)
GROUP BY order_id
ORDER BY order_id;
```

```text
 order_id | any_failed | all_paid
----------+------------+----------
        6 | t          | f
        9 | f          | t
       13 | t          | f
(3 rows)
```

### Is it really a yes-or-no question?

Booleans are often added in a hurry and regretted later. Two patterns deserve a second look.

**A flag that hides a time.** `is_deleted` tells you *that* something was deleted. `deleted_at timestamptz` tells you *when* as well, and `deleted_at IS NULL` gives you the flag for free. The same applies to `is_published`, `is_verified` and `is_paid`.

**Several flags that describe one state.** Three booleans allow eight combinations:

| `is_paid` | `is_shipped` | `is_cancelled` | Meaning |
|---|---|---|---|
| true | true | false | Shipped |
| false | true | true | Shipped, unpaid and cancelled? |

Most combinations make no sense, yet the table accepts them all. One `status` column, as `orders` has, allows only valid states.

A boolean is right when the question truly has two answers and always will, such as `accepts_marketing`. Declare it `NOT NULL` with a default. A nullable boolean has a third state that readers will not expect, as [Module 2](../02-relational-model/03-null-and-three-valued-logic.md) explains.

## UUID

A **UUID** (universally unique identifier) is a 128-bit number, usually written as 32 hexadecimal digits in five groups:

```text
3f2b8c1e-9d47-4a6b-8e21-5c7d9f0a1b23
              │    │
              │    └─ variant
              └─ version (4)
```

Its purpose is to let many machines generate identifiers *without coordinating*. A phone that is offline can create a record with its final identifier and upload it later. There are so many possible values that a collision between random ones is not a practical concern.

PostgreSQL has a `uuid` type and generates values itself:

```sql
SELECT uuid_extract_version(gen_random_uuid()) AS random_uuid,
       uuid_extract_version(uuidv7()) AS time_ordered_uuid;
```

```text
 random_uuid | time_ordered_uuid
-------------+-------------------
           4 |                 7
(1 row)
```

`gen_random_uuid()` creates version 4. `uuidv7()` creates version 7 and was added in PostgreSQL 18. On older versions, version 7 values can be generated in the application.

### Store them as uuid, not text

```sql
SELECT pg_column_size('3f2b8c1e-9d47-4a6b-8e21-5c7d9f0a1b23'::uuid) AS as_uuid,
       pg_column_size('3f2b8c1e-9d47-4a6b-8e21-5c7d9f0a1b23'::text) AS as_text;
```

```text
 as_uuid | as_text
---------+---------
      16 |      40
(1 row)
```

These are bytes. The `uuid` type is less than half the size, compares faster, and rejects malformed values. It also accepts any letter case and always displays lower case, so the same identifier cannot be stored in two forms.

### Version 4 or version 7?

Version 4 is entirely random. Version 7 begins with the time of creation, in milliseconds, and the rest is mostly random. That changes where new values go in an index, which is kept in sorted order:

![Version 4 values are inserted on pages throughout the index. Version 7 values are added at the end.](images/uuid-insertion.svg)

*Figure 1. Where new rows land in the index.*

With version 4, every insert touches an unpredictable page. Pages split and are left partly empty, and once the index no longer fits in memory, inserts begin waiting for the disk. Version 7 avoids this. The effect on size can be measured:

```sql
BEGIN;
CREATE TEMP TABLE v4 (id uuid PRIMARY KEY);
CREATE TEMP TABLE v7 (id uuid PRIMARY KEY);
INSERT INTO v4 SELECT gen_random_uuid() FROM generate_series(1, 100000);
INSERT INTO v7 SELECT uuidv7() FROM generate_series(1, 100000);
SELECT pg_relation_size('v4_pkey') > 1.25 * pg_relation_size('v7_pkey')
       AS v4_index_is_over_25_percent_larger;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
INSERT 0 100000
INSERT 0 100000
 v4_index_is_over_25_percent_larger
------------------------------------
 t
(1 row)

ROLLBACK
```

In repeated runs of this test, the version 4 index was 35 to 40 percent larger.

### Choosing a key type

| | `bigint` identity | UUID v4 | UUID v7 |
|---|---|---|---|
| **Size** | 8 bytes | 16 bytes | 16 bytes |
| **Generated by** | The database | Anyone | Anyone |
| **Insert pattern** | In order | Random | In order |
| **Can be guessed** | Yes, the next is +1 | No | Hard, but shows the creation time |
| **Easy to read and type** | Yes | No | No |

- Choose **`bigint`** by default. It is the smallest and the easiest to work with.
- Choose **UUID v7** when several systems create records, or when clients need the identifier before saving.
- Choose **UUID v4** when the creation time must not be revealed.

A common arrangement is a `bigint` primary key for joins, plus a UUID column with a `UNIQUE` constraint for use in URLs. That hides how many customers or orders you have.

> [!WARNING]
> An unguessable identifier is not access control. Identifiers leak through logs, shared links and browser history. Always check that the current user may see the record.

## Binary data: bytea

`bytea` holds raw bytes. PostgreSQL displays it in hexadecimal after `\x`:

```sql
SELECT 'SQL'::bytea AS bytes,
       length('SQL'::bytea) AS size,
       encode('SQL'::bytea, 'base64') AS as_base64;
```

```text
  bytes   | size | as_base64
----------+------+-----------
 \x53514c |    3 | U1FM
(1 row)
```

It suits small values that belong with a row, such as digests, signatures, encrypted fields and small thumbnails. A **digest**, or hash, is a short fingerprint of some content, useful for detecting duplicates or changes:

```sql
SELECT book_id, left(encode(sha256(title::bytea), 'hex'), 16) AS digest_start
FROM books
WHERE book_id <= 2
ORDER BY book_id;
```

```text
 book_id |   digest_start
---------+------------------
       1 | a4337d14d0ccf7d8
       2 | d6326176501576a0
(2 rows)
```

> [!WARNING]
> Do not store passwords this way. `sha256` is designed to be fast, which helps an attacker who is guessing. Passwords need a deliberately slow function such as Argon2 or bcrypt, normally applied in the application.

### Should files go in the database?

| | In the database (`bytea`) | In object storage, with the path in the database |
|---|---|---|
| **Consistency** | Saved and deleted together with the row | Can drift apart, so orphaned files need cleaning up |
| **Backups** | One backup covers everything, but it grows quickly | Small database backups, files handled separately |
| **Serving** | Every byte passes through a database connection | Served directly, or through a content delivery network |
| **Cost** | Expensive storage | Cheap storage |

For images, videos and documents, object storage is the usual answer. Keep the file's path, size, type and digest in the database. Small files that must never be separated from their row are the exception.

## Other built-in types worth knowing

| Type | For | Why not `text`? |
|---|---|---|
| `inet`, `cidr` | IP addresses and networks | Checks validity, sorts correctly, tests whether an address is in a network |
| `macaddr` | Hardware addresses | Checks validity |
| `bit(n)`, `bit varying` | Strings of bits | Bitwise operators |
| `jsonb` | Structured documents | Can be searched and indexed ([Module 17](../17-json-and-text-search/01-querying-jsonb.md)) |
| `point`, `polygon` and others | Simple geometry | For real maps, use PostGIS ([Module 26](../26-scaling-and-ecosystem/04-extensions.md)) |

```sql
SELECT inet '192.168.1.20' << inet '192.168.1.0/24' AS in_network,
       inet '10.0.0.9' < inet '10.0.0.10' AS sorts_as_an_address,
       '10.0.0.9' < '10.0.0.10' AS sorts_as_text;
```

```text
 in_network | sorts_as_an_address | sorts_as_text
------------+---------------------+---------------
 t          | t                   | f
(1 row)
```

As text, `10.0.0.9` sorts after `10.0.0.10`. As an address, it sorts before. The general lesson of this module is that a specific type knows how to check, sort and compare its own values.

## Common mistakes

- **Adding a boolean where a timestamp or status would say more.**
- **Leaving booleans nullable.**
- **Storing UUIDs as text.**
- **Using random UUIDs for the primary key of a very large, busy table** without considering version 7.
- **Relying on UUIDs for security.**
- **Storing large files in `bytea`**, and then finding that backups take hours.

## Interview questions

<details>
<summary><strong>1. What are the advantages and disadvantages of UUID primary keys?</strong></summary>

They can be generated anywhere without coordination, merge easily between systems, and do not reveal how many rows exist. They take 16 bytes instead of 8, and are repeated in every foreign key and index. Random ones scatter inserts across the index, which hurts caching and causes page splits. They are also hard to read aloud or type. Version 7 fixes the scattering, but exposes the creation time.

</details>

<details>
<summary><strong>2. Why does UUID version 7 perform better than version 4 as a key?</strong></summary>

A B-tree index is sorted. Version 7 values start with a timestamp, so new entries go at the end, and only a few recently used pages need to be in memory. Version 4 values are random, so inserts touch pages throughout the index, causing more page splits, more cache misses and more write-ahead log.

</details>

<details>
<summary><strong>3. Would you store user-uploaded images in PostgreSQL?</strong></summary>

Usually not. They make the database large, slow down backups and occupy connections while being served. Object storage is cheaper and can serve files directly. The database should hold the location and metadata. Storing small images in `bytea` can be reasonable when they must be transactionally consistent with the row.

</details>

<details>
<summary><strong>4. When would you replace a boolean column with something else?</strong></summary>

When you need to know when it became true, use a nullable timestamp. When several booleans describe one state, use a single status column. When a third option appears, such as "pending" beside approved and rejected, use a status as well.

</details>

## Exercises

**1.** For customers 1, 2, 3 and 5, show whether they live in London, using a boolean column. What does it show for customer 5, who has no city, and how could you make it `false` instead?

<details>
<summary>Show answer</summary>

```sql
\pset null '(null)'
SELECT first_name,
       city = 'London' AS in_london,
       city IS NOT DISTINCT FROM 'London' AS in_london_or_false
FROM customers
WHERE customer_id IN (1, 2, 3, 5)
ORDER BY customer_id;
```

```text
Null display is "(null)".
 first_name | in_london | in_london_or_false
------------+-----------+--------------------
 Asha       | f         | f
 Ben        | t         | t
 Chloe      | f         | f
 Elena      | (null)    | f
(4 rows)
```

Comparing with `NULL` gives `NULL`. `IS NOT DISTINCT FROM` always gives true or false. `coalesce(city = 'London', false)` works too.

</details>

**2.** A `users` table has `is_active`, `is_suspended` and `is_deleted`. Suggest a better design, given that support staff need to know when each account was suspended.

<details>
<summary>Show answer</summary>

Use one `status` column with the values `active`, `suspended` and `deleted`, so that contradictory combinations cannot exist. For the times, either add `suspended_at` and `deleted_at`, or, if accounts can be suspended repeatedly, keep a separate table with one row per change of status. The second option also records who made the change and why.

</details>

**3.** You see order URLs such as `/orders/1041` in a competitor's shop. What can you learn, and what could they do differently?

<details>
<summary>Show answer</summary>

Placing an order today and another in a week shows how many orders they receive per week. You can also try nearby numbers, which exposes other people's orders if access is not checked. They could use a random UUID in the URL while keeping the integer key internally. They must check ownership of the order in any case.

</details>

## Summary

- Booleans suit questions with exactly two answers. Otherwise, consider a timestamp or a status.
- Store UUIDs in the `uuid` type. Prefer version 7 for keys, and version 4 when the creation time must stay private.
- `bigint` remains the best default key for a single database.
- `bytea` suits small binary values. Large files usually belong in object storage.
- Specific types such as `inet` check, sort and compare values correctly.

---

Previous: [Dates, Times and Time Zones](03-dates-times-and-time-zones.md) | [Module 3 contents](README.md) | Next: [Enums and Domains](05-enums-and-domains.md)
