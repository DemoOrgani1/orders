package works.weave.socks.orders.entities;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Calendar;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Map;

// curl -XPOST -H 'Content-type: application/json' http://localhost:8082/orders -d '{"customer":
// "http://localhost:8080/customer/1", "address": "http://localhost:8080/address/1", "card":
// "http://localhost:8080/card/1", "items": "http://localhost:8081/carts/1/items"}'

// curl http://localhost:8082/orders/search/customerId\?custId\=1

@JsonIgnoreProperties(ignoreUnknown = true)
@Document
public class CustomerOrder {

    @Id
    private String id;

    private String customerId;

    private Customer customer;

    private Address address;

    private Card card;

    private Collection<Item> items;

    private Shipment shipment;

    private Date date = Calendar.getInstance().getTime();

    private float total;

    /** Item subtotal before discount and shipping. 0 on orders placed before coupons existed. */
    private float subtotal;

    private float shipping;

    /** Amount taken off the item subtotal by the coupon; 0 when no coupon was used. */
    private float discount;

    /** Upper-case coupon code used on this order, or null. */
    private String couponCode;

    /** Whether the customer was a Premium member when the order was placed. False on older orders. */
    private boolean premium;

    /** Premium 10% off the subtotal; 0 for non-members and older orders. */
    private float memberDiscount;

    /** Shipping waived by Premium (4.99 for members); 0 otherwise. */
    private float shippingDiscount;

    /**
     * PENDING, CONFIRMED, SHIPPED, DELIVERED or CANCELLED (see OrderStatus). Orders saved before statuses existed
     * (null) and before this lifecycle (PLACED) are migrated at startup by OrderStatusMigration.
     */
    private String status;

    /** When checkout finished and the order was paid and saved; null while PENDING or if checkout failed. */
    private Date confirmedAt;

    /** When the order was handed to shipping; null before dispatch and on orders shipped before this existed. */
    private Date shippedAt;

    /** When the order was marked delivered (by staff or the DeliveryScheduler); null otherwise. */
    private Date deliveredAt;

    /** When the order was cancelled (by the shopper, or because checkout failed); null otherwise. */
    private Date cancelledAt;

    /** Why the order was cancelled, shown to the shopper (e.g. "Payment declined"); null otherwise. */
    private String cancelReason;

    /** For cancelled orders: whether the stock was put back in the catalogue. Null otherwise. */
    private Boolean stockRestored;

    /**
     * The catalogue reservation holding this order's stock; cancelling releases it by this id, so stock can't be
     * restored twice. Null on orders placed before reservation ids (those release by items).
     */
    @Indexed(sparse = true)
    private String reservationId;

    /** While a StockReconciler instance is retrying a failed stock restore, until when it holds the claim. */
    private Date restoreClaimedUntil;

    /**
     * Whether shipping confirmed it took the shipment: true once recorded; false when dispatch timed out (shipping
     * may or may not have it) or recording failed, which staff check by hand. Null until dispatched.
     */
    private Boolean shipmentConfirmed;

    /** How many dispatch attempts shipping refused; null if none. */
    private Integer dispatchAttempts;

    /** After a refused dispatch, the earliest time to try again (exponential backoff); null otherwise. */
    private Date nextDispatchAt;

    /**
     * USD, EUR, GBP or INR: every amount on the order (item prices, totals, discounts, refund) is in it. Null on
     * orders placed before currencies existed, which are USD.
     */
    private String currency;

    /** Units of the currency per US dollar when the order was placed (null = 1). */
    private Float exchangeRate;

    /** For cancelled orders: what is paid back, the items only (amount charged minus shipping charged). */
    private Float refundAmount;

    /** For cancelled orders: NOT_REQUIRED, PENDING or REFUNDED (see RefundStatus); null otherwise. */
    private String refundStatus;

    /** When payment confirmed the refund. */
    private Date refundedAt;

    /** How many refund attempts failed; null if none. */
    private Integer refundAttempts;

    /** After a failed refund attempt, the earliest time to try again; null otherwise. */
    private Date nextRefundAt;

    /** While an orders instance is paying the refund, until when it holds the claim. Internal. */
    @JsonIgnore
    private Date refundClaimedUntil;

