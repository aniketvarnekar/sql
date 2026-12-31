# Retries and Idempotency

Previous: [ORMs and the N+1 Problem](03-orms-and-the-n-plus-one-problem.md) | [Module 23 contents](README.md) | Next: [LISTEN, NOTIFY and the Outbox Pattern](05-listen-notify-and-the-outbox-pattern.md)

Connections break, transactions collide, servers restart. A robust application tries again. But whoever repeats a payment may charge the customer twice. This chapter shows both halves of the solution: repeating correctly, and making repetition harmless.

**You will learn to:**

- decide which errors are worth repeating
- write a transaction method in Java that repeats safely
- make requests idempotent with a unique key
- connect external services, such as a payment provider, correctly

## Which errors are worth repeating?

PostgreSQL gives every error a five-character code, the **SQLSTATE**. In Java, `getSQLState()` returns it. Check the code, never the text of the message, which depends on the language and version.

| SQLSTATE | Meaning | Repeat? |
|---|---|---|
| `40001`, `40P01` | Serialisation error, deadlock | Yes, the entire transaction |
| `55P03` | Lock not available | Yes, after a pause |
| `57P01`, class `08` | Server shut down, connection broken | Yes, but see the next section |
| `53300` | Too many connections | Yes, after a longer pause |
| `57014` | Cancelled, for example by a time limit | Rarely. It will probably take just as long again |
| `23505` | Duplicate key | No. Handle it as an expected case |
| Other codes in class `23` | Constraint violated | No. The data is wrong |
| Class `42` | Syntax error, missing table or privilege | No. The program is wrong |

For the first line, nothing has been changed: PostgreSQL has rolled back the transaction, and repeating is always safe. This does not hold for a broken connection.

## The uncertain commit

```mermaid
sequenceDiagram
    participant C as Client
    participant A as Application
    participant D as PostgreSQL
    C->>A: pay order 17
    A->>D: BEGIN, INSERT, UPDATE
    A->>D: COMMIT
    Note over D: is saved
    D--xA: the connection breaks
    Note over A: Was it saved or not?
    A--xC: error or no answer
    C->>A: pay order 17 (again)
```

If the connection breaks *before* the `COMMIT`, nothing is saved. If it breaks *afterwards*, everything is saved, but the application receives the same error. It cannot tell the two apart.

The same happens at every stage. The browser loses its connection and the user presses the button again. A gateway repeats the request after a time limit. A message queue delivers a message twice. You cannot prevent repetitions, so **the operation must tolerate them**.

## Idempotency

An operation is **idempotent** if executing it several times has the same effect as executing it once.

| Idempotent by nature | Not idempotent |
|---|---|
| `SET status = 'paid'` | `SET balance = balance - 30` |
| `DELETE ... WHERE order_id = 17` | `INSERT` without a unique key |
| `INSERT ... ON CONFLICT DO NOTHING` | Sending an email |
| `SELECT` | Charging a card |

Sometimes a different formulation is enough. "Set the stock to 12" is idempotent, "reduce it by 1" is not. With the first form, however, you can lose updates. Usually, therefore, you need the second, plus a key.

### An idempotency key

The **client** creates a key for each *intention*, such as a UUID, and sends the same one with every repetition. The server saves the key in the **same transaction** as the change:

```java
try (PreparedStatement insert = connection.prepareStatement("""
        INSERT INTO lab.charges (request_id, account_id, amount)
        VALUES (?, ?, ?)
        ON CONFLICT (request_id) DO NOTHING
        """)) {
    insert.setString(1, requestId);
    insert.setInt(2, accountId);
    insert.setBigDecimal(3, amount);
    if (insert.executeUpdate() == 0) {
        checkSamePayment(connection, requestId, accountId, amount);
        connection.rollback();
        return false;
    }
}
```

