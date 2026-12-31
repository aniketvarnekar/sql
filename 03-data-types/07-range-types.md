# Range Types

Previous: [Arrays and Composite Types](06-arrays-and-composite-types.md) | [Module 3 contents](README.md) | Next: [SELECT and Expressions](../04-query-fundamentals/01-select-and-expressions.md)

Hotel bookings, price periods, employment contracts and salary bands all have a start and an end. The usual design is two columns, and the usual result is a set of tricky comparisons that somebody gets wrong. A range type treats the start and end as one value with proper operators. It also makes possible something that is otherwise very hard: a guarantee that two bookings never overlap.

**You will learn to:**

- create ranges and read their bounds
- test for overlap, containment and gaps
- prevent overlapping periods with a constraint
- decide between a range column and two ordinary columns

## The problem

Do two periods overlap? People often write a list of cases: one starts inside the other, or ends inside it, or surrounds it. The correct condition is short but not obvious:

```text
a_start < b_end  AND  b_start < a_end
```

Even with the right condition, two users can check a room at the same moment, both find it free, and both book it. Range types address both problems.

## Creating ranges

| Type | Range of |
|---|---|
| `int4range`, `int8range` | `integer`, `bigint` |
| `numrange` | `numeric` |
| `daterange` | `date` |
| `tsrange`, `tstzrange` | `timestamp`, `timestamptz` |

A square bracket includes the bound, and a round one excludes it:

```sql
SELECT daterange('2025-07-01', '2025-07-04') AS default_bounds,
       daterange('2025-07-01', '2025-07-04', '[]') AS end_included,
       numrange(10, 20, '[]') AS decimals;
```

```text
     default_bounds      |      end_included       | decimals
-------------------------+-------------------------+----------
 [2025-07-01,2025-07-04) | [2025-07-01,2025-07-05) | [10,20]
(1 row)
```

