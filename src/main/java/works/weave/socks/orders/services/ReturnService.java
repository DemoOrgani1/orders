package works.weave.socks.orders.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;
import works.weave.socks.orders.config.OrdersConfigurationProperties;
import works.weave.socks.orders.entities.CustomerOrder;
import works.weave.socks.orders.entities.Item;
import works.weave.socks.orders.entities.OrderReturn;
import works.weave.socks.orders.entities.ReturnLine;
import works.weave.socks.orders.entities.Shipment;
import works.weave.socks.orders.repositories.CustomerOrderRepository;
import works.weave.socks.orders.resources.LineItem;
import works.weave.socks.orders.resources.ReturnsSummary;
import works.weave.socks.orders.values.OrderStatus;
import works.weave.socks.orders.values.RefundStatus;
import works.weave.socks.orders.values.ReturnStatus;

import java.util.concurrent.TimeUnit;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Returns and replacements for delivered orders (see ReturnStatus).
 * <p>
 * Requesting a return claims the quantities on the order in one atomic findAndModify that only matches while every
 * line still fits in what was bought, so two requests at once can never return more than was bought. A replacement
 * also takes its stock from the catalogue at once, and is refused (409) if there isn't enough.
 */
@Service
public class ReturnService {
    static final int MAX_REASON = 500;

    private final Logger LOG = LoggerFactory.getLogger(getClass());

    /** How long one dispatch attempt holds its claim on a replacement; longer than the HTTP timeout. */
    static final long DISPATCH_CLAIM_SECONDS = 60;

    private final MongoOperations mongo;
    private final CustomerOrderRepository orders;
    private final ReservationService reservations;
    private final long windowDays;
    private final Clock clock;
    private StockService stockService;
    private RefundService refundService;
    private AsyncGetService asyncGetService;
    private OrdersConfigurationProperties config;
    private long timeoutSeconds = 5;
    private LoyaltyService loyaltyService;

    @Autowired
    public ReturnService(MongoOperations mongo, CustomerOrderRepository orders, ReservationService reservations,
                         StockService stockService, RefundService refundService, AsyncGetService asyncGetService,
                         OrdersConfigurationProperties config,
                         @Value("${orders.returns.window-days:30}") long windowDays,
                         @Value("${http.timeout:5}") long timeoutSeconds) {
        this(mongo, orders, reservations, windowDays, Clock.systemUTC());
        wire(stockService, refundService, asyncGetService, config, timeoutSeconds);
    }

    public ReturnService(MongoOperations mongo, CustomerOrderRepository orders, ReservationService reservations,
                         long windowDays, Clock clock) {
        this.mongo = mongo;
        this.orders = orders;
        this.reservations = reservations;
        this.windowDays = Math.max(0, windowDays);
        this.clock = clock;
    }

    /** For tests and wiring: what receiving a return uses. */
    public void wire(StockService stockService, RefundService refundService, AsyncGetService asyncGetService,
                     OrdersConfigurationProperties config, long timeoutSeconds) {
        this.stockService = stockService;
        this.refundService = refundService;
        this.asyncGetService = asyncGetService;
        this.config = config;
        this.timeoutSeconds = timeoutSeconds;
    }

    /** The loyalty ledger, for taking back points earned on refunded socks. Optional. */
    @Autowired(required = false)
    public void setLoyaltyService(LoyaltyService loyaltyService) {
        this.loyaltyService = loyaltyService;
    }