If the key is new, `executeUpdate()` returns 1, and the money is deducted in the same transaction. If it exists, it returns 0, and nothing else happens. The program [`Charge.java`](examples/src/main/java/Charge.java) sends the same request three times. It needs the tables from `reset.sql`:

```bash
mvn -q compile exec:java -Dexec.mainClass=Charge
```

```text
Request a-17, attempt 1, charged: true
Request a-17, attempt 2, charged: false
Request a-17, attempt 3, charged: false
Request a-17 with another amount: request id already used for another payment
Request b-18: not enough money
Balance 70.00, charges 1
```

The failed request `b-18` left no key behind, because the rollback removed that too. The customer can try again with the same key after paying money in.

### What if both arrive at the same time?

The primary key takes care of it. The second request waits until the first has decided:

```sql
-- Session A
BEGIN;
INSERT INTO lab.charges (request_id, account_id, amount) VALUES ('a-17', 1, 30) ON CONFLICT (request_id) DO NOTHING;
-- Session B
BEGIN;
INSERT INTO lab.charges (request_id, account_id, amount) VALUES ('a-17', 1, 30) ON CONFLICT (request_id) DO NOTHING;
-- Session A
UPDATE lab.accounts SET balance = balance - 30 WHERE account_id = 1;
COMMIT;
-- Session B
ROLLBACK;
SELECT balance FROM lab.accounts WHERE account_id = 1;
```

```text
-- Session A
BEGIN
INSERT 0 1

-- Session B
BEGIN
(waits)

-- Session A
UPDATE 1
COMMIT

-- Session B continues
INSERT 0 0

-- Session B
ROLLBACK
 balance
---------
   70.00
(1 row)
```

If A had been rolled back instead, B's `INSERT` would have succeeded, and B would have made the payment. Exactly one of the two takes effect in either case.

A `SELECT` beforehand ("does the key exist?") cannot do this. Both would find nothing, and both would pay.

### Details that matter

- **The client creates the key**, once per intention and before the first attempt. If the server creates it, each repetition gets a new one.
- **Compare the contents.** The same key with another amount is a mistake by the caller. The example reports it instead of staying silent.
- **Return the same answer.** The repetition should receive the same result as the first request, for example the number of the order. Store the answer in the row with the key, or read it again.
- **Clean up.** Delete old keys after a period in which no more repetitions can arrive, such as a few days or weeks.

Often a natural key already exists. "One payment per invoice" is a unique constraint on `invoice_id`, and needs no additional column.

## Repeating transactions in Java

```java
static <T> T inTransaction(HikariDataSource pool, int isolation, Work<T> work) throws Exception {
    for (int attempt = 1; ; attempt++) {
        try (Connection connection = pool.getConnection()) {
            connection.setAutoCommit(false);
            connection.setTransactionIsolation(isolation);
            try {
                T result = work.run(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            }
        } catch (SQLException e) {
            if (!RETRYABLE.contains(e.getSQLState()) || attempt == 20) {
                throw e;
            }
            repeated.incrementAndGet();
        }
        long limit = Math.min(500, 5L << attempt);
        Thread.sleep(ThreadLocalRandom.current().nextLong(limit));
    }
}
```

`RETRYABLE` contains `40001` and `40P01`. Five details make the method correct:

1. **The whole transaction is repeated**, including all reads and decisions. The values read before are out of date.
2. **There is always a `rollback()`** after an error, before the connection goes back to the pool.
3. **The connection is returned before the pause**, so that others can use it.
4. **The number of attempts is limited.** Afterwards, the error is passed on. For a web request, 3 to 5 attempts are usual. The example has more because its threads all want the same row.
5. **The pause grows, and is random.** Without the random part, those who collided would all try again at the same moment, and collide again.

The program [`Retry.java`](examples/src/main/java/Retry.java) has 8 threads withdraw 1 from the same account, 80 times in total. The code deliberately reads the balance, calculates in Java and writes it back:

```bash
mvn -q compile exec:java -Dexec.mainClass=Retry
```

