package works.weave.socks.orders.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;
import works.weave.socks.orders.entities.CustomerOrder;

/**
 * Loyalty points for an order: awarding what a placed order earned, and for a cancelled order taking those back and
 * giving back what was spent on it. Each step is a ledger entry that can exist only once per order (see
 * {@link LoyaltyService}), so these can be called again by the LoyaltyReconciler, or by two instances at once,
 * without moving points twice. The flags set on the order only tell the reconciler what is still to do.
 */
@Service
public class OrderLoyalty {
    private final Logger LOG = LoggerFactory.getLogger(getClass());

    private final LoyaltyService loyalty;
    private final MongoOperations mongo;

    @Autowired
    public OrderLoyalty(LoyaltyService loyalty, MongoOperations mongo) {
        this.loyalty = loyalty;
        this.mongo = mongo;
    }

    /** Awards the points a placed order earned. Throws if that could not be recorded (the reconciler retries). */
    public void award(CustomerOrder order) {
        if (order.getPointsEarned() > 0) {
            loyalty.earn(order.getCustomerId(), order.getId(), order.getPointsEarned());
        }
        setFlag(order.getId(), "pointsAwarded");
        order.setPointsAwarded(true);
    }

    /** {@link #award}, logging instead of throwing: checkout must not fail after the shopper has paid. */
    public void awardQuietly(CustomerOrder order) {
        try {
            award(order);
        } catch (RuntimeException e) {
            LOG.error("Order " + order.getId() + " placed but its " + order.getPointsEarned() + " loyalty points "
                    + "could not be awarded yet; the loyalty reconciler will retry", e);
        }
    }

    /**
     * For a cancelled order: takes back the points it earned (the balance may go below 0) and gives back the points
     * spent on it. Each part is attempted on its own; failures are logged and retried by the reconciler, and never
     * undo the cancellation.
     */
    public void reverseQuietly(CustomerOrder cancelled) {
        try {
            if (cancelled.getPointsEarned() > 0) {
                loyalty.clawBack(cancelled.getCustomerId(), cancelled.getId(), cancelled.getPointsEarned());
            }
            setFlag(cancelled.getId(), "pointsClawedBack");
            cancelled.setPointsClawedBack(true);
        } catch (RuntimeException e) {
            LOG.error("Order " + cancelled.getId() + " cancelled but its earned loyalty points could not be taken "
                    + "back yet; the loyalty reconciler will retry", e);
        }
        try {
            if (cancelled.getPointsRedeemed() > 0) {
                loyalty.returnRedeemed(cancelled.getCustomerId(), cancelled.getId());
            }
            setFlag(cancelled.getId(), "pointsReturned");
            cancelled.setPointsReturned(true);
        } catch (RuntimeException e) {
            LOG.error("Order " + cancelled.getId() + " cancelled but the loyalty points spent on it could not be "
                    + "given back yet; the loyalty reconciler will retry", e);
        }
    }

    private void setFlag(String orderId, String flag) {
        mongo.updateFirst(new Query(Criteria.where("id").is(orderId)), new Update().set(flag, true),
                CustomerOrder.class);
    }
}
