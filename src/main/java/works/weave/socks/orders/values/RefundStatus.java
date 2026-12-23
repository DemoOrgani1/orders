package works.weave.socks.orders.values;

/**
 * Refund of a cancelled order: PENDING until payment confirms it, then REFUNDED; NOT_REQUIRED when nothing was
 * paid for the items. Null on orders that aren't cancelled and on orders cancelled before refunds existed.
 */
public final class RefundStatus {
    public static final String NOT_REQUIRED = "NOT_REQUIRED";
    public static final String PENDING = "PENDING";
    public static final String REFUNDED = "REFUNDED";

    private RefundStatus() {
    }
}
