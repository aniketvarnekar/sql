import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

/** Reads a million rows without keeping them all in memory. Needs the large practice tables. */
public class LargeResult {
    public static void main(String[] args) throws Exception {
        try (Connection connection = Database.connect()) {
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement("SELECT order_id, total FROM large.orders")) {
                statement.setFetchSize(1_000);
                BigDecimal sum = BigDecimal.ZERO;
                long rowCount = 0;
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        sum = sum.add(rows.getBigDecimal("total"));
                        rowCount++;
                    }
                }
                System.out.println(rowCount + " rows, total " + sum);
            }
            connection.commit();
        }
    }
}
