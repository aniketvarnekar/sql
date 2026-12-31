# First to Third Normal Form

Previous: [Functional Dependencies](02-functional-dependencies.md) | [Module 13 contents](README.md) | Next: [BCNF and Higher Normal Forms](04-bcnf-and-higher-normal-forms.md)

Many databases begin life as a spreadsheet with one row per sale and everything in it. It works until a customer moves and half of their rows show the old address. **Normalisation** is the procedure that turns such a table into several, so that each fact is stored once. The goal is not tidiness. It is that the data *cannot* contradict itself.

**You will learn to:**

- recognise the three anomalies caused by redundancy
- bring a table into first, second and third normal form
- carry out the split with SQL, and prove that nothing was lost
- tell harmful redundancy from values that only look redundant

## What goes wrong

This creates a flat sheet from the bookstore, and then changes the city of a customer in one of its rows:

```sql
BEGIN;
CREATE TEMP TABLE sheet AS
SELECT o.order_id, o.ordered_at::date AS ordered_on, c.customer_id, c.first_name, c.city,
       b.book_id, b.title, oi.quantity, oi.unit_price
FROM orders AS o
JOIN customers AS c ON c.customer_id = o.customer_id
JOIN order_items AS oi ON oi.order_id = o.order_id
JOIN books AS b ON b.book_id = oi.book_id;

UPDATE sheet SET city = 'Pune' WHERE order_id = 11;
SELECT DISTINCT customer_id, first_name, city FROM sheet WHERE customer_id = 1;
ROLLBACK;
```

```text
BEGIN
SELECT 21
UPDATE 1
 customer_id | first_name |  city
-------------+------------+--------
           1 | Asha       | Mumbai
           1 | Asha       | Pune
(2 rows)

ROLLBACK
```

Where does Asha live? The table gives two answers. Redundancy leads to three kinds of **anomaly**:

| Anomaly | In the sheet |
|---|---|
| **Update** | The city must be changed in many rows. If one is forgotten, the data contradicts itself |
| **Insert** | A customer without an order cannot be stored, since there is no `order_id` |
| **Delete** | If a customer's only order is deleted, we also lose their name and city |

The cause is always the same: the table contains facts about *several* things. Normalisation gives each its own table.

![The sheet is split in two steps, into orders, customers, books and order items.](images/normal-forms.svg)

*Figure 1. From one sheet to four tables.*

## First normal form

**Each column contains a single value, and there are no repeating groups.** Typical violations:

| Violation | Better |
|---|---|
| `tags = 'sql, beginner, sale'` | A table with one row per tag |
| `phone1`, `phone2`, `phone3` | A table with one row per phone number |
| `name = 'Asha Rao, Mumbai'` | Separate columns |

A list in a column makes every question hard: which books have the tag `sale`? You would have to search inside the text, without an index or a foreign key, and `sale` would also be found in `wholesale`. A list can be split with SQL:

```sql
WITH products (product_id, tags) AS (
    VALUES (1, 'sql, beginner, sale'), (2, 'travel')
)
SELECT p.product_id, trim(t.tag) AS tag
FROM products AS p
CROSS JOIN LATERAL string_to_table(p.tags, ',') AS t (tag)
ORDER BY p.product_id, tag;
```

```text
 product_id |   tag
------------+----------
          1 | beginner
          1 | sale
          1 | sql
          2 | travel
(4 rows)
```

What counts as a *single* value depends on use. A date has a day, month and year, but is normally handled as a unit. PostgreSQL arrays and `jsonb` columns deliberately store several values in one column. That is reasonable if the database seldom has to search the parts and never has to link them to other tables, such as for settings of a user interface. If you catch yourself taking the value apart in queries, it should have been a table.

First normal form also requires a key, so that rows can be told apart.

## Second normal form

**First normal form, and no non-key column depends on only part of a candidate key.**

A *non-key column* is one that belongs to no candidate key. The rule can be violated only if a candidate key consists of several columns. The key of the sheet is `(order_id, book_id)`:

- `title` depends only on `book_id`
- `ordered_on`, `customer_id`, `first_name` and `city` depend only on `order_id`
- `quantity` and `unit_price` depend on both

So there are three kinds of fact, and three tables: `books`, `orders` and `order_items`.

