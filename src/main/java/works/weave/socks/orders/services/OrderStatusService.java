package works.weave.socks.orders.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import works.weave.socks.orders.config.OrdersConfigurationProperties;
import works.weave.socks.orders.entities.CustomerOrder;
import works.weave.socks.orders.entities.Shipment;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutionException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import org.springframework.web.client.HttpStatusCodeException;
import works.weave.socks.orders.repositories.CustomerOrderRepository;
import works.weave.socks.orders.values.OrderStatus;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import works.weave.socks.orders.entities.Item;

/**
 * Order status changes. Each change is a single atomic findAndModify that only matches while the order is
 * still PLACED, so a double click or two concurrent requests can never cancel (and restore stock) twice.
 */
@Service
public class OrderStatusService {
    private final Logger LOG = LoggerFactory.getLogger(getClass());

    private final MongoOperations mongo;
    private final CustomerOrderRepository orders;
    private final StockService stockService;
    private final AsyncGetService asyncGetService;
    private final OrdersConfigurationProperties config;
    private final long timeoutSeconds;
    private final Clock clock;

    @Autowired
    public OrderStatusService(MongoOperations mongo, CustomerOrderRepository orders, StockService stockService,
                              AsyncGetService asyncGetService, OrdersConfigurationProperties config,
                              @Value("${http.timeout:5}") long timeoutSeconds) {
        this(mongo, orders, stockService, asyncGetService, config, timeoutSeconds, Clock.systemUTC());
    }

    public OrderStatusService(MongoOperations mongo, CustomerOrderRepository orders, StockService stockService,
                              AsyncGetService asyncGetService, OrdersConfigurationProperties config,
                              long timeoutSeconds, Clock clock) {
        this.mongo = mongo;
        this.orders = orders;
        this.stockService = stockService;
        this.asyncGetService = asyncGetService;
        this.config = config;
        this.timeoutSeconds = timeoutSeconds;
        this.clock = clock;
    }

    /**
     * The shopper cancels their own order while it is PLACED; its stock goes back to the catalogue.
     *
     * @throws OrderNotFoundException        no such order, or it belongs to another customer
     * @throws OrderStatusConflictException  already shipped (including legacy orders) or already cancelled
     */
    public CustomerOrder cancel(String orderId, String customerId) {
        if (isBlank(orderId) || isBlank(customerId)) {
            throw new OrderNotFoundException();
        }
        Query placedAndOwned = new Query(Criteria.where("id").is(orderId)
                .and("customerId").is(customerId)
                .and("status").is(OrderStatus.PLACED));
        Update cancel = new Update().set("status", OrderStatus.CANCELLED).set("cancelledAt", Date.from(clock.instant()));
        CustomerOrder cancelled = mongo.findAndModify(placedAndOwned, cancel,
                FindAndModifyOptions.options().returnNew(true), CustomerOrder.class);
        if (cancelled == null) {
            CustomerOrder existing = orders.findOne(orderId);
            if (existing == null || !customerId.equals(existing.getCustomerId())) {
                throw new OrderNotFoundException();
            }
            throw conflict(existing.getStatus(), "cancelled");
        }

        // By reservation id when the order has one (exact, at most once); by items for older orders.
        List<Item> items = cancelled.getItems() == null ? null : new ArrayList<>(cancelled.getItems());
        boolean restored = (cancelled.getReservationId() != null || items != null)
                && stockService.release(cancelled.getReservationId(), items);
        if (!restored) {
            LOG.error("Order " + orderId + " cancelled but its stock was not restored yet; the stock reconciler will retry");
        }
        mongo.updateFirst(new Query(Criteria.where("id").is(orderId)), new Update().set("stockRestored", restored),
                CustomerOrder.class);
        cancelled.setStockRestored(restored);
        return cancelled;
    }

    /** First retry after a refused dispatch; doubles with each further refusal. */
    static final long FIRST_RETRY_SECONDS = 60;
    /** Longest wait between dispatch attempts. */
    static final long MAX_RETRY_SECONDS = 30 * 60;

