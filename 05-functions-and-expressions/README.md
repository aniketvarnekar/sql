# Module 5: Functions and Expressions

Raw columns are rarely exactly what you want to show. This module covers the functions that clean, calculate, convert and format values, one row at a time. It does not try to list every function. It covers those you will need regularly, and the ones that behave unexpectedly.

**Before you start:** complete [Module 4](../04-query-fundamentals/README.md). Chapter 3 builds directly on [Dates, Times and Time Zones](../03-data-types/03-dates-times-and-time-zones.md). A few examples join two tables, which [Module 7](../07-joins/README.md) teaches properly. Until then, read `JOIN ... ON` as "with the matching rows from".

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [String Functions](01-string-functions.md) | Cleaning, cutting, replacing and building text |
| 2 | [Numeric Functions](02-numeric-functions.md) | Rounding, percentages, bands, formatting, random values |
| 3 | [Date and Time Functions](03-date-and-time-functions.md) | Parts and periods, empty periods, ages, formats |
| 4 | [CASE Expressions](04-case-expressions.md) | Conditions that return values, in any clause |
| 5 | [Casting and NULL Functions](05-casting-and-null-functions.md) | Conversions, checking input, `coalesce`, `nullif` |

Chapters 4 and 5 are used throughout the rest of the course. Chapters 1 to 3 can also serve as a reference.

## Quick reference

| I want to | Write |
|---|---|
| Ignore letter case and outer spaces | `lower(trim(x))` |
| Take the part after a separator | `split_part(x, '@', 2)` |
| Join values, skipping missing ones | `concat_ws(', ', a, b, c)` |
| Round a price | `round(x, 2)`, with `x` as `numeric` |
| Calculate a percentage | `round(100.0 * part / nullif(total, 0), 1)` |
| Group by month | `date_trunc('month', t, 'UTC')` |
| Find the last day of the month | `(date_trunc('month', d) + interval '1 month - 1 day')::date` |
| Get a duration in minutes | `extract(epoch FROM t2 - t1) / 60` |
| Print a time | `to_char(t, 'YYYY-MM-DD HH24:MI')` |
| Replace a missing value | `coalesce(x, 'none')` |
| Treat an empty string as missing | `nullif(trim(x), '')` |
| Test text before a cast | `pg_input_is_valid(x, 'date')` |

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| `trim(x, 'abc')` and `replace(x, 'abc', '')` | Removes any of the characters from the ends, and removes the whole text anywhere |
| `floor` and `trunc` | Down, and towards zero |
| `greatest` and `max` | Across the columns of a row, and across rows |
| `extract` and `date_trunc` | One component as a number, and the start of the period |
| `MM` and `MI` | Months, and minutes |
| `age(a, b)` and `a - b` | Years, months and days, and an exact number of days |
| `coalesce` and `nullif` | Replaces `NULL`, and creates it |
| Cast and `to_date` | Reads the standard form, and reads the form you specify |

## Check yourself

1. Why does `ltrim('www.wow.example', 'www.')` remove too much?
2. What do `floor`, `ceil`, `trunc` and `round` give for -2.5?
3. How do you make a weekly report show weeks without orders?
4. What is wrong with `to_char(t, 'HH24:MM')`?
5. Why must a `CASE` in an `UPDATE` have an `ELSE`?
6. When is replacing `NULL` with 0 a mistake?

[Back to course contents](../README.md) | Previous: [Module 4, Query Fundamentals](../04-query-fundamentals/README.md) | Next: [Module 6, Aggregation](../06-aggregation/README.md)
