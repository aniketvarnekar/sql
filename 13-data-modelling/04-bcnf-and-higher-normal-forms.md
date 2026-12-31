# BCNF and Higher Normal Forms

Previous: [First to Third Normal Form](03-first-to-third-normal-form.md) | [Module 13 contents](README.md) | Next: [Denormalisation](05-denormalisation.md)

Third normal form is enough for most tables. A few cases remain in which redundancy survives, and they are easy to recognise once you have seen them. This chapter explains Boyce-Codd normal form and the fourth and fifth forms with small examples, and says how far you should go in practice.

**You will learn to:**

- recognise tables that are in third normal form, but not in BCNF
- keep a rule that would be lost in the split
- separate independent facts
- decide how much normalisation is enough

## Boyce-Codd normal form

The definition is shorter than that of third normal form, and stricter:

**For every dependency X → Y that is not trivial, X is a superkey.**

In other words, only keys may determine anything. Third normal form permits one exception: Y may be part of a candidate key. The difference appears only in tables with several *overlapping* candidate keys.

An example. A tutoring school has these rules:

- Each teacher teaches only one subject: `teacher → subject`
- For each subject, a student has only one teacher: `(student, subject) → teacher`

| student | subject | teacher |
|---|---|---|
| Mia | Maths | Reed |
| Mia | Physics | Weiss |
| Noah | Maths | Reed |
| Olga | Maths | Novak |

The candidate keys are `(student, subject)` and `(student, teacher)`. Every column belongs to some candidate key, so there are no non-key columns at all, and the table is in third normal form. Still, "Reed teaches Maths" is stored twice. The reason is that `teacher` determines `subject` without being a key.

The BCNF split is:

- `teachers (teacher, subject)` with the key `teacher`
- `lessons (student, teacher)` with the key `(student, teacher)`

"Reed teaches Maths" is now stored once.

### The price: a rule is lost

Does the split still enforce that a student has only one teacher per subject? Try it:

```sql
BEGIN;
CREATE TEMP TABLE teachers (teacher text PRIMARY KEY, subject text NOT NULL);
CREATE TEMP TABLE lessons (student text, teacher text REFERENCES teachers, PRIMARY KEY (student, teacher));
INSERT INTO teachers VALUES ('Reed', 'Maths'), ('Novak', 'Maths'), ('Weiss', 'Physics');
INSERT INTO lessons VALUES ('Mia', 'Reed'), ('Mia', 'Novak');

SELECT student, subject, array_agg(teacher ORDER BY teacher) AS teachers
FROM lessons
JOIN teachers USING (teacher)
GROUP BY student, subject
HAVING count(*) > 1;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
INSERT 0 3
INSERT 0 2
 student | subject |   teachers
---------+---------+--------------
 Mia     | Maths   | {Novak,Reed}
(1 row)

ROLLBACK
```

Mia has two teachers for Maths, and no constraint objects. The rule covers two tables, and an ordinary constraint cannot do that. This is a known property of BCNF: the split is always possible without loss of data, but not always without loss of a dependency. Third normal form can always preserve both.

### Having both

There is a solution that is not in most textbooks. Keep the subject in `lessons`, and let a **composite foreign key** guarantee that it is correct:

```sql
BEGIN;
CREATE TEMP TABLE teachers (
    teacher text PRIMARY KEY,
    subject text NOT NULL,
    UNIQUE (teacher, subject)
);
CREATE TEMP TABLE lessons (
    student text,
    subject text,
    teacher text NOT NULL,
    PRIMARY KEY (student, subject),
    FOREIGN KEY (teacher, subject) REFERENCES teachers (teacher, subject) ON UPDATE CASCADE
);
INSERT INTO teachers VALUES ('Reed', 'Maths'), ('Novak', 'Maths'), ('Weiss', 'Physics');
INSERT INTO lessons VALUES ('Mia', 'Maths', 'Reed'), ('Noah', 'Maths', 'Reed');
SAVEPOINT s;
INSERT INTO lessons VALUES ('Mia', 'Maths', 'Novak');
ROLLBACK TO s;
INSERT INTO lessons VALUES ('Olga', 'Physics', 'Reed');
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
INSERT 0 3
INSERT 0 2
SAVEPOINT
ERROR:  duplicate key value violates unique constraint "lessons_pkey"
DETAIL:  Key (student, subject)=(Mia, Maths) already exists.
ROLLBACK
ERROR:  insert or update on table "lessons" violates foreign key constraint "lessons_teacher_subject_fkey"
DETAIL:  Key (teacher, subject)=(Reed, Physics) is not present in table "teachers".
ROLLBACK
```

