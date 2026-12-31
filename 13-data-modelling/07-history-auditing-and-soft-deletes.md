# History, Auditing and Soft Deletes

Previous: [Hierarchies and Polymorphic Relationships](06-hierarchies-and-polymorphic-relationships.md) | [Module 13 contents](README.md) | Next: [Star Schemas and Analytics](08-star-schemas-and-analytics.md)

An `UPDATE` overwrites the past. Then someone asks: what did this book cost in March? Who changed the address? Can we restore the customer deleted yesterday? If the design has not provided for it, there is no answer. This chapter presents the patterns for data with a memory, and when each is appropriate.

**You will learn to:**

- choose the right kind of history for a question
- store and query values with a period of validity
- distinguish between when something was true and when it was recorded
- weigh up soft deletes against real ones

## Which question should be answered?

| Question | Pattern | In the bookstore |
|---|---|---|
| What did the customer pay? | Copy the value into the transaction | `order_items.unit_price` |
| What was the price on a certain day? | Periods of validity | `price_history` |
| How did the current value come about? | Store every change | `stock_movements` |
| Who changed what, and when? | Audit log | |
| Can we restore it? | Soft delete or archive | |

These are different requirements. An audit log can answer the price question only with great effort, and a price history does not know who made the change. Often you need two of them.

## Periods of validity

`price_history` has one row for each period in which a price applied:

![The price periods of book 2 touch without a gap. Each order falls into exactly one.](images/validity-periods.svg)

*Figure 1. Each date belongs to exactly one period.*

The price on a certain day is the row whose period contains that day:

```sql
SELECT b.title, h.price
FROM price_history AS h
JOIN books AS b ON b.book_id = h.book_id
WHERE b.book_id IN (2, 8)
  AND h.valid_from <= date '2025-03-15'
  AND (h.valid_to > date '2025-03-15' OR h.valid_to IS NULL)
ORDER BY b.book_id;
```

```text
        title        | price
---------------------+-------
 Queries in Practice | 29.99
 The Glass Orchard   | 12.99
(2 rows)
```

Two conventions make this dependable. `valid_from` belongs to the period and `valid_to` does not, so consecutive periods touch without a gap. And `NULL` in `valid_to` means "until further notice".

To change a price, close the current period and open a new one, both in one statement:

```sql
BEGIN;
WITH closed AS (
    UPDATE price_history
    SET valid_to = '2025-08-01'
    WHERE book_id = 4 AND valid_to IS NULL
    RETURNING book_id
),
opened AS (
    INSERT INTO price_history (book_id, price, valid_from)
    SELECT book_id, 45.00, '2025-08-01' FROM closed
    RETURNING book_id, price
)
UPDATE books AS b
SET price = o.price
FROM opened AS o
WHERE o.book_id = b.book_id;

SELECT price, valid_from, valid_to FROM price_history WHERE book_id = 4 ORDER BY valid_from;
ROLLBACK;
```

```text
BEGIN
UPDATE 1
 price | valid_from |  valid_to
-------+------------+------------
 42.00 | 2025-01-01 | 2025-08-01
 45.00 | 2025-08-01 |
(2 rows)

ROLLBACK
```

### Should valid_to be stored?

The end of a period is the beginning of the next. It can be calculated with [`lead`](../09-window-functions/03-lag-lead-and-value-functions.md), so storing it is a [denormalisation](05-denormalisation.md).

| | Only `valid_from` | `valid_from` and `valid_to` |
|---|---|---|
| Contradictions | Impossible | Gaps and overlaps are possible |
| Gaps on purpose, such as "not for sale" | Need a special row | Simple |
| Value on a certain day | The latest row before it | A simple condition |
| Overlaps preventable by constraint | Not needed | Yes, with an exclusion constraint |

Both are respectable. If you store the end, let the database prevent overlaps, with an [exclusion constraint](../11-tables-and-constraints/05-exclusion-constraints.md) or, from PostgreSQL 18, with `PRIMARY KEY (book_id, valid WITHOUT OVERLAPS)`, where `valid` is a single column with a range type.

## Two kinds of time

On 10 May, someone notices that the price for April was entered incorrectly, and corrects it. An invoice sent on 5 May was therefore based on a wrong value. Can we explain it later? Only if we store two times:

- **Valid time:** when was it true in reality?
- **Recorded time:** when did the database know about it? It is also called *transaction time*.

A table with both is **bitemporal**. (The recorded time is shortened to `tsrange` here to keep the literals readable. In a real table, use `tstzrange`, for the same reasons as `timestamptz`.)

```sql
BEGIN;
CREATE TEMP TABLE prices (
    book_id  int NOT NULL,
    price    numeric(8, 2) NOT NULL,
    valid    daterange NOT NULL,
    recorded tsrange NOT NULL
);
INSERT INTO prices VALUES
    (1, 20.00, '[2025-04-01,2025-05-01)', '[2025-03-28 09:00,2025-05-10 14:00)'),
    (1, 18.00, '[2025-04-01,2025-05-01)', '[2025-05-10 14:00,)');

SELECT 'what we know now' AS view, price FROM prices
WHERE valid @> date '2025-04-15' AND upper_inf(recorded)
UNION ALL
SELECT 'what we believed on 5 May', price FROM prices
WHERE valid @> date '2025-04-15' AND recorded @> timestamp '2025-05-05 12:00';
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 2
           view            | price
---------------------------+-------
 what we know now          | 18.00
 what we believed on 5 May | 20.00
(2 rows)

ROLLBACK
```

