package works.weave.socks.orders.values;

/**
 * Order lifecycle: PLACED -> SHIPPED (internal, staff/tests) or PLACED -> CANCELLED (the shopper; stock is
 * restored). Orders saved before statuses existed have no status and are treated as shipped.
 */
public final class OrderStatus {
    public static final String PLACED = "PLACED";
    public static final String SHIPPED = "SHIPPED";
    public static final String CANCELLED = "CANCELLED";

    private OrderStatus() {
    }

    /** True for SHIPPED and for legacy orders without a status. */
    public static boolean isShipped(String status) {
        return status == null || SHIPPED.equals(status);
    }
}
