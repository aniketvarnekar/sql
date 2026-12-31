import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

public class CacheDemo {
    record Entry(CompletableFuture<String> value, Instant expires) {}

    static final Map<String, String> SIMPLE = new ConcurrentHashMap<>();
    static final Map<String, Entry> CACHE = new ConcurrentHashMap<>();
    static final AtomicInteger QUERIES = new AtomicInteger();

    /** Looks in the cache, and asks the database if nothing is there. */
    static String simple(String key, Supplier<String> loader) {
        String value = SIMPLE.get(key);
        if (value == null) {
            value = loader.get();
            SIMPLE.put(key, value);
        }
        return value;
    }

    /** The first request loads the value. All others wait for the same result. */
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

    public static void main(String[] args) throws Exception {
        try (HikariDataSource pool = Database.pool(20)) {
            Supplier<String> report = () -> ask(pool, "SELECT count(*) FROM orders, pg_sleep(0.5)");
            Duration minute = Duration.ofMinutes(1);

            inParallel(20, () -> simple("report", report));
            System.out.println("simple cache, 20 requests at once: " + QUERIES.getAndSet(0) + " queries");

            inParallel(20, () -> cached("report", minute, report));
            System.out.println("shared loading, 20 requests at once: " + QUERIES.getAndSet(0) + " query");

            Supplier<String> balance = () -> ask(pool, "SELECT balance FROM lab.accounts WHERE account_id = 1");
            System.out.println("balance: " + cached("account:1", minute, balance));
            ask(pool, "UPDATE lab.accounts SET balance = balance + 1 WHERE account_id = 1 RETURNING balance");
            System.out.println("after the change, from the cache: " + cached("account:1", minute, balance));
            CACHE.remove("account:1");
            System.out.println("after deleting the entry: " + cached("account:1", minute, balance));
        }
    }

    static void inParallel(int threads, Supplier<String> task) throws Exception {
        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                results.add(executor.submit(task::get));
            }
            for (Future<String> result : results) {
                result.get();
            }
        }
    }

    static String ask(HikariDataSource pool, String sql) {
        QUERIES.incrementAndGet();
        try (Connection connection = pool.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(sql)) {
            rows.next();
            return rows.getString(1);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
