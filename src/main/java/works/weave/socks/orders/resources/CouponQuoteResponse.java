package works.weave.socks.orders.resources;

import works.weave.socks.orders.values.DiscountType;

/**
 * Response of POST /coupons/quote: what the order would cost with this coupon.
 * total = subtotal - memberDiscount - discount + shipping (Premium members: 10% first, free shipping).
 */
public class CouponQuoteResponse {
    public String code;
    public DiscountType type;
    public float value;
    public float subtotal;
    public float discount;
    public float shipping;
    public float total;
    public boolean premium;
    public float memberDiscount;
    public float shippingDiscount;
    public float savings;
    public String currency;
    public float exchangeRate;
}
