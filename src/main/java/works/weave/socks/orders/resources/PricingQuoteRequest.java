package works.weave.socks.orders.resources;

import org.hibernate.validator.constraints.URL;

import java.net.URI;

/**
 * Body of POST /pricing/quote: whose basket (for Premium status), the carts URL of its items, and an
 * optional coupon code.
 */
public class PricingQuoteRequest {
    public String customerId;
    @URL
    public URI items;
    public String coupon;
}
