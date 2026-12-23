package works.weave.socks.orders.resources;

import works.weave.socks.orders.entities.OrderReturn;

import java.util.Date;
import java.util.List;
import java.util.Map;

/** GET /orders/{id}/returns: the order's returns (newest first) and what can still be returned, until when. */
public class ReturnsSummary {
    public List<OrderReturn> returns;
    /** True while the order is delivered, inside the return window and has something left to return. */
    public boolean returnable;
    /** End of the return window; null when the order can't be returned (not delivered, or no delivery date). */
    public Date returnableUntil;
    /** How many of each sock (by itemId) can still be returned. */
    public Map<String, Integer> remaining;
}
