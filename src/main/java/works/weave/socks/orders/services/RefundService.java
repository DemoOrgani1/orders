package works.weave.socks.orders.services;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import works.weave.socks.orders.config.OrdersConfigurationProperties;
import works.weave.socks.orders.entities.CustomerOrder;
import works.weave.socks.orders.entities.Item;
import works.weave.socks.orders.entities.OrderReturn;
import works.weave.socks.orders.entities.ReturnLine;
import works.weave.socks.orders.values.OrderStatus;
import works.weave.socks.orders.values.RefundStatus;
import works.weave.socks.orders.values.ReturnStatus;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Refunds cancelled orders through payment (POST /paymentRefund). The refund is for the items only: the amount
 * charged minus the shipping charged (Premium orders had free shipping, so they get everything back).
 * <p>
 * The order id is the refund id, and payment pays a refund id at most once, so a refund can be retried safely
 * after any failure, a timeout included. Each attempt first claims the order atomically, so with several orders
 * instances only one pays it at a time.
 */
@Service
public class RefundService {
    /** How long one attempt holds its claim; longer than the HTTP timeout. */
    static final long CLAIM_SECONDS = 60;

    private final Logger LOG = LoggerFactory.getLogger(getClass());
    private final ObjectMapper mapper = new ObjectMapper();

    private final MongoOperations mongo;
    private final OrdersConfigurationProperties config;
    private final RestTemplate restTemplate;
    private final Clock clock;

    @Autowired
    public RefundService(MongoOperations mongo, OrdersConfigurationProperties config,
                         @Value("${http.timeout:5}") long timeoutSeconds) {
        this(mongo, config, restTemplateWithTimeout(timeoutSeconds), Clock.systemUTC());
    }

    public RefundService(MongoOperations mongo, OrdersConfigurationProperties config, RestTemplate restTemplate,
                         Clock clock) {
        this.mongo = mongo;
        this.config = config;
        this.restTemplate = restTemplate;
        this.clock = clock;
    }

