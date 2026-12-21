package works.weave.socks.orders.services;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * At least one sock in the basket doesn't have enough stock. Nothing was reserved or charged.
 * The message names the socks and is shown to the shopper as-is.
 */
@ResponseStatus(value = HttpStatus.NOT_ACCEPTABLE)
public class OutOfStockException extends IllegalStateException {
    public OutOfStockException(String message) {
        super(message);
    }
}