Both rules are enforced. A second Maths teacher for Mia violates the primary key, and a wrong subject for Reed violates the foreign key. The subject is stored redundantly, but **cannot be contradictory**. That is what matters. Redundancy guarded by a constraint is harmless.

## Fourth normal form

The next problem has nothing to do with functional dependencies. A table records which skills and which languages a person has:

![Two independent facts in one table need all combinations. In two tables, each fact is stored once.](images/independent-facts.svg)

*Figure 1. Skills and languages have nothing to do with each other.*

Yuki has two skills and three languages. The two facts are **independent**. If they are in one table, every combination must be present. Otherwise it would look as if Yuki spoke French only when programming in Java. This is called a *multivalued dependency*, written `person →→ skill`.

**Fourth normal form: a table does not contain two independent multivalued facts about the same thing.** The remedy is one table for each fact.

You can test whether a table contains only combinations of two independent facts:

```sql
WITH profile (person, skill, language) AS (
    VALUES ('Yuki', 'SQL', 'English'), ('Yuki', 'SQL', 'Japanese'), ('Yuki', 'SQL', 'French'),
           ('Yuki', 'Java', 'English'), ('Yuki', 'Java', 'Japanese'), ('Yuki', 'Java', 'French'),
           ('Amara', 'Go', 'French')
)
SELECT person, count(DISTINCT skill) AS skills, count(DISTINCT language) AS languages, count(*) AS rows_stored,
       count(*) = count(DISTINCT skill) * count(DISTINCT language) AS all_combinations
FROM profile
GROUP BY person
ORDER BY person;
```

```text
 person | skills | languages | rows_stored | all_combinations
--------+--------+-----------+-------------+------------------
 Amara  |      1 |         1 |           1 | t
 Yuki   |      2 |         3 |           6 | t
(2 rows)
```

If `all_combinations` is true for everyone, the facts are probably independent. Again, only the subject can tell you for certain. If the table meant "programs in this language on this project", the combination itself would be the fact, and one table with three columns would be correct.

This mistake usually arises when two junction tables are merged to save one. It also produces the [row multiplication](../07-joins/07-join-pitfalls-and-row-multiplication.md) known from joins, this time in stored form.

## Fifth normal form

Fifth normal form concerns facts about *three* things that can be split into three pairs, but not into two. Consider which agent sells which product for which company. Suppose that this rule applies:

> If an agent represents a company, and the company makes a product, and the agent sells that kind of product, then the agent sells it for that company.

Then the table with three columns can be derived from three tables with pairs, and should be replaced by them. If the rule does *not* apply, the split invents rows:

```sql
WITH sales (agent, company, product) AS (
    VALUES ('Ana', 'Acme', 'pens'), ('Ana', 'Birch', 'ink'), ('Ben', 'Acme', 'ink')
),
agent_company AS (SELECT DISTINCT agent, company FROM sales),
company_product AS (SELECT DISTINCT company, product FROM sales),
agent_product AS (SELECT DISTINCT agent, product FROM sales)
SELECT agent, company, product, (agent, company, product) IN (TABLE sales) AS really_true
FROM agent_company
JOIN company_product USING (company)
JOIN agent_product USING (agent, product)
ORDER BY agent, company, product;
```

```text
 agent | company | product | really_true
-------+---------+---------+-------------
 Ana   | Acme    | ink     | f
 Ana   | Acme    | pens    | t
 Ana   | Birch   | ink     | t
 Ben   | Acme    | ink     | t
(4 rows)
```

The join claims that Ana sells ink for Acme, which is not in the original table. So here the three columns belong together, and the table is already in fifth normal form.

The practical lesson is to be careful when you take a relationship between three things apart. "Who supplies what to which project" is usually *one* fact.

## Overview

| Form | Requirement | Violated by |
|---|---|---|
| 1NF | Single values, a key | Lists in a column, `phone1`, `phone2` |
| 2NF | No dependency on part of a key | `title` in the order items |
| 3NF | No dependency on a non-key column | `city` in the orders |
| BCNF | Only keys determine anything | `teacher → subject` in the lessons |
| 4NF | No two independent multivalued facts | Skills and languages in one table |
| 5NF | Cannot be split further without loss, except along its keys | Three pairs stored as a triple |

