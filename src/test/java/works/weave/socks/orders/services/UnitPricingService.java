package works.weave.socks.orders.services;

import org.junit.Before;
import org.junit.Test;
import works.weave.socks.orders.entities.Coupon;
import works.weave.socks.orders.entities.Item;
import works.weave.socks.orders.repositories.CouponRepository;
import works.weave.socks.orders.values.DiscountType;
import works.weave.socks.orders.values.Pricing;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;

import static org.junit.Assert.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Member 10% first, then the coupon on the reduced subtotal, free shipping for members.
 * Numbers match the plan's worked examples (1 x Colourful at $18.00).
 */
public class UnitPricingService {
    private static final float DELTA = 0.0001f;
    private static final String MEMBER = "member-1";
    private static final String NON_MEMBER = "someone-else";

    private PricingService pricing;

    @Before
    public void setUp() {
        CouponRepository coupons = mock(CouponRepository.class);
        when(coupons.findByCode("SAVE10"))
                .thenReturn(new Coupon("SAVE10", DiscountType.PERCENTAGE, 10f, 0f, null, true));
        when(coupons.findByCode("FIVEOFF"))
                .thenReturn(new Coupon("FIVEOFF", DiscountType.FIXED, 5f, 25f, null, true));
        when(coupons.findByCode("BIGOFF"))
                .thenReturn(new Coupon("BIGOFF", DiscountType.FIXED, 100f, 0f, null, true));
        CouponService couponService =
                new CouponService(coupons, Clock.fixed(Instant.parse("2026-12-21T10:00:00Z"), ZoneOffset.UTC));

        MembershipService memberships = mock(MembershipService.class);
        when(memberships.isPremium(MEMBER)).thenReturn(true);

        pricing = new PricingService(memberships, couponService);
    }

    private static void assertPricing(Pricing p, float subtotal, float memberDiscount, float discount,
                                      float shipping, float total, float savings) {
        assertEquals("subtotal", subtotal, p.getSubtotal(), DELTA);
        assertEquals("memberDiscount", memberDiscount, p.getMemberDiscount(), DELTA);
        assertEquals("discount", discount, p.getDiscount(), DELTA);
        assertEquals("shipping", shipping, p.getShipping(), DELTA);
        assertEquals("total", total, p.getTotal(), DELTA);
        assertEquals("savings", savings, p.getSavings(), DELTA);
    }

    @Test
    public void nonMemberPaysFullPricePlusShipping() {
        Pricing p = pricing.price(false, 18.00f, null);

        assertFalse(p.isPremium());
        assertPricing(p, 18.00f, 0f, 0f, 4.99f, 22.99f, 0f);
        assertEquals(0f, p.getShippingDiscount(), DELTA);
        assertNull(p.getCouponCode());
    }

    @Test
    public void memberGetsTenPercentOffAndFreeShipping() {
        Pricing p = pricing.price(true, 18.00f, null);

        assertTrue(p.isPremium());
        assertPricing(p, 18.00f, 1.80f, 0f, 0f, 16.20f, 6.79f);
        assertEquals(4.99f, p.getShippingDiscount(), DELTA);
    }

    @Test
    public void memberCouponAppliesToTheReducedSubtotal() {
        // 18.00 - 1.80 = 16.20; SAVE10 takes 10% of 16.20 = 1.62
        Pricing p = pricing.price(true, 18.00f, "save10");

        assertEquals("SAVE10", p.getCouponCode());
        assertPricing(p, 18.00f, 1.80f, 1.62f, 0f, 14.58f, 8.41f);
    }

    @Test
    public void nonMemberCouponIsUnchanged() {
        Pricing p = pricing.price(false, 18.00f, "SAVE10");

        assertPricing(p, 18.00f, 0f, 1.80f, 4.99f, 21.19f, 1.80f);
    }

