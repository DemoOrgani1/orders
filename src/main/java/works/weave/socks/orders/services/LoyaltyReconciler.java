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
import works.weave.socks.orders.entities.CustomerOrder;
import works.weave.socks.orders.entities.LoyaltyEntry;
import works.weave.socks.orders.values.LoyaltyEntryType;
import works.weave.socks.orders.values.OrderStatus;

import java.time.Clock;
import java.util.Date;

/**
 * Finishes loyalty work that was interrupted (a database blip, or an instance stopping mid-checkout), every
 * orders.loyalty.retry-interval-ms. Everything it calls is at most once per order, so running it again, or on two
 * instances at once, never moves points twice.
 * <ol>
 * <li>Entries recorded but not applied: applied now. A spend (REDEEM) is never applied late: if it did not take
 *     at checkout, it is marked rejected.</li>
 * <li>Placed orders whose earned points were not awarded: awarded.</li>
 * <li>Points spent at a checkout that never confirmed its order (missing, or cancelled because checkout failed;
 *     10 minutes on): given back. Still-PENDING orders are left for the PendingOrderSweeper first.</li>
 * <li>Cancelled orders whose points were not yet taken back or given back: done now.</li>
 * </ol>
 */
@Component
public class LoyaltyReconciler {
    static final int BATCH = 100;
    /** Leaves a checkout in progress alone. */
    static final long GRACE_SECONDS = 60;
    /** After this, a spend whose order was never saved belongs to a checkout that died. */
    static final long ORPHAN_SECONDS = 10 * 60;

    private final Logger LOG = LoggerFactory.getLogger(getClass());

    private final MongoOperations mongo;
    private final LoyaltyStore store;
    private final LoyaltyService loyalty;
    private final OrderLoyalty orderLoyalty;
    private final Clock clock;

    @Autowired
    public LoyaltyReconciler(MongoOperations mongo, LoyaltyStore store, LoyaltyService loyalty,
                             OrderLoyalty orderLoyalty) {
        this(mongo, store, loyalty, orderLoyalty, Clock.systemUTC());
    }

    public LoyaltyReconciler(MongoOperations mongo, LoyaltyStore store, LoyaltyService loyalty,
                             OrderLoyalty orderLoyalty, Clock clock) {
        this.mongo = mongo;
        this.store = store;
        this.loyalty = loyalty;
        this.orderLoyalty = orderLoyalty;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${orders.loyalty.retry-interval-ms:60000}",
            initialDelayString = "${orders.loyalty.retry-interval-ms:60000}")
    public void run() {
        try {
            int repaired = reconcile();
            if (repaired > 0) {
                LOG.info("Loyalty reconciler repaired " + repaired + " item(s)");
            }
        } catch (RuntimeException e) {
            LOG.warn("Loyalty reconciler run failed; will try again", e);
        }
    }

    /** One pass of all four repairs. Returns how many things it finished. */
    public int reconcile() {
        return applyUnapplied() + awardUnawarded() + returnOrphanedSpends() + reverseCancelled();
    }

    int applyUnapplied() {
        int done = 0;
        for (LoyaltyEntry entry : store.unapplied(ago(GRACE_SECONDS), BATCH)) {
            try {
                if (LoyaltyEntryType.REDEEM.equals(entry.getType())) {
                    if (store.isApplied(entry.getCustomerId(), entry.getId())) {
                        store.markApplied(entry.getId()); // it did take; step 3 checks its order
                    } else {
                        store.markRejected(entry.getId());
                        if (store.isApplied(entry.getCustomerId(), entry.getId())) {
                            // A very slow checkout's spend landed between the check and the mark: it was taken,
                            // so keep it applied (step 3 gives it back if its order was never saved).
                            store.markApplied(entry.getId());
                        }
                    }
                } else {
                    loyalty.apply(entry);
                }
                done++;
            } catch (RuntimeException e) {
                LOG.warn("Could not finish loyalty entry " + entry.getId() + ": " + e.getMessage());
            }
        }
        return done;
    }

    int awardUnawarded() {
        // Exactly false: orders placed before loyalty points existed have no flag and earn nothing retroactively.
        // Never a PENDING order: it isn't paid (it carries no pointsAwarded flag either; this is belt and braces).
        Query query = new Query(Criteria.where("pointsAwarded").is(false).and("status").ne(OrderStatus.PENDING)
                .and("date").lt(ago(GRACE_SECONDS)))
                .with(new Sort(Sort.Direction.ASC, "date")).limit(BATCH);
        int done = 0;
        for (CustomerOrder order : mongo.find(query, CustomerOrder.class)) {
            try {
                orderLoyalty.award(order);
                done++;
            } catch (RuntimeException e) {
                LOG.warn("Could not award the loyalty points of order " + order.getId() + ": " + e.getMessage());
            }
        }
        return done;
    }

    int returnOrphanedSpends() {
        int done = 0;
        for (LoyaltyEntry redeem : store.unsettledRedeems(ago(ORPHAN_SECONDS), BATCH)) {
            try {
                CustomerOrder order = mongo.findById(redeem.getOrderId(), CustomerOrder.class);
                if (order != null && OrderStatus.PENDING.equals(order.getStatus())) {
                    continue; // checkout still running, or the PendingOrderSweeper hasn't cancelled it yet
                }
                if (order != null && wasPlaced(order)) {
                    loyalty.settleRedeemed(redeem.getOrderId());
                } else {
                    loyalty.returnRedeemed(redeem.getCustomerId(), redeem.getOrderId());
                    LOG.info("Gave back " + (-redeem.getPoints()) + " loyalty points spent on order "
                            + redeem.getOrderId() + ", which was never placed");
                }
                done++;
            } catch (RuntimeException e) {
                LOG.warn("Could not settle loyalty spend " + redeem.getId() + ": " + e.getMessage());
            }
        }
        return done;
    }

    int reverseCancelled() {
        Query query = new Query(Criteria.where("status").is(OrderStatus.CANCELLED).orOperator(
                Criteria.where("pointsEarned").gt(0).and("pointsClawedBack").ne(true),
                Criteria.where("pointsRedeemed").gt(0).and("pointsReturned").ne(true)))
                .with(new Sort(Sort.Direction.ASC, "cancelledAt")).limit(BATCH);
        int done = 0;
        for (CustomerOrder order : mongo.find(query, CustomerOrder.class)) {
            orderLoyalty.reverseQuietly(order); // logs its own failures
            done++;
        }
        return done;
    }

    /**
     * Whether checkout completed (the order was paid and confirmed). For a CANCELLED order: yes if it has a
     * confirmedAt (cancelled by the shopper after confirming; reverseCancelled gives its points back), or if it has
     * no cancelReason (cancelled before this lifecycle, when only placed orders existed). A failed checkout has a
     * cancelReason and no confirmedAt: it was never placed.
     */
    static boolean wasPlaced(CustomerOrder order) {
        if (!OrderStatus.CANCELLED.equals(order.getStatus())) {
            return true; // CONFIRMED, SHIPPED, DELIVERED, or a legacy status
        }
        if (order.getConfirmedAt() != null) {
            return true;
        }
        return order.getCancelReason() == null; // cancelled before cancelReason existed: it had been placed
    }

    private Date ago(long seconds) {
        return Date.from(clock.instant().minusSeconds(seconds));
    }
}
