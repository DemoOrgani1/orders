package works.weave.socks.orders.values;

/**
 * What a loyalty ledger entry does to the balance. Each order can have at most one entry of each type (the entry
 * id is "orderId:TYPE"), which is what stops a reward being given, spent, taken back or returned twice.
 */
public final class LoyaltyEntryType {
    /** Points earned when the order was placed (+). */
    public static final String EARN = "EARN";
    /** Points spent on the order at checkout (-). */
    public static final String REDEEM = "REDEEM";
    /** The order's earned points taken back when it was cancelled (-; may take the balance below 0). */
    public static final String CLAWBACK = "CLAWBACK";
    /** Points spent on the order given back: it was cancelled, or checkout failed after they were taken (+). */
    public static final String RETURN = "RETURN";

    private LoyaltyEntryType() {
    }

    public static String entryId(String orderId, String type) {
        return orderId + ":" + type;
    }
}