    /** Loyalty points spent on this order; 0 on older orders. */
    private long pointsRedeemed;

    /** Taken off the items by those points, in the order's currency. */
    private float pointsDiscount;

    /** Loyalty points this order earns (awarded once placed; taken back if cancelled). */
    private long pointsEarned;

    /** True once the EARN entry is recorded. Null/false: the LoyaltyReconciler will award it. */
    private Boolean pointsAwarded;

    /** Cancelled orders: true once the earned points have been taken back. */
    private Boolean pointsClawedBack;

    /** Cancelled orders: true once the points spent on it have been given back. */
    private Boolean pointsReturned;

    /**
     * Delivered orders: how many of each sock (by itemId) are being or have been returned. Claimed atomically when a
     * return is requested, so returns never add up to more than was bought. Null when nothing was returned.
     */
    private Map<String, Integer> returnedQuantities;

    /** How many returns this order has had; the n in each return's id "&lt;orderId&gt;-R&lt;n&gt;". Null when none. */
    private Integer returnSeq;

    public CustomerOrder() {
    }

    public CustomerOrder(String id, String customerId, Customer customer, Address address, Card card,
                         Collection<Item> items, Shipment shipment, Date date, float total) {
        this.id = id;
        this.customerId = customerId;
        this.customer = customer;
        this.address = address;
        this.card = card;
        this.items = items;
        this.shipment = shipment;
        this.date = date;
        this.total = total;
    }

    @Override
    public String toString() {
        return "CustomerOrder{" +
                "id='" + id + '\'' +
                ", customerId='" + customerId + '\'' +
                ", customer=" + customer +
                ", address=" + address +
                ", card=" + card +
                ", items=" + items +
                ", date=" + date +
                ", subtotal=" + subtotal +
                ", shipping=" + shipping +
                ", discount=" + discount +
                ", couponCode='" + couponCode + '\'' +
                ", premium=" + premium +
                ", memberDiscount=" + memberDiscount +
                ", shippingDiscount=" + shippingDiscount +
                ", status='" + status + '\'' +
                ", confirmedAt=" + confirmedAt +
                ", shippedAt=" + shippedAt +
                ", deliveredAt=" + deliveredAt +
                ", cancelledAt=" + cancelledAt +
                ", cancelReason='" + cancelReason + '\'' +
                ", stockRestored=" + stockRestored +
                ", reservationId='" + reservationId + '\'' +
                ", shipmentConfirmed=" + shipmentConfirmed +
                ", currency='" + currency + '\'' +
                ", exchangeRate=" + exchangeRate +
                ", refundAmount=" + refundAmount +
                ", refundStatus='" + refundStatus + '\'' +
                ", dispatchAttempts=" + dispatchAttempts +
                ", pointsRedeemed=" + pointsRedeemed +
                ", pointsDiscount=" + pointsDiscount +
                ", pointsEarned=" + pointsEarned +
                ", pointsAwarded=" + pointsAwarded +
                ", total=" + total +
                '}';
    }

// Crappy getter setters for Jackson

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getCustomerId() {
        return this.customerId;
    }

    public void setCustomerId(String customerId) {
        this.customerId = customerId;
    }

    public Customer getCustomer() {
        return customer;
    }

    public void setCustomer(Customer customer) {
        this.customer = customer;
    }

    public Address getAddress() {
        return address;
    }

    public void setAddress(Address address) {
        this.address = address;
    }

    public Card getCard() {
        return card;
    }

    public void setCard(Card card) {
        this.card = card;
    }

    public Collection<Item> getItems() {
        return items;
    }

    public void setItems(Collection<Item> items) {
        this.items = items;
    }

    public void setItems(List<Item> items) {
        this.items = items;
    }

    public Date getDate() {
        return date;
    }

    public void setDate(Date date) {
        this.date = date;
    }

    public Shipment getShipment() {
        return shipment;
    }

    public void setShipment(Shipment shipment) {
        this.shipment = shipment;
    }

    public float getTotal() {
        return total;
    }

    public void setTotal(float total) {
        this.total = total;
    }