No price is ever overwritten. A correction ends the recording period of the old row and adds a new one. Banks, insurers and payroll systems need this. For most others, it would be unnecessary effort.

## Storing every change

`stock_movements` does not store the state, but the *events* that led to it. The stock is their sum:

```sql
SELECT moved_at::date AS day, reason, change,
       sum(change) OVER (ORDER BY moved_at, movement_id) AS stock_after
FROM stock_movements
WHERE book_id = 9
ORDER BY moved_at, movement_id;
```

```text
    day     |  reason  | change | stock_after
------------+----------+--------+-------------
 2025-01-01 | purchase |     16 |          16
 2025-04-11 | sale     |     -1 |          15
 2025-04-12 | return   |      1 |          16
 2025-05-06 | sale     |     -1 |          15
(4 rows)
```

Nothing is lost, and each state in the past can be calculated. Accounting has worked in this way for centuries. A mistake is not erased, but corrected by an opposite entry.

If a whole application is built on this principle, it is called **event sourcing**. This is powerful, but demanding: old events must remain readable for ever, and the current state has to be maintained separately. Use the idea for the parts in which the course of events matters, such as money and stock, and not for everything.

## Audit logs

An audit log records who changed which row, when, and from what to what. It is usually filled by a trigger, so that no change can escape:

| changed_at | changed_by | table_name | row_id | old_row | new_row |
|---|---|---|---|---|---|
| 2025-08-01 10:12 | marcus | customers | 2 | `{"city": "London"}` | `{"city": "Leeds"}` |

