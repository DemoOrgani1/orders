package works.weave.socks.orders.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import works.weave.socks.orders.entities.CustomerOrder;
import works.weave.socks.orders.entities.OrderReturn;
import works.weave.socks.orders.values.RefundStatus;

import java.time.Clock;
import java.util.Date;

/**
 * Retries refunds that couldn't be made when the order was cancelled (payment down or slow): every
 * orders.refund.retry-interval-ms it tries each PENDING refund whose backoff has passed, oldest first.
 */
@Component
public class RefundRetrier {
    static final int BATCH = 100;

    private final Logger LOG = LoggerFactory.getLogger(getClass());

    private final MongoOperations mongo;
    private final RefundService refundService;
    private final Clock clock;

    @Autowired
    public RefundRetrier(MongoOperations mongo, RefundService refundService) {
        this(mongo, refundService, Clock.systemUTC());
    }

    public RefundRetrier(MongoOperations mongo, RefundService refundService, Clock clock) {
        this.mongo = mongo;
        this.refundService = refundService;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${orders.refund.retry-interval-ms:60000}",
            initialDelayString = "${orders.refund.retry-interval-ms:60000}")
    public void run() {
        try {
            retryDueRefunds();
        } catch (RuntimeException e) {
            LOG.warn("Refund retry run failed; will try again", e);
        }
        try {
            retryDueReturnRefunds();
        } catch (RuntimeException e) {
            LOG.warn("Return refund retry run failed; will try again", e);
        }
    }

    /** Tries each due PENDING refund of a received return once, oldest first. Returns how many were refunded. */
    public int retryDueReturnRefunds() {
        Date now = Date.from(clock.instant());
        Query due = new Query(Criteria.where("refundStatus").is(RefundStatus.PENDING)
                .orOperator(Criteria.where("nextRefundAt").is(null), Criteria.where("nextRefundAt").lte(now)))
                .with(new Sort(Sort.Direction.ASC, "receivedAt"))
                .limit(BATCH);
        int refunded = 0;
        for (OrderReturn ret : mongo.find(due, OrderReturn.class)) {
            try {
                OrderReturn result = refundService.refundReturn(ret.getId());
                if (result != null && RefundStatus.REFUNDED.equals(result.getRefundStatus())) {
                    refunded++;
                }
            } catch (RuntimeException e) {
                LOG.warn("Could not retry the refund for return " + ret.getId() + ": " + e.getMessage());
            }
        }
        if (refunded > 0) {
            LOG.info("Refunded " + refunded + " return(s) on retry");
        }
        return refunded;
    }

    /** Tries each due PENDING refund once. Returns how many were refunded. */
    public int retryDueRefunds() {
        Date now = Date.from(clock.instant());
        Query due = new Query(Criteria.where("refundStatus").is(RefundStatus.PENDING)
                .orOperator(Criteria.where("nextRefundAt").is(null), Criteria.where("nextRefundAt").lte(now)))
                .with(new Sort(Sort.Direction.ASC, "cancelledAt"))
                .limit(BATCH);
        int refunded = 0;
        for (CustomerOrder order : mongo.find(due, CustomerOrder.class)) {
            try {
                CustomerOrder result = refundService.refund(order.getId());
                if (result != null && RefundStatus.REFUNDED.equals(result.getRefundStatus())) {
                    refunded++;
                }
            } catch (RuntimeException e) {
                LOG.warn("Could not retry the refund for order " + order.getId() + ": " + e.getMessage());
            }
        }
        if (refunded > 0) {
            LOG.info("Refunded " + refunded + " cancelled order(s) on retry");
        }
        return refunded;
    }
}