Two others are mentioned now and then. **Sixth normal form** splits a table until each has a key and at most one other column. It is used in some systems with a complete history. **Domain-key normal form** is a theoretical ideal, in which every rule follows from keys and data types.

## How far should you go?

```mermaid
flowchart TD
    A["Write down the dependencies"] --> B["Design in third normal form"]
    B --> C{"Does a non-key<br/>determine something?"}
    C -->|yes| D["BCNF, or keep it<br/>with a composite foreign key"]
    C -->|no| E{"Two independent lists<br/>in one table?"}
    D --> E
    E -->|yes| F["One table each"]
    E -->|no| G["Done"]
    F --> G
```

Aim for BCNF as the normal case. It takes no more work than third normal form, since a careful design with one table per entity and one per relationship reaches it nearly always. Fourth normal form follows if you never combine two junction tables. You will hardly ever need fifth.

Leaving a normal form is a decision that can be right. The next chapter is about that.

## Differences in other databases

Composite foreign keys are supported by all major systems, so the solution shown above works elsewhere too. Not all have `ON UPDATE CASCADE`. Oracle does not.

## Common mistakes

- **Considering only the primary key** and overlooking other candidate keys.
- **Splitting to BCNF and losing a rule** without noticing.
- **Joining two junction tables into one** to save a join.
- **Splitting three-way relationships into pairs** without checking the meaning.

## Interview questions

<details>
<summary><strong>1. What is the difference between third normal form and BCNF?</strong></summary>

BCNF requires every determinant to be a superkey. Third normal form allows an exception if the dependent column is part of a candidate key. They differ only for tables with overlapping candidate keys. A BCNF split is always lossless, but may not preserve all dependencies.

</details>

<details>
<summary><strong>2. Give an example of a table in third normal form but not in BCNF.</strong></summary>

`(student, subject, teacher)`, where each teacher teaches one subject and each student has one teacher per subject. The keys are `(student, subject)` and `(student, teacher)`. `teacher → subject` holds, but `teacher` is not a key. Third normal form allows it because `subject` is part of a key.

</details>

<details>
<summary><strong>3. What does fourth normal form prevent?</strong></summary>

Two independent multivalued facts in one table, such as the skills and the languages of a person. They would have to be stored in all combinations. The solution is a separate table for each.

</details>

<details>
<summary><strong>4. Which normal form do you aim for in practice?</strong></summary>

Third normal form or BCNF for transactional systems. They remove practically all redundancy. Denormalisation is done afterwards, deliberately and for measured reasons. Analytical systems often use star schemas, whose dimensions are intentionally not normalised.

</details>

## Exercises

**1.** A table `shipments (parcel_id, postcode, city, street)` has the rules `parcel_id → postcode, street` and `postcode → city`. Which normal form does it satisfy? Would you split it?

<details>
<summary>Show answer</summary>

Second, but not third. In theory, `postcodes (postcode, city)` should be separate. In practice, addresses are usually left together. They are stored as they were printed on the label, do not change afterwards, and in many countries a postcode does not determine a single city. This is an example of a dependency that seems obvious but is not a rule.

</details>

**2.** Which rows would have to be added if Amara, who knows Go and speaks French, learns SQL? Compare one table and two.

<details>
<summary>Show answer</summary>

In one table, `(Amara, SQL, French)`, that is, one row for each of their languages. In two tables, one row `(Amara, SQL)` in `skills`, regardless of the number of languages.

</details>

**3.** An order item refers to a product and the warehouse from which it is delivered. Each product is stored in only one warehouse. Is `order_items (order_id, product_id, warehouse_id, quantity)` in BCNF? What if a product can be in several warehouses?

<details>
<summary>Show answer</summary>

If each product is in one warehouse, `product_id → warehouse_id` holds, and `product_id` is not a key. It is a partial dependency, and even second normal form is violated. The warehouse belongs in `products`. If a product can be in several warehouses, the item must state which one was used. Then the table is in BCNF. The same columns can be right or wrong, depending on the rules.

</details>

## Summary

- BCNF: only keys determine other columns.
- The split into BCNF can lose a rule. A composite foreign key can preserve it.
- Fourth normal form: do not mix independent lists.
- Fifth: do not take apart what is true only as a whole.
- BCNF is a good target for ordinary applications.

---

Previous: [First to Third Normal Form](03-first-to-third-normal-form.md) | [Module 13 contents](README.md) | Next: [Denormalisation](05-denormalisation.md)
