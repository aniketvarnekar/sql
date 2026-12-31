import com.zaxxer.hikari.HikariDataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Needs the tables from database/concurrency/reset.sql. */
public class Retry {
    static final Set<String> RETRYABLE = Set.of("40001", "40P01");
    static final AtomicInteger repeated = new AtomicInteger();

    interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    /** Runs the whole transaction, and repeats it after a serialization error or deadlock. */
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

    /** Reads, calculates in Java and writes. */
    static Void withdrawOne(Connection connection) throws SQLException {
        BigDecimal balance;
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT balance FROM lab.accounts WHERE account_id = 1");
             ResultSet rows = select.executeQuery()) {
            rows.next();
            balance = rows.getBigDecimal(1);
        }
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE lab.accounts SET balance = ? WHERE account_id = 1")) {
            update.setBigDecimal(1, balance.subtract(BigDecimal.ONE));
            update.executeUpdate();
        }
        return null;
    }

    public static void main(String[] args) throws Exception {
        try (HikariDataSource pool = Database.pool(8)) {
            for (int isolation : new int[] {Connection.TRANSACTION_READ_COMMITTED, Connection.TRANSACTION_REPEATABLE_READ}) {
                setBalance(pool, 100);
                repeated.set(0);
                try (ExecutorService threads = Executors.newFixedThreadPool(8)) {
                    for (int i = 0; i < 80; i++) {
                        threads.submit(() -> inTransaction(pool, isolation, Retry::withdrawOne));
                    }
                    threads.shutdown();
                    threads.awaitTermination(30, TimeUnit.SECONDS);
                }
                String name = isolation == Connection.TRANSACTION_READ_COMMITTED ? "READ COMMITTED" : "REPEATABLE READ";
                System.out.println(name + ": 100 - 80 withdrawals = 20 is correct: " + (balance(pool) == 20)
                        + ", repeated: " + (repeated.get() > 0));
            }
            setBalance(pool, 100);
        }
    }

    static int balance(HikariDataSource pool) throws SQLException {
        try (Connection connection = pool.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT balance FROM lab.accounts WHERE account_id = 1")) {
            rows.next();
            return rows.getInt(1);
        }
    }

    static void setBalance(HikariDataSource pool, int value) throws SQLException {
        try (Connection connection = pool.getConnection();
             PreparedStatement update = connection.prepareStatement("UPDATE lab.accounts SET balance = ? WHERE account_id = 1")) {
            update.setInt(1, value);
            update.executeUpdate();
        }
    }
}
