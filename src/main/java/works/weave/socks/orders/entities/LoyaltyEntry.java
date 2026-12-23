package works.weave.socks.orders.entities;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import works.weave.socks.orders.values.LoyaltyEntryType;

import java.util.Date;

/**
 * One movement of a customer's loyalty points, tied to an order. The id is "orderId:TYPE" (see
 * {@link LoyaltyEntryType}), so a second EARN (or REDEEM, CLAWBACK, RETURN) for the same order can never be stored.
 * Recording an entry and applying it to the balance are separate steps; {@link LoyaltyAccount} remembers which
 * entries it has applied, so applying is at most once however often it is retried.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@Document
public class LoyaltyEntry {

    @Id
    private String id;

    @Indexed
    private String customerId;

    private String orderId;

    /** EARN, REDEEM, CLAWBACK or RETURN. */
    private String type;

    /** Signed change to the balance: positive for EARN and RETURN, negative for REDEEM and CLAWBACK. */
    private long points;

    private Date createdAt;

    /** True once the balance has been changed by this entry. */
    private boolean applied;

    /** A REDEEM the balance could not cover: never applied, and checkout was refused. */
    private boolean rejected;

    /** REDEEM only: the order was saved, or the points were given back. Until then the reconciler watches it. */
    private boolean settled;

    public LoyaltyEntry() {
    }

    public LoyaltyEntry(String customerId, String orderId, String type, long points, Date createdAt) {
        this.id = LoyaltyEntryType.entryId(orderId, type);
        this.customerId = customerId;
        this.orderId = orderId;
        this.type = type;
        this.points = points;
        this.createdAt = createdAt;
    }

    @Override
    public String toString() {
        return "LoyaltyEntry{" +
                "id='" + id + '\'' +
                ", customerId='" + customerId + '\'' +
                ", type='" + type + '\'' +
                ", points=" + points +
                ", createdAt=" + createdAt +
                ", applied=" + applied +
                ", rejected=" + rejected +
                '}';
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getCustomerId() {
        return customerId;
    }

    public void setCustomerId(String customerId) {
        this.customerId = customerId;
    }

    public String getOrderId() {
        return orderId;
    }

    public void setOrderId(String orderId) {
        this.orderId = orderId;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public long getPoints() {
        return points;
    }

    public void setPoints(long points) {
        this.points = points;
    }

    public Date getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Date createdAt) {
        this.createdAt = createdAt;
    }

    public boolean isApplied() {
        return applied;
    }

    public void setApplied(boolean applied) {
        this.applied = applied;
    }

    public boolean isRejected() {
        return rejected;
    }

    public void setRejected(boolean rejected) {
        this.rejected = rejected;
    }

    public boolean isSettled() {
        return settled;
    }

    public void setSettled(boolean settled) {
        this.settled = settled;
    }
}
