package works.weave.socks.orders.controllers;

import org.junit.Test;
import works.weave.socks.orders.services.CouponService;
import works.weave.socks.orders.services.MembershipService;
import works.weave.socks.orders.services.PricingService;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;

/**
 * Order total arithmetic (moved from OrdersController to PricingService): non-member, no coupon.
 * Coupon and member cases are in UnitPricingService.
 */
public class UnitOrderTotal {
    private static final float DELTA = 0.0001f;

    private final PricingService pricing =
            new PricingService(mock(MembershipService.class), mock(CouponService.class));

    @Test
    public void totalWithoutDiscountIsSubtotalPlusShipping() {
        assertEquals(24.98f, pricing.price(false, 19.99f, null).getTotal(), DELTA);
    }

    @Test
    public void shippingIsTheStandardRate() {
        assertEquals(PricingService.SHIPPING, pricing.price(false, 10f, null).getShipping(), DELTA);
    }

    @Test
    public void emptyCartStillPaysShipping() {
        assertEquals(PricingService.SHIPPING, pricing.price(false, 0f, null).getTotal(), DELTA);
    }

    @Test
    public void floatNoiseInSubtotalIsRoundedToCents() {
        assertEquals(29.99f, pricing.price(false, 24.999998f, null).getTotal(), DELTA);
    }
}
