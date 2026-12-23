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
import java.util.List;

/**
 * Dispatches orders once their cancellation window has passed: every orders.dispatch.interval-ms it hands each
 * CONFIRMED order older than orders.dispatch.window-seconds to shipping (via OrderStatusService.ship). Safe with
 * several orders instances: each order is claimed atomically, so only one of them ships it.
 */
@Component
public class DispatchScheduler {
    static final int BATCH = 100;

    private final Logger LOG = LoggerFactory.getLogger(getClass());

    private final MongoOperations mongo;
    private final OrderStatusService orderStatusService;
    private final long windowSeconds;
    private final Clock clock;

    @Autowired
    public DispatchScheduler(MongoOperations mongo, OrderStatusService orderStatusService,
                             @Value("${orders.dispatch.window-seconds:1800}") long windowSeconds) {
        this(mongo, orderStatusService, windowSeconds, Clock.systemUTC());
    }

    public DispatchScheduler(MongoOperations mongo, OrderStatusService orderStatusService, long windowSeconds,
                             Clock clock) {
        this.mongo = mongo;
        this.orderStatusService = orderStatusService;
        this.windowSeconds = Math.max(0, windowSeconds);
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${orders.dispatch.interval-ms:60000}",
            initialDelayString = "${orders.dispatch.interval-ms:60000}")
    public void run() {
        try {
            dispatchDueOrders();
        } catch (RuntimeException e) {
            // e.g. the database is unreachable: try again next time rather than killing the schedule
            LOG.warn("Dispatch run failed; will try again", e);
        }
    }

    /**
     * Dispatches CONFIRMED orders placed before now - window, oldest first, skipping orders whose last attempt was
     * refused until their backoff (nextDispatchAt) has passed, so a failing order can't hold up the rest.
     * Returns how many were dispatched.
     */
    public int dispatchDueOrders() {
        Date now = Date.from(clock.instant());
        Date cutoff = Date.from(clock.instant().minusSeconds(windowSeconds));
        Query due = new Query(Criteria.where("status").is(OrderStatus.CONFIRMED).and("date").lte(cutoff)
                .orOperator(Criteria.where("nextDispatchAt").is(null), Criteria.where("nextDispatchAt").lte(now)))
                .with(new Sort(Sort.Direction.ASC, "date"))
                .limit(BATCH);
        List<CustomerOrder> orders = mongo.find(due, CustomerOrder.class);
        int dispatched = 0;
        for (CustomerOrder order : orders) {
            try {
                orderStatusService.ship(order.getId());
                dispatched++;
            } catch (OrderStatusConflictException | OrderNotFoundException e) {
                // cancelled (or dispatched by another instance) since we looked: nothing to do
            } catch (RuntimeException e) {
                // ShippingUnavailableException etc.: the order stays Confirmed and is retried next run
                LOG.warn("Could not dispatch order " + order.getId() + ": " + e.getMessage());
            }
        }
        if (dispatched > 0) {
            LOG.info("Dispatched " + dispatched + " order(s) to shipping");
        }
        return dispatched;
    }
}
