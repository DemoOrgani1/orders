package works.weave.socks.orders.values;

/**
 * Full price breakdown of an order or basket. All amounts are rounded to cents.
 *
 * total   = subtotal - memberDiscount - discount - pointsDiscount + shipping
 * savings = memberDiscount + discount + shippingDiscount   (points are shown separately)
 */
public class Pricing {
    private long pointsBalance;
    private long pointsRedeemed;
    private float pointsDiscount;
    private long pointsEarned;

    private final float subtotal;
    private final boolean premium;
    private final float memberDiscount;
    private final String couponCode;
    private final DiscountType couponType;
    private final float couponValue;
    private final float discount;
    private final float shipping;
    private final float shippingDiscount;
    private float total;
    private final float savings;
    private final String currency;
    private final float exchangeRate;

    public Pricing(float subtotal, boolean premium, float memberDiscount, CouponQuote coupon, float discount,
                   float shipping, float shippingDiscount, float total, float savings) {
        this(subtotal, premium, memberDiscount, coupon, discount, shipping, shippingDiscount, total, savings,
                "USD", 1F);
    }

    public Pricing(float subtotal, boolean premium, float memberDiscount, CouponQuote coupon, float discount,
                   float shipping, float shippingDiscount, float total, float savings, String currency,
                   float exchangeRate) {
        this.currency = currency;
        this.exchangeRate = exchangeRate;
        this.subtotal = subtotal;
        this.premium = premium;
        this.memberDiscount = memberDiscount;
        this.couponCode = coupon == null ? null : coupon.getCode();
        this.couponType = coupon == null ? null : coupon.getType();
        this.couponValue = coupon == null ? 0F : coupon.getValue();
        this.discount = discount;
        this.shipping = shipping;
        this.shippingDiscount = shippingDiscount;
        this.total = total;
        this.savings = savings;
    }

    /** Item subtotal before any discount. */
    public float getSubtotal() {
        return subtotal;
    }

    /** Whether the customer was a Premium member when priced. */
    public boolean isPremium() {
        return premium;
    }

    /** Premium 10% off the subtotal; 0 for non-members. */
    public float getMemberDiscount() {
        return memberDiscount;
    }

    /** Upper-case coupon code applied, or null. */
    public String getCouponCode() {
        return couponCode;
    }

    /** FIXED or PERCENTAGE for the applied coupon, or null. */
    public DiscountType getCouponType() {
        return couponType;
    }

    /** The applied coupon's value (amount or percentage); 0 without a coupon. */
    public float getCouponValue() {
        return couponValue;
    }

    /** Coupon discount, applied to the subtotal after the member discount; 0 without a coupon. */
    public float getDiscount() {
        return discount;
    }

    /** Shipping charged: 0 for members, 4.99 otherwise. */
    public float getShipping() {
        return shipping;
    }

    /** Shipping waived by Premium: 4.99 for members, 0 otherwise. */
    public float getShippingDiscount() {
        return shippingDiscount;
    }

    public float getTotal() {
        return total;
    }

    public float getSavings() {
        return savings;
    }

    /** USD, EUR, GBP or INR: every amount here is in this currency. */
    public String getCurrency() {
        return currency;
    }

    /** Units of the currency per US dollar used for these amounts (1 for USD). */
    public float getExchangeRate() {
        return exchangeRate;
    }

    /** The customer's loyalty points before this order (0 when unknown or logged out; can be below 0). */
    public long getPointsBalance() {
        return pointsBalance;
    }

    /** Points spent on this order. */
    public long getPointsRedeemed() {
        return pointsRedeemed;
    }

    /** Taken off the items by the points spent, in the currency. */
    public float getPointsDiscount() {
        return pointsDiscount;
    }

    /** Points this order earns: whole US dollars paid for items, after every discount. */
    public long getPointsEarned() {
        return pointsEarned;
    }

    /** Sets the loyalty step (applied last by PricingService) and the total it leaves. */
    public void applyLoyalty(long pointsBalance, long pointsRedeemed, float pointsDiscount, long pointsEarned,
                             float total) {
        this.pointsBalance = pointsBalance;
        this.pointsRedeemed = pointsRedeemed;
        this.pointsDiscount = pointsDiscount;
        this.pointsEarned = pointsEarned;
        this.total = total;
    }

    @Override
    public String toString() {
        return "Pricing{" +
                "subtotal=" + subtotal +
                ", premium=" + premium +
                ", memberDiscount=" + memberDiscount +
                ", couponCode='" + couponCode + '\'' +
                ", discount=" + discount +
                ", shipping=" + shipping +
                ", shippingDiscount=" + shippingDiscount +
                ", total=" + total +
                ", savings=" + savings +
                ", pointsRedeemed=" + pointsRedeemed +
                ", pointsDiscount=" + pointsDiscount +
                ", pointsEarned=" + pointsEarned +
                '}';
    }
}
