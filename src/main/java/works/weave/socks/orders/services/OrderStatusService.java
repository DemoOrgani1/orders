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
import works.weave.socks.orders.repositories.CustomerOrderRepository;
import works.weave.socks.orders.values.OrderStatus;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;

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

        boolean restored = cancelled.getItems() != null
                && stockService.release(new ArrayList<>(cancelled.getItems()));
        if (!restored) {
            LOG.error("Order " + orderId + " cancelled but its stock was NOT restored; restore it by hand");
        }
        mongo.updateFirst(new Query(Criteria.where("id").is(orderId)), new Update().set("stockRestored", restored),
                CustomerOrder.class);
        cancelled.setStockRestored(restored);
        return cancelled;
    }

    /**
     * Dispatches a PLACED order: claims it atomically (PLACED -> SHIPPED, so it can no longer be cancelled and no
     * other dispatcher can take it), then hands the shipment to shipping. Used by the DispatchScheduler once the
     * cancellation window has passed, and by staff through the internal endpoint.
     *
     * @throws ShippingUnavailableException shipping could not be reached; the order is put back to PLACED and will
     *                                      be dispatched again later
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
        try {
            Shipment shipment = asyncGetService.postResource(config.getShippingUri(),
                    new Shipment(shipped.getCustomerId()), new ParameterizedTypeReference<Shipment>() {
                    }).get(timeoutSeconds, TimeUnit.SECONDS);
            mongo.updateFirst(new Query(Criteria.where("id").is(orderId)), new Update().set("shipment", shipment),
                    CustomerOrder.class);
            shipped.setShipment(shipment);
            LOG.info("Dispatched order " + orderId + " to shipping: " + shipment);
            return shipped;
        } catch (Exception e) {
            // Undo the claim so the order is dispatched again later (and stays cancellable meanwhile). Only undo
            // our own claim: still SHIPPED and still without a shipment.
            mongo.updateFirst(new Query(Criteria.where("id").is(orderId).and("status").is(OrderStatus.SHIPPED)
                            .and("shipment").is(null)),
                    new Update().set("status", OrderStatus.PLACED), CustomerOrder.class);
            LOG.warn("Could not hand order " + orderId + " to shipping; it stays Placed and will be retried", e);
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new ShippingUnavailableException("The order could not be handed to shipping right now.", e);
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
