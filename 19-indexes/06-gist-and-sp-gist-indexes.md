# GiST and SP-GiST Indexes

Previous: [GIN Indexes](05-gin-indexes.md) | [Module 19 contents](README.md) | Next: [BRIN and Hash Indexes](07-brin-and-hash-indexes.md)

Which bookings overlap with tomorrow afternoon? Which five shops are closest to me? Such questions cannot be answered with a sorted list, because time periods and points on a map have no single meaningful order. For this, there is **GiST** (*Generalized Search Tree*), and its relative **SP-GiST**.

**You will learn to:**

- understand how a tree of bounding boxes works
- make searches in time periods and coordinates fast
- find the nearest neighbours without sorting everything
- decide between GiST, SP-GiST and GIN

## A tree of boxes

![Each box encloses the entries below it. A search only follows boxes that touch the area searched for.](images/gist-index.svg)

*Figure 1. GiST with points on a surface. With time periods, the boxes are longer periods.*

Each entry in an upper page describes a box that encloses everything below it. The search asks at each box: "could there be a match in here?" If not, the whole branch is omitted. Unlike in a B-tree, boxes can overlap, so the search sometimes has to follow several branches.

The method is general. Each type only has to say how to enclose several values, and how to test for a match. This is why GiST works with so many types:

| Type | Typical operators | Question |
|---|---|---|
| Ranges (`tstzrange`, `int4range`) | `&&`, `@>`, `<@`, `-\|-` | Do they overlap? Is it contained? |
| `point`, `box`, `polygon` | `<@`, `&&`, `<->` | Is it inside? How far away? |
| `inet`, `cidr` with `inet_ops` | `>>=`, `<<=`, `&&` | Is the address in this network? |
| `text` with `gist_trgm_ops` | `%`, `<->`, `LIKE` | How similar? |
| Simple types with `btree_gist` | `=`, `<`, `<->` | For combining with the others |
| `geometry`, `geography` (PostGIS) | `&&`, `<->` and others | Real maps |

## Time periods

An example with 200,000 bookings of 200 rooms. For the search for overlaps in one hour, I measured:

| | Pages read | Time |
|---|---|---|
| Without index | 1,471 | 12.5 ms |
| With GiST | 6 | 0.1 ms |

The same with 50,000 bookings, to try out yourself:

```sql
CREATE TEMP TABLE bookings AS
SELECT 1 + n % 200 AS room_id,
       tstzrange(t, t + interval '2 hours') AS during
FROM generate_series(0, 49999) AS n,
     LATERAL (SELECT timestamptz '2025-01-01 00:00:00+00' + (n / 200) * interval '3 hours') AS s (t);
CREATE INDEX ON bookings USING gist (during);
ANALYZE bookings;

EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT * FROM bookings
WHERE during && tstzrange('2025-01-20 10:00:00+00', '2025-01-20 11:00:00+00');
```

```text
SELECT 50000
CREATE INDEX
ANALYZE
                                            QUERY PLAN
--------------------------------------------------------------------------------------------------
 Bitmap Heap Scan on bookings (actual rows=200.00 loops=1)
   Recheck Cond: (during && '["2025-01-20 10:00:00+00","2025-01-20 11:00:00+00")'::tstzrange)
   Heap Blocks: exact=3
   ->  Bitmap Index Scan on bookings_during_idx (actual rows=200.00 loops=1)
         Index Cond: (during && '["2025-01-20 10:00:00+00","2025-01-20 11:00:00+00")'::tstzrange)
         Index Searches: 1
(6 rows)
```

Why is a B-tree on beginning and end not enough? `starts_at < '11:00' AND ends_at > '10:00'` consists of two ranges, and a B-tree can only use one of them well. For a time in the middle of the table, it would have to go through half the entries.

### Room and period

Usually you also want to know: is *this* room free? The extension `btree_gist` adds ordinary types to GiST, so that both conditions fit into one index:

```sql
BEGIN;
CREATE EXTENSION btree_gist;
CREATE TEMP TABLE bookings (
    room_id int,
    during tstzrange,
    EXCLUDE USING gist (room_id WITH =, during WITH &&)
);
INSERT INTO bookings VALUES (7, '[2025-03-01 09:00+00, 2025-03-01 11:00+00)');
SAVEPOINT before_conflict;
INSERT INTO bookings VALUES (7, '[2025-03-01 10:00+00, 2025-03-01 12:00+00)');
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE TABLE
INSERT 0 1
SAVEPOINT
ERROR:  conflicting key value violates exclusion constraint "bookings_room_id_during_excl"
DETAIL:  Key (room_id, during)=(7, ["2025-03-01 10:00:00+00","2025-03-01 12:00:00+00")) conflicts with existing key (room_id, during)=(7, ["2025-03-01 09:00:00+00","2025-03-01 11:00:00+00")).
ROLLBACK
```

