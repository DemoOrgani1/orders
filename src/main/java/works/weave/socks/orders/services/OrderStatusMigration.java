package works.weave.socks.orders.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;
import works.weave.socks.orders.entities.CustomerOrder;
import works.weave.socks.orders.values.OrderStatus;

import java.util.List;

/**
 * Moves stored orders onto the Pending / Confirmed / Shipped / Delivered / Cancelled lifecycle, at every startup:
 * <ul>
 * <li>PLACED (paid and saved, under the previous lifecycle) becomes CONFIRMED, with confirmedAt = the order date;</li>
 * <li>no status (saved before statuses existed, and already shipped at checkout) becomes SHIPPED.</li>
 * </ul>
 * Idempotent and safe on several instances at once: each update only matches the old value, so running it again
 * changes nothing. A failure is logged and does not stop the service; the next start retries.
 */
@Component
public class OrderStatusMigration implements ApplicationRunner {
    static final int BATCH = 500;

    private final Logger LOG = LoggerFactory.getLogger(getClass());

    private final MongoOperations mongo;

    @Autowired
    public OrderStatusMigration(MongoOperations mongo) {
        this.mongo = mongo;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            migrate();
        } catch (RuntimeException e) {
            LOG.error("Order status migration failed; it will run again at the next start", e);
        }
    }

    /** Returns {placed -> confirmed, missing -> shipped} counts. */
    public int[] migrate() {
        int confirmed = confirmPlacedOrders();
        int shipped = mongo.updateMulti(new Query(Criteria.where("status").is(null)),
                new Update().set("status", OrderStatus.SHIPPED), CustomerOrder.class).getN();
        if (confirmed > 0 || shipped > 0) {
            LOG.info("Order status migration: " + confirmed + " Placed order(s) now Confirmed, " + shipped
                    + " order(s) without a status now Shipped");
        }
        return new int[]{confirmed, shipped};
    }

    /** One update per order, because confirmedAt is copied from each order's own date. */
    private int confirmPlacedOrders() {
        int total = 0;
        while (true) {
            List<CustomerOrder> batch = mongo.find(
                    new Query(Criteria.where("status").is(OrderStatus.LEGACY_PLACED)).limit(BATCH), CustomerOrder.class);
            if (batch.isEmpty()) {
                return total;
            }
            int changed = 0;
            for (CustomerOrder order : batch) {
                Update update = new Update().set("status", OrderStatus.CONFIRMED);
                if (order.getDate() != null) {
                    update.set("confirmedAt", order.getDate());
                }
                changed += mongo.updateFirst(new Query(Criteria.where("id").is(order.getId())
                        .and("status").is(OrderStatus.LEGACY_PLACED)), update, CustomerOrder.class).getN();
            }
            total += changed;
            // A short batch was the last one; a batch where nothing changed would only be found again.
            if (batch.size() < BATCH || changed == 0) {
                return total;
            }
        }
    }
}
