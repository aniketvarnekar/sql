import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;

/** An order and its event in one transaction, and a relay that forwards the events. Needs reset.sql. */
public class Outbox {

    static void placeOrder(Connection connection, String book, boolean fail) throws SQLException {
        connection.setAutoCommit(false);
        try (PreparedStatement order = connection.prepareStatement(
                     "INSERT INTO lab.orders (book) VALUES (?) RETURNING order_id");
             PreparedStatement event = connection.prepareStatement("""
                     INSERT INTO lab.outbox (event_type, payload)
                     VALUES ('order_placed', jsonb_build_object('order_id', ?::int, 'book', ?::text))
                     """);
             Statement notify = connection.createStatement()) {
            order.setString(1, book);
            int orderId;
            try (ResultSet rows = order.executeQuery()) {
                rows.next();
                orderId = rows.getInt(1);
            }
            event.setInt(1, orderId);
            event.setString(2, book);
            event.executeUpdate();
            notify.execute("NOTIFY outbox");
            if (fail) {
                throw new IllegalStateException("error before the commit");
            }
            connection.commit();
        } catch (SQLException | RuntimeException e) {
            connection.rollback();
            throw e;
        }
    }

    /** Sends all waiting events, and returns how many there were. */
    static int relay(Connection connection) throws SQLException {
        connection.setAutoCommit(false);
        int sent = 0;
        try (Statement select = connection.createStatement();
             PreparedStatement done = connection.prepareStatement(
                     "UPDATE lab.outbox SET sent_at = now() WHERE event_id = ?");
             ResultSet rows = select.executeQuery("""
                     SELECT event_id, event_type, payload
                     FROM lab.outbox
                     WHERE sent_at IS NULL
                     ORDER BY event_id
                     LIMIT 100
                     FOR UPDATE SKIP LOCKED
                     """)) {
            while (rows.next()) {
                send(rows.getLong(1), rows.getString(2), rows.getString(3));
                done.setLong(1, rows.getLong(1));
                done.executeUpdate();
                sent++;
            }
            connection.commit();
        } catch (SQLException | RuntimeException e) {
            connection.rollback();
            throw e;
        }
        return sent;
    }

    /** The endless loop of a real relay. A signal wakes it, and the timeout covers lost signals. */
    static void relayForever(Connection listener, Connection relay) throws SQLException {
        try (Statement statement = listener.createStatement()) {
            statement.execute("LISTEN outbox");
        }
        while (!Thread.currentThread().isInterrupted()) {
            while (relay(relay) > 0) {
                // There may be more than one batch.
            }
            listener.unwrap(PGConnection.class).getNotifications(10_000);
        }
    }

    /** Stands for a call to a message broker or another service. */
    static void send(long id, String type, String payload) {
        System.out.println("   sent " + id + " " + type + " " + payload);
    }

    public static void main(String[] args) throws Exception {
        try (Connection shop = Database.connect();
             Connection relay = Database.connect();
             Connection listener = Database.connect()) {
            try (Statement statement = listener.createStatement()) {
                statement.execute("LISTEN outbox");
            }

            placeOrder(shop, "A Winter in Kyoto", false);
            try {
                placeOrder(shop, "The Glass Orchard", true);
            } catch (IllegalStateException e) {
                System.out.println("Second order: " + e.getMessage());
            }
            placeOrder(shop, "Bread and Salt", false);

            PGNotification[] signals = listener.unwrap(PGConnection.class).getNotifications(1_000);
            System.out.println("Signal received: " + (signals.length > 0));
            System.out.println("First run: " + relay(relay));
            System.out.println("Second run: " + relay(relay));
        }
    }
}