The [exclusion constraint](../11-tables-and-constraints/05-exclusion-constraints.md) creates a GiST index, and uses it to check the rule. The same index also makes your queries for `room_id = 7 AND during && ...` fast. You do not need a second one.

## Nearest neighbours

GiST can do something that most other indexes cannot: it returns rows in the order of their distance. The operator `<->` calculates the distance:

```sql
CREATE TEMP TABLE shops AS
SELECT n AS shop_id, point(n * 7919 % 10007 / 100.0, n * 104729 % 10009 / 100.0) AS position
FROM generate_series(1, 20000) AS n;
EXPLAIN (COSTS OFF) SELECT shop_id FROM shops ORDER BY position <-> point(50, 50) LIMIT 5;

CREATE INDEX ON shops USING gist (position);
EXPLAIN (COSTS OFF) SELECT shop_id FROM shops ORDER BY position <-> point(50, 50) LIMIT 5;

SELECT shop_id, position, round((position <-> point(50, 50))::numeric, 2) AS distance
FROM shops
ORDER BY position <-> point(50, 50)
LIMIT 5;
```

```text
SELECT 20000
                      QUERY PLAN
-------------------------------------------------------
 Limit
   ->  Sort
         Sort Key: (("position" <-> '(50,50)'::point))
         ->  Seq Scan on shops
(4 rows)

CREATE INDEX
                     QUERY PLAN
-----------------------------------------------------
 Limit
   ->  Index Scan using shops_position_idx on shops
         Order By: ("position" <-> '(50,50)'::point)
(3 rows)

 shop_id |   position    | distance
---------+---------------+----------
    3779 | (49.71,50.22) |     0.36
   15842 | (50.46,49.6)  |     0.61
    3108 | (50.39,50.52) |     0.65
   16513 | (49.78,49.3)  |     0.73
   10666 | (49.74,50.87) |     0.91
(5 rows)
```

`Order By` in the plan, in place of a `Sort`, shows that the index provides the order. It begins with the box nearest to the point, and stops after five matches. With 100,000 points, I measured 0.09 ms instead of 15.8 ms, and 9 pages instead of 640.

> [!TIP]
> The type `point` calculates with a flat surface. For real coordinates (longitude and latitude), use the extension **PostGIS** with the type `geography`. It takes the shape of the earth into account, and also works with GiST. The operator is the same.

The same technique finds similar texts (`pg_trgm`), and the nearest value in an ordinary column (`btree_gist`: `ORDER BY stock <-> 20`).

## SP-GiST

**SP-GiST** (*space-partitioned* GiST) divides the space into parts that do **not** overlap, and then divides each part again. A point is always in exactly one part, so the search never has to follow several branches for it.

| | GiST | SP-GiST |
|---|---|---|
| Structure | Boxes that may overlap | Separate parts |
| Points | Good | Often smaller, and just as fast |
| Ranges | Good, and usually the better choice | Possible |
| Text beginnings (`^@`, `LIKE 'abc%'`) | No | Yes, a tree of prefixes |
| Networks (`inet`) | Yes | Yes |
| Several key columns | Yes | No |
| Exclusion constraints on several columns | Yes | No |

In my measurement with 100,000 points, SP-GiST needed 4.5 MB, and GiST 6.5 MB, at practically the same speed. With the 200,000 bookings, it was the other way round: SP-GiST needed 20 MB and 1.7 seconds for building, and GiST 9 MB and 0.1 seconds. Many of these bookings have the same period, which SP-GiST cannot divide.

So begin with GiST. Try SP-GiST for points, networks or addresses with long common beginnings.

## GiST or GIN for text?

Both can do full-text search and trigrams:

| | GIN | GiST |
|---|---|---|
| Searching | Faster | Slower, as matches have to be checked in the table |
| Writing | Slower | Faster |
| Sorting by similarity (`<->`) | No | Yes |

For full-text search, GIN is almost always the right choice. For "the five most similar names", GiST is.

```mermaid
flowchart TD
    A["What are you<br/>searching for?"] -->|"elements in a value"| B["GIN"]
    A -->|"overlapping periods"| C["GiST"]
    A -->|"nearest neighbours"| D["GiST"]
    A -->|"points, prefixes,<br/>networks"| E["GiST or SP-GiST:<br/>measure"]
    A -->|"equality, ranges,<br/>sorting"| F["B-tree"]
```

## Differences in other databases

