package works.weave.socks.orders.services;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import works.weave.socks.orders.entities.Coupon;
import works.weave.socks.orders.repositories.CouponRepository;
import works.weave.socks.orders.values.CouponQuote;
import works.weave.socks.orders.values.DiscountType;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;

/**
 * The single place coupon rules live. Discounts apply to the item subtotal only (never shipping),
 * one coupon per order.
 */
@Service
public class CouponService {
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final CouponRepository couponRepository;
    private final Clock clock;

    @Autowired
    public CouponService(CouponRepository couponRepository) {
        this(couponRepository, Clock.systemUTC());
    }

    public CouponService(CouponRepository couponRepository, Clock clock) {
        this.couponRepository = couponRepository;
        this.clock = clock;
    }

    /**
     * Works out the discount the coupon gives on this item subtotal.
     *
     * @throws InvalidCouponException with a shopper-readable reason when the coupon cannot be used
     */
    public CouponQuote quote(String rawCode, float itemSubtotal) {
        String code = Coupon.normaliseCode(rawCode);
        if (code == null || code.isEmpty()) {
            throw new InvalidCouponException("Please enter a coupon code.");
        }

        Coupon coupon = couponRepository.findByCode(code);
        // Messages deliberately do not echo the code back: it is shopper input and ends up in the page.
        if (coupon == null || !coupon.isActive() || coupon.getType() == null) {
            throw new InvalidCouponException("This coupon is not valid.");
        }
        if (coupon.getExpiresAt() != null && clock.instant().isAfter(coupon.getExpiresAt().toInstant())) {
            throw new InvalidCouponException("This coupon has expired.");
        }

        BigDecimal subtotal = money(itemSubtotal);
        BigDecimal minimum = money(coupon.getMinimumOrderValue());
        if (subtotal.compareTo(minimum) < 0) {
            throw new InvalidCouponException("This coupon requires a minimum order of $" + minimum
                    .toPlainString() + ".");
        }

        BigDecimal value = new BigDecimal(Float.toString(coupon.getValue()));
        BigDecimal discount;
        if (coupon.getType() == DiscountType.PERCENTAGE) {
            discount = subtotal.multiply(value).divide(HUNDRED, 2, RoundingMode.HALF_UP);
        } else {
            discount = value.setScale(2, RoundingMode.HALF_UP);
        }
        // Never discount below zero and never discount a negative amount.
        discount = discount.min(subtotal).max(BigDecimal.ZERO.setScale(2));

        return new CouponQuote(code, coupon.getType(), coupon.getValue(), subtotal.floatValue(),
                discount.floatValue());
    }

    /** Rounds a float amount to cents, avoiding binary-float noise such as 24.999998. */
    static BigDecimal money(float amount) {
        return new BigDecimal(Float.toString(amount)).setScale(2, RoundingMode.HALF_UP);
    }
}
