# Exclusion Constraints

Previous: [UNIQUE, CHECK and NOT NULL](04-unique-check-and-not-null.md) | [Module 11 contents](README.md) | Next: [Identity, Sequences and Generated Columns](06-identity-sequences-and-generated-columns.md)

"No two bookings of the same room may overlap." `UNIQUE` cannot express this, because overlapping periods are not *equal*. `CHECK` cannot either, because it sees only one row. Most applications therefore check it themselves, and most of them get it wrong as soon as two people book at the same moment. PostgreSQL can guarantee it, with an **exclusion constraint**.

**You will learn to:**

- prevent overlapping periods for the same room, person or product
- limit the rule to some of the rows
- use the temporal keys of PostgreSQL 18
- apply the same idea to other kinds of conflict

[Range Types](../03-data-types/07-range-types.md) introduced ranges and the overlap operator `&&`, which this chapter uses.

## Why the application cannot do it

The usual code looks like this:

```text
1. SELECT: is there a booking for this room that overlaps?
2. If not: INSERT the new booking
```

Two requests can both run step 1 before either has reached step 2. Both find the room free, and both insert. A transaction does not help at the normal isolation level, since neither can see the other's uncommitted row ([Module 22](../22-transactions-and-concurrency/03-isolation-levels.md#read-committed)). The database must do the check itself, at the time of the insert.

## The constraint

![In room 1, a booking that overlaps an existing one is rejected. The same period in room 2 is accepted.](images/exclusion-constraint.svg)

*Figure 1. A conflict requires the same room and overlapping periods.*

```sql
BEGIN;
CREATE EXTENSION btree_gist;
CREATE TEMP TABLE bookings (
    room   int NOT NULL,
    during tsrange NOT NULL,
    CONSTRAINT no_double_booking EXCLUDE USING gist (room WITH =, during WITH &&)
);
INSERT INTO bookings VALUES
    (1, '[2025-09-01 09:00, 2025-09-01 11:00)'),
    (1, '[2025-09-01 11:00, 2025-09-01 13:00)'),
    (2, '[2025-09-01 12:00, 2025-09-01 14:00)');
INSERT INTO bookings VALUES (1, '[2025-09-01 12:00, 2025-09-01 14:00)');
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE TABLE
INSERT 0 3
ERROR:  conflicting key value violates exclusion constraint "no_double_booking"
DETAIL:  Key (room, during)=(1, ["2025-09-01 12:00:00","2025-09-01 14:00:00")) conflicts with existing key (room, during)=(1, ["2025-09-01 11:00:00","2025-09-01 13:00:00")).
ROLLBACK
```

Read the constraint like this: *reject a row if there is another one for which all these comparisons are true*. Here: `room = room` **and** `during && during`.

- `USING gist` names the kind of index that supports the overlap operator. The constraint creates this index itself ([Module 19](../19-indexes/06-gist-and-sp-gist-indexes.md)).
- The extension `btree_gist` is needed so that such an index can also contain an ordinary number with `=`. It is part of the standard distribution.
- The ranges include their start and exclude their end, written `[ )`. That is why one booking can begin when another ends.

`UNIQUE` is a special case of this: an exclusion constraint in which all operators are `=`.

If two transactions insert conflicting rows at the same time, the second waits until the first has finished. If the first commits, the second gets the error. There is no gap in time through which a double booking could slip.

## A rule for some of the rows

A cancelled booking should not block the room. A `WHERE` clause limits the constraint, as in a partial index:

```sql
BEGIN;
CREATE EXTENSION btree_gist;
CREATE TEMP TABLE bookings (
    room   int NOT NULL,
    during daterange NOT NULL,
    status text NOT NULL,
    EXCLUDE USING gist (room WITH =, during WITH &&) WHERE (status <> 'cancelled')
);
INSERT INTO bookings VALUES (1, '[2025-09-01, 2025-09-05)', 'cancelled');
INSERT INTO bookings VALUES (1, '[2025-09-03, 2025-09-08)', 'confirmed');
SELECT count(*) AS bookings FROM bookings;
UPDATE bookings SET status = 'confirmed' WHERE status = 'cancelled';
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE TABLE
INSERT 0 1
INSERT 0 1
 bookings
----------
        2
(1 row)

ERROR:  conflicting key value violates exclusion constraint "bookings_room_during_excl"
DETAIL:  Key (room, during)=(1, [2025-09-01,2025-09-05)) conflicts with existing key (room, during)=(1, [2025-09-03,2025-09-08)).
ROLLBACK
```

