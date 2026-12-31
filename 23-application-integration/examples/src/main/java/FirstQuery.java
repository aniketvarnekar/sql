import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

public class FirstQuery {
    public static void main(String[] args) throws Exception {
        String sql = "SELECT title, price, published_year FROM books WHERE price < ? ORDER BY price, title";

        try (Connection connection = Database.connect();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setBigDecimal(1, new BigDecimal("15"));
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    String title = rows.getString("title");
                    BigDecimal price = rows.getBigDecimal("price");
                    Integer year = rows.getObject("published_year", Integer.class);
                    System.out.println(price + "  " + title + "  " + year);
                }
            }
        }
    }
}
