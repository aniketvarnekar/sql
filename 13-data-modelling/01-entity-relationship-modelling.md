# Entity-Relationship Modelling

Previous: [Bulk Loading with COPY](../12-modifying-data/06-bulk-loading-with-copy.md) | [Module 13 contents](README.md) | Next: [Functional Dependencies](02-functional-dependencies.md)

You know how to create tables. But which ones? A database design begins with a conversation, not with `CREATE TABLE`. In this chapter you turn a description in ordinary language into a diagram, and the diagram into tables.

**You will learn to:**

- find entities, attributes and relationships in a description
- ask the questions that decide the design
- read and draw an entity-relationship diagram
- translate each kind of relationship into tables

## From description to model

The bookstore wants to organise events. The manager says:

> "We hold readings in several venues. Each event has one or more of our authors. Customers can register, and we want to know afterwards who actually came. A venue has a limited number of seats."

Read the text three times:

1. **Nouns** suggest *entities*: things you want to store information about. Event, venue, author, customer.
2. **Properties** suggest *attributes*: name of the venue, number of seats, start time.
3. **Verbs** suggest *relationships*: an event *takes place in* a venue, authors *appear at* it, customers *register for* it.

Not every noun is an entity. "Seats" sounds like one, but here it is only a number. It would become an entity if customers could choose a particular seat. Ask: *does it have properties of its own that we need?*

## Asking the right questions

For each relationship, ask two questions in each direction: **how many at most**, and **how many at least**?

| Question | Answer | Consequence |
|---|---|---|
| In how many venues does an event take place? | Exactly one | Reference in `events`, `NOT NULL` |
| How many events can a venue have? | Any number, or none yet | Nothing to enforce |
| How many authors appear at an event? | One or more | Junction table |
| At how many events can an author appear? | Any number | Same junction table |
| Can a customer register twice? | No | Unique combination |
| What do we know about a registration? | When, and whether the person came | Attributes *of the relationship* |

"At most" decides the structure. "At least" decides between `NULL` and `NOT NULL`.

Also ask about time and exceptions. Can a venue change its number of seats later? What happens to registrations if an event is cancelled? Can someone register without being a customer? Every question you ask now saves a migration later.

## The diagram

An **entity-relationship diagram**, or ER diagram, shows entities as boxes and relationships as lines. The most common notation is called *crow's foot*, after the fork that stands for "many":

![Four symbols show exactly one, zero or one, one or more, and zero or more.](images/cardinality-notation.svg)

*Figure 1. The symbol nearest to an entity says how many of it there are.*

The events, as a diagram:

```mermaid
erDiagram
    VENUES ||--o{ EVENTS : hosts
    EVENTS ||--|{ EVENT_AUTHORS : has
    AUTHORS ||--o{ EVENT_AUTHORS : "appears at"
    EVENTS ||--o{ REGISTRATIONS : receives
    CUSTOMERS ||--o{ REGISTRATIONS : makes
    VENUES {
        bigint venue_id PK
        text name
        int seats
    }
    EVENTS {
        bigint event_id PK
        bigint venue_id FK
        text title
        timestamptz starts_at
    }
    REGISTRATIONS {
        bigint event_id PK, FK
        int customer_id PK, FK
        timestamptz registered_at
        boolean attended
    }
```

The diagram is written in Mermaid, which GitHub displays directly. It lives in the repository next to the code, and changes to it can be reviewed like any other change.

Three levels of detail are often distinguished:

| Model | Contains | For |
|---|---|---|
| Conceptual | Entities and relationships only | Talking to the people who know the business |
| Logical | Attributes, keys and normal forms ([chapter 3](03-first-to-third-normal-form.md)) | Designers, independent of the database system |
| Physical | Types, indexes, partitions | The implementation in PostgreSQL |

For a small project, one diagram is enough. But it is worth starting *without* types, so that the conversation stays with the subject.

## From diagram to tables

| Relationship | Implementation |
|---|---|
| One to many | Foreign key in the table on the "many" side |
| Many to many | Junction table with two foreign keys |
| Many to many with attributes | The same, with additional columns |
| One to one | Foreign key with `UNIQUE`, or a shared primary key |
| Required on the "one" side | `NOT NULL` on the foreign key |
| "At least one" on the "many" side | Cannot be expressed by a simple constraint. Check in the application |

