package works.weave.socks.orders.controllers;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.hateoas.Link;
import org.springframework.hateoas.Resource;
import org.springframework.hateoas.mvc.TypeReferences;
import org.springframework.scheduling.annotation.AsyncResult;
import org.springframework.test.util.ReflectionTestUtils;
import works.weave.socks.orders.config.OrdersConfigurationProperties;
import works.weave.socks.orders.entities.*;
import works.weave.socks.orders.repositories.CouponRepository;
import works.weave.socks.orders.repositories.CustomerOrderRepository;
import works.weave.socks.orders.resources.CouponQuoteRequest;
import works.weave.socks.orders.resources.CouponQuoteResponse;
import works.weave.socks.orders.resources.NewOrderResource;
import works.weave.socks.orders.services.AsyncGetService;
import works.weave.socks.orders.services.CouponService;
import works.weave.socks.orders.services.InvalidCouponException;
import works.weave.socks.orders.values.DiscountType;
import works.weave.socks.orders.values.PaymentRequest;
import works.weave.socks.orders.values.PaymentResponse;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;

import static org.junit.Assert.*;
import static org.mockito.AdditionalAnswers.returnsFirstArg;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.*;

/**
 * Checkout with and without coupons: the amount sent to payment, the fields saved on the order,
 * and that an invalid coupon stops the order before payment or shipping is called.
 */
public class UnitOrdersControllerCoupons {
    private static final float DELTA = 0.0001f;
    private static final URI CUSTOMER = URI.create("http://user/customers/57a98d98e4b00679b4a830af");
    private static final URI ADDRESS = URI.create("http://user/addresses/1");
    private static final URI CARD = URI.create("http://user/cards/1");
    private static final URI ITEMS = URI.create("http://carts/carts/57a98d98e4b00679b4a830af/items");

    private final OrdersConfigurationProperties config = new OrdersConfigurationProperties();
    private AsyncGetService async;
    private CustomerOrderRepository orders;
    private CouponRepository coupons;
    private OrdersController controller;

    @Before
    @SuppressWarnings("unchecked")
    public void setUp() throws Exception {
        async = mock(AsyncGetService.class);
        orders = mock(CustomerOrderRepository.class);
        coupons = mock(CouponRepository.class);
        when(orders.save(any(CustomerOrder.class))).thenAnswer(returnsFirstArg());
        when(coupons.findByCode("SAVE10"))
                .thenReturn(new Coupon("SAVE10", DiscountType.PERCENTAGE, 10f, 0f, null, true));
        when(coupons.findByCode("FIVEOFF"))
                .thenReturn(new Coupon("FIVEOFF", DiscountType.FIXED, 5f, 25f, null, true));

        doReturn(new AsyncResult<>(new Resource<>(new Address()))).when(async)
                .getResource(eq(ADDRESS), any(TypeReferences.ResourceType.class));
        doReturn(new AsyncResult<>(new Resource<>(new Card()))).when(async)
                .getResource(eq(CARD), any(TypeReferences.ResourceType.class));
        doReturn(new AsyncResult<>(new Resource<>(new Customer(), new Link(CUSTOMER.toString())))).when(async)
                .getResource(eq(CUSTOMER), any(TypeReferences.ResourceType.class));
        // Two pairs of socks at $10.00: subtotal $20.00.
        doReturn(new AsyncResult<>(Arrays.asList(new Item(null, "sock", 2, 10.00f)))).when(async)
                .getDataList(eq(ITEMS), any(ParameterizedTypeReference.class));
        doReturn(new AsyncResult<>(new PaymentResponse(true, "ok"))).when(async)
                .postResource(eq(config.getPaymentUri()), any(), any(ParameterizedTypeReference.class));
        doReturn(new AsyncResult<>(new Shipment("ship-1"))).when(async)
                .postResource(eq(config.getShippingUri()), any(), any(ParameterizedTypeReference.class));

        controller = new OrdersController();
        ReflectionTestUtils.setField(controller, "config", config);
        ReflectionTestUtils.setField(controller, "asyncGetService", async);
        ReflectionTestUtils.setField(controller, "customerOrderRepository", orders);
        ReflectionTestUtils.setField(controller, "couponService",
                new CouponService(coupons, Clock.fixed(Instant.parse("2026-06-01T12:00:00Z"), ZoneOffset.UTC)));
        ReflectionTestUtils.setField(controller, "timeout", 5L);
    }

