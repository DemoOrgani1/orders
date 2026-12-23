package works.weave.socks.orders.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import works.weave.socks.orders.entities.OrderReturn;
import works.weave.socks.orders.values.ReturnStatus;

import java.time.Clock;
import java.util.Date;

/**
 * Finishes what receiving a return could not (catalogue, shipping or the loyalty ledger down), every
 * orders.returns.reconcile-interval-ms:
 * <ul>
 * <li>received returns whose socks are not back in stock: restocked again (the catalogue restocks a return id at
 * most once, so this is safe to repeat);</li>
 * <li>received replacements not yet handed to shipping whose backoff has passed: dispatched (claimed first, so only
 * one instance sends each, and never resent once shipping may have it);</li>
 * <li>refunded returns whose earned points were not taken back yet (the ledger records a return at most once).</li>
 * </ul>
 * Refunds themselves are retried by the RefundRetrier.
 */
@Component
public class ReturnReconciler {
    static final int BATCH = 100;

    private final Logger LOG = LoggerFactory.getLogger(getClass());

    private final MongoOperations mongo;
    private final ReturnService returns;
    private final Clock clock;

    @Autowired
    public ReturnReconciler(MongoOperations mongo, ReturnService returns) {
        this(mongo, returns, Clock.systemUTC());
    }

    public ReturnReconciler(MongoOperations mongo, ReturnService returns, Clock clock) {
        this.mongo = mongo;
        this.returns = returns;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${orders.returns.reconcile-interval-ms:60000}",
            initialDelayString = "${orders.returns.reconcile-interval-ms:60000}")
    public void run() {
        try {
            retryRestocks();
        } catch (RuntimeException e) {
            LOG.warn("Retrying return restocks failed; will try again", e);
        }
        try {
            retryDispatches();
        } catch (RuntimeException e) {
            LOG.warn("Retrying replacement dispatches failed; will try again", e);
        }
        try {
            retryReleases();
        } catch (RuntimeException e) {
            LOG.warn("Retrying releases of cancelled/expired returns failed; will try again", e);
        }
        try {
            retryUnopenedRefunds();
        } catch (RuntimeException e) {
            LOG.warn("Opening interrupted return refunds failed; will try again", e);
        }
        try {
            retryClawbacks();
        } catch (RuntimeException e) {
            LOG.warn("Retrying return point clawbacks failed; will try again", e);
        }
    }

    /**
     * Cancelled or expired returns whose replacement stock or quantities were not given back yet. Returns how many
     * are now fully released.
     */
    public int retryReleases() {
        Query unreleased = new Query(Criteria.where("status").in(ReturnStatus.CANCELLED, ReturnStatus.EXPIRED)
                .orOperator(Criteria.where("stockRestored").is(false), Criteria.where("claimReleased").is(false)))
                .with(new Sort(Sort.Direction.ASC, "cancelledAt")).limit(BATCH);
        int released = 0;
        for (OrderReturn ret : mongo.find(unreleased, OrderReturn.class)) {
            try {
                returns.release(ret);
                if (Boolean.TRUE.equals(ret.getStockRestored()) && Boolean.TRUE.equals(ret.getClaimReleased())) {
                    released++;
                }
            } catch (RuntimeException e) {
                LOG.warn("Could not release return " + ret.getId() + ": " + e.getMessage());
            }
        }
        return released;
    }

    /**
     * Received refund returns whose refund was never opened (receiving was interrupted between marking it received
     * and recording what it is owed): opens and tries to pay each, then takes back its points. Returns how many now
     * have a refund open.
     */
    public int retryUnopenedRefunds() {
        Query unopened = new Query(Criteria.where("type").is(ReturnStatus.TYPE_REFUND)
                .and("status").is(ReturnStatus.RECEIVED).and("refundStatus").exists(false))
                .with(new Sort(Sort.Direction.ASC, "receivedAt")).limit(BATCH);
        int opened = 0;
        for (OrderReturn ret : mongo.find(unopened, OrderReturn.class)) {
            try {
                returns.settleRefund(ret);
                if (ret.getRefundStatus() != null) {
                    opened++;
                }
            } catch (RuntimeException e) {
                LOG.warn("Could not open the refund for return " + ret.getId() + ": " + e.getMessage());
            }
        }
        if (opened > 0) {
            LOG.info("Opened " + opened + " interrupted return refund(s)");
        }
        return opened;
    }

    /** Received returns whose socks are not back in stock. Returns how many were restocked. */
    public int retryRestocks() {
        // Received returns only: a cancelled or expired one has nothing to restock (see retryReleases).
        Query unrestored = new Query(Criteria.where("status").in(ReturnStatus.RECEIVED, ReturnStatus.REFUNDED,
                ReturnStatus.REPLACEMENT_SHIPPED).and("stockRestored").is(false))
                .with(new Sort(Sort.Direction.ASC, "receivedAt")).limit(BATCH);
        int restored = 0;
        for (OrderReturn ret : mongo.find(unrestored, OrderReturn.class)) {
            try {
                if (returns.restock(ret)) {
                    restored++;
                }
            } catch (RuntimeException e) {
                LOG.warn("Could not retry the restock for return " + ret.getId() + ": " + e.getMessage());
            }
        }
        if (restored > 0) {
            LOG.info("Restocked " + restored + " return(s) on retry");
        }
        return restored;
    }

    /** Received replacements whose dispatch is due. Returns how many were handed to shipping. */
    public int retryDispatches() {
        Date now = Date.from(clock.instant());
        Query due = new Query(Criteria.where("status").is(ReturnStatus.RECEIVED)
                .and("type").is(ReturnStatus.TYPE_REPLACEMENT).and("shipmentConfirmed").exists(false)
                .orOperator(Criteria.where("nextDispatchAt").is(null), Criteria.where("nextDispatchAt").lte(now)))
                .with(new Sort(Sort.Direction.ASC, "receivedAt")).limit(BATCH);
        int shipped = 0;
        for (OrderReturn ret : mongo.find(due, OrderReturn.class)) {
            try {
                OrderReturn result = returns.dispatchReplacement(ret.getId());
                if (result != null && ReturnStatus.REPLACEMENT_SHIPPED.equals(result.getStatus())) {
                    shipped++;
                }
            } catch (RuntimeException e) {
                LOG.warn("Could not retry dispatching the replacement for return " + ret.getId() + ": "
                        + e.getMessage());
            }
        }
        if (shipped > 0) {
            LOG.info("Dispatched " + shipped + " replacement(s) on retry");
        }
        return shipped;
    }

    /**
     * Received refund returns whose earned points were not taken back. Only once their refund is open, so points are
     * never taken from a return whose refund hasn't started. Returns how many were done.
     */
    public int retryClawbacks() {
        Query pending = new Query(Criteria.where("type").is(ReturnStatus.TYPE_REFUND)
                .and("status").ne(ReturnStatus.REQUESTED).and("refundStatus").exists(true)
                .and("pointsClawedBack").ne(true))
                .with(new Sort(Sort.Direction.ASC, "receivedAt")).limit(BATCH);
        int done = 0;
        for (OrderReturn ret : mongo.find(pending, OrderReturn.class)) {
            if (returns.clawBackPoints(ret)) {
                done++;
            }
        }
        return done;
    }
}
