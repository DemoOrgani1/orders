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
 * Marks shipped orders as delivered once they have been on their way for orders.delivery.after-days (shipping keeps
 * no delivery record, so this is an estimate; staff can also mark an order delivered with POST /orders/{id}/deliver).
 * Orders shipped before shippedAt existed are timed from their order date. Orders whose shipment was never confirmed
 * (shipmentConfirmed: false) are left for staff, who check those by hand anyway. 0 days turns this off. Safe with
 * several instances: each delivery only matches a SHIPPED order.
 */
@Component
public class DeliveryScheduler {
    static final int BATCH = 100;
    private static final long SECONDS_PER_DAY = 24L * 60 * 60;

    private final Logger LOG = LoggerFactory.getLogger(getClass());

    private final MongoOperations mongo;
    private final OrderStatusService orderStatusService;
    private final long afterDays;
    private final Clock clock;

    @Autowired
    public DeliveryScheduler(MongoOperations mongo, OrderStatusService orderStatusService,
                             @Value("${orders.delivery.after-days:3}") long afterDays) {
        this(mongo, orderStatusService, afterDays, Clock.systemUTC());
    }

    public DeliveryScheduler(MongoOperations mongo, OrderStatusService orderStatusService, long afterDays, Clock clock) {
        this.mongo = mongo;
        this.orderStatusService = orderStatusService;
        this.afterDays = afterDays;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${orders.delivery.interval-ms:60000}",
            initialDelayString = "${orders.delivery.interval-ms:60000}")
    public void run() {
        try {
            deliverDueOrders();
        } catch (RuntimeException e) {
            LOG.warn("Delivery run failed; will try again", e);
        }
    }

    /** Delivers SHIPPED orders shipped at least afterDays ago, oldest first. Returns how many were delivered. */
    public int deliverDueOrders() {
        if (afterDays <= 0) {
            return 0;
        }
        Date cutoff = Date.from(clock.instant().minusSeconds(afterDays * SECONDS_PER_DAY));
        Query due = new Query(Criteria.where("status").is(OrderStatus.SHIPPED)
                .and("shipmentConfirmed").ne(false)
                .orOperator(Criteria.where("shippedAt").lte(cutoff),
                        Criteria.where("shippedAt").is(null).and("date").lte(cutoff)))
                .with(new Sort(Sort.Direction.ASC, "date"))
                .limit(BATCH);
        List<CustomerOrder> orders = mongo.find(due, CustomerOrder.class);
        int delivered = 0;
        for (CustomerOrder order : orders) {
            try {
                orderStatusService.deliver(order.getId());
                delivered++;
            } catch (OrderStatusConflictException | OrderNotFoundException e) {
                // delivered by staff or another instance since we looked: nothing to do
            } catch (RuntimeException e) {
                LOG.warn("Could not mark order " + order.getId() + " delivered: " + e.getMessage());
            }
        }
        if (delivered > 0) {
            LOG.info("Marked " + delivered + " order(s) delivered");
        }
        return delivered;
    }
}