```sql
BEGIN;
CREATE TABLE venues (
    venue_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name     text NOT NULL UNIQUE,
    seats    int NOT NULL CHECK (seats > 0)
);
CREATE TABLE events (
    event_id  bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    venue_id  bigint NOT NULL REFERENCES venues,
    title     text NOT NULL,
    starts_at timestamptz NOT NULL,
    UNIQUE (venue_id, starts_at)
);
CREATE TABLE event_authors (
    event_id  bigint NOT NULL REFERENCES events ON DELETE CASCADE,
    author_id int NOT NULL REFERENCES authors,
    PRIMARY KEY (event_id, author_id)
);
CREATE TABLE registrations (
    event_id      bigint NOT NULL REFERENCES events,
    customer_id   int NOT NULL REFERENCES customers,
    registered_at timestamptz NOT NULL DEFAULT now(),
    attended      boolean,
    PRIMARY KEY (event_id, customer_id)
);

INSERT INTO venues (name, seats) VALUES ('Shop', 30), ('Town Hall', 200);
INSERT INTO events (venue_id, title, starts_at)
VALUES (1, 'Kyoto in Winter', '2025-09-12 18:00+00'), (2, 'Crime Night', '2025-10-02 19:00+00');
INSERT INTO event_authors VALUES (1, 6), (2, 1), (2, 5);
INSERT INTO registrations (event_id, customer_id) VALUES (1, 3), (1, 8), (2, 1);

SELECT e.title, v.name AS venue, v.seats - count(r.customer_id) AS free_seats
FROM events AS e
JOIN venues AS v ON v.venue_id = e.venue_id
LEFT JOIN registrations AS r ON r.event_id = e.event_id
GROUP BY e.event_id, v.venue_id
ORDER BY e.starts_at;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
CREATE TABLE
CREATE TABLE
INSERT 0 2
INSERT 0 2
INSERT 0 3
INSERT 0 3
      title      |   venue   | free_seats
-----------------+-----------+------------
 Kyoto in Winter | Shop      |         28
 Crime Night     | Town Hall |        199
(2 rows)

ROLLBACK
```

Compare this with the manager's description. `attended` allows `NULL`, which means "not known yet", and is a deliberate decision. The constraint on `(venue_id, starts_at)` only prevents two events from starting at the same venue at exactly the same time. For real protection against overlaps, use an [exclusion constraint](../11-tables-and-constraints/05-exclusion-constraints.md).

Test a model with the questions that the application will ask: which events are fully booked? Who came more than three times? If a question cannot be answered, something is missing.

## Special cases

### One to one

Two tables with exactly one row each for the same thing are often just one table that has been split without need. Good reasons for splitting are:

- a part that exists only for a few rows, such as company data for business customers
- confidential columns with different access rights
- large columns that are seldom needed

```sql
BEGIN;
CREATE TABLE business_details (
    customer_id  int PRIMARY KEY REFERENCES customers ON DELETE CASCADE,
    company_name text NOT NULL,
    tax_number   text NOT NULL UNIQUE
);
INSERT INTO business_details VALUES (2, 'Carter Ltd', 'GB123');
SELECT count(*) AS customers, count(d.customer_id) AS businesses
FROM customers AS c
LEFT JOIN business_details AS d ON d.customer_id = c.customer_id;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
 customers | businesses
-----------+------------
        10 |          1
(1 row)

ROLLBACK
```

The primary key is a foreign key at the same time, so there can be at most one row per customer.

### Dependent entities

Order items exist only as part of an order. Such *weak entities* take the key of their parent into their own: `(order_id, book_id)`. The foreign key usually has `ON DELETE CASCADE`.

### Several relationships between the same entities

An order can have a billing address and a delivery address. These are two relationships, and two columns: `billing_address_id` and `delivery_address_id`. Name the column after its *role*, not only after the table.

### Facts at a point in time

If a customer moves house, should old orders show the new address? No, because the parcel went to the old one. Store a copy of the address with the order. `unit_price` in `order_items` exists for the same reason. This is not redundancy, but a different fact: "the price at the time" is not "the price now".

## Differences in other databases

The method does not depend on the system. Many tools can draw a diagram from an existing database, for example DBeaver, pgAdmin and DataGrip. This is a good way to get to know an unfamiliar schema.

## Common mistakes