    /**
     * The shopper asks to return some socks from their delivered order, for a refund or a replacement.
     *
     * @throws OrderNotFoundException       no such order, or not theirs
     * @throws InvalidReturnException       malformed request (400)
     * @throws OrderStatusConflictException not delivered, outside the window, more than is left to return, or (for
     *                                      a replacement) not enough stock (409)
     */
    public OrderReturn request(String orderId, String customerId, String type, String reason, List<LineItem> lines) {
        if (isBlank(orderId) || isBlank(customerId)) {
            throw new OrderNotFoundException();
        }
        if (!ReturnStatus.isType(type)) {
            throw new InvalidReturnException("Choose a refund or a replacement.");
        }
        Map<String, Integer> wanted = merge(lines);
        String cleanReason = reason == null || reason.trim().isEmpty() ? null : reason.trim();
        if (cleanReason != null && cleanReason.length() > MAX_REASON) {
            throw new InvalidReturnException("Please keep the reason under " + MAX_REASON + " characters.");
        }

        CustomerOrder order = orders.findOne(orderId);
        if (order == null || !customerId.equals(order.getCustomerId())) {
            throw new OrderNotFoundException();
        }
        checkReturnable(order);
        Map<String, Integer> bought = bought(order);
        Map<String, Integer> remaining = remaining(order, bought);
        for (Map.Entry<String, Integer> line : wanted.entrySet()) {
            if (!bought.containsKey(line.getKey())) {
                throw new InvalidReturnException("One of these socks is not on this order.");
            }
            if (line.getValue() > remaining.get(line.getKey())) {
                throw new OrderStatusConflictException(tooMany(remaining.get(line.getKey())));
            }
        }

        CustomerOrder claimed = claim(order, wanted, bought);
        if (claimed == null) {
            // Another return took some of these in the meantime.
            throw new OrderStatusConflictException("Some of these socks are already being returned. Reload the "
                    + "order to see what can still be returned.");
        }
        String returnId = orderId + "-R" + claimed.getReturnSeq();

        Map<String, Float> prices = prices(order);
        List<ReturnLine> returnLines = new ArrayList<>();
        List<Item> items = new ArrayList<>();
        for (Map.Entry<String, Integer> line : wanted.entrySet()) {
            float price = prices.get(line.getKey());
            returnLines.add(new ReturnLine(line.getKey(), line.getValue(), price));
            items.add(new Item(null, line.getKey(), line.getValue(), price));
        }

        String reservationId = null;
        if (ReturnStatus.TYPE_REPLACEMENT.equals(type)) {
            try {
                reservationId = reservations.reserve(items);
            } catch (OutOfStockException e) {
                unclaim(orderId, wanted);
                throw new OrderStatusConflictException(e.getMessage() + " Ask for a refund instead.");
            } catch (InvalidBasketException e) {
                unclaim(orderId, wanted);
                throw new OrderStatusConflictException("One of these socks is no longer sold, so it can't be "
                        + "replaced. Ask for a refund instead.");
            } catch (RuntimeException e) {
                // Unknown whether the catalogue took it: the pending reservation stays and the StockReconciler
                // releases it, since no return will own it.
                unclaim(orderId, wanted);
                throw e;
            }
        }

        OrderReturn ret = new OrderReturn();
        ret.setId(returnId);
        ret.setOrderId(orderId);
        ret.setCustomerId(customerId);
        ret.setType(type);
        ret.setReason(cleanReason);
        ret.setLines(returnLines);
        ret.setStatus(ReturnStatus.REQUESTED);
        ret.setRequestedAt(Date.from(clock.instant()));
        ret.setCurrency(order.getCurrency());
        ret.setReplacementReservationId(reservationId);
        try {
            mongo.insert(ret);
        } catch (RuntimeException e) {
            if (reservationId != null) {
                reservations.abandon(reservationId, items);
            }
            unclaim(orderId, wanted);
            throw e;
        }
        if (reservationId != null) {
            reservations.placed(reservationId); // the return owns the stock now
        }
        LOG.info("Return requested: " + ret);
        return ret;
    }

    /**
     * The order's returns, newest first, and what can still be returned.
     *
     * @throws OrderNotFoundException no such order, or not theirs
     */
    public ReturnsSummary summary(String orderId, String customerId) {
        if (isBlank(orderId) || isBlank(customerId)) {
            throw new OrderNotFoundException();
        }
        CustomerOrder order = orders.findOne(orderId);
        if (order == null || !customerId.equals(order.getCustomerId())) {
            throw new OrderNotFoundException();
        }
        ReturnsSummary summary = new ReturnsSummary();
        summary.returns = mongo.find(new Query(Criteria.where("orderId").is(orderId))
                .with(new Sort(Sort.Direction.DESC, "requestedAt")), OrderReturn.class);
        summary.remaining = remaining(order, bought(order));
        if (OrderStatus.DELIVERED.equals(order.getStatus()) && order.getDeliveredAt() != null) {
            Instant until = order.getDeliveredAt().toInstant().plusSeconds(windowDays * 24 * 3600);
            summary.returnableUntil = Date.from(until);
            boolean anythingLeft = false;
            for (int left : summary.remaining.values()) {
                anythingLeft |= left > 0;
            }
            summary.returnable = !clock.instant().isAfter(until) && anythingLeft;
        }
        return summary;
    }

