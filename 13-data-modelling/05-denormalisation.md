# Denormalisation

Previous: [BCNF and Higher Normal Forms](04-bcnf-and-higher-normal-forms.md) | [Module 13 contents](README.md) | Next: [Hierarchies and Polymorphic Relationships](06-hierarchies-and-polymorphic-relationships.md)

A page shows the number of likes for each post, and counts a million rows every time it is opened. Would it not be better to store the number? Perhaps. **Denormalisation** means storing something that could be calculated or looked up, in order to read faster. It is not a design error, but a trade. This chapter shows what you gain, what you pay, and how to keep the copy correct.

**You will learn to:**

- judge when denormalisation is justified
- choose between the common techniques
- keep redundant data up to date, and find deviations
- recognise the cost for writing

## First, the alternatives

"Joins are slow" is seldom the real reason. Try these first, in this order:

1. **An index.** It solves the majority of problems without any redundancy ([Module 19](../19-indexes/README.md)).
2. **A better query.** Aggregating before joining, or a lateral join for the latest row ([Top N per Group](../10-query-patterns/01-top-n-per-group.md)).
3. **A cache or a materialised view**, if the result may be a few minutes old ([Module 15](../15-views/03-materialised-views.md)).
4. **Denormalisation**, if a measured problem remains.

```mermaid
flowchart TD
    A["Reading is measurably too slow"] --> B{"Does an index or<br/>a better query help?"}
    B -->|yes| Z["Done, no redundancy"]
    B -->|no| C{"May the result be<br/>slightly out of date?"}
    C -->|yes| D["Materialised view or cache"]
    C -->|no| E{"Is it read far more<br/>often than written?"}
    E -->|yes| F["Store it, update it in the<br/>same transaction, check it regularly"]
    E -->|no| G["Rethink the requirement"]
```

## What it brings, and what it costs

I measured the like counter with 1,000 posts and one million likes. The page looks for the most popular post. For writing, 16 sessions added likes at the same time:

| | Read | Likes per second for *one* popular post |
|---|---|---|
| Count each time | 46 ms | 28,500 |
| Column `likes` in `posts` | 0.3 ms | 4,100 |

Reading became 150 times faster, and writing 7 times slower. The reason for the second is not the additional statement. All 16 sessions want to change the *same row*, and have to queue for its lock. With likes spread over many posts, the loss would be much smaller.

Both numbers depend on the pattern of use. A post is read a thousand times for each like, so the exchange is excellent. For a counter that is changed more often than it is read, it would be a poor one.

## Techniques

### Stored totals

The value of an order is stored in the order. It must be updated in the *same transaction* as the items:

```sql
BEGIN;
ALTER TABLE orders ADD COLUMN total numeric(10, 2);
UPDATE orders AS o
SET total = (SELECT sum(oi.quantity * oi.unit_price) FROM order_items AS oi WHERE oi.order_id = o.order_id);

WITH new_item AS (
    INSERT INTO order_items (order_id, book_id, quantity, unit_price)
    VALUES (13, 1, 2, 12.99)
    RETURNING order_id, quantity * unit_price AS amount
)
UPDATE orders AS o
SET total = o.total + n.amount
FROM new_item AS n
WHERE n.order_id = o.order_id
RETURNING o.order_id, old.total AS before, new.total AS after;
ROLLBACK;
```

```text
BEGIN
ALTER TABLE
UPDATE 14
 order_id | before | after
----------+--------+-------
       13 |   9.99 | 35.97
(1 row)

UPDATE 1
ROLLBACK
```

### A copied column

A list of reviews shows the title of the book. Storing the title in `reviews` would save the join. But if the title is corrected, all copies must change. This pays off only for values that hardly ever change, and seldom even then, because the join by primary key is so cheap.

### A pointer to the latest row

`customers.latest_order_id` replaces the search for the newest order. The foreign key guarantees that the order exists, but *not* that it is the newest, or that it belongs to this customer. A composite foreign key `(customer_id, latest_order_id)` to `orders (customer_id, order_id)` ensures the second.

### Summary tables

One row per book and month, maintained by a job every night. Reports then read a few hundred rows instead of millions. This is the most common form in practice, and leads to [star schemas](08-star-schemas-and-analytics.md).

