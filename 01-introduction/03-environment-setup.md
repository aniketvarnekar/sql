# Environment Setup

Previous: [SQL and Command Categories](02-sql-and-command-categories.md) | [Module 1 contents](README.md) | Next: [psql and the Sample Database](04-psql-and-sample-database.md)

This chapter gets a real PostgreSQL server running on your computer with the course's sample data loaded. The recommended route uses Docker and takes two commands. A route without Docker follows.

**You will learn to:**

- start, stop and reset the course database
- explain what the Docker setup creates and where the data is kept
- connect from the terminal, a graphical client or your own code
- diagnose the common connection problems

## Option A: Docker (recommended)

Docker runs programs in **containers**: isolated packages that include everything the program needs. You get the same PostgreSQL version as this course, and you can remove it later without leaving anything behind.

### 1. Install Docker

Follow the [official instructions](https://docs.docker.com/get-started/get-docker/) for your system. Then check that both of these print a version:

```bash
docker --version
docker compose version
```

### 2. Start the database

From the root folder of this repository, which contains `docker-compose.yml`:

```bash
docker compose up -d --wait
```

`-d` runs it in the background, and `--wait` returns only when the database is ready. The first run also downloads PostgreSQL, so it takes longer.

### 3. Connect

```bash
docker compose exec db psql -U student -d bookstore
```

This runs `psql`, PostgreSQL's terminal client, inside the container. You should see a prompt:

```text
bookstore=#
```

### 4. Check that it works

Type this query, including the semicolon, and press Enter:

```sql
SELECT current_database() AS database,
       current_user AS "user",
       current_setting('server_version_num')::integer / 10000 AS major_version,
       (SELECT count(*) FROM books) AS books;
```

```text
 database  |  user   | major_version | books
-----------+---------+---------------+-------
 bookstore | student |            18 |    12
(1 row)
```

If you see version 18 and 12 books, everything is ready. Type `\q` to leave.

## What you just created

![psql, graphical clients and your own code connect through port 5432 to the PostgreSQL container. Data is kept in a separate volume, and the SQL files in database/init run once on first start.](images/docker-setup.svg)

*Figure 1. The parts of the Docker setup.*

[`docker-compose.yml`](../docker-compose.yml) describes all of it. The important parts are:

| Setting | What it does |
|---|---|
| `image: postgres:18` | Uses the official PostgreSQL image, major version 18 |
| `command: [...]` | Starts the server with `pg_stat_statements`, a library for query statistics, which you need in [Module 21](../21-query-tuning/01-finding-slow-queries.md#pg_stat_statements) |
| `POSTGRES_USER`, `POSTGRES_PASSWORD`, `POSTGRES_DB` | Create the user `student` and the database `bookstore` on first start |
| `ports: "127.0.0.1:5432:5432"` | Makes the server reachable on port 5432, from your computer only |
| `bookstore-data:/var/lib/postgresql` | Keeps the data in a **volume**, storage that outlives the container |
| `./database/init:/docker-entrypoint-initdb.d` | Runs the SQL files in that folder, in name order, on first start |
| `./database/performance:/performance` | Makes the files for the large practice tables available, which you need from [Module 19](../19-indexes/README.md) |
| `./database/concurrency:/concurrency` | Makes the practice tables for [Modules 22](../22-transactions-and-concurrency/README.md) and [23](../23-application-integration/README.md) available |
| `./database/security:/security` | Makes the practice roles and tables for [Module 24](../24-security/README.md) available |
| `healthcheck` | Lets `--wait` know when the server accepts connections |

Two details explain most surprises:

1. **The data lives in the volume, not in the container.** Deleting the container does not delete your data.
2. **The init files run only when the volume is empty.** Editing them later has no effect until you reset.

> [!WARNING]
> The password is in a public file, and `student` is a superuser who can do anything on the server. That is fine for practice on your own machine and unacceptable anywhere else. [Module 24](../24-security/01-roles-and-authentication.md) covers proper roles.

## Everyday commands

| Task | Command | Your data |
|---|---|---|
| Start | `docker compose up -d --wait` | Kept |
| Open a SQL prompt | `docker compose exec db psql -U student -d bookstore` | |
| See whether it is running | `docker compose ps` | |
| Read the server's log | `docker compose logs db` | |
| Stop, keep the data | `docker compose down` | Kept |
| **Reset** to the original data | `docker compose down -v`, then start again | **Deleted and reloaded** |

Resetting takes a few seconds, so experiment freely. If you delete every row by accident, reset and carry on.

## Option B: Install PostgreSQL directly

Use this if you cannot run Docker or prefer a permanent installation.

1. Install PostgreSQL 18 from the [official download page](https://www.postgresql.org/download/), which has instructions for each operating system. The installation includes `psql`.
2. Create the database and load the two files, from the root folder of this repository:

```bash
createdb bookstore
psql -d bookstore -v ON_ERROR_STOP=1 -f database/init/01-schema.sql
psql -d bookstore -v ON_ERROR_STOP=1 -f database/init/02-seed.sql
```

3. Connect with `psql -d bookstore`.

Depending on how PostgreSQL was installed, you may need to add `-U postgres` to these commands. To reset, run `dropdb bookstore` and repeat step 2.

Wherever the course shows `docker compose exec db psql -U student -d bookstore`, use `psql -d bookstore` instead. Most examples also work on versions 16 and 17, and newer features are marked. Three more differences matter later:

- A path such as `/performance/large-tables.sql` exists only in the container. Use `database/performance/large-tables.sql` instead, from the root folder of this repository.
- The library `pg_stat_statements` has to be switched on by hand, as [Module 21](../21-query-tuning/01-finding-slow-queries.md#pg_stat_statements) explains.
- The results shown assume the time zone UTC. To match them, run `ALTER DATABASE bookstore SET timezone TO 'UTC';` once and connect again.

## Connecting from other programs

Every client needs the same five facts:

| Setting | Value for this course |
|---|---|
| Host | `localhost` |
| Port | `5432` |
| Database | `bookstore` |
| User | `student` |
| Password | `student` |

They are often combined into one **connection URI**:

```text
postgresql://student:student@localhost:5432/bookstore
             └──┬──┘ └──┬──┘ └───┬───┘ └┬─┘ └───┬───┘
              user  password   host   port  database
```

**Graphical clients.** [pgAdmin](https://www.pgadmin.org/) and [DBeaver](https://dbeaver.io/) are popular free choices. They make browsing tables easy. This course uses `psql`, because it is available wherever PostgreSQL is, including on servers with no graphical interface.

**Your own code.** Any PostgreSQL driver accepts the URI above. In real projects, read it from an environment variable and never commit a password. [Module 23](../23-application-integration/01-parameterised-queries-and-sql-injection.md#a-query-from-java) covers connecting from applications.

> [!NOTE]
> Connecting from your computer requires the password, but `psql` inside the container does not ask for one. The image trusts connections made from within the container. PostgreSQL decides this through a file named `pg_hba.conf`, covered in [Module 24](../24-security/01-roles-and-authentication.md#authentication-who-may-connect).

## Troubleshooting

| Symptom | Likely cause | Fix |
|---|---|---|
| `Cannot connect to the Docker daemon` | Docker is installed but not running | Start Docker Desktop, or the Docker service on Linux |
| `port is already allocated` or `address already in use` | Another program, often another PostgreSQL, uses port 5432 | Change the port to `"127.0.0.1:5433:5432"` in `docker-compose.yml`, and connect to 5433 |
| `service "db" is not running` | The database has not been started | Run `docker compose up -d --wait` |
| `no configuration file provided` | You are in the wrong folder | Change to the folder containing `docker-compose.yml` |
| `connection refused` from a client | The server is stopped, or the port is wrong | Check `docker compose ps` |
| `password authentication failed` | Wrong password, or you reached a different PostgreSQL on that port | Check the settings, then check for a second installation |
| `relation "books" does not exist` | You are connected to another database, or the data failed to load | Run `\conninfo` in `psql`, then check `docker compose logs db` |
| Changes to the init files have no effect | They run only on an empty volume | Reset with `docker compose down -v` |

When something fails, read `docker compose logs db` first. PostgreSQL's log messages usually name the problem.

## Interview questions

<details>
<summary><strong>1. Why should a database container store its data in a volume?</strong></summary>

A container's own file system is discarded when the container is removed, for example when it is upgraded. A volume is managed separately, so the data survives. For a database, running without a volume means losing everything the first time the container is replaced.

</details>

<details>
<summary><strong>2. Can you upgrade PostgreSQL by changing the image from <code>postgres:18</code> to <code>postgres:19</code>?</strong></summary>

Not by itself. The format of the data files changes between major versions, so version 19 cannot open files written by 18. You need `pg_upgrade`, a dump and restore, or logical replication. Minor versions, such as 18.6 to 18.7, use the same format, so replacing the program is enough. [Module 25](../25-operations/06-major-version-upgrades.md) covers upgrades.

</details>

<details>
<summary><strong>3. What information does a client need to connect to PostgreSQL?</strong></summary>

Host, port, database, user, and usually a password or another credential such as a certificate. A connection is always to one specific database. To work with a different database on the same server, you open another connection.

</details>

<details>
<summary><strong>4. Why publish the port as <code>127.0.0.1:5432:5432</code> instead of <code>5432:5432</code>?</strong></summary>

The short form listens on every network interface, so other machines on the network could reach the database. Binding to `127.0.0.1` limits it to the local computer. That matters most when the password is weak, as it is here.

</details>

## Exercises

**1.** Prove that data survives a restart. Add a row, stop the database, start it, and look for the row.

<details>
<summary>Show answer</summary>

In `psql`, run `INSERT INTO categories (name) VALUES ('Test');` and leave with `\q`. Then run `docker compose down` and `docker compose up -d --wait`. Connect again and run `SELECT * FROM categories WHERE name = 'Test';`. The row is still there, because the volume was kept.

Now run `docker compose down -v`, start again, and repeat the query. The row is gone, because `-v` deleted the volume and the init files ran on a new, empty one.

</details>

**2.** You add a column to `01-schema.sql`, run `docker compose down` and `docker compose up -d --wait`, but the column does not appear. Why?

<details>
<summary>Show answer</summary>

The init files run only when the volume is empty. `docker compose down` without `-v` keeps it. Either reset with `-v`, which loses any other changes, or apply the change to the running database with `ALTER TABLE`. Real systems always use the second approach, through migrations ([Module 14](../14-schema-migrations/01-versioned-migrations.md)).

</details>

**3.** Without connecting, how can you tell whether the server started correctly?

<details>
<summary>Show answer</summary>

`docker compose ps` shows the container's state, including `healthy` once its health check passes. `docker compose logs db` shows the log, which should contain `database system is ready to accept connections`. That line appears twice after a first start, because the server restarts once after running the init files.

</details>

## Summary

- `docker compose up -d --wait` starts the database, and `docker compose exec db psql -U student -d bookstore` opens a prompt.
- Data lives in a volume. `down` keeps it and `down -v` deletes it.
- The files in `database/init` run only on an empty volume.
- Every client needs a host, port, database, user and password.
- When something goes wrong, read the server's log first.

---

Previous: [SQL and Command Categories](02-sql-and-command-categories.md) | [Module 1 contents](README.md) | Next: [psql and the Sample Database](04-psql-and-sample-database.md)