    private static NewOrderResource order(String coupon) {
        NewOrderResource resource = new NewOrderResource();
        resource.customer = CUSTOMER;
        resource.address = ADDRESS;
        resource.card = CARD;
        resource.items = ITEMS;
        resource.coupon = coupon;
        return resource;
    }

    @SuppressWarnings("unchecked")
    private float chargedAmount() {
        ArgumentCaptor<Object> body = ArgumentCaptor.forClass(Object.class);
        verify(async).postResource(eq(config.getPaymentUri()), body.capture(), any(ParameterizedTypeReference.class));
        return ((PaymentRequest) body.getValue()).getAmount();
    }

    @Test
    public void orderWithoutCouponChargesSubtotalPlusShipping() {
        CustomerOrder saved = controller.newOrder(order(null));

        assertEquals(24.99f, chargedAmount(), DELTA);
        assertEquals(24.99f, saved.getTotal(), DELTA);
        assertEquals(20.00f, saved.getSubtotal(), DELTA);
        assertEquals(4.99f, saved.getShipping(), DELTA);
        assertEquals(0f, saved.getDiscount(), DELTA);
        assertNull(saved.getCouponCode());
    }

    @Test
    public void blankCouponIsTreatedAsNoCoupon() {
        CustomerOrder saved = controller.newOrder(order("   "));

        assertEquals(24.99f, chargedAmount(), DELTA);
        assertNull(saved.getCouponCode());
    }

    @Test
    public void validCouponIsChargedAndRecordedOnTheOrder() {
        CustomerOrder saved = controller.newOrder(order("save10"));

        assertEquals(22.99f, chargedAmount(), DELTA);
        assertEquals(22.99f, saved.getTotal(), DELTA);
        assertEquals(20.00f, saved.getSubtotal(), DELTA);
        assertEquals(4.99f, saved.getShipping(), DELTA);
        assertEquals(2.00f, saved.getDiscount(), DELTA);
        assertEquals("SAVE10", saved.getCouponCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void invalidCouponStopsTheOrderBeforePaymentOrShipping() {
        try {
            controller.newOrder(order("FIVEOFF")); // $20 is under FIVEOFF's $25 minimum
            fail("Expected InvalidCouponException");
        } catch (InvalidCouponException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("minimum order of $25.00"));
        }
        verify(async, never()).postResource(any(URI.class), any(), any(ParameterizedTypeReference.class));
        verify(orders, never()).save(any(CustomerOrder.class));
    }

    @Test
    public void quoteUsesTheSameArithmeticAsCheckout() {
        CouponQuoteRequest request = new CouponQuoteRequest();
        request.code = "save10";
        request.items = ITEMS;

        CouponQuoteResponse quote = controller.quoteCoupon(request);

        assertEquals("SAVE10", quote.code);
        assertEquals(DiscountType.PERCENTAGE, quote.type);
        assertEquals(20.00f, quote.subtotal, DELTA);
        assertEquals(2.00f, quote.discount, DELTA);
        assertEquals(4.99f, quote.shipping, DELTA);
        assertEquals(22.99f, quote.total, DELTA);
    }

    @Test(expected = InvalidCouponException.class)
    public void quoteRejectsAnInvalidCoupon() {
        CouponQuoteRequest request = new CouponQuoteRequest();
        request.code = "NOPE";
        request.items = ITEMS;

        controller.quoteCoupon(request);
    }

    @Test(expected = IllegalStateException.class)
    public void quoteRequiresItems() {
        CouponQuoteRequest request = new CouponQuoteRequest();
        request.code = "SAVE10";

        controller.quoteCoupon(request);
    }
}
