package works.weave.socks.orders.values;

/**
 * The result of applying a coupon to an item subtotal. Amounts are rounded to cents.
 */
public class CouponQuote {
    private final String code;
    private final DiscountType type;
    private final float value;
    private final float subtotal;
    private final float discount;

    public CouponQuote(String code, DiscountType type, float value, float subtotal, float discount) {
        this.code = code;
        this.type = type;
        this.value = value;
        this.subtotal = subtotal;
        this.discount = discount;
    }

    public String getCode() {
        return code;
    }

    public DiscountType getType() {
        return type;
    }

    public float getValue() {
        return value;
    }

    public float getSubtotal() {
        return subtotal;
    }

    public float getDiscount() {
        return discount;
    }

    @Override
    public String toString() {
        return "CouponQuote{" +
                "code='" + code + '\'' +
                ", type=" + type +
                ", value=" + value +
                ", subtotal=" + subtotal +
                ", discount=" + discount +
                '}';
    }
}
