package works.weave.socks.orders.services;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/** The order could not be handed to shipping; it stays Placed and will be dispatched again later. */
@ResponseStatus(value = HttpStatus.SERVICE_UNAVAILABLE)
public class ShippingUnavailableException extends IllegalStateException {
    public ShippingUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
