package works.weave.socks.orders.resources;

import org.hibernate.validator.constraints.URL;

import java.net.URI;

/**
 * Body of POST /coupons/quote: a coupon code and the carts URL of the items it would apply to.
 */
public class CouponQuoteRequest {
    public String code;
    /** Optional: when the customer is a Premium member the coupon applies after the member discount. */
    public String customerId;
    @URL
    public URI items;
    /** USD (default), EUR, GBP or INR. */
    public String currency;
}
