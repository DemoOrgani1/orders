package works.weave.socks.orders.services;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/** No such return. */
@ResponseStatus(value = HttpStatus.NOT_FOUND)
public class ReturnNotFoundException extends IllegalStateException {
    public ReturnNotFoundException() {
        super("Return not found.");
    }
}
