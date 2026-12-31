import com.zaxxer.hikari.HikariDataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/** An idempotent payment. Needs the tables from database/concurrency/reset.sql. */
public class Charge {

    /** Returns true if the money was taken now, and false if the request had already been handled. */
    static boolean charge(Connection connection, String requestId, int accountId, BigDecimal amount) throws SQLException {
        connection.setAutoCommit(false);
        try {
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
            try (PreparedStatement update = connection.prepareStatement("""
                    UPDATE lab.accounts SET balance = balance - ?
                    WHERE account_id = ? AND balance >= ?
                    """)) {
                update.setBigDecimal(1, amount);
                update.setInt(2, accountId);
                update.setBigDecimal(3, amount);
                if (update.executeUpdate() == 0) {
                    throw new IllegalStateException("not enough money");
                }
            }
            connection.commit();
            return true;
        } catch (SQLException | RuntimeException e) {
            connection.rollback();
            throw e;
        }
    }

    /** The same key with other data is a mistake of the caller, not a repetition. */
    static void checkSamePayment(Connection connection, String requestId, int accountId, BigDecimal amount) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT account_id = ? AND amount = ? FROM lab.charges WHERE request_id = ?")) {
            select.setInt(1, accountId);
            select.setBigDecimal(2, amount);
            select.setString(3, requestId);
            try (ResultSet rows = select.executeQuery()) {
                rows.next();
                if (!rows.getBoolean(1)) {
                    throw new IllegalArgumentException("request id already used for another payment");
                }
            }
        }
    }

    public static void main(String[] args) throws Exception {
        try (HikariDataSource pool = Database.pool(2)) {
            for (int i = 1; i <= 3; i++) {
                try (Connection connection = pool.getConnection()) {
                    System.out.println("Request a-17, attempt " + i + ", charged: "
                            + charge(connection, "a-17", 1, new BigDecimal("30")));
                }
            }
            try (Connection connection = pool.getConnection()) {
                charge(connection, "a-17", 1, new BigDecimal("99"));
            } catch (IllegalArgumentException e) {
                System.out.println("Request a-17 with another amount: " + e.getMessage());
            }
            try (Connection connection = pool.getConnection()) {
                charge(connection, "b-18", 1, new BigDecimal("500"));
            } catch (IllegalStateException e) {
                System.out.println("Request b-18: " + e.getMessage());
            }
            try (Connection connection = pool.getConnection();
                 Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery(
                         "SELECT balance, (SELECT count(*) FROM lab.charges) FROM lab.accounts WHERE account_id = 1")) {
                rows.next();
                System.out.println("Balance " + rows.getBigDecimal(1) + ", charges " + rows.getInt(2));
            }
        }
    }
}