    // ---- receiving (staff) ----

    /**
     * Staff mark a return's parcel received (REQUESTED -> RECEIVED, atomically, so only once), flagging any damaged
     * socks. Then the non-damaged socks go back into stock, and the refund is paid (with the points earned on it
     * taken back) or the replacement is handed to shipping. Anything that fails after the status change is left for
     * the ReturnReconciler/RefundRetrier; it never undoes the receipt.
     *
     * @param damagedItemIds socks that came back damaged (not restocked); each must be on the return
     * @throws ReturnNotFoundException       no such return
     * @throws InvalidReturnException        a damaged sock that is not on the return
     * @throws OrderStatusConflictException  already received
     */
    public OrderReturn receive(String returnId, List<String> damagedItemIds) {
        OrderReturn existing = isBlank(returnId) ? null : mongo.findById(returnId, OrderReturn.class);
        if (existing == null) {
            throw new ReturnNotFoundException();
        }
        List<String> damaged = damagedItemIds == null ? new ArrayList<String>() : damagedItemIds;
        List<ReturnLine> lines = new ArrayList<>();
        for (ReturnLine line : existing.getLines()) {
            ReturnLine copy = new ReturnLine(line.getItemId(), line.getQuantity(), line.getUnitPrice());
            copy.setDamaged(damaged.contains(line.getItemId()));
            lines.add(copy);
        }
        for (String id : damaged) {
            boolean onReturn = false;
            for (ReturnLine line : lines) {
                onReturn |= line.getItemId().equals(id);
            }
            if (!onReturn) {
                throw new InvalidReturnException("A damaged sock must be one of the socks on this return.");
            }
        }
        OrderReturn received = mongo.findAndModify(
                new Query(Criteria.where("id").is(returnId).and("status").is(ReturnStatus.REQUESTED)),
                new Update().set("status", ReturnStatus.RECEIVED).set("receivedAt", Date.from(clock.instant()))
                        .set("lines", lines).set("stockRestored", false),
                FindAndModifyOptions.options().returnNew(true), OrderReturn.class);
        if (received == null) {
            throw new OrderStatusConflictException("This return has already been received.");
        }
        // The receipt stands from here on: each step below is retried by the ReturnReconciler/RefundRetrier if it
        // fails, so a failure is logged rather than undoing or failing the receipt.
        try {
            restock(received);
        } catch (RuntimeException e) {
            LOG.error("Return " + returnId + " received but restocking it failed; the return reconciler will retry", e);
        }
        if (ReturnStatus.TYPE_REFUND.equals(received.getType())) {
            settleRefund(received);
        } else {
            try {
                OrderReturn dispatched = dispatchReplacement(received.getId());
                if (dispatched != null) {
                    received = dispatched;
                }
            } catch (RuntimeException e) {
                LOG.error("Return " + returnId + " received but its replacement could not be dispatched yet; the "
                        + "return reconciler will retry", e);
            }
        }
        return received;
    }

    /**
     * For a received refund return: opens the refund if it isn't yet, tries to pay it, then takes back the points
     * earned on it (only once the refund is open, so points are never taken without a refund on its way). Each part
     * is safe to repeat; failures are logged and retried by the ReturnReconciler/RefundRetrier.
     */
    void settleRefund(OrderReturn received) {
        try {
            if (received.getRefundStatus() == null) {
                openRefund(received);
            }
            if (RefundStatus.PENDING.equals(received.getRefundStatus())) {
                copyRefund(refundService.refundReturn(received.getId()), received);
            }
        } catch (RuntimeException e) {
            LOG.error("Return " + received.getId() + " received but its refund could not be opened or paid yet; the "
                    + "return reconciler will retry", e);
        }
        if (received.getRefundStatus() != null) {
            clawBackPoints(received);
        }
    }

