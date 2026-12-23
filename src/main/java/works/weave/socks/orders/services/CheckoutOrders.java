package works.weave.socks.orders.services;

import com.mongodb.BasicDBObject;
import com.mongodb.DBObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;
import works.weave.socks.orders.controllers.OrdersController;
import works.weave.socks.orders.entities.CustomerOrder;
import works.weave.socks.orders.values.OrderStatus;
import works.weave.socks.orders.values.RefundStatus;

import java.time.Clock;
import java.util.Date;

/**
 * The order record while checkout runs: saved PENDING before stock is reserved and payment taken, then moved
 * atomically to CONFIRMED (paid and saved) or CANCELLED with a reason the shopper sees. Both moves only match a
 * PENDING order, so checkout and the PendingOrderSweeper can never both win.
 * <p>
 * A PENDING order deliberately carries no reservationId, pointsRedeemed or pointsAwarded: until it is confirmed the
 * stock and loyalty reconcilers treat it exactly like checkout that never saved an order.
 */
@Service
public class CheckoutOrders {
    static final String PAYMENT_DECLINED = "Payment declined";
    static final String NOT_ENOUGH_POINTS = "Not enough loyalty points";
    static final String SERVICE_UNAVAILABLE = "A service was unavailable";
    public static final String CHECKOUT_INTERRUPTED = "Checkout interrupted";

    private final Logger LOG = LoggerFactory.getLogger(getClass());

    private final MongoOperations mongo;
    private final Clock clock;

    @Autowired
    public CheckoutOrders(MongoOperations mongo) {
        this(mongo, Clock.systemUTC());
    }

    public CheckoutOrders(MongoOperations mongo, Clock clock) {
        this.mongo = mongo;
        this.clock = clock;
    }

    /** Saves the order as PENDING (an insert: an id that already exists fails rather than overwrites). */
    public CustomerOrder pending(CustomerOrder order) {
        order.setStatus(OrderStatus.PENDING);
        mongo.insert(order);
        return order;
    }

    /**
     * Writes the paid order over its PENDING record and makes it CONFIRMED, in one atomic update. The date the order
     * was placed (the PENDING record's) is kept.
     *
     * @throws IllegalStateException the order is no longer PENDING (the sweeper cancelled it as interrupted)
     */
    public CustomerOrder confirm(CustomerOrder order) {
        order.setStatus(OrderStatus.CONFIRMED);
        order.setConfirmedAt(Date.from(clock.instant()));
        CustomerOrder confirmed = mongo.findAndModify(pendingOrder(order.getId()), setAllFieldsOf(order),
                FindAndModifyOptions.options().returnNew(true), CustomerOrder.class);
        if (confirmed == null) {
            LOG.error("Order " + order.getId() + " was paid but is no longer Pending (cancelled as interrupted?); "
                    + "it was not confirmed. Check its payment by hand.");
            throw new IllegalStateException("Unable to create order: checkout took too long.");
        }
        return confirmed;
    }

    /**
     * Checkout failed: the PENDING order becomes CANCELLED with the reason. Nothing was charged, so no refund is
     * needed. Best-effort: if this can't be recorded the PendingOrderSweeper cancels the order later.
     */
    public void fail(String orderId, String reason) {
        try {
            mongo.updateFirst(pendingOrder(orderId), failed(reason), CustomerOrder.class);
        } catch (RuntimeException e) {
            LOG.warn("Could not record that checkout of order " + orderId + " failed (" + reason + "); the pending "
                    + "order sweeper will cancel it", e);
        }
    }

    /** Cancels one order left PENDING by a crashed checkout. True if this call cancelled it. */
    public boolean interrupt(String orderId) {
        return mongo.updateFirst(pendingOrder(orderId), failed(CHECKOUT_INTERRUPTED), CustomerOrder.class).getN() > 0;
    }

    /** What the shopper is told about a failed checkout. Only messages written for shoppers are passed on. */
    public static String reasonFor(Throwable e) {
        if (e instanceof OrdersController.PaymentDeclinedException) {
            return PAYMENT_DECLINED;
        }
        if ((e instanceof OutOfStockException || e instanceof InvalidCouponException
                || e instanceof InvalidBasketException) && e.getMessage() != null) {
            return e.getMessage();
        }
        if (e instanceof InsufficientPointsException) {
            return NOT_ENOUGH_POINTS;
        }
        return SERVICE_UNAVAILABLE;
    }

    /**
     * A $set of every field the order has, except its id and the date it was placed. (Update.fromDBObject is not used:
     * in this Spring Data version it builds a replacement document, which would drop the fields it leaves out.)
     */
    private Update setAllFieldsOf(CustomerOrder order) {
        DBObject fields = new BasicDBObject();
        mongo.getConverter().write(order, fields);
        Update update = new Update();
        for (String key : fields.keySet()) {
            if (!"_id".equals(key) && !"date".equals(key)) {
                update.set(key, fields.get(key));
            }
        }
        return update;
    }

    private Update failed(String reason) {
        return new Update().set("status", OrderStatus.CANCELLED)
                .set("cancelledAt", Date.from(clock.instant()))
                .set("cancelReason", reason)
                .set("refundStatus", RefundStatus.NOT_REQUIRED);
    }

    private static Query pendingOrder(String orderId) {
        return new Query(Criteria.where("id").is(orderId).and("status").is(OrderStatus.PENDING));
    }
}
