package works.weave.socks.orders.services;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * The shopper's points no longer cover what checkout was about to spend (for example, spent on another order in
 * the meantime). Nothing was charged. The message is shown to the shopper as-is.
 */
@ResponseStatus(value = HttpStatus.NOT_ACCEPTABLE)
public class InsufficientPointsException extends IllegalStateException {
    public InsufficientPointsException(String message) {
        super(message);
    }
}
