package works.weave.socks.orders.services;

import works.weave.socks.orders.entities.LoyaltyEntry;

import java.util.Date;
import java.util.List;

/**
 * The storage operations loyalty points rely on. Each is atomic on its own; {@link LoyaltyService} builds the
 * at-most-once guarantees out of them. {@link MongoLoyaltyStore} is the real one.
 */
public interface LoyaltyStore {

    enum ApplyResult {
        /** This call changed the balance. */
        APPLIED,
        /** The entry had already changed the balance (an earlier call, a retry or another instance); nothing done. */
        ALREADY_APPLIED,
        /** A required minimum balance was not there; nothing done. */
        INSUFFICIENT
    }

    /** Stores a new entry. False when an entry with its id (same order and type) already exists. */
    boolean insertEntry(LoyaltyEntry entry);

    LoyaltyEntry findEntry(String entryId);

    /**
     * In one atomic step: unless the account has already applied entryId, adds delta to the balance and records
     * entryId as applied. With requireBalance true, only while the balance is at least -delta (a spend it covers).
     * Creates the account if the customer has none.
     */
    ApplyResult apply(String customerId, String entryId, long delta, boolean requireBalance);

    /** Whether the customer's account has applied this entry. */
    boolean isApplied(String customerId, String entryId);

    /** Marks the entry applied, clearing any rejected mark (the balance did change). */
    void markApplied(String entryId);

    void markRejected(String entryId);

    /** For REDEEM entries: the order was saved, or the points were returned. The reconciler stops looking at it. */
    void markSettled(String entryId);

    /** 0 when the customer has no account. */
    long balance(String customerId);

    List<LoyaltyEntry> recent(String customerId, int limit);

    /** Entries neither applied nor rejected, created before the given time, oldest first. */
    List<LoyaltyEntry> unapplied(Date createdBefore, int limit);

    /** REDEEM entries that were applied but not settled, created before the given time, oldest first. */
    List<LoyaltyEntry> unsettledRedeems(Date createdBefore, int limit);
}
