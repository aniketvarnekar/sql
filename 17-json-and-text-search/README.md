# Module 17: JSON and Text Search

Not all data is made up of numbers and short names. This module covers two kinds that do not fit into simple columns: documents with a flexible structure, and texts in which people search. PostgreSQL can handle both, without a second system.

**Before you start:** complete [Module 7](../07-joins/README.md), especially lateral joins, and [Module 11](../11-tables-and-constraints/README.md), especially generated columns. Indexes are used here for a particular purpose. [Module 19](../19-indexes/README.md) explains how they work.

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [Querying JSONB](01-querying-jsonb.md) | Reading, searching, changing and creating documents |
| 2 | [JSON Path and JSON_TABLE](02-json-path-and-json-table.md) | Conditions inside documents, standard functions, import |
| 3 | [Modelling and Indexing JSONB](03-modelling-and-indexing-jsonb.md) | Column or document, checks, GIN and B-tree indexes |
| 4 | [Full-Text Search](04-full-text-search.md) | Words, word forms, ranking, fast search |
| 5 | [Fuzzy Search with Trigrams](05-fuzzy-search-with-trigrams.md) | Typing mistakes, parts of words, possible duplicates |

## Which search do I need?

| Someone searches for | Tool | Index |
|---|---|---|
| An exact value | `=` | B-tree |
| The beginning of a text | `LIKE 'abc%'` | B-tree with `text_pattern_ops` |
| A part of a text | `ILIKE '%abc%'` | GIN with `gin_trgm_ops` |
| Words in longer texts | `@@` | GIN on `tsvector` |
| Something misspelled | `%`, `<%` | GIN with `gin_trgm_ops` |
| A value in a document | `@>` | GIN with `jsonb_path_ops` |
| Always the same key in a document | `->>` | B-tree on the expression |

## Checklist for a JSONB column

1. Is there a reason not to use columns?
2. Are common, checked and referenced properties stored outside the document?
3. Is there at least one `CHECK` on the type of the document?
4. Do the operators in the queries match the index?
5. Do the documents stay small, without lists that grow for ever?

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| `json` and `jsonb` | The original text, and a binary form that can be indexed |
| `->` and `->>` | Returns JSON, and returns text |
| `@>` and `@?` | Contains a document, and a path finds something |
| JSON `null` and SQL `NULL` | A value in the document, and no value |
| `jsonb_ops` and `jsonb_path_ops` | More operators, and a smaller index |
| `tsvector` and `tsquery` | The prepared text, and the prepared search |
| Stemming and similarity | Cuts off endings by rules, and compares characters |

## Check yourself

1. Why does a misspelled key not cause an error?
2. What happens to nested objects with `||`?
3. Why does a GIN index not help with `doc ->> 'sku' = 'X'`?
4. Why should the text search configuration always be stated?
5. Which search finds "houses" for "house", and which "measure" for "maesure"?
6. Why does a trigram index not help with `LIKE '%ab%'`?

[Back to course contents](../README.md) | Previous: [Module 16, Functions, Procedures and Triggers](../16-functions-procedures-and-triggers/README.md) | Next: [Module 18, Storage Internals](../18-storage-internals/README.md)
