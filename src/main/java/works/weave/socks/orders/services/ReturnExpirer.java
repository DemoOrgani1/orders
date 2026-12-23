package works.weave.socks.orders.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Date;

/**
 * Expires returns still REQUESTED orders.returns.expire-days after they were requested (nothing came back), every
 * orders.returns.expire-interval-ms: their replacement stock goes back and their quantities can be returned again.
 */
@Component
public class ReturnExpirer {
    private final Logger LOG = LoggerFactory.getLogger(getClass());

    private final ReturnService returns;
    private final long expireDays;
    private final Clock clock;

    @Autowired
    public ReturnExpirer(ReturnService returns, @Value("${orders.returns.expire-days:14}") long expireDays) {
        this(returns, expireDays, Clock.systemUTC());
    }

    public ReturnExpirer(ReturnService returns, long expireDays, Clock clock) {
        this.returns = returns;
        this.expireDays = Math.max(0, expireDays);
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${orders.returns.expire-interval-ms:3600000}",
            initialDelayString = "${orders.returns.expire-interval-ms:3600000}")
    public void run() {
        try {
            expireDue();
        } catch (RuntimeException e) {
            LOG.warn("Expiring returns failed; will try again", e);
        }
    }

    /** Returns how many were expired. */
    public int expireDue() {
        return returns.expireRequestedBefore(Date.from(clock.instant().minusSeconds(expireDays * 24 * 3600)));
    }
}
