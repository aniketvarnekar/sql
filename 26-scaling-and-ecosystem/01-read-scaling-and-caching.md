# Read Scaling and Caching

Previous: [Major Version Upgrades](../25-operations/06-major-version-upgrades.md) | [Module 26 contents](README.md) | Next: [Sharding](02-sharding.md)

The shop has grown. The database is at 80% load, and marketing announces a campaign. What do you do? Many teams immediately think of distributed systems. In most cases, something much simpler is sufficient. This chapter shows the order of the measures, and covers the two that relieve a database of reading queries: caches and replicas.

**You will learn to:**

- find the cheapest measure that solves the problem
- cache results, and decide when they become invalid
- avoid the typical errors of caches
- distribute reading queries to replicas

## First find the bottleneck

"The database is too slow" can have very different causes, and each has its own remedy:

| Bottleneck | How you recognise it | What helps |
|---|---|---|
| Individual bad queries | Few queries cause most of the time in `pg_stat_statements` | [Index, rewriting](../21-query-tuning/README.md) |
| Too many queries | Each is fast, but there are hundreds per page | [Avoiding N+1](../23-application-integration/03-orms-and-the-n-plus-one-problem.md), cache |
| Reading, processor | Processor at its limit, mostly `SELECT` | Cache, replicas, larger server |
| Reading, disk | Many sessions wait for `IO` | More memory, partitioning |
| **Writing** | A lot of WAL, busy disk | Batches, fewer indexes, larger server, finally sharding |
| Connections | `too many clients already` | [Pool](../23-application-integration/02-connection-pooling.md) |
| Locks | Sessions wait for `Lock` | [Shorter transactions](../22-transactions-and-concurrency/README.md) |

A cache or a replica only helps with **reading**. Neither relieves the primary of a single write.

## The order

![Steps from bottom to top: tune queries and indexes, a larger server, pool and cache, read replicas, moving data out, and finally sharding. Effort and risk increase upwards.](images/scaling-steps.svg)

*Figure 1. Only go up a step when the ones below are exhausted.*

1. **Queries and indexes.** One missing index can make a factor of 1,000. No other measure achieves this.
2. **A larger server.** This takes an hour, and no code changes. Servers with over 100 cores and several terabytes of memory can be rented. *Scaling up* is unfashionable, but often the cheapest way when you include working hours.
3. **Pool and cache.**
4. **Read replicas.**
5. **Moving data out:** old data to an archive, analyses to a [data warehouse](../13-data-modelling/08-star-schemas-and-analytics.md), files to object storage.
6. **Sharding.** The [next chapter](02-sharding.md) explains why this is the last step.

## Caching

A cache stores a result that has already been calculated, closer to the user. The effect is easily calculated: with a hit rate of 95%, only one in 20 requests reaches the database.

| Where | Examples | Suitable for |
|---|---|---|
| Browser, CDN | `Cache-Control`, Cloudflare | Images, public pages |
| In the application | Caffeine, a `Map` | Small, frequently used data. Each instance has its own |
| Shared | Redis, Valkey, Memcached | Several instances, sessions, larger results |
| In the database | [Materialised view](../15-views/03-materialised-views.md), summary table | Expensive calculations that are joined further with SQL |

The database itself also caches: frequently used pages are in `shared_buffers`. A query by primary key therefore takes well under a millisecond. **Caching such queries is rarely worthwhile.** Cache what is expensive or extremely frequent.

### Cache-aside

The most widespread pattern: the application looks in the cache first, and asks the database only if nothing is there.

```mermaid
sequenceDiagram
    participant A as Application
    participant C as Cache
    participant D as Database
    A->>C: report?
    C-->>A: not there
    A->>D: SELECT ...
    D-->>A: result
    A->>C: store for 60 seconds
    Note over A,C: Later requests
    A->>C: report?
    C-->>A: result
```

In Java, this appears to be simple:

```java
static String simple(String key, Supplier<String> loader) {
    String value = SIMPLE.get(key);
    if (value == null) {
        value = loader.get();
        SIMPLE.put(key, value);
    }
    return value;
}
```

But there is a problem here. The most popular entry expires, and at this moment 20 requests arrive. All of them find nothing, and **all** ask the database for the same expensive result. This is known as a *cache stampede*, and it hits the database when it is busiest. The remedy: only the first loads, and the others wait for its result.

