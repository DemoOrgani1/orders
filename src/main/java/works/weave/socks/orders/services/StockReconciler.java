package works.weave.socks.orders.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import works.weave.socks.orders.entities.CustomerOrder;
import works.weave.socks.orders.entities.Item;
import works.weave.socks.orders.entities.OrderReturn;
import works.weave.socks.orders.entities.PendingReservation;
import works.weave.socks.orders.values.OrderStatus;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;

/**
 * Makes sure stock is never lost (security review finding 6):
 * <ul>
 * <li>a reservation that no saved order owns, older than orders.stock.pending-timeout-seconds, is released by its
 * id: checkout died, or the catalogue timed out and nobody knows whether the stock was taken. Releasing by id is
 * safe either way;</li>
 * <li>a cancelled order whose stock release failed (stockRestored=false) is retried. Each order is claimed
 * atomically first, so with several orders instances only one retries it at a time.</li>
 * </ul>
 */
@Component
public class StockReconciler {
    static final int BATCH = 100;
    /** How long one instance holds a restore claim before another may retry. */
    static final long CLAIM_SECONDS = 120;

    private final Logger LOG = LoggerFactory.getLogger(getClass());

    private final MongoOperations mongo;
    private final StockService stockService;
    private final long pendingTimeoutSeconds;
    private final Clock clock;

    @Autowired
    public StockReconciler(MongoOperations mongo, StockService stockService,
                           @Value("${orders.stock.pending-timeout-seconds:300}") long pendingTimeoutSeconds) {
        this(mongo, stockService, pendingTimeoutSeconds, Clock.systemUTC());
    }

    public StockReconciler(MongoOperations mongo, StockService stockService, long pendingTimeoutSeconds, Clock clock) {
        this.mongo = mongo;
        this.stockService = stockService;
        this.pendingTimeoutSeconds = Math.max(0, pendingTimeoutSeconds);
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${orders.stock.reconcile-interval-ms:60000}",
            initialDelayString = "${orders.stock.reconcile-interval-ms:60000}")
    public void run() {
        try {
            releaseAbandonedReservations();
        } catch (RuntimeException e) {
            LOG.warn("Releasing abandoned reservations failed; will try again", e);
        }
        try {
            retryFailedRestores();
        } catch (RuntimeException e) {
            LOG.warn("Retrying failed stock restores failed; will try again", e);
        }
    }

    /** Releases stale reservations that no order owns. Returns how many were released. */
    public int releaseAbandonedReservations() {
        Date cutoff = Date.from(clock.instant().minusSeconds(pendingTimeoutSeconds));
        Query stale = new Query(Criteria.where("createdAt").lte(cutoff))
                .with(new Sort(Sort.Direction.ASC, "createdAt"))
                .limit(BATCH);
        int released = 0;
        for (PendingReservation pending : mongo.find(stale, PendingReservation.class)) {
            String id = pending.getId();
            boolean owned = mongo.exists(new Query(Criteria.where("reservationId").is(id)), CustomerOrder.class)
                    || mongo.exists(new Query(Criteria.where("replacementReservationId").is(id)), OrderReturn.class);
            if (owned) {
                // The order (or a return's replacement) was saved but the record wasn't removed. It owns the stock:
                // keep it.
                remove(id);
                continue;
            }
            if (stockService.release(id, Collections.<Item>emptyList())) {
                LOG.info("Released abandoned stock reservation " + pending);
                remove(id);
                released++;
            } else {
                LOG.warn("Could not release abandoned reservation " + id + " yet; will retry");
            }
        }
        return released;
    }

    /** Retries the stock release for cancelled orders where it failed. Returns how many were restored. */
    public int retryFailedRestores() {
        Instant now = clock.instant();
        Query failed = new Query(Criteria.where("status").is(OrderStatus.CANCELLED).and("stockRestored").is(false))
                .limit(BATCH);
        List<CustomerOrder> candidates = mongo.find(failed, CustomerOrder.class);
        int restored = 0;
        for (CustomerOrder candidate : candidates) {
            CustomerOrder claimed = claim(candidate.getId(), now);
            if (claimed == null) {
                continue; // restored meanwhile, or another instance is on it
            }
            List<Item> items = claimed.getItems() == null ? null : new ArrayList<>(claimed.getItems());
            boolean ok = (claimed.getReservationId() != null || items != null)
                    && stockService.release(claimed.getReservationId(), items);
            if (ok) {
                mongo.updateFirst(new Query(Criteria.where("id").is(claimed.getId())),
                        new Update().set("stockRestored", true).unset("restoreClaimedUntil"), CustomerOrder.class);
                LOG.info("Restored stock for cancelled order " + claimed.getId() + " on retry");
                restored++;
            } else {
                LOG.warn("Stock for cancelled order " + claimed.getId() + " still not restored; will retry");
            }
        }
        return restored;
    }

    /** Atomically claims a failed restore for CLAIM_SECONDS, unless someone else holds an unexpired claim. */
    private CustomerOrder claim(String orderId, Instant now) {
        Date nowDate = Date.from(now);
        Query unclaimed = new Query(new Criteria().andOperator(
                Criteria.where("id").is(orderId).and("status").is(OrderStatus.CANCELLED).and("stockRestored").is(false),
                new Criteria().orOperator(Criteria.where("restoreClaimedUntil").is(null),
                        Criteria.where("restoreClaimedUntil").lte(nowDate))));
        return mongo.findAndModify(unclaimed,
                new Update().set("restoreClaimedUntil", Date.from(now.plusSeconds(CLAIM_SECONDS))),
                FindAndModifyOptions.options().returnNew(true), CustomerOrder.class);
    }

    private void remove(String reservationId) {
        mongo.remove(new Query(Criteria.where("id").is(reservationId)), PendingReservation.class);
    }
}