    private static RestTemplate restTemplateWithTimeout(long timeoutSeconds) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        int millis = (int) Math.min(Integer.MAX_VALUE, timeoutSeconds * 1000L);
        factory.setConnectTimeout(millis);
        factory.setReadTimeout(millis);
        return new RestTemplate(factory);
    }

    /** What a cancelled order gets back: amount charged minus shipping charged, in cents, never below 0. */
    public static float refundAmount(CustomerOrder order) {
        BigDecimal paid = BigDecimal.valueOf(order.getTotal());
        BigDecimal shipping = BigDecimal.valueOf(order.getShipping());
        BigDecimal items = paid.subtract(shipping).setScale(2, RoundingMode.HALF_UP);
        return items.signum() > 0 ? items.floatValue() : 0f;
    }

    /**
     * Records what a just-cancelled order is owed (once): PENDING with the amount, or NOT_REQUIRED when the items
     * cost nothing. Updates the given order to match.
     */
    public void open(CustomerOrder cancelled) {
        float amount = refundAmount(cancelled);
        String status = amount > 0 ? RefundStatus.PENDING : RefundStatus.NOT_REQUIRED;
        mongo.updateFirst(new Query(Criteria.where("id").is(cancelled.getId())
                        .and("status").is(OrderStatus.CANCELLED).and("refundStatus").is(null)),
                new Update().set("refundAmount", amount).set("refundStatus", status), CustomerOrder.class);
        cancelled.setRefundAmount(amount);
        cancelled.setRefundStatus(status);
    }

    /**
     * One refund attempt for a PENDING order. Returns the order as it now stands (REFUNDED, or still PENDING with
     * the next attempt scheduled), or null when there was nothing to do (not pending, or another instance holds
     * the claim). Never throws for a payment failure.
     */
    public CustomerOrder refund(String orderId) {
        Instant now = clock.instant();
        Date nowDate = Date.from(now);
        Query claimable = new Query(new Criteria().andOperator(
                Criteria.where("id").is(orderId).and("refundStatus").is(RefundStatus.PENDING),
                new Criteria().orOperator(Criteria.where("refundClaimedUntil").is(null),
                        Criteria.where("refundClaimedUntil").lte(nowDate))));
        CustomerOrder claimed = mongo.findAndModify(claimable,
                new Update().set("refundClaimedUntil", Date.from(now.plusSeconds(CLAIM_SECONDS))),
                FindAndModifyOptions.options().returnNew(true), CustomerOrder.class);
        if (claimed == null) {
            return null;
        }
        Float amount = claimed.getRefundAmount();
        if (amount == null || amount <= 0) {
            // Shouldn't happen (open() never makes these PENDING): nothing to pay.
            mongo.updateFirst(new Query(Criteria.where("id").is(orderId)),
                    new Update().set("refundStatus", RefundStatus.NOT_REQUIRED).unset("refundClaimedUntil"),
                    CustomerOrder.class);
            claimed.setRefundStatus(RefundStatus.NOT_REQUIRED);
            return claimed;
        }
        String failure = pay(orderId, amount, claimed.getCurrency());
        if (failure == null) {
            Date refundedAt = Date.from(clock.instant());
            mongo.updateFirst(new Query(Criteria.where("id").is(orderId).and("refundStatus").is(RefundStatus.PENDING)),
                    new Update().set("refundStatus", RefundStatus.REFUNDED).set("refundedAt", refundedAt)
                            .unset("refundClaimedUntil").unset("nextRefundAt"),
                    CustomerOrder.class);
            claimed.setRefundStatus(RefundStatus.REFUNDED);
            claimed.setRefundedAt(refundedAt);
            claimed.setNextRefundAt(null);
            claimed.setRefundClaimedUntil(null);
            LOG.info("Refunded " + amount + " for cancelled order " + orderId);
            return claimed;
        }
        int attempts = (claimed.getRefundAttempts() == null ? 0 : claimed.getRefundAttempts()) + 1;
        Date next = Date.from(now.plusSeconds(OrderStatusService.retryDelaySeconds(attempts)));
        mongo.updateFirst(new Query(Criteria.where("id").is(orderId).and("refundStatus").is(RefundStatus.PENDING)),
                new Update().set("refundAttempts", attempts).set("nextRefundAt", next).unset("refundClaimedUntil"),
                CustomerOrder.class);
        claimed.setRefundAttempts(attempts);
        claimed.setNextRefundAt(next);
        claimed.setRefundClaimedUntil(null);
        LOG.warn("Refund of " + amount + " for order " + orderId + " not made yet (attempt " + attempts + "): "
                + failure + "; will retry after " + next);
        return claimed;
    }

    /**
     * Asks payment to pay a refund id. Payment pays an id at most once, so this is safe to repeat after any failure.
     *
     * @return null when payment confirmed the refund; otherwise why not (including timeouts, after which payment may
     * or may not have paid)
     */
    String pay(String refundId, float amount, String currency) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("refundId", refundId);
            body.put("amount", amount);
            // Refunds go back in what was paid. Orders from before currencies are USD.
            body.put("currency", currency == null ? CurrencyService.USD : currency);
            String response = restTemplate.postForObject(config.getPaymentRefundUri(), body, String.class);
            JsonNode result = mapper.readTree(response == null ? "{}" : response);
            if (result.path("refunded").asBoolean(false)) {
                return null;
            }
            return "payment did not refund it: " + response;
        } catch (Exception e) {
            return e.toString();
        }
    }

    // ---- returns of delivered orders ----

    /** What the order paid for its items, in total, as a BigDecimal (amount charged minus shipping charged). */
    private static BigDecimal paidForItems(CustomerOrder order) {
        return BigDecimal.valueOf(refundAmount(order)).setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * What a returned set of lines gets back: their share (by list value) of what the order paid for its items, so
     * coupon, Premium and points discounts reduce it in proportion and shipping is kept. Never more than is left
     * after the order's earlier refunds; the last refund of an order gets exactly what is left, so rounding never
     * loses or adds a cent.
     *
     * @param alreadyRefunded what earlier returns of this order were (or are being) refunded
     * @param last            whether this return takes back the last of the order's socks not yet refunded
     */
    public static float returnRefundAmount(CustomerOrder order, List<ReturnLine> lines, float alreadyRefunded,
                                           boolean last) {
        BigDecimal paid = paidForItems(order);
        BigDecimal left = paid.subtract(BigDecimal.valueOf(alreadyRefunded)).setScale(2, RoundingMode.HALF_UP);
        if (left.signum() <= 0) {
            return 0f;
        }
        if (last) {
            return left.floatValue();
        }
        BigDecimal orderValue = BigDecimal.ZERO;
        if (order.getItems() != null) {
            for (Item item : order.getItems()) {
                if (item != null) {
                    orderValue = orderValue.add(BigDecimal.valueOf(item.getUnitPrice())
                            .multiply(BigDecimal.valueOf(item.getQuantity())));
                }
            }
        }
        BigDecimal linesValue = BigDecimal.ZERO;
        for (ReturnLine line : lines) {
            linesValue = linesValue.add(BigDecimal.valueOf(line.getUnitPrice())
                    .multiply(BigDecimal.valueOf(line.getQuantity())));
        }
        if (orderValue.signum() <= 0 || linesValue.signum() <= 0) {
            return 0f;
        }
        BigDecimal share = paid.multiply(linesValue).divide(orderValue, 2, RoundingMode.HALF_UP);
        return share.min(left).floatValue();
    }

    /**
     * One refund attempt for a received return whose refund is PENDING, under the return's id. Returns the return as
     * it now stands (REFUNDED, or still pending with the next attempt scheduled), or null when there was nothing to
     * do (not pending, or another instance holds the claim). Never throws for a payment failure.
     */
    public OrderReturn refundReturn(String returnId) {
        Instant now = clock.instant();
        Date nowDate = Date.from(now);
        Query claimable = new Query(new Criteria().andOperator(
                Criteria.where("id").is(returnId).and("refundStatus").is(RefundStatus.PENDING),
                new Criteria().orOperator(Criteria.where("refundClaimedUntil").is(null),
                        Criteria.where("refundClaimedUntil").lte(nowDate))));
        OrderReturn claimed = mongo.findAndModify(claimable,
                new Update().set("refundClaimedUntil", Date.from(now.plusSeconds(CLAIM_SECONDS))),
                FindAndModifyOptions.options().returnNew(true), OrderReturn.class);
        if (claimed == null) {
            return null;
        }
        Float amount = claimed.getRefundAmount();
        Query stillPending = new Query(Criteria.where("id").is(returnId).and("refundStatus").is(RefundStatus.PENDING));
        if (amount == null || amount <= 0) {
            Date done = Date.from(clock.instant());
            mongo.updateFirst(stillPending, new Update().set("refundStatus", RefundStatus.NOT_REQUIRED)
                    .set("status", ReturnStatus.REFUNDED).set("completedAt", done).unset("refundClaimedUntil"),
                    OrderReturn.class);
            claimed.setRefundStatus(RefundStatus.NOT_REQUIRED);
            claimed.setStatus(ReturnStatus.REFUNDED);
            claimed.setCompletedAt(done);
            return claimed;
        }
        String failure = pay(returnId, amount, claimed.getCurrency());
        if (failure == null) {
            Date refundedAt = Date.from(clock.instant());
            mongo.updateFirst(stillPending, new Update().set("refundStatus", RefundStatus.REFUNDED)
                    .set("refundedAt", refundedAt).set("status", ReturnStatus.REFUNDED).set("completedAt", refundedAt)
                    .unset("refundClaimedUntil").unset("nextRefundAt"), OrderReturn.class);
            claimed.setRefundStatus(RefundStatus.REFUNDED);
            claimed.setRefundedAt(refundedAt);
            claimed.setStatus(ReturnStatus.REFUNDED);
            claimed.setCompletedAt(refundedAt);
            claimed.setNextRefundAt(null);
            claimed.setRefundClaimedUntil(null);
            LOG.info("Refunded " + amount + " for return " + returnId);
            return claimed;
        }
        int attempts = (claimed.getRefundAttempts() == null ? 0 : claimed.getRefundAttempts()) + 1;
        Date next = Date.from(now.plusSeconds(OrderStatusService.retryDelaySeconds(attempts)));
        mongo.updateFirst(stillPending, new Update().set("refundAttempts", attempts).set("nextRefundAt", next)
                .unset("refundClaimedUntil"), OrderReturn.class);
        claimed.setRefundAttempts(attempts);
        claimed.setNextRefundAt(next);
        claimed.setRefundClaimedUntil(null);
        LOG.warn("Refund of " + amount + " for return " + returnId + " not made yet (attempt " + attempts + "): "
                + failure + "; will retry after " + next);
        return claimed;
    }
}
