package works.weave.socks.orders.services;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import works.weave.socks.orders.entities.Item;
import works.weave.socks.orders.values.CouponQuote;
import works.weave.socks.orders.values.Pricing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * The single place an order's price is worked out (checkout and basket previews use the same code), in the
 * shopper's currency:
 *
 * 0. each unit price (stored in USD) is converted once: round(usd x rate, 2)
 * 1. subtotal       = sum of quantity x converted unit price, rounded to cents
 * 2. memberDiscount = 10% of subtotal for Premium members (HALF_UP), else 0
 * 3. coupon         = quoted on (subtotal - memberDiscount): its percentage and minimum use the reduced amount;
 *                     fixed amounts and minimums are converted like prices
 * 4. shipping       = 0 for members, 4.99 USD converted otherwise
 * 5. points         = spent last, on the items left after member discount and coupon (never shipping):
 *                     1 point = 0.01 USD converted; at most the balance and at most enough to cover the items
 *                     (rounded up to whole points, so points can bring the items to exactly 0)
 * 6. total          = subtotal - memberDiscount - coupon - pointsDiscount + shipping
 * 7. pointsEarned   = whole US dollars of (items - memberDiscount - coupon - pointsDiscount)
 */
@Service
public class PricingService {
    public static final float SHIPPING = 4.99F;
    private static final BigDecimal SHIPPING_AMOUNT = new BigDecimal("4.99");
    private static final BigDecimal MEMBER_RATE = new BigDecimal("0.10");
    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2);
    private static final BigDecimal POINTS_PER_USD_OFF = BigDecimal.valueOf(LoyaltyService.POINTS_PER_USD_OFF);

    private final MembershipService membershipService;
    private final CouponService couponService;
    private final CurrencyService currencyService;
    private final LoyaltyService loyaltyService;

    @Autowired
    public PricingService(MembershipService membershipService, CouponService couponService,
                          CurrencyService currencyService, LoyaltyService loyaltyService) {
        this.membershipService = membershipService;
        this.couponService = couponService;
        this.currencyService = currencyService;
        this.loyaltyService = loyaltyService;
    }

    /** Without loyalty balances (tests): points can be earned but never spent. */
    public PricingService(MembershipService membershipService, CouponService couponService,
                          CurrencyService currencyService) {
        this(membershipService, couponService, currencyService, null);
    }

    /** With the default currencies (tests). */
    public PricingService(MembershipService membershipService, CouponService couponService) {
        this(membershipService, couponService, CurrencyService.defaults());
    }

    public CurrencyService currencies() {
        return currencyService;
    }

    /** Prices these items for this customer in USD, with an optional coupon. */
    public Pricing price(String customerId, List<Item> items, String coupon) {
        return price(customerId, items, coupon, CurrencyService.USD);
    }

    /**
     * Prices these items for this customer in the given currency (null = USD), with an optional coupon.
     *
     * @throws InvalidBasketException       when an item has a quantity below 1 or a negative price
     * @throws InvalidCouponException       when a coupon is given and cannot be used on this order
     * @throws UnsupportedCurrencyException for a currency the shop doesn't support
     */
    public Pricing price(String customerId, List<Item> items, String coupon, String currency) {
        return price(customerId, items, coupon, currency, 0L);
    }

    /**
     * As above, spending up to pointsRequested of the customer's loyalty points (capped at their balance and at
     * what covers the items). The result says how many points are spent and earned, and the balance it used.
     *
     * @throws IllegalArgumentException for negative pointsRequested
     */
    public Pricing price(String customerId, List<Item> items, String coupon, String currency, long pointsRequested) {
        if (pointsRequested < 0) {
            throw new IllegalArgumentException("Points must not be negative.");
        }
        String code = currencyService.normalise(currency);
        List<Item> converted = convertItems(items, code);
        long balance = loyaltyService == null ? 0L : loyaltyService.balance(customerId);
        return price(membershipService.isPremium(customerId), subtotalOf(converted), coupon, code, balance,
                pointsRequested);
    }

    /** Prices an item subtotal in USD for a member or non-member, with an optional coupon. */
    public Pricing price(boolean premium, float itemSubtotal, String coupon) {
        return price(premium, itemSubtotal, coupon, CurrencyService.USD);
    }

    /** Prices an item subtotal already in the currency, for a member or non-member, with an optional coupon. */
    public Pricing price(boolean premium, float itemSubtotal, String coupon, String currency) {
        return price(premium, itemSubtotal, coupon, currency, 0L, 0L);
    }

    /**
     * Prices an item subtotal already in the currency, spending up to pointsRequested of a balance of
     * pointsBalance loyalty points (see step 5 above).
     */
    public Pricing price(boolean premium, float itemSubtotal, String coupon, String currency, long pointsBalance,
                         long pointsRequested) {
        String code = currencyService.normalise(currency);
        BigDecimal rate = currencyService.rate(code);
        // A negative subtotal must never reach the zero-total path below, which skips payment.
        if (!(itemSubtotal >= 0F) || Float.isInfinite(itemSubtotal)) {
            throw new InvalidBasketException("Your basket total is not valid.");
        }
        BigDecimal subtotal = money(itemSubtotal);
        BigDecimal memberDiscount = premium ? subtotal.multiply(MEMBER_RATE).setScale(2, RoundingMode.HALF_UP) : ZERO;
        BigDecimal afterMember = subtotal.subtract(memberDiscount);

        CouponQuote quote = hasCoupon(coupon)
                ? couponService.quote(coupon, afterMember.floatValue(), rate, currencyService.symbol(code)) : null;
        BigDecimal discount = quote == null ? ZERO : money(quote.getDiscount());

        BigDecimal shippingAmount = currencyService.convert(SHIPPING_AMOUNT, code);
        BigDecimal shipping = premium ? ZERO : shippingAmount;
        BigDecimal shippingDiscount = premium ? shippingAmount : ZERO;
        BigDecimal total = afterMember.subtract(discount).add(shipping).max(ZERO);
        BigDecimal savings = memberDiscount.add(discount).add(shippingDiscount);

        Pricing pricing = new Pricing(subtotal.floatValue(), premium, memberDiscount.floatValue(),
                quote, discount.floatValue(), shipping.floatValue(),
                shippingDiscount.floatValue(), total.floatValue(), savings.floatValue(), code, rate.floatValue());

        // 5-7: loyalty points, last, on the items only.
        BigDecimal items = afterMember.subtract(discount).max(ZERO);
        long usable = Math.max(0L, Math.min(pointsRequested, pointsBalance));
        long redeemed = Math.min(usable, pointsToCover(items, rate));
        // Rounded down: a point is never worth more than 1 US cent in any currency.
        BigDecimal pointsDiscount = BigDecimal.valueOf(redeemed).multiply(rate)
                .divide(POINTS_PER_USD_OFF, 2, RoundingMode.FLOOR).min(items);
        BigDecimal itemsPaid = items.subtract(pointsDiscount);
        long earned = LoyaltyService.pointsEarnedFor(
                itemsPaid.divide(rate, 6, RoundingMode.HALF_UP).doubleValue());
        BigDecimal totalAfterPoints = itemsPaid.add(shipping).max(ZERO);
        pricing.applyLoyalty(pointsBalance, redeemed, pointsDiscount.floatValue(), earned,
                totalAfterPoints.floatValue());
        return pricing;
    }

    /** The fewest whole points worth at least this amount of the currency. */
    static long pointsToCover(BigDecimal amount, BigDecimal rate) {
        if (amount.signum() <= 0) {
            return 0L;
        }
        try {
            return amount.multiply(POINTS_PER_USD_OFF).divide(rate, 0, RoundingMode.CEILING).longValueExact();
        } catch (ArithmeticException e) {
            throw new InvalidBasketException("Your basket total is not valid.");
        }
    }

    /**
     * The items with each unit price (USD) converted to the currency, as they are priced, charged and saved on the
     * order. Invalid lines are refused first (see {@link #subtotalOf}).
     */
    public List<Item> convertItems(List<Item> items, String currency) {
        String code = currencyService.normalise(currency);
        subtotalOf(items); // validates quantities and prices
        List<Item> converted = new ArrayList<>();
        if (items == null) {
            return converted;
        }
        for (Item item : items) {
            BigDecimal price = currencyService.convert(money(item.getUnitPrice()), code);
            converted.add(new Item(item.getId(), item.getItemId(), item.getQuantity(), price.floatValue()));
        }
        return converted;
    }

    /**
     * Sum of quantity x unit price. Rejects quantities below 1 and negative or non-numeric prices: carts does
     * not validate them, and a basket with a negative line could otherwise bring the total to 0 and skip payment.
     */
    public static float subtotalOf(List<Item> items) {
        if (items == null) {
            return 0F;
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (Item item : items) {
            if (item.getQuantity() < 1) {
                throw new InvalidBasketException("Each item in your basket needs a quantity of at least 1.");
            }
            if (!(item.getUnitPrice() >= 0F) || Float.isInfinite(item.getUnitPrice())) {
                throw new InvalidBasketException("An item in your basket has an invalid price.");
            }
            sum = sum.add(money(item.getUnitPrice()).multiply(BigDecimal.valueOf(item.getQuantity())));
        }
        return sum.floatValue();
    }

    /** Rounds a float amount to cents, avoiding binary-float noise such as 24.999998. */
    public static BigDecimal money(float amount) {
        return new BigDecimal(Float.toString(amount)).setScale(2, RoundingMode.HALF_UP);
    }

    private static boolean hasCoupon(String code) {
        return code != null && !code.trim().isEmpty();
    }
}