```text
READ COMMITTED: 100 - 80 withdrawals = 20 is correct: false, repeated: false
REPEATABLE READ: 100 - 80 withdrawals = 20 is correct: true, repeated: true
```

With `READ COMMITTED`, withdrawals are lost without any error. With `REPEATABLE READ`, PostgreSQL reports each collision, and repeating leads to the correct result.

> [!IMPORTANT]
> The code inside the transaction can run several times. It must not do anything that a rollback does not undo: no emails, no calls to other services, no changes to variables outside.

In Spring, `@Retryable` can take over this task. It must act *outside* `@Transactional`. If it is inside, it repeats in a transaction that has already been aborted, and every attempt fails with `25P02`.

### Repeat only at one level

If the browser, gateway, service and database layer each make three attempts, one click can become 3⁴ = 81 executions. This happens precisely when the server is already overloaded. Decide on **one** level for repetitions, usually the outermost for broken connections and the transaction method for `40001` and `40P01`.

## External services

A payment provider knows nothing about your transaction. There are two tempting orders, and both are wrong:

| Order | What can go wrong |
|---|---|
| Charge the card, then `COMMIT` | The `COMMIT` fails: charged, but no order |
| `COMMIT`, then charge the card | The program crashes in between: an order, but no payment, and nobody notices |

The solution is to save the **intention** first, and use a state for every step:

```mermaid
flowchart LR
    A["Transaction 1<br/>save the order as<br/>payment_pending"] --> B["Call the provider<br/>with the key<br/>outside any transaction"]
    B -->|success| C["Transaction 2<br/>paid"]
    B -->|declined| D["Transaction 2<br/>declined"]
    B -->|no answer| E["Stays<br/>payment_pending"]
    E -->|"a job repeats it<br/>with the same key"| B
```

1. In the first transaction, the order is saved as `payment_pending`, along with a key for the payment.
2. The provider is called **outside** a transaction. No connection is occupied and no lock is held during this time. Many providers accept an idempotency key for exactly this purpose.
3. A second transaction saves the result.
4. A job regularly looks for orders that have been `payment_pending` for too long, and repeats the call **with the same key**, or asks the provider for the state.

No crash, at whatever point, leads to a double charge or a forgotten order. The state in the database always tells what still needs to be done.

If the service does not support a key, first ask it whether the operation has already been executed. If that is impossible too, you have to choose: rather twice, or rather not at all? For a reminder email, twice is acceptable. For a bank transfer, a person should check it.

## "Exactly once" does not exist

| Delivery | Meaning | How |
|---|---|---|
| At most once | Can be lost | Do not repeat |
| At least once | Can arrive twice | Repeat until confirmed |
| Exactly once, in effect | Can arrive twice, but takes effect once | At least once, **plus** an idempotent recipient |

Between two systems, no protocol can guarantee that a message is *delivered* exactly once, because the last confirmation can always be lost. What can be achieved is that it *takes effect* once.

## Differences in other databases

- **Codes:** MySQL reports a deadlock as error 1213 with SQLSTATE `40001`, SQL Server as error 1205, and Oracle as ORA-00060. Java's `SQLException` offers `getErrorCode()` for such numbers.
- **After a deadlock**, MySQL and SQL Server roll back the whole transaction. Oracle only undoes the one statement, and the application has to decide.
- **`ON CONFLICT DO NOTHING`** corresponds most closely to `INSERT IGNORE` in MySQL, which however also turns other errors into warnings. Elsewhere, you catch the duplicate key error, or use `MERGE`.
- **CockroachDB** and other distributed databases report `40001` far more often. There, a method like the one above is compulsory.

## Common mistakes

- **Repeating only the failed statement**, instead of the transaction.
- **Repeating every error**, including incorrect SQL.
- **No pause, or always the same one.**
- **Creating the key on the server**, or a new one per attempt.
- **Saving the key in a separate transaction.** A crash in between makes the request appear done, although it is not.
- **Calling a payment provider inside a transaction.**
- **Repeating at several levels** at once.

