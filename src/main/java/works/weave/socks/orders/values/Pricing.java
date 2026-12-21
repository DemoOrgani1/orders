package works.weave.socks.orders.values;

/**
 * Full price breakdown of an order or basket. All amounts are rounded to cents.
 *
 * total   = subtotal - memberDiscount - discount + shipping
 * savings = memberDiscount + discount + shippingDiscount
 */
public class Pricing {
    private final float subtotal;
    private final boolean premium;
    private final float memberDiscount;
    private final String couponCode;
    private final DiscountType couponType;
    private final float couponValue;
    private final float discount;
    private final float shipping;
    private final float shippingDiscount;
    private final float total;
    private final float savings;

    public Pricing(float subtotal, boolean premium, float memberDiscount, CouponQuote coupon, float discount,
                   float shipping, float shippingDiscount, float total, float savings) {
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
                '}';
    }
}