    public float getSubtotal() {
        return subtotal;
    }

    public void setSubtotal(float subtotal) {
        this.subtotal = subtotal;
    }

    public float getShipping() {
        return shipping;
    }

    public void setShipping(float shipping) {
        this.shipping = shipping;
    }

    public float getDiscount() {
        return discount;
    }

    public void setDiscount(float discount) {
        this.discount = discount;
    }

    public String getCouponCode() {
        return couponCode;
    }

    public void setCouponCode(String couponCode) {
        this.couponCode = couponCode;
    }

    public boolean isPremium() {
        return premium;
    }

    public void setPremium(boolean premium) {
        this.premium = premium;
    }

    public float getMemberDiscount() {
        return memberDiscount;
    }

    public void setMemberDiscount(float memberDiscount) {
        this.memberDiscount = memberDiscount;
    }

    public float getShippingDiscount() {
        return shippingDiscount;
    }

    public void setShippingDiscount(float shippingDiscount) {
        this.shippingDiscount = shippingDiscount;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Date getCancelledAt() {
        return cancelledAt;
    }

    public void setCancelledAt(Date cancelledAt) {
        this.cancelledAt = cancelledAt;
    }

    public Date getConfirmedAt() {
        return confirmedAt;
    }

    public void setConfirmedAt(Date confirmedAt) {
        this.confirmedAt = confirmedAt;
    }

    public Date getShippedAt() {
        return shippedAt;
    }

    public void setShippedAt(Date shippedAt) {
        this.shippedAt = shippedAt;
    }

    public Date getDeliveredAt() {
        return deliveredAt;
    }

    public void setDeliveredAt(Date deliveredAt) {
        this.deliveredAt = deliveredAt;
    }

    public String getCancelReason() {
        return cancelReason;
    }

    public void setCancelReason(String cancelReason) {
        this.cancelReason = cancelReason;
    }

    public Boolean getStockRestored() {
        return stockRestored;
    }

    public void setStockRestored(Boolean stockRestored) {
        this.stockRestored = stockRestored;
    }

    public String getReservationId() {
        return reservationId;
    }

    public void setReservationId(String reservationId) {
        this.reservationId = reservationId;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public Float getExchangeRate() {
        return exchangeRate;
    }

    public void setExchangeRate(Float exchangeRate) {
        this.exchangeRate = exchangeRate;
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

    public Date getRestoreClaimedUntil() {
        return restoreClaimedUntil;
    }

    public void setRestoreClaimedUntil(Date restoreClaimedUntil) {
        this.restoreClaimedUntil = restoreClaimedUntil;
    }

    public long getPointsRedeemed() {
        return pointsRedeemed;
    }

    public void setPointsRedeemed(long pointsRedeemed) {
        this.pointsRedeemed = pointsRedeemed;
    }

    public float getPointsDiscount() {
        return pointsDiscount;
    }

    public void setPointsDiscount(float pointsDiscount) {
        this.pointsDiscount = pointsDiscount;
    }

    public long getPointsEarned() {
        return pointsEarned;
    }

    public void setPointsEarned(long pointsEarned) {
        this.pointsEarned = pointsEarned;
    }

    public Boolean getPointsAwarded() {
        return pointsAwarded;
    }

    public void setPointsAwarded(Boolean pointsAwarded) {
        this.pointsAwarded = pointsAwarded;
    }

    public Boolean getPointsClawedBack() {
        return pointsClawedBack;
    }

    public void setPointsClawedBack(Boolean pointsClawedBack) {
        this.pointsClawedBack = pointsClawedBack;
    }

    public Boolean getPointsReturned() {
        return pointsReturned;
    }

    public void setPointsReturned(Boolean pointsReturned) {
        this.pointsReturned = pointsReturned;
    }

    public Map<String, Integer> getReturnedQuantities() {
        return returnedQuantities;
    }

    public void setReturnedQuantities(Map<String, Integer> returnedQuantities) {
        this.returnedQuantities = returnedQuantities;
    }

    public Integer getReturnSeq() {
        return returnSeq;
    }

    public void setReturnSeq(Integer returnSeq) {
        this.returnSeq = returnSeq;
    }
}
