import java.io.StringReader;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.postgresql.PGConnection;

/** Compares ways to write and read many rows. The times depend on your computer. */
public class BatchInsert {
    static final int ROWS = 10_000;

    interface Work {
        void run(Connection connection) throws Exception;
    }

    public static void main(String[] args) throws Exception {
        for (int round = 1; round <= 2; round++) {
            System.out.println("Round " + round);
            measure("one statement per row", Database.URL, BatchInsert::single);
            measure("JDBC batch", Database.URL, BatchInsert::batch);
            measure("JDBC batch, rewritten", Database.URL + "?reWriteBatchedInserts=true", BatchInsert::batch);
            measure("COPY", Database.URL, BatchInsert::copy);
        }
    }

    static void single(Connection connection) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("INSERT INTO numbers VALUES (?, ?)")) {
            for (int i = 0; i < ROWS; i++) {
                insert.setInt(1, i);
                insert.setString(2, "row " + i);
                insert.executeUpdate();
            }
        }
    }

    static void batch(Connection connection) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("INSERT INTO numbers VALUES (?, ?)")) {
            for (int i = 0; i < ROWS; i++) {
                insert.setInt(1, i);
                insert.setString(2, "row " + i);
                insert.addBatch();
                if ((i + 1) % 1_000 == 0) {
                    insert.executeBatch();
                }
            }
            insert.executeBatch();
        }
    }

    static void copy(Connection connection) throws Exception {
        StringBuilder data = new StringBuilder();
        for (int i = 0; i < ROWS; i++) {
            data.append(i).append(",row ").append(i).append('\n');
        }
        connection.unwrap(PGConnection.class).getCopyAPI()
                .copyIn("COPY numbers FROM STDIN (FORMAT csv)", new StringReader(data.toString()));
    }

    static void measure(String name, String url, Work work) throws Exception {
        try (Connection connection = DriverManager.getConnection(url, Database.USER, Database.PASSWORD)) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TEMP TABLE numbers (n integer, note text)");
                long start = System.nanoTime();
                work.run(connection);
                long ms = (System.nanoTime() - start) / 1_000_000;
                try (ResultSet rows = statement.executeQuery("SELECT count(*) FROM numbers")) {
                    rows.next();
                    System.out.printf("  %-24s %5d ms, %d rows%n", name, ms, rows.getInt(1));
                }
            }
            connection.rollback();
        }
    }
}
