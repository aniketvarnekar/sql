import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.List;
import java.util.function.Function;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;

public class NPlusOne {

    @Entity(name = "Customer")
    @Table(name = "customers")
    static class Customer {
        @Id
        @Column(name = "customer_id")
        Integer id;

        @Column(name = "first_name")
        String firstName;

        @OneToMany(mappedBy = "customer")
        List<Order> orders;
    }

    @Entity(name = "Order")
    @Table(name = "orders")
    static class Order {
        @Id
        @Column(name = "order_id")
        Integer id;

        String status;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "customer_id")
        Customer customer;
    }

    /** Only the columns that the page needs. */
    record CustomerSummary(String firstName, long orders) {}

    public static void main(String[] args) {
        try (SessionFactory factory = configuration().buildSessionFactory()) {
            count(factory, "Lazy loading in a loop", session -> total(
                    session.createSelectionQuery("from Customer c order by c.id", Customer.class).getResultList()));

            count(factory, "join fetch", session -> total(
                    session.createSelectionQuery(
                            "from Customer c left join fetch c.orders order by c.id", Customer.class).getResultList()));

            count(factory, "Projection to a record", session -> session.createSelectionQuery(
                            "select c.firstName, count(o) from Customer c left join c.orders o group by c.id, c.firstName",
                            CustomerSummary.class)
                    .getResultList().stream().mapToLong(CustomerSummary::orders).sum());
        }

        Configuration batched = configuration().setProperty("hibernate.default_batch_fetch_size", "50");
        try (SessionFactory factory = batched.buildSessionFactory()) {
            count(factory, "Lazy loading with batch size 50", session -> total(
                    session.createSelectionQuery("from Customer c order by c.id", Customer.class).getResultList()));
        }
    }

    /** Looks harmless, but customer.orders can execute a query. */
    static long total(List<Customer> customers) {
        long orders = 0;
        for (Customer customer : customers) {
            orders += customer.orders.size();
        }
        return orders;
    }

    static void count(SessionFactory factory, String name, Function<Session, Long> work) {
        factory.getStatistics().clear();
        Long orders = factory.fromSession(work);
        long statements = factory.getStatistics().getPrepareStatementCount();
        System.out.printf("%-31s %2d statements, %d orders%n", name, statements, orders);
    }

    static Configuration configuration() {
        java.util.logging.Logger.getLogger("org.hibernate").setLevel(java.util.logging.Level.OFF);
        return new Configuration()
                .addAnnotatedClass(Customer.class)
                .addAnnotatedClass(Order.class)
                .setProperty("hibernate.connection.url", Database.URL)
                .setProperty("hibernate.connection.username", Database.USER)
                .setProperty("hibernate.connection.password", Database.PASSWORD)
                .setProperty("hibernate.generate_statistics", "true");
    }
}
