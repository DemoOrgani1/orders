package works.weave.socks.orders.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.ResponseStatus;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The shared internal token (orders.internal-token, from INTERNAL_TOKEN) that staff and internal endpoints require in
 * the X-Internal-Token header: marking orders shipped or delivered, receiving returns and the staff returns list.
 * Checked inside each handler, so no URL variant can reach one without it. When no token is configured the
 * endpoints stay open as before, with a warning logged once.
 */
@Component
public class InternalAuth {
    public static final String HEADER = "X-Internal-Token";

    private final Logger LOG = LoggerFactory.getLogger(getClass());
    private final byte[] token;
    private final AtomicBoolean warned = new AtomicBoolean();

    @Autowired
    public InternalAuth(@Value("${orders.internal-token:}") String token) {
        this.token = token == null || token.trim().isEmpty() ? null : token.trim().getBytes(StandardCharsets.UTF_8);
    }

    /** The token to send on internal calls, or null when none is configured. */
    public String token() {
        return token == null ? null : new String(token, StandardCharsets.UTF_8);
    }

    /** @throws InternalTokenRequiredException a token is configured and this isn't it (401) */
    public void require(String presented) {
        if (token == null) {
            if (warned.compareAndSet(false, true)) {
                LOG.warn("INTERNAL_TOKEN is not set: staff/internal endpoints (ship, deliver, receive returns) are "
                        + "open to anything that can reach orders. Set it on orders, catalogue and front-end.");
            }
            return;
        }
        byte[] given = presented == null ? new byte[0] : presented.getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(token, given)) {
            throw new InternalTokenRequiredException();
        }
    }

    /** 401: a staff/internal endpoint was called without the right internal token. */
    @ResponseStatus(value = HttpStatus.UNAUTHORIZED)
    public static class InternalTokenRequiredException extends RuntimeException {
        public InternalTokenRequiredException() {
            super("This needs the internal token.");
        }
    }
}