    /** Puts the non-damaged socks of a received return back into stock (once, by the return id). */
    boolean restock(OrderReturn received) {
        List<Item> items = new ArrayList<>();
        for (ReturnLine line : received.getLines()) {
            if (!line.isDamaged()) {
                items.add(new Item(null, line.getItemId(), line.getQuantity(), line.getUnitPrice()));
            }
        }
        boolean restored = items.isEmpty() || stockService.restock(received.getId(), items);
        if (restored) {
            mongo.updateFirst(new Query(Criteria.where("id").is(received.getId())),
                    new Update().set("stockRestored", true), OrderReturn.class);
        } else {
            LOG.warn("Return " + received.getId() + " received but its socks are not back in stock yet; the return "
                    + "reconciler will retry");
        }
        received.setStockRestored(restored);
        return restored;
    }

    /**
     * Records what a received refund return is owed (once): its share of what the order paid for its items, capped
     * by what earlier refunds left; PENDING, or NOT_REQUIRED (and done) when that is nothing.
     */
    void openRefund(OrderReturn received) {
        CustomerOrder order = orders.findOne(received.getOrderId());
        if (order == null) {
            // Can't happen for a return made through request(); refuse to guess an amount.
            LOG.error("REFUND NOT OPENED: return " + received.getId() + " names order " + received.getOrderId()
                    + " which no longer exists; refund it by hand");
            return;
        }
        float alreadyRefunded = 0f;
        long pointsAlreadyGivenBack = 0L;
        Map<String, Integer> refundedQuantities = new LinkedHashMap<>();
        List<OrderReturn> others = mongo.find(new Query(Criteria.where("orderId").is(received.getOrderId())
                .and("type").is(ReturnStatus.TYPE_REFUND).and("id").ne(received.getId())
                .and("refundAmount").exists(true)), OrderReturn.class);
        for (OrderReturn other : others) {
            alreadyRefunded += other.getRefundAmount() == null ? 0f : other.getRefundAmount();
            pointsAlreadyGivenBack += other.getPointsGivenBack() == null ? 0L : other.getPointsGivenBack();
            addQuantities(refundedQuantities, other.getLines());
        }
        addQuantities(refundedQuantities, received.getLines());
        boolean last = refundedQuantities.equals(bought(order));
        float amount = RefundService.returnRefundAmount(order, received.getLines(), alreadyRefunded, last);
        long pointsBack = spentPointsShare(order, received.getLines(), pointsAlreadyGivenBack, last);
        String refundStatus = amount > 0 ? RefundStatus.PENDING : RefundStatus.NOT_REQUIRED;
        Update update = new Update().set("refundAmount", amount).set("refundStatus", refundStatus)
                .set("pointsGivenBack", pointsBack);
        received.setPointsGivenBack(pointsBack);
        if (amount <= 0) {
            Date done = Date.from(clock.instant());
            update.set("status", ReturnStatus.REFUNDED).set("completedAt", done);
            received.setStatus(ReturnStatus.REFUNDED);
            received.setCompletedAt(done);
        }
        mongo.updateFirst(new Query(Criteria.where("id").is(received.getId()).and("refundStatus").exists(false)),
                update, OrderReturn.class);
        received.setRefundAmount(amount);
        received.setRefundStatus(refundStatus);
    }

    private static void addQuantities(Map<String, Integer> totals, List<ReturnLine> lines) {
        if (lines != null) {
            for (ReturnLine line : lines) {
                totals.merge(line.getItemId(), line.getQuantity(), Integer::sum);
            }
        }
    }

    private static void copyRefund(OrderReturn from, OrderReturn to) {
        if (from == null) {
            return;
        }
        to.setRefundStatus(from.getRefundStatus());
        to.setRefundedAt(from.getRefundedAt());
        to.setRefundAttempts(from.getRefundAttempts());
        to.setNextRefundAt(from.getNextRefundAt());
        to.setStatus(from.getStatus());
        to.setCompletedAt(from.getCompletedAt());
    }