    /**
     * Dispatches a PLACED order: claims it atomically (PLACED -> SHIPPED, so it can no longer be cancelled and no
     * other dispatcher can take it), then hands the shipment to shipping. Used by the DispatchScheduler once the
     * cancellation window has passed, and by staff through the internal endpoint.
     * <p>
     * Only when shipping <b>definitely</b> did not take the shipment (connection refused, or it answered with an
     * error status) does the order go back to PLACED, to be retried after a backoff. When it is unknown whether
     * shipping took it (a timeout), or shipping took it but recording that failed, the order stays SHIPPED with
     * shipmentConfirmed=false: it is never sent twice and can no longer be cancelled (its stock is with the
     * shipment). Staff check those by hand; shipping keeps no record to reconcile against.
     *
     * @throws ShippingUnavailableException shipping refused; the order is back to PLACED and will be retried later
     */
    public CustomerOrder ship(String orderId) {
        if (isBlank(orderId)) {
            throw new OrderNotFoundException();
        }
        Query placed = new Query(Criteria.where("id").is(orderId).and("status").is(OrderStatus.PLACED));
        CustomerOrder shipped = mongo.findAndModify(placed, new Update().set("status", OrderStatus.SHIPPED),
                FindAndModifyOptions.options().returnNew(true), CustomerOrder.class);
        if (shipped == null) {
            CustomerOrder existing = orders.findOne(orderId);
            if (existing == null) {
                throw new OrderNotFoundException();
            }
            throw conflict(existing.getStatus(), "shipped");
        }
        if (shipped.getShipment() != null) {
            // Placed before shipments moved to dispatch: its shipment already went out at checkout. Don't send twice.
            return shipped;
        }
        Shipment shipment;
        try {
            shipment = asyncGetService.postResource(config.getShippingUri(),
                    new Shipment(shipped.getCustomerId()), new ParameterizedTypeReference<Shipment>() {
                    }).get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            if (definitelyRefused(e)) {
                return backOff(shipped, e);
            }
            // Shipping may have the shipment: sending it again could ship twice. Keep it SHIPPED, unconfirmed.
            LOG.error("UNCONFIRMED SHIPMENT: order " + orderId + " may or may not have reached shipping; it stays "
                    + "Shipped and will not be sent again. Check it by hand.", e);
            markUnconfirmed(orderId);
            shipped.setShipmentConfirmed(false);
            return shipped;
        }
        try {
            mongo.updateFirst(new Query(Criteria.where("id").is(orderId)),
                    new Update().set("shipment", shipment).set("shipmentConfirmed", true), CustomerOrder.class);
        } catch (RuntimeException e) {
            // Shipping has it; only our record failed. Never undo: it must not be sent (or cancelled) again.
            LOG.error("Order " + orderId + " was handed to shipping (" + shipment + ") but that could not be "
                    + "recorded; it stays Shipped", e);
            shipped.setShipment(shipment);
            shipped.setShipmentConfirmed(false);
            return shipped;
        }
        shipped.setShipment(shipment);
        shipped.setShipmentConfirmed(true);
        LOG.info("Dispatched order " + orderId + " to shipping: " + shipment);
        return shipped;
    }

    /** True only when shipping certainly did not take the shipment: it refused the connection or answered an error. */
    static boolean definitelyRefused(Throwable e) {
        Throwable cause = e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e;
        if (cause instanceof HttpStatusCodeException) {
            return true; // it answered, with an error
        }
        for (Throwable t = cause; t != null; t = t.getCause()) {
            if (t instanceof ConnectException || t instanceof UnknownHostException
                    || t instanceof NoRouteToHostException) {
                return true; // the request never reached it
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return false;
    }

    /** Undoes our claim (only while still SHIPPED without a shipment) and schedules the next attempt. */
    private CustomerOrder backOff(CustomerOrder claimed, Exception e) {
        int attempts = (claimed.getDispatchAttempts() == null ? 0 : claimed.getDispatchAttempts()) + 1;
        long delay = retryDelaySeconds(attempts);
        Date next = Date.from(clock.instant().plusSeconds(delay));
        mongo.updateFirst(new Query(Criteria.where("id").is(claimed.getId()).and("status").is(OrderStatus.SHIPPED)
                        .and("shipment").is(null)),
                new Update().set("status", OrderStatus.PLACED).set("dispatchAttempts", attempts)
                        .set("nextDispatchAt", next),
                CustomerOrder.class);
        LOG.warn("Shipping refused order " + claimed.getId() + " (attempt " + attempts + "); it stays Placed and "
                + "will be retried after " + next, e);
        throw new ShippingUnavailableException("The order could not be handed to shipping right now.", e);
    }

    /** 60s, 120s, 240s, ... capped at 30 minutes. */
    static long retryDelaySeconds(int attempts) {
        int doublings = Math.max(0, Math.min(attempts - 1, 20));
        return Math.min(MAX_RETRY_SECONDS, FIRST_RETRY_SECONDS << doublings);
    }

    private void markUnconfirmed(String orderId) {
        try {
            mongo.updateFirst(new Query(Criteria.where("id").is(orderId)), new Update().set("shipmentConfirmed", false),
                    CustomerOrder.class);
        } catch (RuntimeException e) {
            LOG.error("Could not record that order " + orderId + "'s shipment is unconfirmed", e);
        }
    }

    private static OrderStatusConflictException conflict(String status, String action) {
        if (OrderStatus.CANCELLED.equals(status)) {
            return new OrderStatusConflictException("This order has already been cancelled.");
        }
        if (OrderStatus.isShipped(status)) {
            return new OrderStatusConflictException("This order has already shipped and can't be " + action + ".");
        }
        return new OrderStatusConflictException("This order can't be " + action + " right now.");
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
