package works.weave.socks.orders.services;

import org.junit.Before;
import org.junit.Test;
import works.weave.socks.orders.entities.Coupon;
import works.weave.socks.orders.entities.Item;
import works.weave.socks.orders.repositories.CouponRepository;
import works.weave.socks.orders.values.DiscountType;
import works.weave.socks.orders.values.Pricing;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;

import static org.junit.Assert.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Loyalty points in pricing: spent last on the items only (after Premium and coupon), 100 points = $1, capped at
 * the balance and at what covers the items; earning is whole US dollars of what is paid for items.
 */
public class UnitPricingLoyalty {
    private static final float DELTA = 0.0001f;
    private static final String MEMBER = "member-1";
    private static final String SHOPPER = "shopper-1";

    private PricingService pricing;
    private LoyaltyService loyalty;

    @Before
    public void setUp() {
        CouponRepository coupons = mock(CouponRepository.class);
        when(coupons.findByCode("SAVE10"))
                .thenReturn(new Coupon("SAVE10", DiscountType.PERCENTAGE, 10f, 0f, null, true));
        CouponService couponService =
                new CouponService(coupons, Clock.fixed(Instant.parse("2026-12-22T10:00:00Z"), ZoneOffset.UTC));
        MembershipService memberships = mock(MembershipService.class);
        when(memberships.isPremium(MEMBER)).thenReturn(true);
        loyalty = mock(LoyaltyService.class);
        pricing = new PricingService(memberships, couponService, CurrencyService.defaults(), loyalty);
    }

    @Test
    public void withoutPointsTheTotalIsUnchangedAndWholeDollarsAreEarned() {
        Pricing p = pricing.price(false, 18.00f, null, "USD", 0L, 0L);

        assertEquals(22.99f, p.getTotal(), DELTA);
        assertEquals(0L, p.getPointsRedeemed());
        assertEquals(0f, p.getPointsDiscount(), DELTA);
        assertEquals(18L, p.getPointsEarned());
    }

    @Test
    public void shippingNeverEarnsPoints() {
        assertEquals(24L, pricing.price(false, 24.99f, null, "USD", 0L, 0L).getPointsEarned());
    }

    @Test
    public void hundredPointsTakeOneDollarOffAndThePointsPartEarnsNothing() {
        Pricing p = pricing.price(false, 18.00f, null, "USD", 1000L, 500L);

        assertEquals(500L, p.getPointsRedeemed());
        assertEquals(5.00f, p.getPointsDiscount(), DELTA);
        assertEquals(17.99f, p.getTotal(), DELTA); // 18 - 5 + 4.99 shipping
        assertEquals(13L, p.getPointsEarned());
        assertEquals(1000L, p.getPointsBalance());
    }

    @Test
    public void pointsCoverAtMostTheItemsNeverShipping() {
        Pricing p = pricing.price(false, 18.00f, null, "USD", 5000L, 5000L);

        assertEquals(1800L, p.getPointsRedeemed());
        assertEquals(18.00f, p.getPointsDiscount(), DELTA);
        assertEquals(4.99f, p.getTotal(), DELTA);
        assertEquals(0L, p.getPointsEarned());
    }

    @Test
    public void spendingIsCappedAtTheBalance() {
        Pricing p = pricing.price(false, 18.00f, null, "USD", 300L, 1000L);

        assertEquals(300L, p.getPointsRedeemed());
        assertEquals(3.00f, p.getPointsDiscount(), DELTA);
    }

    @Test
    public void aNegativeBalanceSpendsNothing() {
        Pricing p = pricing.price(false, 18.00f, null, "USD", -250L, 1000L);

        assertEquals(0L, p.getPointsRedeemed());
        assertEquals(22.99f, p.getTotal(), DELTA);
        assertEquals(-250L, p.getPointsBalance());
    }

    @Test
    public void pointsComeAfterPremiumAndTheCoupon() {
        // 18.00 - 1.80 member = 16.20; SAVE10 -1.62 = 14.58; 1000 points -10.00 = 4.58; members ship free.
        Pricing p = pricing.price(true, 18.00f, "SAVE10", "USD", 1000L, 1000L);

        assertEquals(1.80f, p.getMemberDiscount(), DELTA);
        assertEquals(1.62f, p.getDiscount(), DELTA);
        assertEquals(10.00f, p.getPointsDiscount(), DELTA);
        assertEquals(4.58f, p.getTotal(), DELTA);
        assertEquals(4L, p.getPointsEarned());
        // member 1.80 + coupon 1.62 + waived shipping 4.99; points are reported separately from savings
        assertEquals(8.41f, p.getSavings(), DELTA);
    }

    @Test
    public void inOtherCurrenciesPointsAreWorthOneUsCentConvertedAndRoundUpToCoverTheItems() {
        // 1000.00 INR of items at 83 INR/USD needs 1204.8 -> 1205 points; the discount is capped at the items.
        Pricing p = pricing.price(false, 1000.00f, null, "INR", 5000L, 5000L);

        assertEquals(1205L, p.getPointsRedeemed());
        assertEquals(1000.00f, p.getPointsDiscount(), 0.001f);
        assertEquals(414.17f, p.getTotal(), 0.001f); // only shipping (4.99 USD converted) is left
        assertEquals(0L, p.getPointsEarned());
    }

    @Test
    public void pointsSpentInEurosAreConverted() {
        Pricing p = pricing.price(false, 20.00f, null, "EUR", 500L, 500L);

        assertEquals(4.60f, p.getPointsDiscount(), DELTA); // 5 USD x 0.92
        assertEquals(500L, p.getPointsRedeemed());
    }

    @Test
    public void earningInAnotherCurrencyCountsWholeUsDollars() {
        // 1000 INR / 83 = 12.05 USD -> 12 points
        assertEquals(12L, pricing.price(false, 1000.00f, null, "INR", 0L, 0L).getPointsEarned());
    }

    @Test
    public void theCustomerPathReadsTheirBalance() {
        when(loyalty.balance(SHOPPER)).thenReturn(700L);

        Pricing p = pricing.price(SHOPPER, Collections.singletonList(new Item(null, "sock", 1, 18.00f)),
                null, "USD", 2000L);

        assertEquals(700L, p.getPointsBalance());
        assertEquals(700L, p.getPointsRedeemed());
        assertEquals(15.99f, p.getTotal(), DELTA);
    }

    @Test(expected = IllegalArgumentException.class)
    public void negativePointsAreRefused() {
        pricing.price(SHOPPER, Collections.singletonList(new Item(null, "sock", 1, 18.00f)), null, "USD", -1L);
    }

    @Test
    public void withoutALoyaltyServicePointsAreEarnedButNeverSpent() {
        PricingService plain = new PricingService(mock(MembershipService.class),
                new CouponService(mock(CouponRepository.class)));
        Pricing p = plain.price(SHOPPER, Collections.singletonList(new Item(null, "sock", 1, 18.00f)), null,
                "USD", 500L);

        assertEquals(0L, p.getPointsRedeemed());
        assertEquals(18L, p.getPointsEarned());
    }

    @Test
    public void nothingToCoverNeedsNoPoints() {
        assertEquals(0L, PricingService.pointsToCover(BigDecimal.ZERO, BigDecimal.ONE));
        assertEquals(1L, PricingService.pointsToCover(new BigDecimal("0.01"), BigDecimal.ONE));
    }
}