## Third normal form

**Second normal form, and no non-key column depends on another non-key column.**

`orders` now contains `order_id`, `ordered_on`, `customer_id`, `first_name` and `city`. The name and city do not describe the order. They describe the customer: `order_id → customer_id → city`. They move to `customers`.

A well-known summary, after William Kent, is that every non-key column must depend on "the key, the whole key, and nothing but the key":

| Phrase | Form |
|---|---|
| The key | First |
| The whole key | Second |
| Nothing but the key | Third |

## Carrying out the split

With `SELECT DISTINCT`, each group of columns becomes a table. Then the parts are joined again, and compared with the original in both directions:

```sql
BEGIN;
CREATE TEMP TABLE sheet AS
SELECT o.order_id, o.ordered_at::date AS ordered_on, c.customer_id, c.first_name, c.city,
       b.book_id, b.title, oi.quantity, oi.unit_price
FROM orders AS o
JOIN customers AS c ON c.customer_id = o.customer_id
JOIN order_items AS oi ON oi.order_id = o.order_id
JOIN books AS b ON b.book_id = oi.book_id;

CREATE TEMP TABLE n_customers AS SELECT DISTINCT customer_id, first_name, city FROM sheet;
CREATE TEMP TABLE n_books AS SELECT DISTINCT book_id, title FROM sheet;
CREATE TEMP TABLE n_orders AS SELECT DISTINCT order_id, ordered_on, customer_id FROM sheet;
CREATE TEMP TABLE n_items AS SELECT order_id, book_id, quantity, unit_price FROM sheet;

ALTER TABLE n_customers ADD PRIMARY KEY (customer_id);
ALTER TABLE n_books ADD PRIMARY KEY (book_id);
ALTER TABLE n_orders ADD PRIMARY KEY (order_id);
ALTER TABLE n_items ADD PRIMARY KEY (order_id, book_id);

CREATE TEMP VIEW rejoined AS
SELECT order_id, ordered_on, customer_id, first_name, city, book_id, title, quantity, unit_price
FROM n_items
JOIN n_orders USING (order_id)
JOIN n_customers USING (customer_id)
JOIN n_books USING (book_id);

SELECT (SELECT count(*) FROM sheet) AS sheet_rows,
       (SELECT count(*) FROM (TABLE sheet EXCEPT TABLE rejoined) AS x) AS missing,
       (SELECT count(*) FROM (TABLE rejoined EXCEPT TABLE sheet) AS y) AS invented;
ROLLBACK;
```

```text
BEGIN
SELECT 21
SELECT 8
SELECT 11
SELECT 12
SELECT 21
ALTER TABLE
ALTER TABLE
ALTER TABLE
ALTER TABLE
CREATE VIEW
 sheet_rows | missing | invented
------------+---------+----------
         21 |       0 |        0
(1 row)

ROLLBACK
```

Nothing is missing, and nothing was invented.

The step with the primary keys is a valuable test. With the contradictory city from the beginning, `SELECT DISTINCT` would return two rows for customer 1, and `ADD PRIMARY KEY` would fail. **The constraint finds the contradictions for you.** In a real migration, this is where you discover how bad the old data is, and somebody has to decide which value is right.

Finally, add the foreign keys. Without them, the tables would be split but not connected.

## What the split achieves

| Before | After |
|---|---|
| A city stored once for each item sold | Once per customer |
| A customer without orders is impossible | A row in `customers` |
| Rules such as `customer_id → city` cannot be enforced | Guaranteed by the primary key |
| No joins needed | Joins, which are fast with indexes |

The number of joins is the usual objection. For ordinary quantities of data it is unfounded, as joining a few rows by primary key takes a fraction of a millisecond. The chapter on [denormalisation](05-denormalisation.md) covers the exceptions.

## Redundant or not?

**Looks redundant, but is not:** `unit_price` in `order_items`. The price in `books` changes, and the price at the time of the sale does not. `book_id → unit_price` does not hold.

