import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;

public class SqlInjection {

    /** Never do this: the input becomes part of the SQL text. */
    static void searchUnsafe(Connection connection, String input) throws SQLException {
        String sql = "SELECT title, price FROM books WHERE stock > 0 AND title ILIKE '%" + input + "%'";
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(sql)) {
            print(rows);
        }
    }

    /** The input is sent separately, and is never read as SQL. */
    static void searchSafe(Connection connection, String input) throws SQLException {
        String sql = "SELECT title, price FROM books WHERE stock > 0 AND title ILIKE '%' || ? || '%'";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, input);
            try (ResultSet rows = statement.executeQuery()) {
                print(rows);
            }
        }
    }

    /** Names of columns cannot be parameters, so they come from a fixed list. */
    static final Map<String, String> SORT_COLUMNS = Map.of(
            "title", "title",
            "cheapest", "price, title",
            "newest", "published_year DESC NULLS LAST, title");

    static void listSorted(Connection connection, String sort) throws SQLException {
        String orderBy = SORT_COLUMNS.getOrDefault(sort, "title");
        String sql = "SELECT title, price FROM books ORDER BY " + orderBy + " LIMIT 2";
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rows = statement.executeQuery()) {
            print(rows);
        }
    }

    /** A list of any length is one parameter: an array. */
    static void findByIds(Connection connection, Integer... ids) throws SQLException {
        String sql = "SELECT title, price FROM books WHERE book_id = ANY (?) ORDER BY book_id";
        Array array = connection.createArrayOf("integer", ids);
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setArray(1, array);
            try (ResultSet rows = statement.executeQuery()) {
                print(rows);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        try (Connection connection = Database.connect()) {
            System.out.println("1. Normal input, unsafe query");
            searchUnsafe(connection, "atlas");
            searchUnsafe(connection, "kyoto");

            System.out.println("2. Attack on the unsafe query");
            searchUnsafe(connection, "zzz%' UNION SELECT email, 0 FROM customers WHERE customer_id <= 3 --");

            System.out.println("3. The same attack on the safe query");
            searchSafe(connection, "zzz%' UNION SELECT email, 0 FROM customers WHERE customer_id <= 3 --");

            System.out.println("4. Sorting with a fixed list");
            listSorted(connection, "cheapest");
            listSorted(connection, "price; DROP TABLE books");

            System.out.println("5. A list of ids");
            findByIds(connection, 3, 7);
        }
    }

    private static void print(ResultSet rows) throws SQLException {
        boolean empty = true;
        while (rows.next()) {
            empty = false;
            System.out.println("   " + rows.getString(1) + " | " + rows.getBigDecimal(2));
        }
        if (empty) {
            System.out.println("   (nothing found)");
        }
    }
}
