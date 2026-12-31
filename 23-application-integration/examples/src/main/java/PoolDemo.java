import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

public class PoolDemo {
    public static void main(String[] args) throws Exception {
        try (HikariDataSource pool = Database.pool(2)) {
            System.out.println("1. close() returns the connection, the server process stays the same");
            String first = ask(pool, "SELECT pg_backend_pid()");
            String second = ask(pool, "SELECT pg_backend_pid()");
            System.out.println("   same process: " + first.equals(second));

            System.out.println("2. All connections are in use");
            try (Connection a = pool.getConnection(); Connection b = pool.getConnection()) {
                pool.getConnection();
            } catch (SQLException e) {
                System.out.println("   " + e.getClass().getSimpleName() + " after two seconds of waiting");
            }

            System.out.println("3. Settings of a session survive close()");
            ask(pool, "SELECT set_config('lab.user', 'amira', false)");
            System.out.println("   next user of the connection sees: " + ask(pool, "SELECT current_setting('lab.user', true)"));

            System.out.println("4. Settings of a transaction do not");
            try (Connection connection = pool.getConnection()) {
                connection.setAutoCommit(false);
                try (Statement statement = connection.createStatement()) {
                    statement.execute("SELECT set_config('lab.tenant', '42', true)");
                }
                connection.commit();
            }
            System.out.println("   next user of the connection sees: '" + ask(pool, "SELECT current_setting('lab.tenant', true)") + "'");
        }
    }

    static String ask(HikariDataSource pool, String sql) throws SQLException {
        try (Connection connection = pool.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(sql)) {
            rows.next();
            return rows.getString(1);
        }
    }
}
