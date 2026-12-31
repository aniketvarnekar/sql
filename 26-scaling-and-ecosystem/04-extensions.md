# Extensions

Previous: [Foreign Data Wrappers](03-foreign-data-wrappers.md) | [Module 26 contents](README.md) | Next: [SQL Across Database Systems](05-sql-across-database-systems.md)

You have already used several extensions in this course: `pg_stat_statements`, `pg_trgm`, `btree_gist`, `postgres_fdw`. They add data types, functions, index types, and even entire areas of application such as maps or searching by meaning. Before you introduce another database system, it is worth asking whether an extension already does the job.

**You will learn to:**

- install, update and remove extensions
- judge whether an extension is suitable for production
- calculate distances on the Earth
- search by meaning with `pgvector`

## Installing

An extension consists of files on the server and objects in the database. The files must already be there, for example in the Docker image or in a package such as `postgresql-18-postgis-3`. `CREATE EXTENSION` then creates the objects **in the current database**:

```sql
BEGIN;
SELECT name, installed_version IS NOT NULL AS installed, comment
FROM pg_available_extensions
WHERE name IN ('cube', 'earthdistance', 'pg_trgm', 'unaccent')
ORDER BY name;

CREATE EXTENSION earthdistance CASCADE;

SELECT extname, extnamespace::regnamespace AS schema
FROM pg_extension
WHERE extname IN ('cube', 'earthdistance')
ORDER BY extname;
ROLLBACK;
```

```text
BEGIN
     name      | installed |                              comment
---------------+-----------+-------------------------------------------------------------------
 cube          | f         | data type for multidimensional cubes
 earthdistance | f         | calculate great-circle distances on the surface of the Earth
 pg_trgm       | f         | text similarity measurement and index searching based on trigrams
 unaccent      | f         | text search dictionary that removes accents
(4 rows)

NOTICE:  installing required extension "cube"
CREATE EXTENSION
    extname    | schema
---------------+--------
 cube          | public
 earthdistance | public
(2 rows)

ROLLBACK
```

`CASCADE` also installed `cube`, on which `earthdistance` depends. Useful commands:

| Command | Purpose |
|---|---|
| `\dx` | List the installed extensions |
| `\dx+ pg_trgm` | Everything the extension contains |
| `ALTER EXTENSION pg_trgm UPDATE` | To the version of the files. Do this after every upgrade of the server |
| `DROP EXTENSION pg_trgm` | Remove. Fails if something depends on it, such as an index |

Things to know:

- **Rights.** Some extensions are *trusted*, and the owner of the database may install them. The others require a superuser, because they contain C code that runs inside the server.
- **Preloading.** Some have to be in `shared_preload_libraries`, and need a restart: `pg_stat_statements`, `pg_cron`, TimescaleDB, Citus.
- **Migrations.** `CREATE EXTENSION IF NOT EXISTS` belongs in your [migrations](../14-schema-migrations/README.md), so that every environment has the same.
- **Schema.** With `CREATE EXTENSION ... SCHEMA extensions`, the functions do not end up between your own objects. The schema must then be in the `search_path`.

## What is available?

Included with PostgreSQL (*contrib*):