One general table with `jsonb` columns is enough for all audited tables. [Module 16](../16-functions-procedures-and-triggers/04-triggers.md#an-audit-log-for-any-table) builds the trigger, and [Module 24](../24-security/04-encryption-and-auditing.md#auditing-who-did-what) discusses the requirements for security. Keep in mind:

- The log grows quickly. Partition it by month, and decide how long to keep it.
- It contains personal data, and is subject to the same rules on deletion.
- Revoke the right to change or delete rows in it.
- The database knows only the user of the connection. The application must pass on the name of the real person.

## Soft deletes

In place of `DELETE`, the row is marked: `deleted_at timestamptz`, with `NULL` for active rows. The advantages are obvious: restoring is simple, and references remain valid. The disadvantages show up later:

```sql
BEGIN;
CREATE TEMP TABLE members (
    member_id  int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    email      text NOT NULL,
    deleted_at timestamptz
);
CREATE UNIQUE INDEX members_active_email ON members (email) WHERE deleted_at IS NULL;
CREATE TEMP VIEW active_members AS SELECT member_id, email FROM members WHERE deleted_at IS NULL;

INSERT INTO members (email) VALUES ('asha@example.com'), ('ben@example.com');
UPDATE members SET deleted_at = now() WHERE email = 'asha@example.com';
INSERT INTO members (email) VALUES ('asha@example.com');

SELECT * FROM active_members ORDER BY member_id;
SELECT count(*) AS all_rows FROM members;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE INDEX
CREATE VIEW
INSERT 0 2
UPDATE 1
INSERT 0 1
 member_id |      email
-----------+------------------
         2 | ben@example.com
         3 | asha@example.com
(2 rows)

 all_rows
----------
        3
(1 row)

ROLLBACK
```

- **Every query** must exclude the deleted rows. If one is forgotten, deleted customers appear in a report. A view helps, provided that everyone uses it.
- **Unique constraints** must become partial indexes. Otherwise nobody can register again with the same address.
- **Foreign keys do not help any more.** The parent still exists, so new rows can refer to a deleted customer. Deleting children in a cascade must be programmed.
- **The table grows**, although most of its rows are no longer needed.
- **Personal data** is not deleted. If a person requests deletion under data protection law, a mark is not enough.

### Alternatives

| Alternative | Suits |
|---|---|
| Really delete, and move the row into an archive table ([DELETE and TRUNCATE](../12-modifying-data/03-delete-and-truncate.md#archiving)) | Restoring is rare |
| A status that means something: `cancelled`, `closed` | It is a state in the business, not a deletion |
| Remove the personal data and keep the row | Orders must be kept, but the person forgotten |
| Really delete, with backups for emergencies | Unimportant data |

The second is often the most honest. Orders are not deleted, but cancelled. Accounts are closed. Products are discontinued. Ask what "delete" means to the user, and the right model usually follows.

```mermaid
flowchart TD
    A["The user clicks 'delete'"] --> B{"Is it really a change of state?"}
    B -->|yes| C["Status: cancelled, closed"]
    B -->|no| D{"Must it be possible to undo it?"}
    D -->|no| E["DELETE"]
    D -->|"for a few days"| F["deleted_at, and a job<br/>that deletes later"]
    D -->|"rarely"| G["Archive table"]
```

A combination that has proved useful is `deleted_at` as a recycle bin, with a job that really deletes the rows after 30 days.

## Differences in other databases

- **SQL Server** and **MariaDB** have *system-versioned* tables, defined in the SQL standard. The database keeps old versions by itself, and `FOR SYSTEM_TIME AS OF` queries them. PostgreSQL does not have this built in. Triggers or extensions such as `temporal_tables` provide it.
- **Oracle** offers Flashback queries.

## Common mistakes

- **Overwriting values that will be needed later**, such as prices, addresses and tax rates.
- **Periods that include their end**, so that a day belongs to two of them.
- **`updated_at` as a history.** It says that something changed, but not what.
- **Soft deletes for all tables** as a precaution.
- **Forgetting the unique constraint** when introducing `deleted_at`.
- **Mixing up valid time and recorded time.**

## Interview questions

<details>
<summary><strong>1. How would you store prices so that the price on any past day can be found?</strong></summary>

In a table with product, price and period of validity, with the start included and the end excluded, and an exclusion constraint against overlaps. The query looks for the row whose period contains the day. In addition, the price paid is copied into the order item, as orders must not depend on later corrections.

</details>

<details>
<summary><strong>2. What are the disadvantages of soft deletes?</strong></summary>

All queries need a filter, unique constraints have to be partial, foreign keys no longer protect against references to deleted rows, the table grows, and data protection rules may demand real deletion. Alternatives are a meaningful status, an archive table, or removing the personal data only.

</details>

<details>
<summary><strong>3. What is a bitemporal table?</strong></summary>

A table with two periods for each row: when the fact was valid in reality, and when it was recorded in the database. You can thus answer not only "what applied on 15 April?" but also "what did we believe on 5 May about 15 April?". It is needed where corrections must remain traceable.

</details>

<details>
<summary><strong>4. How do you implement an audit log?</strong></summary>

With a trigger on each audited table, which writes the time, the user, the operation, and the old and new row as `jsonb` into a log table. The application sets the actual user for the transaction. The log should be protected against changes, partitioned by time, and have a defined retention period.

</details>

## Exercises

**1.** For each order item of book 2, compare the price paid with the price in `price_history` on the day of the order.

<details>
<summary>Show answer</summary>

```sql
SELECT o.order_id, o.ordered_at::date AS day, oi.unit_price AS paid, h.price AS list_price
FROM order_items AS oi
JOIN orders AS o ON o.order_id = oi.order_id
JOIN price_history AS h
  ON h.book_id = oi.book_id
 AND h.valid_from <= o.ordered_at::date
 AND (h.valid_to > o.ordered_at::date OR h.valid_to IS NULL)
WHERE oi.book_id = 2
ORDER BY o.order_id;
```

```text
 order_id |    day     | paid  | list_price
----------+------------+-------+------------
        1 | 2025-03-02 | 29.99 |      29.99
        6 | 2025-05-06 | 34.50 |      34.50
       10 | 2025-06-21 | 34.50 |      34.50
       14 | 2025-07-22 | 34.50 |      34.50
(4 rows)
```

The prices agree. In a real shop, they could differ because of discounts, which is another reason to store the price paid.

</details>

**2.** Calculate `valid_to` for all periods of `price_history` from `valid_from` alone, and check whether it agrees with the stored value.

<details>
<summary>Show answer</summary>

```sql
SELECT count(*) AS periods,
       count(*) FILTER (WHERE valid_to IS DISTINCT FROM next_start) AS deviations
FROM (
    SELECT valid_to, lead(valid_from) OVER (PARTITION BY book_id ORDER BY valid_from) AS next_start
    FROM price_history
) AS p;
```

```text
 periods | deviations
---------+------------
      15 |          0
(1 row)
```

The stored column is redundant here, and correct.

</details>

**3.** A customer asks for their account to be deleted. Tax law requires orders to be kept for ten years. How do you solve this?

<details>
<summary>Show answer</summary>

Keep the orders and remove the reference to the person: overwrite the name, email and address in the customer row with neutral values, or set `customer_id` in the orders to `NULL` and delete the customer row. What the invoice must contain by law should be stored with the invoice itself, and deleted after the period has ended. Also consider reviews, logs, audit tables and backups.

</details>

## Summary

- Decide which question about the past must be answered, and choose the pattern accordingly.
- Periods include their start and exclude their end. Prevent overlaps with a constraint.
- Valid time and recorded time are two different things.
- Money and stock deserve a list of changes, not only a current value.
- Soft deletes have hidden costs. Often a meaningful status or an archive is better.

---

Previous: [Hierarchies and Polymorphic Relationships](06-hierarchies-and-polymorphic-relationships.md) | [Module 13 contents](README.md) | Next: [Star Schemas and Analytics](08-star-schemas-and-analytics.md)
