package works.weave.socks.orders.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import works.weave.socks.orders.entities.LoyaltyEntry;
import works.weave.socks.orders.values.LoyaltyEntryType;

import java.time.Clock;
import java.util.Collections;
import java.util.Date;
import java.util.List;

/**
 * Loyalty points: 1 point per whole US dollar paid for items, 100 points = 1 US dollar off.
 * <p>
 * Every change is a ledger entry tied to an order, one per order and type (EARN, REDEEM, CLAWBACK, RETURN), and
 * applying an entry to the balance happens at most once (see {@link LoyaltyStore#apply}). So calling any of the
 * methods here again for the same order (a retry, a double click, the reconciler, another instance) never moves
 * points twice.
 */
@Service
public class LoyaltyService {
    /** Points earned per whole US dollar paid for items. */
    public static final long POINTS_PER_USD = 1;
    /** Points that make one US dollar off. */
    public static final long POINTS_PER_USD_OFF = 100;

    private final Logger LOG = LoggerFactory.getLogger(getClass());

    private final LoyaltyStore store;
    private final Clock clock;

    @Autowired
    public LoyaltyService(LoyaltyStore store) {
        this(store, Clock.systemUTC());
    }

    public LoyaltyService(LoyaltyStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    /** The customer's balance; 0 for a customer without one (or no customer). */
    public long balance(String customerId) {
        return isBlank(customerId) ? 0L : store.balance(customerId);
    }

    /** Newest first. */
    public List<LoyaltyEntry> recent(String customerId, int limit) {
        return isBlank(customerId) ? Collections.<LoyaltyEntry>emptyList() : store.recent(customerId, limit);
    }

    /** Awards the points a placed order earned. Null when there is nothing to earn. */
    public LoyaltyEntry earn(String customerId, String orderId, long points) {
        return record(customerId, orderId, LoyaltyEntryType.EARN, points);
    }

    /**
     * Spends points on an order, before payment. Only while the balance covers them.
     *
     * @throws InsufficientPointsException the balance no longer covers them; nothing was taken
     */
    public LoyaltyEntry redeem(String customerId, String orderId, long points) {
        return record(customerId, orderId, LoyaltyEntryType.REDEEM, points);
    }

    /** Takes back the points a cancelled order earned. May take the balance below 0. */
    public LoyaltyEntry clawBack(String customerId, String orderId, long points) {
        return record(customerId, orderId, LoyaltyEntryType.CLAWBACK, points);
    }

    /**
     * Gives back the points spent on an order (cancelled, or checkout failed after they were taken). Only what the
     * order's REDEEM actually took: nothing when there was no REDEEM or it was refused.
     */
    public LoyaltyEntry returnRedeemed(String customerId, String orderId) {
        LoyaltyEntry redeem = store.findEntry(LoyaltyEntryType.entryId(orderId, LoyaltyEntryType.REDEEM));
        if (redeem == null) {
            return null;
        }
        if (customerId != null && !customerId.equals(redeem.getCustomerId())) {
            throw new IllegalStateException("Loyalty spend on order " + orderId + " belongs to another customer");
        }
        if (redeem.isRejected()) {
            return null;
        }
        if (!redeem.isApplied() && !store.isApplied(redeem.getCustomerId(), redeem.getId())) {
            // Recorded but never taken (e.g. the instance stopped in between): nothing to give back, and it must
            // never be taken later.
            store.markRejected(redeem.getId());
            return null;
        }
        LoyaltyEntry returned = record(redeem.getCustomerId(), orderId, LoyaltyEntryType.RETURN, -redeem.getPoints());
        store.markSettled(redeem.getId());
        return returned;
    }

    /**
     * Gives back part of the points spent on an order whose socks were returned, under the return's id (so at most
     * once per return). Null for 0 points.
     */
    public LoyaltyEntry giveBackForReturn(String customerId, String returnId, long points) {
        return record(customerId, returnId, LoyaltyEntryType.RETURN, points);
    }

    /** The order the points were spent on was saved: they stay spent. */
    public void settleRedeemed(String orderId) {
        store.markSettled(LoyaltyEntryType.entryId(orderId, LoyaltyEntryType.REDEEM));
    }

    /**
     * Records the entry (once per order and type) and applies it to the balance (once). Returns the entry, or null
     * for 0 points.
     */
    LoyaltyEntry record(String customerId, String orderId, String type, long points) {
        if (isBlank(customerId) || isBlank(orderId)) {
            throw new IllegalArgumentException("A customer and an order are required.");
        }
        if (points < 0) {
            throw new IllegalArgumentException("Points must not be negative.");
        }
        if (points == 0) {
            return null;
        }
        long delta = signed(type, points);
        LoyaltyEntry entry = new LoyaltyEntry(customerId, orderId, type, delta, Date.from(clock.instant()));
        if (!store.insertEntry(entry)) {
            LoyaltyEntry existing = store.findEntry(entry.getId());
            if (existing == null) {
                throw new IllegalStateException("Loyalty entry " + entry.getId() + " exists but cannot be read");
            }
            if (!customerId.equals(existing.getCustomerId())) {
                throw new IllegalStateException("Loyalty entry " + entry.getId() + " belongs to another customer");
            }
            if (existing.isRejected()) {
                if (LoyaltyEntryType.REDEEM.equals(type)) {
                    throw insufficient();
                }
                return existing;
            }
            if (existing.isApplied()) {
                return existing;
            }
            entry = existing; // recorded before but not applied yet: apply it now (still at most once)
        }
        return apply(entry);
    }

    /** Applies a recorded entry to the balance, at most once. Used again by the reconciler for unapplied ones. */
    LoyaltyEntry apply(LoyaltyEntry entry) {
        boolean spend = LoyaltyEntryType.REDEEM.equals(entry.getType());
        LoyaltyStore.ApplyResult result = store.apply(entry.getCustomerId(), entry.getId(), entry.getPoints(), spend);
        if (result == LoyaltyStore.ApplyResult.INSUFFICIENT) {
            if (!spend) {
                // Only a spend needs a balance; anything else is a fault, retried later rather than lost.
                throw new IllegalStateException("Loyalty entry " + entry.getId() + " could not be applied");
            }
            store.markRejected(entry.getId());
            entry.setRejected(true);
            throw insufficient();
        }
        if (spend && result == LoyaltyStore.ApplyResult.APPLIED) {
            LoyaltyEntry stored = store.findEntry(entry.getId());
            if (stored != null && stored.isRejected()) {
                // A give-back for this order ran while we were taking the points and decided they were never
                // taken. They were: give them back now, and refuse this checkout, which has been abandoned.
                LOG.warn("Loyalty spend " + entry.getId() + " landed after it was abandoned; giving the points back");
                record(entry.getCustomerId(), entry.getOrderId(), LoyaltyEntryType.RETURN, -entry.getPoints());
                throw insufficient();
            }
        }
        if (result == LoyaltyStore.ApplyResult.ALREADY_APPLIED) {
            LOG.info("Loyalty entry " + entry.getId() + " was already applied; balance unchanged");
        }
        store.markApplied(entry.getId());
        entry.setApplied(true);
        return entry;
    }

    /** Points earned for paying this many US dollars for items: whole dollars only. */
    public static long pointsEarnedFor(double usdPaidForItems) {
        if (!(usdPaidForItems > 0) || Double.isInfinite(usdPaidForItems)) {
            return 0L;
        }
        // The tiny epsilon keeps 25.00 that arrives as 24.9999999 from earning 24.
        return (long) Math.floor(usdPaidForItems + 1e-6) * POINTS_PER_USD;
    }

    private static long signed(String type, long points) {
        switch (type) {
            case LoyaltyEntryType.EARN:
            case LoyaltyEntryType.RETURN:
                return points;
            case LoyaltyEntryType.REDEEM:
            case LoyaltyEntryType.CLAWBACK:
                return -points;
            default:
                throw new IllegalArgumentException("Unknown loyalty entry type: " + type);
        }
    }

    private static InsufficientPointsException insufficient() {
        return new InsufficientPointsException("You no longer have enough points for this order. "
                + "Please review your basket and try again.");
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
