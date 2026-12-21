package works.weave.socks.orders.services;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import works.weave.socks.orders.entities.Item;
import works.weave.socks.orders.values.CouponQuote;
import works.weave.socks.orders.values.Pricing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * The single place an order's price is worked out (checkout and basket previews use the same code):
 *
 * 1. subtotal       = sum of quantity x unit price, rounded to cents
 * 2. memberDiscount = 10% of subtotal for Premium members (HALF_UP), else 0
 * 3. coupon         = quoted on (subtotal - memberDiscount): its percentage and minimum use the reduced amount
 * 4. shipping       = 0 for members, 4.99 otherwise
 * 5. total          = subtotal - memberDiscount - coupon + shipping
 */
@Service
public class PricingService {
    public static final float SHIPPING = 4.99F;
    private static final BigDecimal SHIPPING_AMOUNT = new BigDecimal("4.99");
    private static final BigDecimal MEMBER_RATE = new BigDecimal("0.10");
    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2);

    private final MembershipService membershipService;
    private final CouponService couponService;

    @Autowired
    public PricingService(MembershipService membershipService, CouponService couponService) {
        this.membershipService = membershipService;
        this.couponService = couponService;
    }

    /**
     * Prices these items for this customer, with an optional coupon.
     *
     * @throws InvalidBasketException when an item has a quantity below 1 or a negative price
     * @throws InvalidCouponException when a coupon is given and cannot be used on this order
     */
    public Pricing price(String customerId, List<Item> items, String coupon) {
        return price(membershipService.isPremium(customerId), subtotalOf(items), coupon);
    }

    /** Prices an item subtotal for a member or non-member, with an optional coupon. */
    public Pricing price(boolean premium, float itemSubtotal, String coupon) {
        // A negative subtotal must never reach the zero-total path below, which skips payment.
        if (!(itemSubtotal >= 0F) || Float.isInfinite(itemSubtotal)) {
            throw new InvalidBasketException("Your basket total is not valid.");
        }
        BigDecimal subtotal = money(itemSubtotal);
        BigDecimal memberDiscount = premium ? subtotal.multiply(MEMBER_RATE).setScale(2, RoundingMode.HALF_UP) : ZERO;
        BigDecimal afterMember = subtotal.subtract(memberDiscount);

        CouponQuote quote = hasCoupon(coupon) ? couponService.quote(coupon, afterMember.floatValue()) : null;
        BigDecimal discount = quote == null ? ZERO : money(quote.getDiscount());

        BigDecimal shipping = premium ? ZERO : SHIPPING_AMOUNT;
        BigDecimal shippingDiscount = premium ? SHIPPING_AMOUNT : ZERO;
        BigDecimal total = afterMember.subtract(discount).add(shipping).max(ZERO);
        BigDecimal savings = memberDiscount.add(discount).add(shippingDiscount);

        return new Pricing(subtotal.floatValue(), premium, memberDiscount.floatValue(),
                quote, discount.floatValue(), shipping.floatValue(),
                shippingDiscount.floatValue(), total.floatValue(), savings.floatValue());
    }

    /**
     * Sum of quantity x unit price. Rejects quantities below 1 and negative or non-numeric prices: carts does
     * not validate them, and a basket with a negative line could otherwise bring the total to 0 and skip payment.
     */
    public static float subtotalOf(List<Item> items) {
        if (items == null) {
            return 0F;
        }
        for (Item item : items) {
            if (item.getQuantity() < 1) {
                throw new InvalidBasketException("Each item in your basket needs a quantity of at least 1.");
            }
            if (!(item.getUnitPrice() >= 0F) || Float.isInfinite(item.getUnitPrice())) {
                throw new InvalidBasketException("An item in your basket has an invalid price.");
            }
        }
        return (float) items.stream().mapToDouble(i -> i.getQuantity() * i.getUnitPrice()).sum();
    }

    /** Rounds a float amount to cents, avoiding binary-float noise such as 24.999998. */
    public static BigDecimal money(float amount) {
        return new BigDecimal(Float.toString(amount)).setScale(2, RoundingMode.HALF_UP);
    }

    private static boolean hasCoupon(String code) {
        return code != null && !code.trim().isEmpty();
    }
}
