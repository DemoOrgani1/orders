package works.weave.socks.orders.services;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/** No such order, or not this customer's order (the two are deliberately indistinguishable). */
@ResponseStatus(value = HttpStatus.NOT_FOUND)
public class OrderNotFoundException extends IllegalStateException {
    public OrderNotFoundException() {
        super("Order not found.");
    }
}
