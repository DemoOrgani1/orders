package works.weave.socks.orders.resources;

import java.util.Date;

/**
 * Response of /memberships/{customerId}: Premium status and what the customer has saved on past orders.
 */
public class MembershipStatus {
    public String customerId;
    public boolean premium;
    /** Start of the current (or most recent) membership; null if never joined. */
    public Date joinedAt;
    /** When last cancelled; null if active or never joined. */
    public Date cancelledAt;
    /** Premium savings on orders placed as a member: 10% discounts plus free shipping. */
    public float premiumSavings;
    /** All savings on this customer's orders: Premium plus coupons. */
    public float totalSavings;
    /** Number of orders placed as a Premium member. */
    public int memberOrders;
    /** Currency of the savings amounts (orders in other currencies are converted via their recorded rate). */
    public String currency;
}
