package works.weave.socks.orders.entities;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/**
 * Premium membership of one customer: 10% off every purchase and free shipping while active.
 * One document per customer (unique index on customerId, ensured at startup by CouponSeeder).
 * Free to join, lasts until the customer cancels.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@Document
public class Membership {

    @Id
    private String id;

    private String customerId;

    private boolean active;

    /** Start of the current (or most recent) membership period. */
    private Date joinedAt;

    /** When the customer last cancelled; null while active. */
    private Date cancelledAt;

    public Membership() {
    }

    public Membership(String customerId) {
        this.customerId = customerId;
    }

    @Override
    public String toString() {
        return "Membership{" +
                "id='" + id + '\'' +
                ", customerId='" + customerId + '\'' +
                ", active=" + active +
                ", joinedAt=" + joinedAt +
                ", cancelledAt=" + cancelledAt +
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

    public boolean isActive() {
        return active;
    }

    public void setActive(boolean active) {
        this.active = active;
    }

    public Date getJoinedAt() {
        return joinedAt;
    }

    public void setJoinedAt(Date joinedAt) {
        this.joinedAt = joinedAt;
    }

    public Date getCancelledAt() {
        return cancelledAt;
    }

    public void setCancelledAt(Date cancelledAt) {
        this.cancelledAt = cancelledAt;
    }
}
