package works.weave.socks.orders.values;

/**
 * Return lifecycle (for delivered orders):
 * <pre>
 *   REQUESTED ──► RECEIVED ──► REFUNDED              (type REFUND)
 *                     └──────► REPLACEMENT_SHIPPED   (type REPLACEMENT)
 * </pre>
 * REQUESTED: the shopper asked; accepted at once (quantities claimed on the order, and for a replacement its stock
 * reserved). RECEIVED: staff marked the parcel received; non-damaged socks go back into stock and the refund or
 * replacement starts. A refund that payment hasn't confirmed yet stays RECEIVED with refundStatus PENDING.
 * <p>
 * A REQUESTED return can also end as CANCELLED (by the shopper) or EXPIRED (nothing came back in time): its
 * replacement stock is released and its quantities can be returned again.
 */
public final class ReturnStatus {
    public static final String REQUESTED = "REQUESTED";
    public static final String RECEIVED = "RECEIVED";
    public static final String REFUNDED = "REFUNDED";
    public static final String REPLACEMENT_SHIPPED = "REPLACEMENT_SHIPPED";
    /** The shopper cancelled it while REQUESTED. */
    public static final String CANCELLED = "CANCELLED";
    /** Still REQUESTED after orders.returns.expire-days: nothing came back. */
    public static final String EXPIRED = "EXPIRED";

    /** What the shopper asked for. */
    public static final String TYPE_REFUND = "REFUND";
    public static final String TYPE_REPLACEMENT = "REPLACEMENT";

    private ReturnStatus() {
    }

    public static boolean isType(String type) {
        return TYPE_REFUND.equals(type) || TYPE_REPLACEMENT.equals(type);
    }
}
