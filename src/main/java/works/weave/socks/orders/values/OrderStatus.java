package works.weave.socks.orders.values;

/**
 * Order lifecycle:
 * <pre>
 *   PENDING ──► CONFIRMED ──► SHIPPED ──► DELIVERED
 *      │            │
 *      ▼            ▼
 *  CANCELLED    CANCELLED
 * </pre>
 * PENDING: checkout is reserving stock and taking payment. CONFIRMED: paid and saved; the shopper can still cancel.
 * SHIPPED: handed to shipping (dispatch). DELIVERED: marked by staff or automatically N days after shipping.
 * CANCELLED: by the shopper while CONFIRMED, or because checkout failed (with a cancelReason).
 * <p>
 * Orders stored as PLACED (the previous lifecycle) or without a status are migrated at startup by
 * OrderStatusMigration; until then a missing status counts as shipped.
 */
public final class OrderStatus {
    public static final String PENDING = "PENDING";
    public static final String CONFIRMED = "CONFIRMED";
    public static final String SHIPPED = "SHIPPED";
    public static final String DELIVERED = "DELIVERED";
    public static final String CANCELLED = "CANCELLED";

    /** The previous lifecycle's "paid and saved" status; only OrderStatusMigration should use it. */
    public static final String LEGACY_PLACED = "PLACED";

    private OrderStatus() {
    }

    /** True once the order has left: SHIPPED, DELIVERED, and legacy orders without a status. */
    public static boolean isShipped(String status) {
        return status == null || SHIPPED.equals(status) || DELIVERED.equals(status);
    }

    /** True for orders that were paid and went (or will go) out: CONFIRMED, SHIPPED, DELIVERED, or no status. */
    public static boolean isPaidAndActive(String status) {
        return CONFIRMED.equals(status) || isShipped(status);
    }
}
