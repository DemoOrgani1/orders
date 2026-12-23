package works.weave.socks.orders.values;

/**
 * How a coupon's value is applied to the item subtotal.
 */
public enum DiscountType {
    /** {@code value} is an amount of money taken off the subtotal (capped at the subtotal). */
    FIXED,
    /** {@code value} is a percentage (0 < value <= 100) of the subtotal. */
    PERCENTAGE
}