The constraint also covers updates. The cancelled booking cannot be reactivated, because the room has been given to someone else.

## If you have two columns

Many tables have `starts_at` and `ends_at` in place of a range. You need not change them. The constraint can build the range:

```sql
BEGIN;
CREATE EXTENSION btree_gist;
CREATE TEMP TABLE shifts (
    employee_id int NOT NULL,
    starts_at   timestamp NOT NULL,
    ends_at     timestamp NOT NULL,
    CHECK (ends_at > starts_at),
    EXCLUDE USING gist (employee_id WITH =, tsrange(starts_at, ends_at) WITH &&)
);
INSERT INTO shifts VALUES (8, '2025-09-01 08:00', '2025-09-01 16:00');
INSERT INTO shifts VALUES (8, '2025-09-01 15:00', '2025-09-01 23:00');
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE TABLE
INSERT 0 1
ERROR:  conflicting key value violates exclusion constraint "shifts_employee_id_tsrange_excl"
DETAIL:  Key (employee_id, tsrange(starts_at, ends_at))=(8, ["2025-09-01 15:00:00","2025-09-01 23:00:00")) conflicts with existing key (employee_id, tsrange(starts_at, ends_at))=(8, ["2025-09-01 08:00:00","2025-09-01 16:00:00")).
ROLLBACK
```

The check is important. If start and end are the same, the range is empty, and an empty range overlaps nothing.

## Temporal keys in PostgreSQL 18

From version 18, there is a shorter form for the most frequent case, which is also part of the SQL standard. `WITHOUT OVERLAPS` can be used in a primary key or unique constraint:

```sql
BEGIN;
CREATE EXTENSION btree_gist;
CREATE TEMP TABLE book_prices (
    book_id int,
    valid   daterange,
    price   numeric(8, 2) NOT NULL,
    PRIMARY KEY (book_id, valid WITHOUT OVERLAPS)
);
INSERT INTO book_prices VALUES
    (2, '[2025-01-01, 2025-04-01)', 29.99),
    (2, '[2025-04-01,)', 34.50);
SELECT price FROM book_prices WHERE book_id = 2 AND valid @> date '2025-05-06';
INSERT INTO book_prices VALUES (2, '[2025-06-01, 2025-07-01)', 19.99);
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE TABLE
INSERT 0 2
 price
-------
 34.50
(1 row)

ERROR:  conflicting key value violates exclusion constraint "book_prices_pkey"
DETAIL:  Key (book_id, valid)=(2, [2025-06-01,2025-07-01)) conflicts with existing key (book_id, valid)=(2, [2025-04-01,)).
ROLLBACK
```

It says "each book has at most one price at any time". The error message reveals that an exclusion constraint is at work behind it. In contrast to one you write yourself, a temporal key also rejects empty ranges.

A foreign key can refer to such a key. With `PERIOD`, PostgreSQL checks that the referenced row exists *during the entire period*:

```sql
BEGIN;
CREATE EXTENSION btree_gist;
CREATE TEMP TABLE contracts (
    employee_id int,
    valid       daterange,
    PRIMARY KEY (employee_id, valid WITHOUT OVERLAPS)
);
CREATE TEMP TABLE assignments (
    employee_id int,
    during      daterange,
    project     text NOT NULL,
    FOREIGN KEY (employee_id, PERIOD during) REFERENCES contracts (employee_id, PERIOD valid)
);
INSERT INTO contracts VALUES (4, '[2025-01-01, 2025-07-01)'), (4, '[2025-07-01, 2026-01-01)');
INSERT INTO assignments VALUES (4, '[2025-05-01, 2025-09-01)', 'Search');
INSERT INTO assignments VALUES (4, '[2025-11-01, 2026-03-01)', 'Mobile app');
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE TABLE
CREATE TABLE
INSERT 0 2
INSERT 0 1
ERROR:  insert or update on table "assignments" violates foreign key constraint "assignments_employee_id_during_fkey"
DETAIL:  Key (employee_id, during)=(4, [2025-11-01,2026-03-01)) is not present in table "contracts".
ROLLBACK
```