    /**
     * Settles the loyalty points of a refunded return: takes back the points the order earned on the returned socks
     * (their share by list value, rounded down) and gives back the points spent on them (pointsGivenBack, worked
     * out with the refund). Both are recorded under the return id, so each happens at most once. Failures are
     * logged and left for the ReturnReconciler.
     */
    boolean clawBackPoints(OrderReturn received) {
        if (loyaltyService == null || !ReturnStatus.TYPE_REFUND.equals(received.getType())) {
            return false;
        }
        try {
            CustomerOrder order = orders.findOne(received.getOrderId());
            long points = order == null ? 0L : pointsFor(order, received.getLines());
            if (points > 0) {
                loyaltyService.clawBack(received.getCustomerId(), received.getId(), points);
            }
            long spentBack = received.getPointsGivenBack() == null ? 0L : received.getPointsGivenBack();
            if (spentBack > 0) {
                loyaltyService.giveBackForReturn(received.getCustomerId(), received.getId(), spentBack);
            }
            mongo.updateFirst(new Query(Criteria.where("id").is(received.getId())),
                    new Update().set("pointsClawedBack", true), OrderReturn.class);
            received.setPointsClawedBack(true);
            return true;
        } catch (RuntimeException e) {
            LOG.error("Return " + received.getId() + " received but the loyalty points earned on it could not be "
                    + "taken back yet; the return reconciler will retry", e);
            return false;
        }
    }

    /**
     * The returned socks' share (by list value) of the points spent on the order, rounded down, never more than
     * is left after earlier returns; the last return of the order gets exactly what is left.
     */
    static long spentPointsShare(CustomerOrder order, List<ReturnLine> lines, long alreadyGivenBack, boolean last) {
        long left = Math.max(0L, order.getPointsRedeemed() - alreadyGivenBack);
        if (left == 0 || last) {
            return left;
        }
        double orderValue = 0;
        if (order.getItems() != null) {
            for (Item item : order.getItems()) {
                orderValue += (double) item.getUnitPrice() * item.getQuantity();
            }
        }
        double linesValue = 0;
        for (ReturnLine line : lines) {
            linesValue += (double) line.getUnitPrice() * line.getQuantity();
        }
        if (!(orderValue > 0)) {
            return 0L;
        }
        return Math.min(left, (long) Math.floor(order.getPointsRedeemed() * linesValue / orderValue + 1e-9));
    }

    /** The returned socks' share (by list value) of the points the order earned, rounded down. */
    static long pointsFor(CustomerOrder order, List<ReturnLine> lines) {
        if (order.getPointsEarned() <= 0) {
            return 0L;
        }
        double orderValue = 0;
        if (order.getItems() != null) {
            for (Item item : order.getItems()) {
                orderValue += (double) item.getUnitPrice() * item.getQuantity();
            }
        }
        double linesValue = 0;
        for (ReturnLine line : lines) {
            linesValue += (double) line.getUnitPrice() * line.getQuantity();
        }
        if (!(orderValue > 0)) {
            return 0L;
        }
        return Math.min(order.getPointsEarned(),
                (long) Math.floor(order.getPointsEarned() * linesValue / orderValue + 1e-9));
    }

