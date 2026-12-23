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
    /** USD (default), EUR, GBP or INR. */
    public String currency;
    /** Optional: at most this many loyalty points to spend (capped at the balance and the items). Not negative. */
    public Long points;
}
