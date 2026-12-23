package works.weave.socks.orders.entities;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;
import java.util.List;

/**
 * A return of some socks from a delivered order, for a refund or a replacement (see ReturnStatus). Its id is
 * "&lt;orderId&gt;-R&lt;n&gt;"; that id is also the refund id sent to payment, the restock id sent to the catalogue and
 * the loyalty clawback reference, so each of those happens at most once per return.
 * <p>
 * Kept in its own collection with no repository, so Spring Data REST does not expose it: it is only reached through
 * the endpoints in OrdersController, which check the customer.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@Document
public class OrderReturn {
    @Id
    private String id;

    @Indexed
    private String orderId;

    private String customerId;

    /** REFUND or REPLACEMENT. */
    private String type;

    /** The shopper's reason, as typed (trimmed, at most 500 characters); may be null. */
    private String reason;

    private List<ReturnLine> lines;

    /** REQUESTED, RECEIVED, REFUNDED or REPLACEMENT_SHIPPED. */
    private String status;

    private Date requestedAt;
    private Date receivedAt;
    /** When it was refunded or the replacement was handed to shipping. */
    private Date completedAt;

    /** When it was cancelled by the shopper or expired; null otherwise. */
    private Date cancelledAt;

    /**
     * Cancelled/expired returns: true once its quantities were given back to the order (so they can be returned
     * again). Null for returns that didn't end that way.
     */
    private Boolean claimReleased;

    /** The order's currency (null = USD); the refund is paid in it. */
    private String currency;

    /** Refunds: what is paid back; set when received. */
    private Float refundAmount;
    /** Refunds: NOT_REQUIRED, PENDING or REFUNDED (see RefundStatus); null until received. */
    private String refundStatus;
    private Date refundedAt;
    private Integer refundAttempts;
    private Date nextRefundAt;
    @JsonIgnore
    private Date refundClaimedUntil;

    /** Whether the non-damaged socks were put back into stock; null until received. */
    private Boolean stockRestored;

    /** Replacements: the catalogue reservation holding the replacement socks. */
    @Indexed(sparse = true)
    private String replacementReservationId;
    /** Replacements: the shipment shipping took. */
    private Shipment shipment;
    /** Replacements: true once shipping took it; false when unknown (checked by hand). Null until dispatched. */
    private Boolean shipmentConfirmed;
    private Integer dispatchAttempts;
    private Date nextDispatchAt;
    @JsonIgnore
    private Date dispatchClaimedUntil;

    /**
     * Refunds: the loyalty points spent on the order that are given back for the returned share; set with the
     * refund amount. Null until then (and on replacements).
     */
    private Long pointsGivenBack;

    /**
     * Refunds: true once the points earned on the returned share were taken back and the points spent on it
     * (pointsGivenBack) were given back.
     */
    private Boolean pointsClawedBack;

    public OrderReturn() {
    }

    @Override
    public String toString() {
        return "OrderReturn{id='" + id + "', orderId='" + orderId + "', type='" + type + "', status='" + status
                + "', lines=" + lines + ", refundAmount=" + refundAmount + ", refundStatus='" + refundStatus
                + "', stockRestored=" + stockRestored + ", replacementReservationId='" + replacementReservationId
                + "', shipmentConfirmed=" + shipmentConfirmed + '}';
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getOrderId() {
        return orderId;
    }

    public void setOrderId(String orderId) {
        this.orderId = orderId;
    }

    public String getCustomerId() {
        return customerId;
    }

    public void setCustomerId(String customerId) {
        this.customerId = customerId;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public List<ReturnLine> getLines() {
        return lines;
    }

    public void setLines(List<ReturnLine> lines) {
        this.lines = lines;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Date getRequestedAt() {
        return requestedAt;
    }

    public void setRequestedAt(Date requestedAt) {
        this.requestedAt = requestedAt;
    }

    public Date getReceivedAt() {
        return receivedAt;
    }

    public void setReceivedAt(Date receivedAt) {
        this.receivedAt = receivedAt;
    }

    public Date getCompletedAt() {
        return completedAt;
    }

    public void setCompletedAt(Date completedAt) {
        this.completedAt = completedAt;
    }

    public Date getCancelledAt() {
        return cancelledAt;
    }

    public void setCancelledAt(Date cancelledAt) {
        this.cancelledAt = cancelledAt;
    }

    public Boolean getClaimReleased() {
        return claimReleased;
    }

    public void setClaimReleased(Boolean claimReleased) {
        this.claimReleased = claimReleased;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public Float getRefundAmount() {
        return refundAmount;
    }

    public void setRefundAmount(Float refundAmount) {
        this.refundAmount = refundAmount;
    }

    public String getRefundStatus() {
        return refundStatus;
    }

    public void setRefundStatus(String refundStatus) {
        this.refundStatus = refundStatus;
    }

    public Date getRefundedAt() {
        return refundedAt;
    }

    public void setRefundedAt(Date refundedAt) {
        this.refundedAt = refundedAt;
    }

    public Integer getRefundAttempts() {
        return refundAttempts;
    }

    public void setRefundAttempts(Integer refundAttempts) {
        this.refundAttempts = refundAttempts;
    }

    public Date getNextRefundAt() {
        return nextRefundAt;
    }

    public void setNextRefundAt(Date nextRefundAt) {
        this.nextRefundAt = nextRefundAt;
    }

    @JsonIgnore
    public Date getRefundClaimedUntil() {
        return refundClaimedUntil;
    }

    @JsonIgnore
    public void setRefundClaimedUntil(Date refundClaimedUntil) {
        this.refundClaimedUntil = refundClaimedUntil;
    }

    public Boolean getStockRestored() {
        return stockRestored;
    }

    public void setStockRestored(Boolean stockRestored) {
        this.stockRestored = stockRestored;
    }

    public String getReplacementReservationId() {
        return replacementReservationId;
    }

    public void setReplacementReservationId(String replacementReservationId) {
        this.replacementReservationId = replacementReservationId;
    }

    public Shipment getShipment() {
        return shipment;
    }

    public void setShipment(Shipment shipment) {
        this.shipment = shipment;
    }

    public Boolean getShipmentConfirmed() {
        return shipmentConfirmed;
    }

    public void setShipmentConfirmed(Boolean shipmentConfirmed) {
        this.shipmentConfirmed = shipmentConfirmed;
    }

    public Integer getDispatchAttempts() {
        return dispatchAttempts;
    }

    public void setDispatchAttempts(Integer dispatchAttempts) {
        this.dispatchAttempts = dispatchAttempts;
    }

    public Date getNextDispatchAt() {
        return nextDispatchAt;
    }

    public void setNextDispatchAt(Date nextDispatchAt) {
        this.nextDispatchAt = nextDispatchAt;
    }

    @JsonIgnore
    public Date getDispatchClaimedUntil() {
        return dispatchClaimedUntil;
    }

    @JsonIgnore
    public void setDispatchClaimedUntil(Date dispatchClaimedUntil) {
        this.dispatchClaimedUntil = dispatchClaimedUntil;
    }

    public Long getPointsGivenBack() {
        return pointsGivenBack;
    }

    public void setPointsGivenBack(Long pointsGivenBack) {
        this.pointsGivenBack = pointsGivenBack;
    }

    public Boolean getPointsClawedBack() {
        return pointsClawedBack;
    }

    public void setPointsClawedBack(Boolean pointsClawedBack) {
        this.pointsClawedBack = pointsClawedBack;
    }
}