The first assignment spans two contracts that follow each other without a gap, which is accepted. The second extends beyond the end of the last contract, and is rejected.

## Other kinds of conflict

An exclusion constraint works with any operator that a suitable index supports, not only with periods. This one makes sure that all animals in a cage are of the *same* kind:

```sql
BEGIN;
CREATE EXTENSION btree_gist;
CREATE TEMP TABLE animals (
    cage   int NOT NULL,
    animal text NOT NULL,
    EXCLUDE USING gist (cage WITH =, animal WITH <>)
);
INSERT INTO animals VALUES (1, 'zebra'), (1, 'zebra'), (2, 'lion');
INSERT INTO animals VALUES (1, 'lion');
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE TABLE
INSERT 0 3
ERROR:  conflicting key value violates exclusion constraint "animals_cage_animal_excl"
DETAIL:  Key (cage, animal)=(1, lion) conflicts with existing key (cage, animal)=(1, zebra).
ROLLBACK
```

The conflict is: same cage, *different* animal. In a shop, the same pattern could ensure that all items in a parcel go to the same address. Further uses are network address ranges that must not overlap, and geometric areas.

## Practical notes

- **Time zones.** For real appointments, use `tstzrange` and `timestamptz` ([Dates, Times and Time Zones](../03-data-types/03-dates-times-and-time-zones.md)).
- **Buffers.** If a room needs 30 minutes for cleaning, store or calculate a longer range for the constraint.
- **Moving bookings.** To swap two bookings, make the constraint `DEFERRABLE`, so that it can be checked at the end of the transaction.
- **Errors.** The code is `23P01`. An application can turn it into "This room has just been taken", and suggest another time.
- **`ON CONFLICT`.** `INSERT ... ON CONFLICT DO NOTHING` works with exclusion constraints. `DO UPDATE` does not.
- **Speed.** Each insert has to search the index for overlaps. This is somewhat slower than a unique check, but rarely noticeable.

## Differences in other databases

