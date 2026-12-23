package works.weave.socks.orders.services;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/** A return request that is malformed: no lines, a bad quantity, a sock not on the order, an unknown type. */
@ResponseStatus(value = HttpStatus.BAD_REQUEST)
public class InvalidReturnException extends IllegalArgumentException {
    public InvalidReturnException(String message) {
        super(message);
    }
}
