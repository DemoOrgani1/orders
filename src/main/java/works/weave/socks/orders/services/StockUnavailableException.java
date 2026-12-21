package works.weave.socks.orders.services;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/** Stock could not be checked (catalogue unreachable or failing). The order is not placed. */
@ResponseStatus(value = HttpStatus.SERVICE_UNAVAILABLE)
public class StockUnavailableException extends IllegalStateException {
    public StockUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
