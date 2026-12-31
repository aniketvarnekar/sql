# Module 3: Data Types

A column's type decides which values it accepts, how they sort and compare, and how much space they take. A good choice catches mistakes the moment they happen. A poor one is expensive to change once the table is large and programs depend on it.

**Before you start:** complete [Module 2](../02-relational-model/README.md), especially the chapter on `NULL`. Some examples create a table inside `BEGIN` and `ROLLBACK`, so that nothing is left behind.

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [Numeric Types](01-numeric-types.md) | Integers, exact decimals, floating point, money, rounding |
| 2 | [Text and Collations](02-text-and-collations.md) | `text` and `varchar`, UTF-8, sorting rules, ignoring letter case |
| 3 | [Dates, Times and Time Zones](03-dates-times-and-time-zones.md) | `timestamptz`, conversions, clock changes, filtering by period |
| 4 | [Boolean, UUID and Binary](04-boolean-uuid-and-binary.md) | Flags and states, UUID versions 4 and 7, files and digests |
| 5 | [Enums and Domains](05-enums-and-domains.md) | Fixed lists of values, reusable rules |
| 6 | [Arrays and Composite Types](06-arrays-and-composite-types.md) | Lists in a column, `unnest`, row comparisons |
| 7 | [Range Types](07-range-types.md) | Periods, overlap, preventing double bookings |

Topics 1 to 3 are essential. If you are new to SQL, you can read 4 to 7 later and use the table below until then.

## Quick guide to choosing a type

| You want to store | Use | Avoid |
|---|---|---|
| A primary key | `bigint` identity, or `uuid` | `integer` for tables that keep growing |
| A count | `integer` | |
| Money | `numeric`, with a currency code | `double precision`, `money` |
| A measurement | `double precision` | |
| Any text | `text`, with a `CHECK` if limited | `char(n)`, `varchar(255)` by habit |
| A phone number or postcode | `text` | Any numeric type |
| When something happened | `timestamptz` | `timestamp`, `text` |
| A birthday or due date | `date` | `timestamptz` |
| A future local appointment | `timestamp` and a zone name | `timestamptz` alone |
| Yes or no | `boolean NOT NULL` | Text such as `'Y'` and `'N'` |
| One of a fixed list | `text` with `CHECK`, or a lookup table | Unexplained numbers |
| A short, simple list | An array | Text separated by commas |
| A list of references | A junction table | An array of identifiers |
| A period | A range, or two columns | |
| A large file | Object storage, with its path in `text` | `bytea` |

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| `numeric` and `double precision` | Exact, and approximate |
| `length` and `octet_length` | Characters, and bytes |
| Encoding and collation | How characters become bytes, and how text is compared |
| `timestamp` and `timestamptz` | A clock reading, and a moment in time |
| Offset and time zone | `+01:00`, and `Europe/London` with its history of clock changes |
| `1 day` and `24 hours` | Different when the clocks change |
| Enum and domain | A new list of values, and an existing type with rules |
| `cardinality` and `array_length` | For an empty array, 0 and `NULL` |
| `[` and `(` in a range | Bound included, and bound excluded |

## Check yourself

1. Why does `8 / 14 * 100` return 0, and how do you fix it?
2. What exactly does a `timestamptz` column store?
3. Why does `BETWEEN '2025-07-01' AND '2025-07-31'` lose data on a `timestamptz` column?
4. Two email addresses differ only in letter case. How do you stop both from being registered?
5. When is a UUID a better key than a `bigint`, and which version would you choose?
6. How can the database guarantee that a room is never booked twice for the same night?

[Back to course contents](../README.md) | Previous: [Module 2, The Relational Model](../02-relational-model/README.md) | Next: [Module 4, Query Fundamentals](../04-query-fundamentals/README.md)
