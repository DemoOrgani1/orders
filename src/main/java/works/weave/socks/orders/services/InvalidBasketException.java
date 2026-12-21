package works.weave.socks.orders.services;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * A basket that cannot be priced or ordered: no items, an item quantity below 1 or a negative price.
 * The message is shown to the shopper as-is.
 */
@ResponseStatus(value = HttpStatus.NOT_ACCEPTABLE)
public class InvalidBasketException extends IllegalStateException {
    public InvalidBasketException(String message) {
        super(message);
    }
}
