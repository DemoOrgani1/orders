package works.weave.socks.orders.controllers;

import org.junit.Before;
import org.junit.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.scheduling.annotation.AsyncResult;
import org.springframework.test.util.ReflectionTestUtils;
import works.weave.socks.orders.entities.Coupon;
import works.weave.socks.orders.entities.Item;
import works.weave.socks.orders.repositories.CouponRepository;
import works.weave.socks.orders.resources.PricingQuoteRequest;
import works.weave.socks.orders.services.*;
import works.weave.socks.orders.values.DiscountType;
import works.weave.socks.orders.values.Pricing;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.*;

public class UnitPricingController {
    private static final float DELTA = 0.0001f;
    private static final URI ITEMS = URI.create("http://carts/carts/cust-1/items");

    private AsyncGetService async;
    private MembershipService memberships;
    private PricingController controller;

    @Before
    public void setUp() {
        async = mock(AsyncGetService.class);
        memberships = mock(MembershipService.class);
        CouponRepository coupons = mock(CouponRepository.class);
        when(coupons.findByCode("FIVEOFF"))
                .thenReturn(new Coupon("FIVEOFF", DiscountType.FIXED, 5f, 25f, null, true));
        controller = new PricingController();
        ReflectionTestUtils.setField(controller, "asyncGetService", async);
        ReflectionTestUtils.setField(controller, "pricingService", new PricingService(memberships,
                new CouponService(coupons, Clock.fixed(Instant.parse("2026-12-21T10:00:00Z"), ZoneOffset.UTC))));
        ReflectionTestUtils.setField(controller, "timeout", 5L);
    }

    @SuppressWarnings("unchecked")
    private void basketIs(Item... items) throws Exception {
        List<Item> list = Arrays.asList(items);
        doReturn(new AsyncResult<>(list)).when(async).getDataList(eq(ITEMS), any(ParameterizedTypeReference.class));
    }

    private static PricingQuoteRequest request(String customerId, String coupon) {
        PricingQuoteRequest request = new PricingQuoteRequest();
        request.customerId = customerId;
        request.items = ITEMS;
        request.coupon = coupon;
        return request;
    }

    @Test(expected = BadRequestException.class)
    public void itemsAreRequired() {
        controller.quote(new PricingQuoteRequest());
    }

    @Test
    public void missingCustomerIsPricedAsANonMember() throws Exception {
        basketIs(new Item(null, "colourful", 1, 18f));

        Pricing pricing = controller.quote(request(null, null));

        assertFalse(pricing.isPremium());
        assertEquals(22.99f, pricing.getTotal(), DELTA);
    }

    @Test
    public void memberIsPricedWithDiscountAndFreeShipping() throws Exception {
        when(memberships.isPremium("cust-1")).thenReturn(true);
        basketIs(new Item(null, "colourful", 1, 18f));

        Pricing pricing = controller.quote(request("cust-1", null));

        assertTrue(pricing.isPremium());
        assertEquals(16.20f, pricing.getTotal(), DELTA);
    }

    @Test(expected = InvalidCouponException.class)
    public void refusedCouponIsA406() throws Exception {
        basketIs(new Item(null, "colourful", 1, 18f));
        controller.quote(request("cust-1", "FIVEOFF"));
    }

    @Test(expected = InvalidBasketException.class)
    public void invalidBasketIsA406() throws Exception {
        basketIs(new Item(null, "colourful", 1, 18f), new Item(null, "nerd-leg", -20, 7.99f));
        controller.quote(request("cust-1", null));
    }
}