- **Starting with screens.** A form often mixes several entities. Tables should follow the subject, not the user interface.
- **Lists in columns**, such as `author1`, `author2`, `author3`. That is a many-to-many relationship.
- **Forgetting that a relationship can have attributes.** "When did they register?" belongs in the junction table.
- **Modelling for every conceivable future.** Design for the requirements you have, in such a way that it can be extended.
- **Not asking about exceptions.** "Always" and "never" deserve a second question.

## Interview questions

<details>
<summary><strong>1. How do you design a database from a set of requirements?</strong></summary>

Find the entities, their attributes and relationships. For each relationship, clarify the maximum and minimum in both directions. Draw a diagram and discuss it with the people who know the subject. Translate it into tables with keys and constraints, check the normal forms, and test it against the queries the application needs. Only then think about indexes.

</details>

<details>
<summary><strong>2. How do you implement a many-to-many relationship?</strong></summary>

With a junction table that contains the keys of both tables as foreign keys. The combination is the primary key, if a pair may occur only once. Attributes of the relationship, such as a date or a role, become additional columns. An index starting with the second column supports searches from the other side.

</details>

<details>
<summary><strong>3. When is something an attribute, and when an entity?</strong></summary>

It is an entity if it has properties of its own, is referred to by several others, or must exist independently. A city is an attribute as long as you only print it. If you store its population or a delivery fee per city, it becomes an entity.

</details>

<details>
<summary><strong>4. When does a one-to-one relationship make sense?</strong></summary>

If the second part is optional and exists only for some rows, needs different access rights, or contains large, rarely used data. Otherwise, a single table is simpler. A one-to-one relationship is implemented with a shared primary key, or with a unique foreign key.

</details>

## Exercises

**1.** A school says: "Each course is taught by one teacher. Students enrol in courses and receive a grade at the end. A course can require others to be completed first." List the tables with their keys.

<details>
<summary>Show answer</summary>

- `teachers (teacher_id, name)`
- `students (student_id, name)`
- `courses (course_id, title, teacher_id)`
- `enrolments (student_id, course_id, grade)` with the primary key `(student_id, course_id)`, and `grade` empty until the end
- `course_requirements (course_id, required_course_id)` with both as the primary key, and a check that they differ

The last one is a many-to-many relationship of a table with itself. Worth asking: can a student repeat a course? Then the key of `enrolments` also needs the term.

</details>

**2.** Look at the bookstore schema. Which relationships are many-to-many, and which junction tables have attributes of their own?

<details>
<summary>Show answer</summary>

- Books and authors, through `book_authors`, with no attributes
- Orders and books, through `order_items`, with `quantity` and `unit_price`
- Customers and books, through `reviews`, with rating, comment and date

`reviews` has its own `review_id`, but is a junction table in nature. The unique constraint on `(book_id, customer_id)` shows this.

</details>

**3.** The order in which authors appear on the cover should be stored. Where does it belong? Write the change.

<details>
<summary>Show answer</summary>

It is neither a property of the book nor of the author, but of their connection. The existing rows first get a provisional number by `author_id`. The true order must then be entered by someone who has the book:

```sql
BEGIN;
ALTER TABLE book_authors ADD COLUMN position int;
UPDATE book_authors AS ba
SET position = n.position
FROM (
    SELECT book_id, author_id, row_number() OVER (PARTITION BY book_id ORDER BY author_id) AS position
    FROM book_authors
) AS n
WHERE n.book_id = ba.book_id AND n.author_id = ba.author_id;
ALTER TABLE book_authors ALTER COLUMN position SET NOT NULL;
ALTER TABLE book_authors ADD UNIQUE (book_id, position);
SELECT * FROM book_authors WHERE position > 1 ORDER BY book_id;
ROLLBACK;
```

```text
BEGIN
ALTER TABLE
UPDATE 13
ALTER TABLE
ALTER TABLE
 book_id | author_id | position
---------+-----------+----------
       4 |         7 |        2
       9 |         6 |        2
(2 rows)

ROLLBACK
```

</details>

## Summary

- Nouns suggest entities, and verbs relationships. Ask "at most?" and "at least?" in both directions.
- One to many becomes a foreign key, and many to many a junction table, which can have its own attributes.
- Store facts that apply to a point in time as copies.
- Test the model with the questions that the application will ask.

---

Previous: [Bulk Loading with COPY](../12-modifying-data/06-bulk-loading-with-copy.md) | [Module 13 contents](README.md) | Next: [Functional Dependencies](02-functional-dependencies.md)