By default the start is included and the end is not, `[)`. This is the half-open form recommended for time in [chapter 3](03-dates-times-and-time-zones.md#filtering-by-time). It suits a hotel: a stay of 1 to 4 July uses the nights of the 1st, 2nd and 3rd, and the next guest can arrive on the 4th.

Notice that the second range was rewritten to end at 5 July, excluded. Dates and integers are *discrete*, meaning that each value has a definite next one, so PostgreSQL converts such ranges to the `[)` form. Equal ranges then always look equal. Decimals and timestamps have no next value, and keep the bounds you gave.

### Ranges without an end

Leaving out a bound means that the range continues for ever in that direction. This fits the `price_history` table, where a current price has no end date:

```sql
SELECT book_id, price, daterange(valid_from, valid_to) AS valid
FROM price_history
WHERE book_id IN (2, 8)
ORDER BY book_id, valid_from;
```

```text
 book_id | price |          valid
---------+-------+-------------------------
       2 | 29.99 | [2025-01-01,2025-04-01)
       2 | 34.50 | [2025-04-01,)
       8 | 14.99 | [2025-01-01,2025-03-01)
       8 | 12.99 | [2025-03-01,)
(4 rows)
```

> [!WARNING]
> `daterange(start, NULL)` means "no end", not "end unknown". If a missing end date in your data means that somebody forgot to fill it in, the range will match everything after the start.

## Working with ranges

![Ranges on a number line: overlapping, containing, adjacent, before, and the intersection of two ranges.](images/range-operators.svg)

*Figure 1. The main range operators.*

| Operator | Question |
|---|---|
| `r @> value` | Does the range contain this value? |
| `a @> b` | Does `a` contain all of `b`? |
| `a && b` | Do they overlap? |
| `a -\|- b` | Are they adjacent, touching without overlapping? |
| `a << b` | Is `a` entirely before `b`? |
| `a * b` | What do they have in common? |
| `a + b`, `a - b` | Union and difference, if the result is a single range |

`lower(r)` and `upper(r)` return the bounds, and `isempty(r)` tests for a range that contains nothing.

What did each of these books cost on 15 March 2025?

```sql
SELECT b.title, p.price
FROM price_history AS p
JOIN books AS b ON b.book_id = p.book_id
WHERE b.book_id IN (2, 6, 8)
  AND daterange(p.valid_from, p.valid_to) @> date '2025-03-15'
ORDER BY b.title;
```

```text
        title        | price
---------------------+-------
 Bread and Salt      | 24.00
 Queries in Practice | 29.99
 The Glass Orchard   | 12.99
(3 rows)
```

The condition handles the open end without a special case. With separate columns you would write `valid_from <= '2025-03-15' AND (valid_to > '2025-03-15' OR valid_to IS NULL)`, and forgetting the last part is a common bug.

## Preventing overlaps

An **exclusion constraint** guarantees that no two rows conflict according to operators you choose. Here, no two bookings may have the same room (`=`) and overlapping dates (`&&`):

```sql
BEGIN;
CREATE EXTENSION btree_gist;
CREATE TABLE bookings (
    room  integer NOT NULL,
    guest text NOT NULL,
    stay  daterange NOT NULL,
    EXCLUDE USING gist (room WITH =, stay WITH &&)
);
INSERT INTO bookings VALUES (101, 'Asha',  '[2025-07-01,2025-07-04)');
INSERT INTO bookings VALUES (101, 'Ben',   '[2025-07-04,2025-07-06)');
INSERT INTO bookings VALUES (102, 'Chloe', '[2025-07-02,2025-07-05)');
INSERT INTO bookings VALUES (101, 'Daniel', '[2025-07-03,2025-07-05)');
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE TABLE
INSERT 0 1
INSERT 0 1
INSERT 0 1
ERROR:  conflicting key value violates exclusion constraint "bookings_room_stay_excl"
DETAIL:  Key (room, stay)=(101, [2025-07-03,2025-07-05)) conflicts with existing key (room, stay)=(101, [2025-07-01,2025-07-04)).
ROLLBACK
```

Ben can arrive on the day Asha leaves, and Chloe has a different room. Daniel's booking conflicts, and is refused. The guarantee also holds when two requests arrive at the same moment, which no check in application code can promise without explicit locking.

The constraint is enforced by a GiST index, which understands overlap. The `btree_gist` extension, included with PostgreSQL, adds support for plain `=` in that kind of index.

### The PostgreSQL 18 form

PostgreSQL 18 added a standard way to say the same for keys that apply over time. `WITHOUT OVERLAPS` goes on the last column of a primary key or unique constraint:

```sql
BEGIN;
CREATE EXTENSION btree_gist;
CREATE TABLE room_rates (
    room  integer,
    rate  numeric(8, 2) NOT NULL,
    valid daterange,
    PRIMARY KEY (room, valid WITHOUT OVERLAPS)
);
INSERT INTO room_rates VALUES (101, 80.00, '[2025-01-01,2025-06-01)');
INSERT INTO room_rates VALUES (101, 95.00, '[2025-06-01,)');
INSERT INTO room_rates VALUES (101, 70.00, '[2025-05-01,2025-05-15)');
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE TABLE
INSERT 0 1
INSERT 0 1
ERROR:  conflicting key value violates exclusion constraint "room_rates_pkey"
DETAIL:  Key (room, valid)=(101, [2025-05-01,2025-05-15)) conflicts with existing key (room, valid)=(101, [2025-01-01,2025-06-01)).
ROLLBACK
```

Read it as "a room has at most one rate at any time". [Module 11](../11-tables-and-constraints/05-exclusion-constraints.md) covers exclusion constraints and temporal keys further.

## Multiranges: several periods in one value

A **multirange** holds an ordered list of ranges that do not touch. `range_agg` builds one, merging ranges that overlap or meet:

```sql
SELECT range_agg(period) AS merged
FROM (VALUES
    (int4range(1, 5)),
    (int4range(4, 8)),
    (int4range(8, 10)),
    (int4range(15, 20))
) AS t (period);
```

```text
      merged
------------------
 {[1,10),[15,20)}
(1 row)
```

Subtracting one multirange from another finds gaps. When is a meeting room free between 09:00 and 17:00?

```sql
SELECT unnest(
           tsmultirange(tsrange('2025-07-01 09:00', '2025-07-01 17:00'))
           - range_agg(busy)
       ) AS free
FROM (VALUES
    (tsrange('2025-07-01 09:30', '2025-07-01 11:00')),
    (tsrange('2025-07-01 10:30', '2025-07-01 12:00')),
    (tsrange('2025-07-01 14:00', '2025-07-01 15:00'))
) AS meetings (busy);
```

```text
                     free
-----------------------------------------------
 ["2025-07-01 09:00:00","2025-07-01 09:30:00")
 ["2025-07-01 12:00:00","2025-07-01 14:00:00")
 ["2025-07-01 15:00:00","2025-07-01 17:00:00")
(3 rows)
```

The two overlapping meetings were merged first. Doing this with separate start and end columns takes a window function and considerable care, as [Module 10](../10-query-patterns/03-gaps-and-islands.md#merging-overlapping-periods) shows in "gaps and islands".

## Range column or two columns?

| | One range column | Start and end columns |
|---|---|---|
| **Prevent overlaps** | Directly | By building a range inside the constraint |
| **Start after end** | Impossible, rejected with an error | Needs a `CHECK` |
| **Search for overlap or containment** | One operator, one GiST index | Several conditions |
| **Support in ORMs and tools** | Mixed | Universal |
| **Reports and exports** | Need `lower()` and `upper()` | Ready to use |

Both designs are respectable. The bookstore uses two columns for `price_history`, because they are simple and every tool understands them. You can still build a range when you need one, as this chapter did, and even base a constraint or index on the expression:

```sql
BEGIN;
CREATE EXTENSION btree_gist;
ALTER TABLE price_history
    ADD CONSTRAINT one_price_at_a_time
    EXCLUDE USING gist (book_id WITH =, daterange(valid_from, valid_to) WITH &&);
INSERT INTO price_history VALUES (1, 10.99, '2025-08-01', '2025-09-01');
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
ALTER TABLE
ERROR:  conflicting key value violates exclusion constraint "one_price_at_a_time"
DETAIL:  Key (book_id, daterange(valid_from, valid_to))=(1, [2025-08-01,2025-09-01)) conflicts with existing key (book_id, daterange(valid_from, valid_to))=(1, [2025-01-01,)).
ROLLBACK
```

Prefer a range column when overlap rules are central to the table, as in a booking system.

## Differences in other databases

Range types are specific to PostgreSQL. Other systems store two columns, and prevent overlaps with triggers, explicit locks or application code. The SQL standard has *periods*, which MariaDB and DB2 support in part, and PostgreSQL's `WITHOUT OVERLAPS` follows the standard's wording.

## Common mistakes

- **Including both ends for time periods**, so that back-to-back bookings appear to conflict.
- **Treating a missing end as unknown.** In a range it means unlimited.
- **Checking for overlap in the application and then inserting.** Two requests can both pass the check. Use a constraint.
- **Expecting `upper(r)` to be the last included day.** For dates it is the day *after*, so subtract 1 to display it.
- **Forgetting `btree_gist`** when combining `=` with a range. The error says that the data type has no default operator class for `gist`.

## Interview questions

<details>
<summary><strong>1. How do you check whether two date ranges overlap?</strong></summary>

With half-open ranges, they overlap when each starts before the other ends: `a_start < b_end AND b_start < a_end`. If both ends are included, use `<=`. In PostgreSQL, `a && b` on range values expresses it directly and can use a GiST index.

</details>

<details>
<summary><strong>2. How would you prevent double bookings?</strong></summary>

In PostgreSQL, with an exclusion constraint: `EXCLUDE USING gist (room WITH =, stay WITH &&)`, or `WITHOUT OVERLAPS` from version 18. The database then rejects conflicts, even from simultaneous transactions. Without such a feature you need to lock the room's row, or use serializable transactions, because a check followed by an insert is a race condition.

</details>

<details>
<summary><strong>3. Why are half-open ranges preferred for time periods?</strong></summary>

Consecutive periods share a boundary without overlapping, so there are no gaps and no double counting. The length is simply the end minus the start. They also do not depend on precision: you never have to decide between 23:59:59 and 23:59:59.999.

</details>

<details>
<summary><strong>4. What is the difference between <code>daterange('2025-01-01', NULL)</code> and <code>daterange('2025-01-01', 'infinity')</code>?</strong></summary>

The first has no upper bound at all, and `upper_inf()` returns true for it. The second has an upper bound whose value is the special date `infinity`, and `upper_inf()` returns false. They contain the same ordinary dates but do not compare as equal, so choose one convention. `NULL` is the usual choice.

</details>

## Exercises

**1.** Without running it, decide which are true: (a) `int4range(1, 5) @> 5`, (b) `int4range(1, 5) && int4range(5, 9)`, (c) `int4range(1, 5) -|- int4range(5, 9)`, (d) `int4range(1, 5, '[]') = int4range(1, 6)`.

<details>
<summary>Show answer</summary>

```sql
SELECT int4range(1, 5) @> 5 AS a,
       int4range(1, 5) && int4range(5, 9) AS b,
       int4range(1, 5) -|- int4range(5, 9) AS c,
       int4range(1, 5, '[]') = int4range(1, 6) AS d;
```

```text
 a | b | c | d
---+---+---+---
 f | f | t | t
(1 row)
```

The default range excludes its end, so 5 is not in the first range, and the two ranges touch without overlapping. In (d), both are stored as `[1,6)`.

</details>

**2.** Which books had a price that applied for only part of 2025, and for how many days did each such price apply? (Ignore prices with no end.)

<details>
<summary>Show answer</summary>

```sql
SELECT b.title, p.price, p.valid_to - p.valid_from AS days
FROM price_history AS p
JOIN books AS b ON b.book_id = p.book_id
WHERE p.valid_to IS NOT NULL
  AND daterange(p.valid_from, p.valid_to) && daterange('2025-01-01', '2026-01-01')
ORDER BY days DESC;
```

```text
        title        | price | days
---------------------+-------+------
 Bread and Salt      | 24.00 |  120
 Queries in Practice | 29.99 |   90
 The Glass Orchard   | 14.99 |   59
(3 rows)
```

With half-open periods, the length is simply the end minus the start.

</details>

**3.** A doctor's appointments are stored in `starts_at` and `ends_at` columns of type `timestamptz`. Write a constraint that stops one doctor from having overlapping appointments, without changing the columns.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE EXTENSION btree_gist;
CREATE TABLE appointments (
    doctor_id integer NOT NULL,
    starts_at timestamptz NOT NULL,
    ends_at   timestamptz NOT NULL,
    CHECK (ends_at > starts_at),
    EXCLUDE USING gist (doctor_id WITH =, tstzrange(starts_at, ends_at) WITH &&)
);
INSERT INTO appointments VALUES (1, '2025-07-01 09:00+00', '2025-07-01 09:30+00');
INSERT INTO appointments VALUES (1, '2025-07-01 09:30+00', '2025-07-01 10:00+00');
INSERT INTO appointments VALUES (1, '2025-07-01 09:45+00', '2025-07-01 10:15+00');
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE TABLE
INSERT 0 1
INSERT 0 1
ERROR:  conflicting key value violates exclusion constraint "appointments_doctor_id_tstzrange_excl"
DETAIL:  Key (doctor_id, tstzrange(starts_at, ends_at))=(1, ["2025-07-01 09:45:00+00","2025-07-01 10:15:00+00")) conflicts with existing key (doctor_id, tstzrange(starts_at, ends_at))=(1, ["2025-07-01 09:30:00+00","2025-07-01 10:00:00+00")).
ROLLBACK
```

The first two meet at 09:30 and do not conflict. The third overlaps the second. The `CHECK` rules out appointments of zero length, which produce an empty range that overlaps nothing.

</details>

## Summary

- A range is one value with a start and an end. `[` includes a bound, `)` excludes it, and `[)` is the default.
- `@>` tests containment and `&&` tests overlap, with no special cases for open ends.
- Exclusion constraints and `WITHOUT OVERLAPS` prevent conflicts, even between simultaneous transactions.
- Multiranges merge periods and find gaps.
- Two ordinary columns are fine as well. You can build ranges from them in queries and constraints.

---

Previous: [Arrays and Composite Types](06-arrays-and-composite-types.md) | [Module 3 contents](README.md) | Next: [SELECT and Expressions](../04-query-fundamentals/01-select-and-expressions.md)
