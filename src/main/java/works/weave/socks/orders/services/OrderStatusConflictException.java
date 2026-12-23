package works.weave.socks.orders.services;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/** The order is not in a state that allows this change (e.g. cancelling a shipped order). */
@ResponseStatus(value = HttpStatus.CONFLICT)
public class OrderStatusConflictException extends IllegalStateException {
    public OrderStatusConflictException(String message) {
        super(message);
    }
}