- **MySQL** and **SQL Server** have *spatial indexes* for geometries. Neither has range types or an index for them, so overlaps must be formulated with two columns.
- **Oracle** has *Oracle Spatial*.
- An index that can be extended to your own types, as with GiST, is a speciality of PostgreSQL.

## Common mistakes

- **Storing beginning and end in two columns**, and expecting a B-tree to find overlaps quickly.
- **`ORDER BY` with a function instead of the operator `<->`.** Only the operator can use the index.
- **`<->` without `LIMIT`.** Then all rows are needed anyway.
- **`point` for coordinates on the earth.**
- **Forgetting `btree_gist`** if an `integer` is to be in the same index.

## Interview questions

<details>
<summary><strong>1. What is a GiST index suitable for?</strong></summary>

For types without a simple order: ranges, geometric objects, networks. It answers questions about overlap, containment and distance. It is also the basis for exclusion constraints and for searching for nearest neighbours.

</details>

<details>
<summary><strong>2. Why is a B-tree on <code>(starts_at, ends_at)</code> not good for overlaps?</strong></summary>

An overlap consists of two conditions in opposite directions: the beginning is before the end of the other, and the end is after its beginning. A B-tree can narrow down only one of them effectively. GiST stores the period as a whole, and excludes whole branches.

</details>

<details>
<summary><strong>3. How does PostgreSQL find the five nearest shops without calculating all distances?</strong></summary>

With an index scan in order of distance. For each box in the GiST tree, a minimum distance can be calculated. PostgreSQL always continues with the nearest box, and stops when it has five matches and all remaining boxes are farther away.

</details>

<details>
<summary><strong>4. What is the difference between GiST and SP-GiST?</strong></summary>

GiST uses enclosing areas that may overlap. SP-GiST divides the space into separate parts, similar to a quadtree or a prefix tree. SP-GiST can be more compact for evenly divisible data such as points, but does not support several key columns.

</details>

## Exercises

**1.** Which index type do you choose? (a) Which discounts were valid on 5 May? (`valid daterange`), (b) all articles with the tag "sql", (c) orders of a customer by date, (d) the ten nearest charging stations, (e) to which network does this IP address belong?

<details>
<summary>Show answer</summary>

(a) GiST with `valid @> date '2025-05-05'`. (b) GIN. (c) B-tree. (d) GiST with `<->`, or SP-GiST. (e) GiST or SP-GiST with `network >>= inet '...'`.

</details>

**2.** Find the three books in the bookstore whose price is closest to 20, with the operator `<->` and an index that could serve this.

<details>
<summary>Show answer</summary>

`btree_gist` offers `<->` for `integer` and `date`, for example, but not for `numeric`. The price in cents helps:

```sql
BEGIN;
CREATE EXTENSION btree_gist;
CREATE INDEX ON books USING gist (((price * 100)::int));
SELECT title, price
FROM books
ORDER BY (price * 100)::int <-> 2000, title
LIMIT 3;
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE INDEX
       title       | price
-------------------+-------
 A Winter in Kyoto | 18.00
 Bread and Salt    | 22.00
 Rivers of Lagos   | 18.00
(3 rows)

ROLLBACK
```

With 12 books, PostgreSQL does not use the index. With 12 million, it would.

</details>

**3.** Create a table with network addresses, and find the networks that contain `10.9.9.7`.

<details>
<summary>Show answer</summary>

```sql
CREATE TEMP TABLE networks AS
SELECT format('%s.%s.%s.0/24', n % 20, n / 20 % 50, n / 1000)::cidr AS network
FROM generate_series(0, 19999) AS n;
CREATE INDEX ON networks USING gist (network inet_ops);
ANALYZE networks;
EXPLAIN (COSTS OFF) SELECT * FROM networks WHERE network >>= inet '10.9.9.7';
SELECT * FROM networks WHERE network >>= inet '10.9.9.7';
```

```text
SELECT 20000
CREATE INDEX
ANALYZE
                       QUERY PLAN
--------------------------------------------------------
 Index Only Scan using networks_network_idx on networks
   Index Cond: (network >>= '10.9.9.7'::inet)
(2 rows)

   network
-------------
 10.9.9.0/24
(1 row)
```

</details>

## Summary

- GiST is a tree of boxes. A search skips all boxes that cannot contain a match.
- It serves time periods, geometry, networks and exclusion constraints.
- `ORDER BY column <-> value LIMIT n` finds the nearest neighbours directly.
- SP-GiST divides the space without overlaps. It can be better for points and prefixes.
- For elements in a value, GIN remains the first choice.

---

Previous: [GIN Indexes](05-gin-indexes.md) | [Module 19 contents](README.md) | Next: [BRIN and Hash Indexes](07-brin-and-hash-indexes.md)