```java
static String cached(String key, Duration lifetime, Supplier<String> loader) {
    Entry entry = CACHE.compute(key, (k, old) ->
            old != null && old.expires().isAfter(Instant.now())
                    ? old
                    : new Entry(CompletableFuture.supplyAsync(loader), Instant.now().plus(lifetime)));
    try {
        return entry.value().join();
    } catch (CompletionException e) {
        CACHE.remove(key, entry);
        throw e;
    }
}
```

The program [`CacheDemo.java`](../23-application-integration/examples/src/main/java/CacheDemo.java) belongs to the [examples of Module 23](../23-application-integration/README.md#running-the-java-examples), and needs the practice tables from `reset.sql`:

```bash
mvn -q compile exec:java -Dexec.mainClass=CacheDemo
```

```text
simple cache, 20 requests at once: 20 queries
shared loading, 20 requests at once: 1 query
balance: 100.00
after the change, from the cache: 100.00
after deleting the entry: 101.00
```

In real projects, use a library such as **Caffeine**. It does the same with `cache.get(key, loader)`, and additionally limits the size. A plain `Map` without a limit is a memory leak.

### When does an entry become invalid?

The last three lines of the output show the real difficulty. The cache does not know that the database has changed.

| Strategy | Advantage | Disadvantage |
|---|---|---|
| **Lifetime** (*time to live*) | Simple, and corrects every error by itself | Outdated for up to this time |
| **Delete after changing** | Quickly up to date | Every place that writes must remember it |
| **Events** | Also covers changes by others | More parts ([outbox, CDC](../23-application-integration/05-listen-notify-and-the-outbox-pattern.md)) |
| **Version in the key**, `book:3:v17` | Never wrong | The version must be known |

Always start with a lifetime, even if you also delete. If a deletion is lost, the error disappears by itself.

Three rules prevent the most common errors:

1. **Delete the entry, do not overwrite it.** If two transactions change the same row, their writes to the cache can arrive in the wrong order.
2. **Only delete after the `COMMIT`.** Before that, another request still reads the old value, and stores it again.
3. **Vary the lifetime a little**, such as 60 seconds plus a random 0 to 10. Otherwise, all entries created together also expire together.

Even so, a short window remains in which an outdated value can get into the cache. This is why the following applies:

> [!IMPORTANT]
> Never make decisions based on a cache if they must be correct: account balance, remaining stock at checkout, permissions that have been withdrawn. Display the stock from the cache, but check it in the transaction.

### What if the cache fails?

A cache must be dispensable. If the database can only carry the load with a hit rate of 95%, then the failure of the cache is also the failure of the database, with 20 times as many queries. So limit the concurrent queries with the pool, test the case, and fill important entries before a new cache receives all the traffic.

## Read replicas

[Module 25](../25-operations/04-replication.md) set up a standby. Each additional one can take over reading queries, and thus multiply the reading capacity.

```mermaid
flowchart LR
    A["Application"] -->|"write pool"| P["Primary"]
    A -->|"read pool"| R1["Replica 1"]
    A -->|"read pool"| R2["Replica 2"]
    B["Reports"] --> R3["Replica 3"]
    P -.->|WAL| R1
    P -.->|WAL| R2
    P -.-> R3
```

The Java driver distributes the connections itself:

```text
jdbc:postgresql://db1,db2,db3/bookstore?targetServerType=preferSecondary&loadBalanceHosts=true
```

Two things limit the benefit:

- **Every replica applies all writes.** If the primary is mostly busy with writing, a considerable part of each replica's capacity goes into applying the same changes. The more is written, the less a replica gains.
- **The delay.** A replica shows an older state. Decide for each query whether this is acceptable, and send everything that belongs to a change to the primary.

Do not distribute automatically by "every `SELECT` goes to the replica". A transaction that reads and then writes belongs entirely on the primary.

### Cache or replica?

| | Cache | Replica |
|---|---|---|
| Suitable for | The same few queries, very often | Many different queries |
| Query language | By key only | All of SQL |
| Up to date | As you define | Usually within milliseconds |
| Work in the code | Invalidation at every place | A second pool |
| Relieves an expensive query | Yes, it runs only once | It costs just as much, but elsewhere |

## An example calculation

The shop has 6,000 queries per second, and the server is at 80% load. 60% of the load comes from the start page and the bestseller list, 25% from searches, and 15% from orders. In the campaign, twice the traffic is expected.

1. A cache of 30 seconds for the start page and the bestsellers eliminates almost the entire 60%. The load falls to about 32%.
2. With twice the traffic, this gives about 64%.

One day's work is sufficient, and no new server was needed. If the traffic doubles again, searches can go to a replica.

## Differences in other databases

- **MySQL** had a built-in cache for query results, which was removed in version 8.0: it became invalid with every change to a table, and slowed down busy servers. PostgreSQL never had one.
- **Oracle** has a *result cache*, and **SQL Server** has *indexed views*, which are updated with every change.
- **Amazon Aurora**, **AlloyDB** and **Neon** separate computing from storage. Replicas read the same storage, and can be added within minutes.

## Common mistakes

- **A cache instead of an index.** The slow query remains slow for whoever is first.
- **Caching without a lifetime.**
- **Not considering the stampede.**
- **Caching data per user under a shared key.** Somebody then sees somebody else's data. The key must contain everything on which the result depends.
- **Expecting replicas to help with writing.**
- **Building for a million users** when there are a thousand.

## Interview questions

<details>
<summary><strong>1. The database is overloaded with reading queries. How do you proceed?</strong></summary>

First I find the most expensive queries with <code>pg_stat_statements</code>, and improve indexes and queries. Then I check whether a larger server is enough. After that, I cache frequent, expensive results, and then add read replicas for queries that tolerate a small delay. Sharding would not be the answer to a reading problem.

</details>

<details>
<summary><strong>2. What is a cache stampede, and how do you prevent it?</strong></summary>

A popular entry expires, and many requests calculate it at the same time. This is prevented by letting only one load it while the others wait, by renewing entries before they expire, or by continuing to deliver the old value in the meantime. Slightly varying lifetimes prevent many entries from expiring together.

</details>

<details>
<summary><strong>3. Why do you delete a cache entry after a change, instead of updating it?</strong></summary>

With two concurrent changes, the updates of the cache can arrive in a different order from the commits, and the older value would then remain permanently. After deletion, the next request loads the current state from the database.

</details>

<details>
<summary><strong>4. Why do ten replicas not bring ten times the capacity?</strong></summary>

They only take over reading, and each must also apply all the changes of the primary. The more is written, the less capacity remains. The primary's limit for writing does not change at all.

</details>

## Exercises

**1.** A page needs 40 queries of 0.5 ms each. The network round trip takes 1 ms. Someone suggests Redis. What do you suggest?

<details>
<summary>Show answer</summary>

The page needs 40 × 1.5 = 60 ms, of which 40 ms are round trips. With Redis, almost all of these would remain, as each query to Redis also crosses the network. It is better to combine the 40 queries into one or two, which takes a few milliseconds.

</details>

**2.** Which lifetime do you choose for: a list of countries, the price on the product page, the number of new messages, the permissions of a user?

<details>
<summary>Show answer</summary>

- Countries: a day or longer. They practically never change.
- Price: 30 to 60 seconds on the product page. At checkout, the price is read from the database.
- New messages: a few seconds, or no cache at all, as an index makes the query fast.
- Permissions: at most a few seconds, and deleted when changed. A withdrawn permission that continues to work is a security problem.

</details>

**3.** The primary is at 90%: 75% for writing and 15% for reading. Your colleague suggests two replicas. How much does this bring?

<details>
<summary>Show answer</summary>

At most the 15% of reading is removed, and the primary remains at 75%. The replicas must also process the writing. The problem is writing. Look at whether unnecessary indexes exist, whether changes can be combined into batches, whether many small transactions can become fewer, and whether old data can be moved. Then consider a larger server.

</details>

## Summary

- Find the bottleneck first. Caches and replicas only help with reading.
- Go up the steps in order: queries, server, cache, replicas, moving data out, sharding.
- Every cache entry needs a lifetime, and loading must be protected against a stampede.
- Delete entries after the `COMMIT`, and never make important decisions with cached data.
- Replicas also apply all writes, and are slightly behind.

---

Previous: [Major Version Upgrades](../25-operations/06-major-version-upgrades.md) | [Module 26 contents](README.md) | Next: [Sharding](02-sharding.md)
