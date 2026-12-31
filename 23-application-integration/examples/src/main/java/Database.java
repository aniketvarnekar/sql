import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/** Connection details, taken from the environment, with the values of this course as defaults. */
final class Database {
    static final String URL = setting("DB_URL", "jdbc:postgresql://localhost:5432/bookstore");
    static final String USER = setting("DB_USER", "student");
    static final String PASSWORD = setting("DB_PASSWORD", "student");

    static Connection connect() throws SQLException {
        return DriverManager.getConnection(URL, USER, PASSWORD);
    }

    static HikariDataSource pool(int size) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(URL);
        config.setUsername(USER);
        config.setPassword(PASSWORD);
        config.setMaximumPoolSize(size);
        config.setConnectionTimeout(2_000);
        return new HikariDataSource(config);
    }

    private static String setting(String name, String fallback) {
        String value = System.getenv(name);
        return value != null ? value : fallback;
    }

    private Database() {}
}
