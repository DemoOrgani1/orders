package works.weave.socks.orders.services;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/** A currency the shop doesn't support (only USD, EUR, GBP and INR are). */
@ResponseStatus(value = HttpStatus.BAD_REQUEST)
public class UnsupportedCurrencyException extends IllegalArgumentException {
    public UnsupportedCurrencyException(String message) {
        super(message);
    }
}
