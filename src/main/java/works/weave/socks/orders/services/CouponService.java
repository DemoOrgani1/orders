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
        return quote(rawCode, itemSubtotal, BigDecimal.ONE, "$");
    }

    /**
     * As {@link #quote(String, float)} for a subtotal in another currency: the coupon's fixed amount and minimum
     * (defined in USD) are converted at {@code rate} (units per USD) with the same rounding as prices, and the
     * minimum is named with {@code symbol}.
     */
    public CouponQuote quote(String rawCode, float itemSubtotal, BigDecimal rate, String symbol) {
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
        BigDecimal minimum = convert(money(coupon.getMinimumOrderValue()), rate);
        if (subtotal.compareTo(minimum) < 0) {
            throw new InvalidCouponException("This coupon requires a minimum order of " + symbol + minimum
                    .toPlainString() + ".");
        }

        BigDecimal value = new BigDecimal(Float.toString(coupon.getValue()));
        BigDecimal discount;
        if (coupon.getType() == DiscountType.PERCENTAGE) {
            discount = subtotal.multiply(value).divide(HUNDRED, 2, RoundingMode.HALF_UP);
        } else {
            discount = convert(value.setScale(2, RoundingMode.HALF_UP), rate);
        }
        // Never discount below zero and never discount a negative amount.
        discount = discount.min(subtotal).max(BigDecimal.ZERO.setScale(2));

        return new CouponQuote(code, coupon.getType(), coupon.getValue(), subtotal.floatValue(),
                discount.floatValue());
    }

    /** A USD amount in units of the currency, same rule as CurrencyService.convert. */
    private static BigDecimal convert(BigDecimal usd, BigDecimal rate) {
        return usd.multiply(rate).setScale(2, RoundingMode.HALF_UP);
    }

    /** Rounds a float amount to cents, avoiding binary-float noise such as 24.999998. */
    static BigDecimal money(float amount) {
        return new BigDecimal(Float.toString(amount)).setScale(2, RoundingMode.HALF_UP);
    }
}
