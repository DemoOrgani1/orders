package works.weave.socks.orders.services;

import org.junit.Before;
import org.junit.Test;
import works.weave.socks.orders.entities.Coupon;
import works.weave.socks.orders.repositories.CouponRepository;
import works.weave.socks.orders.values.CouponQuote;
import works.weave.socks.orders.values.DiscountType;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Matchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class UnitCouponService {
    private static final float DELTA = 0.0001f;
    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");

    private CouponRepository repository;
    private CouponService service;

    @Before
    public void setUp() {
        repository = mock(CouponRepository.class);
        service = new CouponService(repository, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    // ---- helpers ----

    private Coupon stub(String code, DiscountType type, float value, float minimum, Date expiresAt, boolean active) {
        Coupon coupon = new Coupon(code, type, value, minimum, expiresAt, active);
        when(repository.findByCode(code)).thenReturn(coupon);
        return coupon;
    }

    private Coupon stubActive(String code, DiscountType type, float value) {
        return stub(code, type, value, 0f, null, true);
    }

    private String expectInvalid(String code, float subtotal) {
        try {
            service.quote(code, subtotal);
            fail("Expected InvalidCouponException for code " + code + " and subtotal " + subtotal);
            return null;
        } catch (InvalidCouponException e) {
            return e.getMessage();
        }
    }

    private static void assertContains(String expectedPart, String actual) {
        assertTrue("Expected message to contain '" + expectedPart + "' but was '" + actual + "'",
                actual != null && actual.contains(expectedPart));
    }

    // ---- code normalisation and blank input ----

    @Test
    public void codeIsTrimmedAndUpperCasedBeforeLookup() {
        stubActive("SAVE10", DiscountType.PERCENTAGE, 10f);

        CouponQuote quote = service.quote("  save10 ", 50f);

        verify(repository).findByCode("SAVE10");
        assertEquals("SAVE10", quote.getCode());
    }

    @Test
    public void nullCodeIsRejectedWithoutLookup() {
        assertEquals("Please enter a coupon code.", expectInvalid(null, 50f));
        verify(repository, never()).findByCode(anyString());
    }

    @Test
    public void emptyCodeIsRejectedWithoutLookup() {
        assertEquals("Please enter a coupon code.", expectInvalid("", 50f));
        verify(repository, never()).findByCode(anyString());
    }

    @Test
    public void whitespaceOnlyCodeIsRejectedWithoutLookup() {
        assertEquals("Please enter a coupon code.", expectInvalid("   \t ", 50f));
        verify(repository, never()).findByCode(anyString());
    }

    // ---- unusable coupons ----

    @Test
    public void unknownCodeIsRejected() {
        when(repository.findByCode("NOPE")).thenReturn(null);

        String message = expectInvalid("nope", 50f);

        assertContains("is not valid", message);
    }

    @Test
    public void rejectionMessageDoesNotEchoTheCode() {
        // The code is shopper input and the message is shown in the page.
        String message = expectInvalid("<img src=x onerror=alert(1)>", 50f);

        assertEquals("This coupon is not valid.", message);
    }

    @Test
    public void inactiveCouponIsRejected() {
        stub("OLD", DiscountType.FIXED, 5f, 0f, null, false);

        assertContains("is not valid", expectInvalid("OLD", 50f));
    }

    @Test
    public void couponWithNullTypeIsRejected() {
        stub("BROKEN", null, 5f, 0f, null, true);

        assertContains("is not valid", expectInvalid("BROKEN", 50f));
    }

    // ---- expiry ----

    @Test
    public void couponWithoutExpiryNeverExpires() {
        stub("FOREVER", DiscountType.FIXED, 5f, 0f, null, true);

        assertEquals(5.00f, service.quote("FOREVER", 50f).getDiscount(), DELTA);
    }

    @Test
    public void couponExpiredOneMillisecondAgoIsRejected() {
        stub("GONE", DiscountType.FIXED, 5f, 0f, Date.from(NOW.minusMillis(1)), true);

        assertContains("has expired", expectInvalid("GONE", 50f));
    }

    @Test
    public void couponExpiringExactlyNowIsStillValid() {
        stub("EDGE", DiscountType.FIXED, 5f, 0f, Date.from(NOW), true);

        assertEquals(5.00f, service.quote("EDGE", 50f).getDiscount(), DELTA);
    }

    @Test
    public void couponExpiringInTheFutureIsValid() {
        stub("LATER", DiscountType.FIXED, 5f, 0f, Date.from(NOW.plusSeconds(3600)), true);

        assertEquals(5.00f, service.quote("LATER", 50f).getDiscount(), DELTA);
    }

    // ---- minimum order ----

    @Test
    public void subtotalExactlyAtMinimumIsAccepted() {
        stub("MIN25", DiscountType.FIXED, 5f, 25f, null, true);

        CouponQuote quote = service.quote("MIN25", 25.00f);

        assertEquals(25.00f, quote.getSubtotal(), DELTA);
        assertEquals(5.00f, quote.getDiscount(), DELTA);
    }

    @Test
    public void subtotalOneCentBelowMinimumIsRejected() {
        stub("MIN25", DiscountType.FIXED, 5f, 25f, null, true);

        assertContains("minimum order of $25.00", expectInvalid("MIN25", 24.99f));
    }

    @Test
    public void subtotalWithFloatNoiseJustUnderMinimumRoundsToCentsAndIsAccepted() {
        // 24.999998f is what float arithmetic can produce for a 25.00 basket; it rounds to 25.00.
        stub("MIN25", DiscountType.FIXED, 5f, 25f, null, true);

        CouponQuote quote = service.quote("MIN25", 24.999998f);

        assertEquals(25.00f, quote.getSubtotal(), DELTA);
        assertEquals(5.00f, quote.getDiscount(), DELTA);
    }

    // ---- percentage discounts ----

    @Test
    public void percentageDiscountIsRoundedHalfUpToCents() {
        stubActive("TEN", DiscountType.PERCENTAGE, 10f);

        CouponQuote quote = service.quote("TEN", 19.99f); // 1.999 -> 2.00

        assertEquals(2.00f, quote.getDiscount(), DELTA);
        assertEquals(19.99f, quote.getSubtotal(), DELTA);
        assertEquals(DiscountType.PERCENTAGE, quote.getType());
        assertEquals(10f, quote.getValue(), DELTA);
    }

    @Test
    public void percentageDiscountExactHalfCentRoundsUp() {
        stubActive("FIFTEEN", DiscountType.PERCENTAGE, 15f);

        assertEquals(5.00f, service.quote("FIFTEEN", 33.33f).getDiscount(), DELTA); // 4.9995 -> 5.00
    }

    @Test
    public void hundredPercentDiscountIsWholeSubtotal() {
        stubActive("FREE", DiscountType.PERCENTAGE, 100f);

        assertEquals(42.50f, service.quote("FREE", 42.50f).getDiscount(), DELTA);
    }

    // ---- fixed discounts ----

    @Test
    public void fixedDiscountIsTakenOffSubtotal() {
        stubActive("FIVEOFF", DiscountType.FIXED, 5f);

        CouponQuote quote = service.quote("FIVEOFF", 30f);

        assertEquals(5.00f, quote.getDiscount(), DELTA);
        assertEquals(DiscountType.FIXED, quote.getType());
    }

    @Test
    public void fixedDiscountIsCappedAtSubtotal() {
        stubActive("FIVEOFF", DiscountType.FIXED, 5f);

        assertEquals(3.50f, service.quote("FIVEOFF", 3.50f).getDiscount(), DELTA);
    }

    @Test
    public void fixedDiscountIsRoundedToCents() {
        stubActive("ODD", DiscountType.FIXED, 2.005f);

        assertEquals(2.01f, service.quote("ODD", 10f).getDiscount(), DELTA);
    }

    @Test
    public void zeroSubtotalGivesZeroDiscount() {
        stubActive("FIVEOFF", DiscountType.FIXED, 5f);

        assertEquals(0f, service.quote("FIVEOFF", 0f).getDiscount(), DELTA);
    }
}
