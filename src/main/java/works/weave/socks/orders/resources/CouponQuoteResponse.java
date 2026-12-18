package works.weave.socks.orders.resources;

import works.weave.socks.orders.values.DiscountType;

/**
 * Response of POST /coupons/quote: what the order would cost with this coupon.
 * total = subtotal - discount + shipping.
 */
public class CouponQuoteResponse {
    public String code;
    public DiscountType type;
    public float value;
    public float subtotal;
    public float discount;
    public float shipping;
    public float total;
}
