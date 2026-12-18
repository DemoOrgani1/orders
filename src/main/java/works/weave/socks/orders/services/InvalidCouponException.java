package works.weave.socks.orders.services;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * A coupon that cannot be applied: unknown, inactive, expired or below its minimum order value.
 * The message is shown to the shopper as-is.
 */
@ResponseStatus(value = HttpStatus.NOT_ACCEPTABLE)
public class InvalidCouponException extends IllegalStateException {
    public InvalidCouponException(String message) {
        super(message);
    }
}
