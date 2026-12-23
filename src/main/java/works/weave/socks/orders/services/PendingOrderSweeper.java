package works.weave.socks.orders.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import works.weave.socks.orders.entities.CustomerOrder;
import works.weave.socks.orders.values.OrderStatus;

import java.time.Clock;
import java.util.Date;

/**
 * Cancels orders a crashed checkout left PENDING, as "Checkout interrupted", once they are older than
 * orders.stock.pending-timeout-seconds (the same timeout after which their stock reservation is released). Their
 * stock and any points spent are recovered by the StockReconciler and LoyaltyReconciler, exactly as for a checkout
 * that crashed before orders were saved PENDING. Each cancel only matches a PENDING order, so it is safe with several
 * instances and never races a checkout that is just confirming.
 */
@Component
public class PendingOrderSweeper {
    static final int BATCH = 100;

    private final Logger LOG = LoggerFactory.getLogger(getClass());

    private final MongoOperations mongo;
    private final CheckoutOrders checkoutOrders;
    private final long timeoutSeconds;
    private final Clock clock;

    @Autowired
    public PendingOrderSweeper(MongoOperations mongo, CheckoutOrders checkoutOrders,
                               @Value("${orders.stock.pending-timeout-seconds:300}") long timeoutSeconds) {
        this(mongo, checkoutOrders, timeoutSeconds, Clock.systemUTC());
    }

    public PendingOrderSweeper(MongoOperations mongo, CheckoutOrders checkoutOrders, long timeoutSeconds, Clock clock) {
        this.mongo = mongo;
        this.checkoutOrders = checkoutOrders;
        this.timeoutSeconds = Math.max(0, timeoutSeconds);
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${orders.stock.reconcile-interval-ms:60000}",
            initialDelayString = "${orders.stock.reconcile-interval-ms:60000}")
    public void run() {
        try {
            sweep();
        } catch (RuntimeException e) {
            LOG.warn("Pending order sweep failed; will try again", e);
        }
    }

    /** Returns how many stuck PENDING orders were cancelled. */
    public int sweep() {
        Date cutoff = Date.from(clock.instant().minusSeconds(timeoutSeconds));
        Query stuck = new Query(Criteria.where("status").is(OrderStatus.PENDING).and("date").lt(cutoff))
                .with(new Sort(Sort.Direction.ASC, "date")).limit(BATCH);
        int cancelled = 0;
        for (CustomerOrder order : mongo.find(stuck, CustomerOrder.class)) {
            try {
                if (checkoutOrders.interrupt(order.getId())) {
                    cancelled++;
                    LOG.warn("Order " + order.getId() + " was left Pending by an interrupted checkout; cancelled");
                }
            } catch (RuntimeException e) {
                LOG.warn("Could not cancel stuck pending order " + order.getId() + ": " + e.getMessage());
            }
        }
        return cancelled;
    }
}