## Interview questions

<details>
<summary><strong>1. How do you prevent a customer from being charged twice when they click twice?</strong></summary>

The client creates an idempotency key per payment and sends it with every attempt. The server inserts it with a unique constraint in the same transaction as the change. If it already exists, the server returns the first result. Disabling the button in the browser helps users, but is no guarantee.

</details>

<details>
<summary><strong>2. The connection breaks during COMMIT. What do you know?</strong></summary>

Nothing certain. The transaction may have been saved or not. The application must find out, for example using the key, or repeat an operation that is idempotent.

</details>

<details>
<summary><strong>3. Why is the pause between attempts random?</strong></summary>

Transactions that collided fail at the same time. With equal pauses, they would start again at the same time and collide again. Randomness, called jitter, spreads them. The growing pause also relieves an overloaded server.

</details>

<details>
<summary><strong>4. Why does a call to another service not belong in a transaction?</strong></summary>

Three reasons. During the call, it holds locks and a connection. A rollback does not undo the call. And if the transaction is repeated, the call is executed again. It is better to save the intention, call the service afterwards and save the result in a second transaction.

</details>

## Exercises

**1.** Which of these operations are idempotent? (a) `UPDATE books SET price = price * 1.1`, (b) `UPDATE orders SET status = 'shipped' WHERE order_id = 14`, (c) `INSERT INTO reviews ...` with a unique constraint on book and customer.

<details>
<summary>Show answer</summary>

(a) No, every execution increases the price again. (b) Yes. If, however, the order was set to `delivered` in the meantime, a late repetition resets it. The condition `AND status = 'pending'` prevents this. (c) Yes in effect: the second attempt fails with `23505` and changes nothing. With `ON CONFLICT DO NOTHING`, there is no error either.

</details>

**2.** A message "stock +5 for book 3" can arrive twice. Write a statement that processes it only once, and test it with temporary tables.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE TEMP TABLE processed (message_id text PRIMARY KEY);
CREATE TEMP TABLE stock AS SELECT book_id, stock FROM books WHERE book_id = 3;
WITH new_message AS (
    INSERT INTO processed VALUES ('m-1') ON CONFLICT DO NOTHING RETURNING message_id
)
UPDATE stock SET stock = stock + 5 WHERE book_id = 3 AND EXISTS (SELECT 1 FROM new_message);
WITH new_message AS (
    INSERT INTO processed VALUES ('m-1') ON CONFLICT DO NOTHING RETURNING message_id
)
UPDATE stock SET stock = stock + 5 WHERE book_id = 3 AND EXISTS (SELECT 1 FROM new_message);
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
SELECT 1
UPDATE 1
UPDATE 0
ROLLBACK
```

The second execution changes nothing, `UPDATE 0`. Both steps are in one statement, so they succeed or fail together.

</details>

**3.** In the method `inTransaction`, somebody moves `Thread.sleep` into the inner `catch`, directly after the `rollback()`. Everything still works in the test. What is the disadvantage?

<details>
<summary>Show answer</summary>

The connection is still borrowed there. During the pause, it lies unused, while other threads wait for it. When many transactions collide, the pauses occupy the whole pool, and the application stands still although the database has nothing to do.

</details>

## Summary

- Decide by SQLSTATE. Always repeat `40001` and `40P01`, and always the entire transaction.
- After a broken connection, you do not know whether the `COMMIT` succeeded.
- An idempotency key with a unique constraint, in the same transaction, makes repetition harmless.
- Use a random, growing pause, a limited number of attempts, and only one level.
- Save the intention before calling an external service, and call it outside the transaction.

---

Previous: [ORMs and the N+1 Problem](03-orms-and-the-n-plus-one-problem.md) | [Module 23 contents](README.md) | Next: [LISTEN, NOTIFY and the Outbox Pattern](05-listen-notify-and-the-outbox-pattern.md)