    @Test
    public void couponMinimumIsCheckedAgainstTheReducedSubtotalForMembers() {
        // 18.00 + 7.99 = 25.99; member pays 23.39 after 10%, under FIVEOFF's $25 minimum
        try {
            pricing.price(true, 25.99f, "FIVEOFF");
            fail("Expected FIVEOFF to be refused for a member on 25.99");
        } catch (InvalidCouponException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("minimum order of $25.00"));
        }
    }

    @Test
    public void sameCartIsAboveTheMinimumForANonMember() {
        Pricing p = pricing.price(false, 25.99f, "FIVEOFF");

        assertPricing(p, 25.99f, 0f, 5.00f, 4.99f, 25.98f, 5.00f);
    }

    @Test
    public void memberFixedCouponStacksOnTheReducedSubtotal() {
        // 36.00 - 3.60 = 32.40 >= 25, minus 5.00
        Pricing p = pricing.price(true, 36.00f, "FIVEOFF");

        assertPricing(p, 36.00f, 3.60f, 5.00f, 0f, 27.40f, 13.59f);
    }

    @Test
    public void memberCouponCoveringEverythingGivesAZeroTotal() {
        // BIGOFF ($100) is capped at the reduced subtotal 16.20; members pay no shipping
        Pricing p = pricing.price(true, 18.00f, "BIGOFF");

        assertPricing(p, 18.00f, 1.80f, 16.20f, 0f, 0f, 22.99f);
    }

    @Test
    public void memberDiscountIsRoundedHalfUpToCents() {
        // 10% of 19.99 = 1.999 -> 2.00
        Pricing p = pricing.price(true, 19.99f, null);

        assertPricing(p, 19.99f, 2.00f, 0f, 0f, 17.99f, 6.99f);
    }

    @Test
    public void subtotalFloatNoiseIsRoundedToCents() {
        Pricing p = pricing.price(false, 24.999998f, null);

        assertEquals(25.00f, p.getSubtotal(), DELTA);
        assertEquals(29.99f, p.getTotal(), DELTA);
    }

    @Test
    public void membershipIsLookedUpByCustomerAndItemsAreSummed() {
        Item colourful = new Item(null, "colourful", 1, 18.00f);
        Item nerdLeg = new Item(null, "nerd-leg", 2, 7.99f);

        Pricing member = pricing.price(MEMBER, Arrays.asList(colourful, nerdLeg), null);
        Pricing other = pricing.price(NON_MEMBER, Arrays.asList(colourful, nerdLeg), null);

        // 18.00 + 2 x 7.99 = 33.98
        assertTrue(member.isPremium());
        assertPricing(member, 33.98f, 3.40f, 0f, 0f, 30.58f, 8.39f);
        assertFalse(other.isPremium());
        assertPricing(other, 33.98f, 0f, 0f, 4.99f, 38.97f, 0f);
    }

    // ---- Invalid baskets (a negative line could otherwise bring the total to 0 and skip payment) ----

    @Test(expected = InvalidBasketException.class)
    public void negativeQuantityIsRejected() {
        pricing.price(MEMBER, Arrays.asList(new Item(null, "holy", 1, 99.99f), new Item(null, "nerd-leg", -20, 7.99f)),
                null);
    }

    @Test(expected = InvalidBasketException.class)
    public void zeroQuantityIsRejected() {
        pricing.price(NON_MEMBER, Arrays.asList(new Item(null, "colourful", 0, 18.00f)), null);
    }

    @Test(expected = InvalidBasketException.class)
    public void negativeUnitPriceIsRejected() {
        pricing.price(NON_MEMBER, Arrays.asList(new Item(null, "colourful", 1, -18.00f)), null);
    }

    @Test(expected = InvalidBasketException.class)
    public void nonNumericUnitPriceIsRejected() {
        pricing.price(NON_MEMBER, Arrays.asList(new Item(null, "colourful", 1, Float.NaN)), null);
    }

    @Test(expected = InvalidBasketException.class)
    public void negativeSubtotalIsRejected() {
        pricing.price(true, -4.99f, null);
    }

    @Test
    public void emptyBasketCanStillBePreviewed() {
        // Checkout refuses empty baskets (OrdersController); a basket preview just shows the shipping.
        assertEquals(4.99f, pricing.price(NON_MEMBER, java.util.Collections.<Item>emptyList(), null).getTotal(), DELTA);
    }

    @Test
    public void blankCouponMeansNoCoupon() {
        Pricing p = pricing.price(true, 18.00f, "   ");

        assertNull(p.getCouponCode());
        assertEquals(16.20f, p.getTotal(), DELTA);
    }
}
