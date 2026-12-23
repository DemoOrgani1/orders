package works.weave.socks.orders.resources;

/** Body of POST /orders/{id}/cancel: the customer cancelling (must own the order). */
public class CancelOrderRequest {
    public String customerId;
}