### Values in an array or JSON

Tags as an array in the row of the article save two joins. In return, there are no foreign keys, and renaming a tag changes many rows. Suitable for data that is always read and written as a whole.

### What is not denormalisation

`unit_price` in the order items and the delivery address in the order are *facts at a point in time*. They must not follow later changes. That is precisely the difference: a denormalised copy has to be updated, and a snapshot must not be.

## Keeping the copy correct

| Method | Advantage | Risk |
|---|---|---|
| [Generated column](../11-tables-and-constraints/06-identity-sequences-and-generated-columns.md#generated-columns) | Always right | Only from the same row |
| Same statement or transaction | Clear and fast | Each program must remember it |
| Trigger ([Module 16](../16-functions-procedures-and-triggers/04-triggers.md#keeping-a-copy-in-step)) | Works for every program | Hidden, slows down each write |
| Materialised view ([Module 15](../15-views/03-materialised-views.md)) | Simple | Out of date between refreshes |
| Nightly job | No effect on writes | Out of date for up to a day |

Choose the highest row in the table that solves your problem.

### Finding deviations

Every redundant value will be wrong at some point, because of a bug, a manual correction or a forgotten program. So for each copy, write a query that compares it with the source, and run it regularly.

The bookstore has such a value. `books.stock` is the sum of all `stock_movements`. This check finds books for which the two disagree:

```sql
BEGIN;
CREATE TEMP VIEW stock_check AS
SELECT b.book_id, b.title, b.stock AS stored, coalesce(sum(m.change), 0) AS calculated
FROM books AS b
LEFT JOIN stock_movements AS m ON m.book_id = b.book_id
GROUP BY b.book_id
HAVING b.stock <> coalesce(sum(m.change), 0);

SELECT count(*) AS deviations FROM stock_check;

UPDATE books SET stock = stock - 3 WHERE book_id = 10;
SELECT * FROM stock_check;

UPDATE books AS b
SET stock = c.calculated
FROM stock_check AS c
WHERE c.book_id = b.book_id;
SELECT count(*) AS deviations FROM stock_check;
ROLLBACK;
```

```text
BEGIN
CREATE VIEW
 deviations
------------
          0
(1 row)

UPDATE 1
 book_id |         title          | stored | calculated
---------+------------------------+--------+------------
      10 | Mountains Without Maps |     17 |         20
(1 row)

UPDATE 1
 deviations
------------
          0
(1 row)

ROLLBACK
```

Someone changed the stock without recording a movement. The query finds the difference, and because the movements are the **source of truth**, the stock can be recalculated. Always define which of two values is the source. Without that, nobody knows which one to believe after a deviation.

### Counters under heavy load

If many sessions change the same counter, write each change as a row of its own, and add them up later:

```sql
BEGIN;
CREATE TEMP TABLE counters (name text PRIMARY KEY, value bigint NOT NULL);
CREATE TEMP TABLE counter_changes (name text NOT NULL, change int NOT NULL);
INSERT INTO counters VALUES ('likes', 1000);
INSERT INTO counter_changes VALUES ('likes', 1), ('likes', 1), ('likes', -1), ('likes', 1);

SELECT c.value + coalesce(sum(d.change), 0) AS current_value
FROM counters AS c
LEFT JOIN counter_changes AS d ON d.name = c.name
GROUP BY c.name;

WITH taken AS (DELETE FROM counter_changes RETURNING name, change)
UPDATE counters AS c
SET value = c.value + t.change
FROM (SELECT name, sum(change) AS change FROM taken GROUP BY name) AS t
WHERE t.name = c.name
RETURNING c.name, c.value;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
INSERT 0 1
INSERT 0 4
 current_value
---------------
          1002
(1 row)

 name  | value
-------+-------
 likes |  1002
(1 row)

UPDATE 1
ROLLBACK
```

Sessions that insert rows do not wait for each other, and a job collects the changes every few seconds. The exact number remains available at any time.

## Tables that are too wide

The opposite of splitting is a table with 200 columns, because "everything belongs to the customer". This also has a price. PostgreSQL stores rows as a whole, so a query for two columns reads the full width, and each update writes a complete new version of the row. If a small part of the columns changes constantly, such as `last_seen_at`, move it into a table of its own with a one-to-one relationship.

## Differences in other databases

- **SQL Server** and **Oracle** have indexed or materialised views that the database keeps up to date with each change. This can replace a hand-written copy. PostgreSQL refreshes materialised views only on command.
- **Document databases** such as MongoDB recommend embedding related data. The same question arises there: who updates the copies?

## Common mistakes

- **Denormalising before measuring**, because joins are said to be slow.
- **No defined source of truth.**
- **Updating the copy in a separate transaction**, or in the application after the commit.
- **No query that checks the copy.**
- **One counter row** that all sessions have to change.
- **Not documenting it.** A comment on the column should say where the value comes from.

## Interview questions

<details>
<summary><strong>1. When would you denormalise?</strong></summary>

When a query is measurably too slow, indexes and a better query are not enough, the data is read much more often than written, and a slightly outdated result from a materialised view or cache is not acceptable. Then I store the value, update it in the same transaction, define the source of truth, and check regularly for deviations.

</details>

<details>
<summary><strong>2. What are the disadvantages of a stored counter?</strong></summary>

Each write also has to change the counter, and sessions that change the same row wait for one another. The counter can deviate from the real number if a program forgets to update it. For heavily used counters, write changes as separate rows and combine them later, or split the counter into several rows.

</details>

<details>
<summary><strong>3. Is the price in the order items a denormalisation?</strong></summary>

No. It is the price at the time of the sale, a separate fact that must not change with the list price. A denormalised value must always equal its source.

</details>

<details>
<summary><strong>4. How do you keep redundant data consistent?</strong></summary>

If possible, with a generated column, which is always right. Otherwise, update both in one transaction, either in the program or with a trigger. Use a relative change such as `total = total + x`, to avoid lost updates. In addition, run a comparison with the source of truth regularly, and have a way to recalculate the values.

</details>

## Exercises

**1.** Write a query that compares a stored column `orders.total` with the items. Add the column as above, damage one value on purpose, and find it.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
ALTER TABLE orders ADD COLUMN total numeric(10, 2);
UPDATE orders AS o
SET total = (SELECT sum(quantity * unit_price) FROM order_items AS oi WHERE oi.order_id = o.order_id);
UPDATE orders SET total = 99 WHERE order_id = 6;

SELECT o.order_id, o.total AS stored, sum(oi.quantity * oi.unit_price) AS calculated
FROM orders AS o
LEFT JOIN order_items AS oi ON oi.order_id = o.order_id
GROUP BY o.order_id
HAVING o.total IS DISTINCT FROM sum(oi.quantity * oi.unit_price);
ROLLBACK;
```

```text
BEGIN
ALTER TABLE
UPDATE 14
UPDATE 1
 order_id | stored | calculated
----------+--------+------------
        6 |  99.00 |      92.48
(1 row)

ROLLBACK
```

`IS DISTINCT FROM` also finds orders without a stored total.

</details>

**2.** For each case, say whether you would denormalise: the number of unread messages in the header of every page; the name of the country in each address; the average rating of a book in the search results.

<details>
<summary>Show answer</summary>

- Unread messages: possibly. First try a partial index on unread messages, because a user usually has only a few, and counting them is then fast enough.
- Name of the country: no. The table of countries is tiny, and the join costs next to nothing.
- Average rating: a good candidate. It is needed for many books at once and changes rarely. Store the sum and the number of ratings, not the average, since both can be updated with simple additions.

</details>

**3.** Why is it wrong to update the counter in the application after the transaction has been committed?

<details>
<summary>Show answer</summary>

If the application stops between the two steps, the counter remains wrong for ever, and nobody notices. In one transaction, both changes are stored or neither is.

</details>

## Summary

- Denormalisation speeds up reading, and costs effort for every write and for correctness.
- First try indexes, better queries and materialised views. Measure.
- Update the copy in the same transaction, define the source of truth, and check for deviations.
- Avoid single rows that everyone wants to change.

---

Previous: [BCNF and Higher Normal Forms](04-bcnf-and-higher-normal-forms.md) | [Module 13 contents](README.md) | Next: [Hierarchies and Polymorphic Relationships](06-hierarchies-and-polymorphic-relationships.md)
