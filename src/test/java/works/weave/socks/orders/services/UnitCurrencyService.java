package works.weave.socks.orders.services;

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
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/** Currencies: the conversion rule, and pricing in EUR, GBP and INR (default rates 0.92, 0.79, 83.00). */
public class UnitCurrencyService {
    private static final float DELTA = 0.0001f;
    private static final String MEMBER = "member";
    private static final String NON_MEMBER = "someone";

    private final CurrencyService currencies = CurrencyService.defaults();

    private PricingService pricing() {
        MembershipService memberships = mock(MembershipService.class);
        when(memberships.isPremium(MEMBER)).thenReturn(true);
        CouponRepository coupons = mock(CouponRepository.class);
        when(coupons.findByCode("SAVE10")).thenReturn(new Coupon("SAVE10", DiscountType.PERCENTAGE, 10f, 0f, null, true));
        when(coupons.findByCode("FIVEOFF")).thenReturn(new Coupon("FIVEOFF", DiscountType.FIXED, 5f, 25f, null, true));
        return new PricingService(memberships,
                new CouponService(coupons, Clock.fixed(Instant.parse("2026-06-01T12:00:00Z"), ZoneOffset.UTC)),
                currencies);
    }

    private static List<Item> colourful(int quantity) {
        return Arrays.asList(new Item(null, "colourful", quantity, 18.00f));
    }

    // ---- the rule ----

    @Test
    public void convertsWithTheConfiguredRateRoundedHalfUpToCents() {
        assertEquals(new BigDecimal("16.56"), currencies.convert(new BigDecimal("18.00"), "EUR"));
        assertEquals(new BigDecimal("4.59"), currencies.convert(new BigDecimal("4.99"), "EUR"));   // 4.5908
        assertEquals(new BigDecimal("3.94"), currencies.convert(new BigDecimal("4.99"), "GBP"));   // 3.9421
        assertEquals(new BigDecimal("8299.17"), currencies.convert(new BigDecimal("99.99"), "INR"));
        assertEquals(new BigDecimal("18.00"), currencies.convert(new BigDecimal("18"), "USD"));
    }

    @Test
    public void currencyCodesAreNormalisedAndUnknownOnesRefused() {
        assertEquals("USD", currencies.normalise(null));
        assertEquals("USD", currencies.normalise(" "));
        assertEquals("EUR", currencies.normalise(" eur "));
        for (String code : new String[]{"JPY", "US D", "<script>"}) {
            try {
                currencies.normalise(code);
                fail("Expected UnsupportedCurrencyException for " + code);
            } catch (UnsupportedCurrencyException expected) {
                // ok
            }
        }
    }

    @Test
    public void ratesMustBePositiveWithAtMostSixDecimals() {
        for (String bad : new String[]{"0", "-1", "abc", "0.1234567"}) {
            try {
                new CurrencyService(bad, "0.79", "83");
                fail("Expected a refused rate: " + bad);
            } catch (IllegalArgumentException expected) {
                // ok
            }
        }
        assertEquals(new BigDecimal("0.123456"), new CurrencyService("0.123456", "0.79", "83").rate("EUR"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void describesEachCurrencyForTheFrontEnd() {
        Map<String, Object> described = currencies.describe();
        assertEquals("USD", described.get("default"));
        List<Map<String, Object>> list = (List<Map<String, Object>>) described.get("currencies");
        assertEquals(4, list.size());
        assertEquals("INR", list.get(3).get("code"));
        assertEquals("\u20b9", list.get(3).get("symbol"));
        assertEquals("83", list.get(3).get("rate"));
        assertEquals("0.92", list.get(1).get("rate"));
    }

    // ---- pricing in another currency ----

    @Test
    public void euroBasketUsesConvertedUnitPricesAndShipping() {
        Pricing p = pricing().price(NON_MEMBER, colourful(2), null, "EUR");

        assertEquals("EUR", p.getCurrency());
        assertEquals(0.92f, p.getExchangeRate(), DELTA);
        assertEquals(33.12f, p.getSubtotal(), DELTA);   // 2 x 16.56
        assertEquals(4.59f, p.getShipping(), DELTA);
        assertEquals(37.71f, p.getTotal(), DELTA);
    }

    @Test
    public void poundsWithAPercentageCoupon() {
        Pricing p = pricing().price(NON_MEMBER, colourful(1), "SAVE10", "gbp");

        assertEquals(14.22f, p.getSubtotal(), DELTA);
        assertEquals(1.42f, p.getDiscount(), DELTA);
        assertEquals(3.94f, p.getShipping(), DELTA);
        assertEquals(16.74f, p.getTotal(), DELTA);
    }

    @Test
    public void rupeesForAMemberFreeShippingAndTenPercent() {
        Pricing p = pricing().price(MEMBER, Arrays.asList(new Item(null, "holy", 1, 99.99f)), null, "INR");

        assertEquals(8299.17f, p.getSubtotal(), 0.001f);
        assertEquals(829.92f, p.getMemberDiscount(), 0.001f);
        assertEquals(0f, p.getShipping(), DELTA);
        assertEquals(414.17f, p.getShippingDiscount(), 0.001f);
        assertEquals(7469.25f, p.getTotal(), 0.001f);
    }

    @Test
    public void fixedCouponAmountsAndMinimumsAreConvertedToo() {
        // FIVEOFF: $5 off orders of $25 -> EUR 4.60 off orders of EUR 23.00
        Pricing p = pricing().price(NON_MEMBER, colourful(2), "FIVEOFF", "EUR"); // 33.12
        assertEquals(4.60f, p.getDiscount(), DELTA);

        try {
            pricing().price(NON_MEMBER, colourful(1), "FIVEOFF", "EUR");          // 16.56 < 23.00
            fail("Expected InvalidCouponException");
        } catch (InvalidCouponException e) {
            assertEquals("This coupon requires a minimum order of \u20ac23.00.", e.getMessage());
        }
    }

    @Test
    public void usdIsUnchanged() {
        Pricing p = pricing().price(NON_MEMBER, colourful(1), "SAVE10", null);
        assertEquals("USD", p.getCurrency());
        assertEquals(21.19f, p.getTotal(), DELTA);
    }

    @Test
    public void convertedItemsKeepIdsAndQuantities() {
        List<Item> items = pricing().convertItems(Arrays.asList(new Item("i1", "colourful", 3, 18.00f)), "GBP");
        assertEquals(1, items.size());
        assertEquals("colourful", items.get(0).getItemId());
        assertEquals(3, items.get(0).getQuantity());
        assertEquals(14.22f, items.get(0).getUnitPrice(), DELTA);
    }

    @Test(expected = UnsupportedCurrencyException.class)
    public void anUnsupportedCurrencyIsRefusedBeforePricing() {
        pricing().price(NON_MEMBER, colourful(1), null, "JPY");
    }

    @Test(expected = InvalidBasketException.class)
    public void invalidLinesAreStillRefusedInAnyCurrency() {
        pricing().price(NON_MEMBER, Arrays.asList(new Item(null, "x", -3, 18f)), null, "EUR");
    }
}
