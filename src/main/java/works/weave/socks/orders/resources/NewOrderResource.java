package works.weave.socks.orders.resources;

import org.hibernate.validator.constraints.URL;

import java.net.URI;
import java.util.List;

public class NewOrderResource {
    @URL
    public URI customer;
    @URL
    public URI address;
    @URL
    public URI card;
    /** The basket to order: a carts items URL. Exactly one of items and lineItems is given. */
    @URL
    public URI items;
    /**
     * Or the socks to order directly, without a basket ("Buy now"). Priced from the catalogue, never from the
     * request. Exactly one of items and lineItems is given.
     */
    public List<LineItem> lineItems;
    /** Optional coupon code; validated before payment. */
    public String coupon;
    /** USD (default), EUR, GBP or INR: the order is priced and charged in it. */
    public String currency;
    /**
     * Optional: at most this many loyalty points to spend (capped at the balance and at what covers the items).
     * Negative is refused (400).
     */
    public Long points;
}