**Looks harmless, but is redundant:** a column `line_total` with `quantity * unit_price`, or an `age` next to the `birth_date`. They depend on other columns of the row. Calculate them in the query. `line_total` can also be a [generated column](../11-tables-and-constraints/06-identity-sequences-and-generated-columns.md#generated-columns), which cannot contradict its sources. `age` cannot, because it also depends on today's date.

**Repeated values are not in themselves redundancy.** That `category_id` 6 occurs in many books is normal. It would be redundant if the *name* of category 6 were repeated.

**A surrogate key does not normalise anything.** If you add an `id` to the sheet, the primary key has only one column, and second normal form seems to be satisfied. But `(order_id, book_id)` is still a candidate key, and the definition refers to *all* candidate keys. The redundancy is unchanged.

## Differences in other databases

Normal forms are independent of the system. Data warehouses with column storage, such as BigQuery, ClickHouse or Redshift, work well with wide, denormalised tables, because they are loaded rather than edited ([Star Schemas and Analytics](08-star-schemas-and-analytics.md)).

## Common mistakes

- **Normalising by feeling**, without writing down the dependencies.
- **Splitting too far.** First and last name do not need tables of their own.
- **Turning every text into a lookup table**, even if it depends only on the key.
- **Assuming that an `id` column makes a table normalised.**
- **Removing historical values** because they look redundant.

## Interview questions

<details>
<summary><strong>1. Explain the first three normal forms.</strong></summary>

First: each column holds a single value, there are no repeating groups, and rows have a key. Second: in addition, no non-key column depends on only part of a candidate key. Third: in addition, no non-key column depends on another non-key column. Briefly: the key, the whole key, and nothing but the key.

</details>

<details>
<summary><strong>2. Which problems does normalisation solve?</strong></summary>

Redundancy and the resulting anomalies. Update anomaly: a fact has to be changed in several places and can become contradictory. Insert anomaly: a fact cannot be stored without another. Delete anomaly: deleting one fact removes another too.

</details>

<details>
<summary><strong>3. Is a table with a single-column primary key always in second normal form?</strong></summary>

It is, if this is the only candidate key. If a surrogate key was added while a composite candidate key exists, partial dependencies on that key still violate second normal form.

</details>

<details>
<summary><strong>4. Does storing the price in the order items violate third normal form?</strong></summary>

No. The price at the time of the sale depends on the order and the book together, not on the book alone, whose price changes. It is a separate fact from the current list price.

</details>

## Exercises

**1.** In which normal form is `employees (employee_id, name, department, department_phone)`? Correct it.

<details>
<summary>Show answer</summary>

Second, but not third, because `employee_id → department → department_phone`. Result: `departments (department, phone)`, and `employees (employee_id, name, department)` with a foreign key.

</details>

**2.** A cinema stores `(film, director, screening_time, screen, screen_seats)`, one row per screening. Each film has one director, each screen a fixed number of seats, and a screen shows one film at a time. Find the key and the normal form, and split the table.

<details>
<summary>Show answer</summary>

The key is `(screen, screening_time)`. `screen → screen_seats` is a partial dependency, so the table is only in first normal form. `film → director` is transitive.

- `screens (screen, seats)`
- `films (film, director)`
- `screenings (screen, screening_time, film)`

</details>

**3.** A flat list contains these pairs of customer and city: (1, Mumbai), (1, Pune), (2, London), (2, London), (3, Paris). Write a query that finds all customers with contradictory cities.

<details>
<summary>Show answer</summary>

```sql
WITH list (customer_id, city) AS (
    VALUES (1, 'Mumbai'), (1, 'Pune'), (2, 'London'), (2, 'London'), (3, 'Paris')
)
SELECT customer_id, array_agg(DISTINCT city ORDER BY city) AS cities
FROM list
GROUP BY customer_id
HAVING count(DISTINCT city) > 1;
```

```text
 customer_id |    cities
-------------+---------------
           1 | {Mumbai,Pune}
(1 row)
```

Run such a query for each expected dependency before you split a table with old data.

</details>

## Summary

- Redundancy leads to update, insert and delete anomalies.
- First: single values. Second: the whole key. Third: nothing but the key.
- Split with `SELECT DISTINCT`, add primary and foreign keys, and compare the result with the original.
- The value at a point in time is a fact of its own, and not redundant.

---

Previous: [Functional Dependencies](02-functional-dependencies.md) | [Module 13 contents](README.md) | Next: [BCNF and Higher Normal Forms](04-bcnf-and-higher-normal-forms.md)
