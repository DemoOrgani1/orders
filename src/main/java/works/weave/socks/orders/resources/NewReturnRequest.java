package works.weave.socks.orders.resources;

import java.util.List;

/**
 * POST /orders/{id}/returns: which socks come back (itemId + quantity per line), REFUND or REPLACEMENT, and an
 * optional reason. The customer comes from the front-end's session, never from the shopper. Prices are not taken
 * from the request: they are the ones on the order.
 */
public class NewReturnRequest {
    public String customerId;
    public String type;
    public String reason;
    public List<LineItem> lines;
}