    /**
     * Hands a received replacement to shipping, like OrderStatusService.ship: it is claimed first (so only one
     * instance sends it), and only when shipping <b>definitely</b> did not take it (refused connection, or an error
     * status) is it retried after a backoff. When it is unknown (a timeout), it is marked shipped with
     * shipmentConfirmed=false and never sent again; staff check those by hand.
     *
     * @return the return as it now stands, or null when there was nothing to do (not due, or someone else has it)
     */
    public OrderReturn dispatchReplacement(String returnId) {
        Instant now = clock.instant();
        Date nowDate = Date.from(now);
        Query due = new Query(new Criteria().andOperator(
                Criteria.where("id").is(returnId).and("status").is(ReturnStatus.RECEIVED)
                        .and("type").is(ReturnStatus.TYPE_REPLACEMENT).and("shipmentConfirmed").exists(false),
                new Criteria().orOperator(Criteria.where("nextDispatchAt").is(null),
                        Criteria.where("nextDispatchAt").lte(nowDate)),
                new Criteria().orOperator(Criteria.where("dispatchClaimedUntil").is(null),
                        Criteria.where("dispatchClaimedUntil").lte(nowDate))));
        OrderReturn claimed = mongo.findAndModify(due,
                new Update().set("dispatchClaimedUntil", Date.from(now.plusSeconds(DISPATCH_CLAIM_SECONDS))),
                FindAndModifyOptions.options().returnNew(true), OrderReturn.class);
        if (claimed == null) {
            return null;
        }
        Query mine = new Query(Criteria.where("id").is(returnId).and("status").is(ReturnStatus.RECEIVED));
        Shipment shipment;
        try {
            shipment = asyncGetService.postResource(config.getShippingUri(), new Shipment(claimed.getCustomerId()),
                    new ParameterizedTypeReference<Shipment>() {
                    }).get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            if (OrderStatusService.definitelyRefused(e)) {
                int attempts = (claimed.getDispatchAttempts() == null ? 0 : claimed.getDispatchAttempts()) + 1;
                Date next = Date.from(now.plusSeconds(OrderStatusService.retryDelaySeconds(attempts)));
                mongo.updateFirst(mine, new Update().set("dispatchAttempts", attempts).set("nextDispatchAt", next)
                        .unset("dispatchClaimedUntil"), OrderReturn.class);
                claimed.setDispatchAttempts(attempts);
                claimed.setNextDispatchAt(next);
                LOG.warn("Shipping refused the replacement for return " + returnId + " (attempt " + attempts
                        + "); will retry after " + next, e);
                return claimed;
            }
            LOG.error("UNCONFIRMED SHIPMENT: the replacement for return " + returnId + " may or may not have reached "
                    + "shipping; it is marked shipped and will not be sent again. Check it by hand.", e);
            Date done = Date.from(clock.instant());
            mongo.updateFirst(mine, new Update().set("status", ReturnStatus.REPLACEMENT_SHIPPED)
                    .set("completedAt", done).set("shipmentConfirmed", false).unset("dispatchClaimedUntil"),
                    OrderReturn.class);
            claimed.setStatus(ReturnStatus.REPLACEMENT_SHIPPED);
            claimed.setCompletedAt(done);
            claimed.setShipmentConfirmed(false);
            return claimed;
        }
        Date done = Date.from(clock.instant());
        mongo.updateFirst(mine, new Update().set("status", ReturnStatus.REPLACEMENT_SHIPPED).set("completedAt", done)
                .set("shipment", shipment).set("shipmentConfirmed", true).unset("dispatchClaimedUntil")
                .unset("nextDispatchAt"), OrderReturn.class);
        claimed.setStatus(ReturnStatus.REPLACEMENT_SHIPPED);
        claimed.setCompletedAt(done);
        claimed.setShipment(shipment);
        claimed.setShipmentConfirmed(true);
        LOG.info("Replacement for return " + returnId + " handed to shipping: " + shipment);
        return claimed;
    }

    private void checkReturnable(CustomerOrder order) {
        if (!OrderStatus.DELIVERED.equals(order.getStatus())) {
            throw new OrderStatusConflictException(OrderStatus.CANCELLED.equals(order.getStatus())
                    ? "This order was cancelled, so there is nothing to return."
                    : "Only delivered orders can be returned.");
        }
        if (order.getDeliveredAt() == null) {
            throw new OrderStatusConflictException("This order can't be returned online.");
        }
        Instant until = order.getDeliveredAt().toInstant().plusSeconds(windowDays * 24 * 3600);
        if (clock.instant().isAfter(until)) {
            throw new OrderStatusConflictException("Returns are accepted for " + windowDays + " days after delivery; "
                    + "the window for this order has closed.");
        }
    }

    /** Lines added up per sock; 400 for an empty request, a bad sock id or a quantity below 1. */
    static Map<String, Integer> merge(List<LineItem> lines) {
        if (lines == null || lines.isEmpty()) {
            throw new InvalidReturnException("Choose at least one sock to return.");
        }
        Map<String, Integer> merged = new LinkedHashMap<>();
        for (LineItem line : lines) {
            if (line == null || !CatalogueService.isSockId(line.itemId)) {
                throw new InvalidReturnException("Each sock to return needs a valid id.");
            }
            if (line.quantity == null || line.quantity < 1 || line.quantity > 1000) {
                throw new InvalidReturnException("Quantity must be a whole number of at least 1.");
            }
            merged.merge(line.itemId, line.quantity, Integer::sum);
        }
        return merged;
    }

    /** How many of each sock the order bought. */
    static Map<String, Integer> bought(CustomerOrder order) {
        Map<String, Integer> bought = new LinkedHashMap<>();
        if (order.getItems() != null) {
            for (Item item : order.getItems()) {
                if (item != null && item.getItemId() != null && item.getQuantity() > 0) {
                    bought.merge(item.getItemId(), item.getQuantity(), Integer::sum);
                }
            }
        }
        return bought;
    }