- Exclusion constraints exist only in PostgreSQL and systems derived from it.
- **MariaDB** supports `WITHOUT OVERLAPS` in keys for tables with an application-time period.
- Elsewhere, the usual solution is to lock a row that stands for the room, then check, then insert ([Module 22](../22-transactions-and-concurrency/05-row-level-locks.md#locking-while-reading)), or to store one row for each room and time slot, with a unique constraint. The second works in every database, provided that bookings consist of fixed slots.

## Common mistakes

- **Checking for overlaps only in the application.**
- **Forgetting the equality part.** `EXCLUDE (during WITH &&)` alone allows only one booking at a time in the whole building.
- **Closed ranges `[ ]`** for times, so that consecutive bookings conflict.
- **Forgetting cancelled rows.**
- **Forgetting the extension `btree_gist`**, which leads to the error "no default operator class for access method "gist"".

## Interview questions

<details>
<summary><strong>1. How do you prevent double bookings in PostgreSQL?</strong></summary>

With an exclusion constraint: `EXCLUDE USING gist (room_id WITH =, during WITH &&)`, where `during` is a range. Cancelled bookings can be left out with a `WHERE` condition. From version 18, `UNIQUE (room_id, during WITHOUT OVERLAPS)` is available. The guarantee also holds for simultaneous transactions.

</details>

<details>
<summary><strong>2. Why is a <code>SELECT</code> before the <code>INSERT</code> not sufficient?</strong></summary>

Between the two statements, another transaction can insert a conflicting row. Under `READ COMMITTED`, neither transaction sees the other's uncommitted row. You need a constraint, an explicit lock on a common row, or the isolation level `SERIALIZABLE` with a retry.

</details>

<details>
<summary><strong>3. What is the difference between a unique and an exclusion constraint?</strong></summary>

A unique constraint compares rows only for equality. An exclusion constraint allows any suitable operator for each column, such as overlap or inequality, and rejects a row if all comparisons with an existing row are true. It uses a GiST or SP-GiST index in most cases, in place of a B-tree.

</details>

<details>
<summary><strong>4. How would you solve the problem in a database without exclusion constraints?</strong></summary>

Lock the row of the room with `SELECT ... FOR UPDATE`, check for overlaps, and insert, all in one transaction. Every program must follow this protocol. If bookings consist of fixed slots, store one row per slot with a unique constraint on room and slot, which the database can then guarantee.

</details>

## Exercises

**1.** A driver may have only one trip at a time, and a car may be used for only one trip at a time. Write the table with the necessary constraints.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE EXTENSION btree_gist;
CREATE TEMP TABLE trips (
    driver_id int NOT NULL,
    car_id    int NOT NULL,
    during    tsrange NOT NULL CHECK (NOT isempty(during)),
    CONSTRAINT driver_is_free EXCLUDE USING gist (driver_id WITH =, during WITH &&),
    CONSTRAINT car_is_free EXCLUDE USING gist (car_id WITH =, during WITH &&)
);
INSERT INTO trips VALUES (1, 50, '[2025-09-01 08:00, 2025-09-01 10:00)');
INSERT INTO trips VALUES (2, 50, '[2025-09-01 09:00, 2025-09-01 11:00)');
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE TABLE
INSERT 0 1
ERROR:  conflicting key value violates exclusion constraint "car_is_free"
DETAIL:  Key (car_id, during)=(50, ["2025-09-01 09:00:00","2025-09-01 11:00:00")) conflicts with existing key (car_id, during)=(50, ["2025-09-01 08:00:00","2025-09-01 10:00:00")).
ROLLBACK
```

Two separate rules need two constraints. A single one with driver, car and period would reject only trips in which both are the same. The name in the message tells the application which of the two was the problem.

</details>

**2.** The table `price_history` of the bookstore has `valid_from` and `valid_to`, and a primary key on `(book_id, valid_from)`. Which error does that key not prevent? Add a constraint that does, and confirm that the existing data satisfies it.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE EXTENSION btree_gist;
ALTER TABLE price_history
    ADD CONSTRAINT one_price_at_a_time
    EXCLUDE USING gist (book_id WITH =, daterange(valid_from, valid_to) WITH &&);
INSERT INTO price_history VALUES (2, 19.99, '2025-06-01', '2025-07-01');
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
ALTER TABLE
ERROR:  conflicting key value violates exclusion constraint "one_price_at_a_time"
DETAIL:  Key (book_id, daterange(valid_from, valid_to))=(2, [2025-06-01,2025-07-01)) conflicts with existing key (book_id, daterange(valid_from, valid_to))=(2, [2025-04-01,)).
ROLLBACK
```

The primary key prevents only two prices with the same *first day*. `daterange(valid_from, NULL)` has no end, which matches the meaning of `valid_to` in this table.

</details>

**3.** A hotel wants to allow up to *three* overlapping bookings of the category "double room". Can an exclusion constraint do this?

<details>
<summary>Show answer</summary>

Not directly, since it always compares two rows and cannot count. Model the three rooms individually, and assign each booking to one of them. The constraint then applies to each room. This also matches reality, because at some point each guest needs a particular room.

</details>

## Summary

- An exclusion constraint rejects a row if every comparison with an existing row is true.
- `room WITH =, during WITH &&` prevents double bookings, even with simultaneous requests.
- `WHERE` limits the rule, for example to bookings that are not cancelled.
- PostgreSQL 18 offers `WITHOUT OVERLAPS` for keys and `PERIOD` for foreign keys.

---

Previous: [UNIQUE, CHECK and NOT NULL](04-unique-check-and-not-null.md) | [Module 11 contents](README.md) | Next: [Identity, Sequences and Generated Columns](06-identity-sequences-and-generated-columns.md)
