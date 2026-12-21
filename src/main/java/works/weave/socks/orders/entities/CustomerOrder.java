package works.weave.socks.orders.entities;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Calendar;
import java.util.Collection;
import java.util.Date;
import java.util.List;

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

    /** PLACED, SHIPPED or CANCELLED (see OrderStatus); null on orders saved before statuses existed. */
    private String status;

    /** When the shopper cancelled; null otherwise. */
    private Date cancelledAt;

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
                ", cancelledAt=" + cancelledAt +
                ", stockRestored=" + stockRestored +
                ", reservationId='" + reservationId + '\'' +
                ", shipmentConfirmed=" + shipmentConfirmed +
                ", dispatchAttempts=" + dispatchAttempts +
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
}