| Extension | Purpose | In this course |
|---|---|---|
| `pg_stat_statements` | Which queries cost the most | [Module 21](../21-query-tuning/01-finding-slow-queries.md) |
| `pg_trgm` | Similar texts, `LIKE '%...%'` with an index | [Module 17](../17-json-and-text-search/05-fuzzy-search-with-trigrams.md) |
| `btree_gist` | Simple types in exclusion constraints | [Module 11](../11-tables-and-constraints/05-exclusion-constraints.md) |
| `postgres_fdw`, `file_fdw` | Other servers, files | [Chapter 3](03-foreign-data-wrappers.md) |
| `unaccent` | Removes accents: Hôtel becomes Hotel | [Module 17](../17-json-and-text-search/04-full-text-search.md#several-languages-and-accents) |
| `pgcrypto` | Encryption in the database | [Module 24](../24-security/04-encryption-and-auditing.md) |
| `pgstattuple`, `pageinspect` | Bloat, looking into pages | [Module 18](../18-storage-internals/README.md) |
| `auto_explain` | Plans of slow queries in the log | [Module 20](../20-query-planner/02-reading-explain-analyze.md#plans-from-production) |

Widespread extensions by others:

| Extension | Purpose |
|---|---|
| **PostGIS** | Maps, routes, areas. The reference among geographical databases |
| **pgvector** | Searching by meaning |
| **TimescaleDB** | Time series: automatic partitions, compression |
| **Citus** | [Sharding](02-sharding.md#ways-to-shard) |
| **pg_cron** | Scheduled tasks in the database |
| **pg_partman** | Creates and deletes [partitions](../21-query-tuning/05-table-partitioning.md) |
| **pg_repack** | Removes bloat without a long lock |
| **pgAudit** | Audit log |
| **HypoPG** | Tests indexes without creating them |

## Distances on the Earth

Where is the nearest bookshop? `earthdistance` calculates with a sphere. The result is in metres:

```sql
BEGIN;
CREATE EXTENSION earthdistance CASCADE;
CREATE TEMP TABLE shops (city text PRIMARY KEY, latitude float8 NOT NULL, longitude float8 NOT NULL);
INSERT INTO shops VALUES
    ('Berlin', 52.52, 13.40), ('Hamburg', 53.55, 9.99), ('Munich', 48.14, 11.58), ('Vienna', 48.21, 16.37);
CREATE INDEX ON shops USING gist (ll_to_earth(latitude, longitude));

-- from Leipzig
SELECT city,
       round(earth_distance(ll_to_earth(51.34, 12.37), ll_to_earth(latitude, longitude)) / 1000) AS km
FROM shops
ORDER BY km
LIMIT 2;
ROLLBACK;
```

```text
BEGIN
NOTICE:  installing required extension "cube"
CREATE EXTENSION
CREATE TABLE
INSERT 0 4
CREATE INDEX
  city   | km
---------+-----
 Berlin  | 149
 Hamburg | 294
(2 rows)

ROLLBACK
```

With four rows, PostgreSQL does not need the index. With many, it helps to find all shops within a radius: `WHERE earth_box(ll_to_earth(51.34, 12.37), 50000) @> ll_to_earth(latitude, longitude)`. The box also contains some points slightly outside the radius, so add a second condition with `earth_distance(...) <= 50000`.

A common mistake is to calculate with the degrees as if they were on a flat surface. One degree of longitude is 111 km at the equator, but only about 70 km in Leipzig.

For anything beyond "nearby", take **PostGIS**. It knows areas ("is the address in the delivery area?"), routes and hundreds of coordinate systems. The type `geography` calculates in metres:

```text
SELECT name
FROM shops
WHERE ST_DWithin(location, ST_MakePoint(12.37, 51.34)::geography, 50000);   -- longitude first!
```

## Searching by meaning with pgvector

[Full-text search](../17-json-and-text-search/04-full-text-search.md) finds words, and [trigrams](../17-json-and-text-search/05-fuzzy-search-with-trigrams.md) find similar spellings. But neither finds *A Winter in Kyoto* for the search "travelling in Japan". For this, a language model turns each text into an **embedding**: a list of several hundred numbers. Texts with a similar meaning receive similar numbers, and thus lie close together in space.

![Books as points: two novels about travelling lie close together, two books about programming lie elsewhere. The search text is also a point, and the nearest books are the result.](images/embeddings.svg)

*Figure 1. Searching means finding the nearest points. Real embeddings have hundreds of dimensions, not two.*

The extension `pgvector` provides the type `vector` and the search for the nearest neighbours. It is not part of PostgreSQL, so the [lab](README.md#the-lab) uses an image that contains it:

```bash
docker compose --profile vector up -d --wait vector
vector() { docker compose exec -T vector psql -X -U student -d bookstore "$@" < /dev/null; }
```

We use three invented dimensions, so that you can see what is happening: travel, technology, food.

```bash
vector -q -c "CREATE EXTENSION vector" \
       -c "CREATE TABLE books (title text PRIMARY KEY, embedding vector(3) NOT NULL)" \
       -c "INSERT INTO books VALUES
           ('A Winter in Kyoto',       '[0.9, 0.0, 0.3]'),
           ('The Last Cartographer',   '[0.8, 0.2, 0.0]'),
           ('Designing Small Systems', '[0.0, 1.0, 0.0]'),
           ('Bread and Salt',          '[0.2, 0.0, 0.9]')"
vector -c "SELECT title, round((embedding <=> '[1, 0, 0.2]')::numeric, 3) AS distance
           FROM books
           ORDER BY embedding <=> '[1, 0, 0.2]'
           LIMIT 3"
```

```text
         title         | distance
-----------------------+----------
 A Winter in Kyoto     |    0.008
 The Last Cartographer |    0.049
 Bread and Salt        |    0.596
(3 rows)
```

| Operator | Distance | Use |
|---|---|---|
| `<=>` | Cosine: only the direction counts | The usual choice for texts |
| `<->` | Euclidean: the direct distance | Images, measured values |
| `<#>` | Negative inner product | The fastest, for vectors of length 1 |

In reality, your application calls a model once for each text when saving, and once for each search. Both must be the **same** model. If you change it, all embeddings have to be calculated again.

### Two index types

Without an index, PostgreSQL calculates the distance to every row. The result is exact, and quick enough for some ten thousand rows. For more, there are two approximate indexes:

| | `hnsw` | `ivfflat` |
|---|---|---|
| Idea | A network of neighbours, in several layers. The search moves closer and closer | Divides the points into lists, and searches only the nearest ones |
| Setting for searching | `hnsw.ef_search` (default 40) | `ivfflat.probes` |
| Creating | Slow, more memory | Fast |
| New rows | No problem | The lists become outdated, so rebuild occasionally |
| On an empty table | Yes | No. Create it after loading |

```text
CREATE INDEX ON books USING hnsw (embedding vector_cosine_ops);
```

*Approximate* means that the index can miss some of the actual neighbours. The proportion it finds is called *recall*. I measured it with pgvector 1.0, 50,000 artificial vectors with 128 dimensions in 200 groups, and 100 searches for 10 neighbours each:

| | Time per search | Recall | Creating | Size |
|---|---|---|---|---|
| Without an index | 10.3 ms | 100% | | |
| `hnsw`, `ef_search = 10` | 0.13 ms | 78% | 5.6 s | 40 MB |
| `hnsw`, `ef_search = 40` | 0.24 ms | 94% | | |
| `hnsw`, `ef_search = 100` | 0.27 ms | 99% | | |
| `ivfflat`, `probes = 1` | 0.05 ms | 92% | 0.6 s | 27 MB |
| `ivfflat`, `probes = 14` | 0.41 ms | 100% | | |

The table itself has 28 MB. My data falls into clear groups, which suits `ivfflat` particularly well. Real embeddings are less tidy, so measure with your own. Usually, `hnsw` is the better start.

> [!WARNING]
> With a `WHERE`, the index first finds the nearest rows, and only then filters. If the filter leaves few of them, the result has fewer rows than requested. In my test with `WHERE category = 3 LIMIT 10` and `hnsw.iterative_scan = off`, there were **no** rows at all, although 1,000 matched. Current versions continue the search in this case: `hnsw.iterative_scan` is `strict_order` by default in 1.0, and must be switched on in 0.8.

### Combined search

Meaning alone is not enough. Whoever searches for the ISBN or an exact title wants exactly that. Good searches combine both results, for example with *reciprocal rank fusion*: each row receives `1 / (60 + rank)` points from each list, and the sum decides.

The same technique supplies language models with your own data (*retrieval-augmented generation*):

```mermaid
flowchart LR
    Q["Question"] --> E["Model creates<br/>an embedding"]
    E --> S["pgvector finds the<br/>5 best passages"]
    S --> L["Language model answers<br/>using the passages"]
    Q --> L
```

An advantage of keeping this in PostgreSQL: rights, filters, joins and transactions apply as usual. With [row-level security](../24-security/03-row-level-security.md), nobody finds passages they may not read. A specialised vector database becomes interesting with hundreds of millions of vectors.

```bash
docker compose --profile vector down -v
```

## Is the extension suitable for production?

An extension is code inside your database server. An error in it can bring down the entire server. Check beforehand:

1. **Does your provider allow it?** With managed services, only extensions on their list can be installed. This is often the deciding question.
2. **Is it maintained?** Is there a version for the current PostgreSQL, and how soon after the last major version did it appear?
3. **What happens during an upgrade?** An extension without a version for 19 blocks your upgrade to 19.
4. **Does it create its own storage format?** You can remove `pg_trgm` at any time. Moving away from TimescaleDB or Citus is a project.
5. **Which licence does it have?** Some functions of TimescaleDB, for example, are under a licence that does not permit offering them as a database service.

## Differences in other databases

- **MySQL** has plugins and components, but far fewer. Vector and map functions are built in, to varying degrees.
- **SQL Server** and **Oracle** offer many such functions as part of the product or as paid options. Both now have a vector type.
- **SQLite** has loadable extensions, such as SpatiaLite and `sqlite-vec`.

## Common mistakes

- **Installing in the wrong database.** Extensions apply per database.
- **Forgetting `ALTER EXTENSION ... UPDATE`** after an upgrade.
- **Discovering only at the end** that the cloud provider does not offer the extension.
- **Swapping longitude and latitude.** PostGIS expects the longitude first.
- **Creating the vector index with a different operator** from the query. With `vector_l2_ops`, it is not used for `<=>`.
- **Searching with a different model** from the one used for saving.

## Interview questions

<details>
<summary><strong>1. What is a PostgreSQL extension?</strong></summary>

A package of types, functions, operators or index methods that is installed and removed as a unit with <code>CREATE EXTENSION</code>, separately for each database. The files must be available on the server. Dumps contain only the command, and not the individual objects.

</details>

<details>
<summary><strong>2. When do you use pgvector, and when a specialised vector database?</strong></summary>

If the data is already in PostgreSQL, and there are up to some millions or tens of millions of vectors, pgvector is simpler: no second system, no synchronisation, and filters, rights and transactions work. A specialised system pays off with very large quantities or very high search rates.

</details>

<details>
<summary><strong>3. What is the difference between hnsw and ivfflat?</strong></summary>

<code>hnsw</code> builds a network of neighbours. It is slower to create and larger, but usually has a better ratio of speed and recall, and copes with new rows. <code>ivfflat</code> divides the data into lists. It is created quickly, but needs existing data, and becomes worse if the data changes a lot. Both are approximate.

</details>

<details>
<summary><strong>4. What do you check before using an extension in production?</strong></summary>

Whether the provider supports it, whether it is maintained for current versions, whether it needs preloading, how it behaves during upgrades, how hard it would be to remove, and its licence.

</details>

## Exercises

**1.** Which index type or extension do you use for: (a) "find customers whose name sounds like Mayer", (b) "all restaurants within 2 km", (c) "questions similar to this one, even with other words", (d) "delete log entries every night at 3"?

<details>
<summary>Show answer</summary>

- (a) `pg_trgm` for similar spelling, or `fuzzystrmatch` for similar sounds (`dmetaphone`).
- (b) PostGIS with `ST_DWithin` and a GiST index, or `earthdistance` for simple cases.
- (c) `pgvector` with embeddings.
- (d) `pg_cron`. With partitions per day, `pg_partman` can drop entire partitions instead.

</details>

**2.** A search with `pgvector` returns only 4 instead of 10 results, although hundreds of rows match the filter. Explain it, and give two solutions.

<details>
<summary>Show answer</summary>

The index supplies the nearest candidates (40 by default), and the filter then removes all but 4. Solutions: switch on iterative scans, if your version does not use them by default (`SET hnsw.iterative_scan = strict_order`), or increase `hnsw.ef_search`. For a few fixed filter values, a partial index per value also helps, and if the filter leaves only a few thousand rows, an ordinary index on the filter column and an exact calculation.

</details>

**3.** Your team wants to introduce Elasticsearch for product search, with 200,000 products. Which arguments are there for staying with PostgreSQL first?

<details>
<summary>Show answer</summary>

200,000 products are a small amount. Full-text search, trigrams and, if required, pgvector cover words, typing errors and meaning. There is no synchronisation, no second system to operate, and the results are always up to date. Elasticsearch becomes worthwhile for many languages with fine tuning of relevance, very many facets, or a very high load.

</details>

## Summary

- Extensions are installed per database, and have to be updated after server upgrades.
- Check whether an extension solves the problem before you introduce another system.
- `earthdistance` is sufficient for simple distances, and PostGIS for real maps.
- `pgvector` finds rows with a similar meaning. Its indexes are approximate, and filters need attention.
- Check provider, maintenance, upgrades and licence before relying on an extension.

---

Previous: [Foreign Data Wrappers](03-foreign-data-wrappers.md) | [Module 26 contents](README.md) | Next: [SQL Across Database Systems](05-sql-across-database-systems.md)
