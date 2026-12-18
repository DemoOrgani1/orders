package works.weave.socks.orders.resources;

import org.hibernate.validator.constraints.URL;

import java.net.URI;

/**
 * Body of POST /coupons/quote: a coupon code and the carts URL of the items it would apply to.
 */
public class CouponQuoteRequest {
    public String code;
    @URL
    public URI items;
}