    /** The unit price each sock was bought at (the first line's, when a sock appears twice). */
    static Map<String, Float> prices(CustomerOrder order) {
        Map<String, Float> prices = new LinkedHashMap<>();
        if (order.getItems() != null) {
            for (Item item : order.getItems()) {
                if (item != null && item.getItemId() != null) {
                    prices.putIfAbsent(item.getItemId(), item.getUnitPrice());
                }
            }
        }
        return prices;
    }

    /** How many of each sock can still be returned: bought minus already being or been returned. */
    static Map<String, Integer> remaining(CustomerOrder order, Map<String, Integer> bought) {
        Map<String, Integer> returned = order.getReturnedQuantities();
        Map<String, Integer> remaining = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> line : bought.entrySet()) {
            Integer done = returned == null ? null : returned.get(line.getKey());
            remaining.put(line.getKey(), Math.max(0, line.getValue() - (done == null ? 0 : done)));
        }
        return remaining;
    }

    /**
     * Atomically adds the quantities to returnedQuantities and takes the next return number, only while the order
     * is still delivered, theirs, and every line still fits. Null when it no longer fits.
     */
    private CustomerOrder claim(CustomerOrder order, Map<String, Integer> wanted, Map<String, Integer> bought) {
        List<Criteria> conditions = new ArrayList<>();
        conditions.add(Criteria.where("id").is(order.getId()).and("customerId").is(order.getCustomerId())
                .and("status").is(OrderStatus.DELIVERED));
        Update update = new Update().inc("returnSeq", 1);
        for (Map.Entry<String, Integer> line : wanted.entrySet()) {
            String field = "returnedQuantities." + line.getKey();
            int mostAlreadyReturned = bought.get(line.getKey()) - line.getValue();
            conditions.add(new Criteria().orOperator(Criteria.where(field).exists(false),
                    Criteria.where(field).lte(mostAlreadyReturned)));
            update.inc(field, line.getValue());
        }
        Query query = new Query(new Criteria().andOperator(conditions.toArray(new Criteria[conditions.size()])));
        return mongo.findAndModify(query, update, FindAndModifyOptions.options().returnNew(true), CustomerOrder.class);
    }

    /** Gives back a claim whose return could not be created, or was cancelled or expired. True if recorded. */
    private boolean unclaim(String orderId, Map<String, Integer> wanted) {
        Update update = new Update();
        for (Map.Entry<String, Integer> line : wanted.entrySet()) {
            update.inc("returnedQuantities." + line.getKey(), -line.getValue());
        }
        try {
            mongo.updateFirst(new Query(Criteria.where("id").is(orderId)), update, CustomerOrder.class);
            return true;
        } catch (RuntimeException e) {
            LOG.error("RETURN CLAIM NOT GIVEN BACK yet: order " + orderId + " still counts " + wanted
                    + " as returned", e);
            return false;
        }
    }

    /** Staff list: returns in a status, oldest first, at most 200. @throws InvalidReturnException unknown status */
    public List<OrderReturn> withStatus(String status) {
        if (!ReturnStatus.REQUESTED.equals(status) && !ReturnStatus.RECEIVED.equals(status)
                && !ReturnStatus.REFUNDED.equals(status) && !ReturnStatus.REPLACEMENT_SHIPPED.equals(status)
                && !ReturnStatus.CANCELLED.equals(status) && !ReturnStatus.EXPIRED.equals(status)) {
            throw new InvalidReturnException("Unknown return status.");
        }
        return mongo.find(new Query(Criteria.where("status").is(status))
                .with(new Sort(Sort.Direction.ASC, "requestedAt")).limit(200), OrderReturn.class);
    }

    // ---- cancelling and expiring requested returns ----

    /**
     * The shopper cancels their own return while it is still REQUESTED (atomically, so only once): socks set aside
     * for a replacement go back into stock, and the quantities can be returned again.
     *
     * @throws ReturnNotFoundException      no such return on this order, or not theirs
     * @throws OrderStatusConflictException already received, cancelled or expired
     */
    public OrderReturn cancel(String orderId, String returnId, String customerId) {
        if (isBlank(orderId) || isBlank(returnId) || isBlank(customerId)) {
            throw new ReturnNotFoundException();
        }
        OrderReturn ended = end(new Query(Criteria.where("id").is(returnId).and("orderId").is(orderId)
                .and("customerId").is(customerId).and("status").is(ReturnStatus.REQUESTED)), ReturnStatus.CANCELLED);
        if (ended == null) {
            OrderReturn existing = mongo.findById(returnId, OrderReturn.class);
            if (existing == null || !orderId.equals(existing.getOrderId())
                    || !customerId.equals(existing.getCustomerId())) {
                throw new ReturnNotFoundException();
            }
            throw new OrderStatusConflictException(ReturnStatus.CANCELLED.equals(existing.getStatus())
                    || ReturnStatus.EXPIRED.equals(existing.getStatus())
                    ? "This return has already been cancelled."
                    : "We have already received this return, so it can't be cancelled.");
        }
        release(ended);
        LOG.info("Return cancelled by the shopper: " + ended);
        return ended;
    }

    /** Expires every return still REQUESTED that was requested before the cutoff. Returns how many expired. */
    public int expireRequestedBefore(Date cutoff) {
        Query due = new Query(Criteria.where("status").is(ReturnStatus.REQUESTED).and("requestedAt").lte(cutoff))
                .with(new Sort(Sort.Direction.ASC, "requestedAt")).limit(100);
        int expired = 0;
        for (OrderReturn candidate : mongo.find(due, OrderReturn.class)) {
            try {
                OrderReturn ended = end(new Query(Criteria.where("id").is(candidate.getId())
                        .and("status").is(ReturnStatus.REQUESTED)), ReturnStatus.EXPIRED);
                if (ended != null) {
                    release(ended);
                    expired++;
                }
            } catch (RuntimeException e) {
                LOG.warn("Could not expire return " + candidate.getId() + ": " + e.getMessage());
            }
        }
        if (expired > 0) {
            LOG.info("Expired " + expired + " return(s) never sent back");
        }
        return expired;
    }

    /** REQUESTED -> CANCELLED/EXPIRED, atomically; null when it no longer matches. */
    private OrderReturn end(Query requested, String status) {
        Update update = new Update().set("status", status).set("cancelledAt", Date.from(clock.instant()))
                .set("claimReleased", false);
        // Only a replacement holds stock to give back.
        update.set("stockRestored", false);
        return mongo.findAndModify(requested, update, FindAndModifyOptions.options().returnNew(true),
                OrderReturn.class);
    }

    /**
     * For a cancelled or expired return: releases its replacement reservation (by id, so at most once) and gives its
     * quantities back to the order. The quantities are given back at most once: the return is claimed first
     * (claimReleased false -> true), and the claim is undone if the order could not be updated. Safe to repeat; the
     * ReturnReconciler retries what failed.
     */
    void release(OrderReturn ended) {
        boolean stockOk = true;
        if (ended.getReplacementReservationId() != null) {
            List<Item> items = new ArrayList<>();
            for (ReturnLine line : ended.getLines()) {
                items.add(new Item(null, line.getItemId(), line.getQuantity(), line.getUnitPrice()));
            }
            stockOk = stockService.release(ended.getReplacementReservationId(), items);
            if (!stockOk) {
                LOG.warn("Replacement stock for return " + ended.getId() + " not released yet; the return "
                        + "reconciler will retry");
            }
        }
        if (stockOk) {
            mongo.updateFirst(new Query(Criteria.where("id").is(ended.getId())), new Update().set("stockRestored", true),
                    OrderReturn.class);
            ended.setStockRestored(true);
        }
        Query unreleased = new Query(Criteria.where("id").is(ended.getId()).and("claimReleased").is(false));
        if (mongo.findAndModify(unreleased, new Update().set("claimReleased", true), OrderReturn.class) != null) {
            Map<String, Integer> quantities = new LinkedHashMap<>();
            addQuantities(quantities, ended.getLines());
            if (unclaim(ended.getOrderId(), quantities)) {
                ended.setClaimReleased(true);
            } else {
                mongo.updateFirst(new Query(Criteria.where("id").is(ended.getId())),
                        new Update().set("claimReleased", false), OrderReturn.class);
            }
        }
    }

    private static String tooMany(int left) {
        if (left <= 0) {
            return "One of these socks has already been returned.";
        }
        return "You can return at most " + left + " more of one of these socks.";
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
