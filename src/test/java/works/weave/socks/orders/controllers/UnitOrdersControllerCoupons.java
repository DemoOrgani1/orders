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
import works.weave.socks.orders.services.CheckoutOrders;
import works.weave.socks.orders.services.CouponService;
import works.weave.socks.orders.services.InvalidBasketException;
import works.weave.socks.orders.services.InvalidCouponException;
import works.weave.socks.orders.services.MembershipService;
import works.weave.socks.orders.services.PricingService;
import works.weave.socks.orders.services.OutOfStockException;
import works.weave.socks.orders.services.ReservationService;
import works.weave.socks.orders.services.StockUnavailableException;
import org.mockito.InOrder;
import works.weave.socks.orders.values.DiscountType;
import works.weave.socks.orders.values.PaymentRequest;
import works.weave.socks.orders.values.PaymentResponse;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;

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
    private CheckoutOrders checkout;
    private CouponRepository coupons;
    private MembershipService memberships;
    private ReservationService stock;
    private OrdersController controller;

    private void customerIsPremium() {
        when(memberships.isPremium("57a98d98e4b00679b4a830af")).thenReturn(true);
    }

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
        checkout = CheckoutOrdersStub.backedBy(orders);
        ReflectionTestUtils.setField(controller, "checkoutOrders", checkout);
        when(coupons.findByCode("BIGOFF"))
                .thenReturn(new Coupon("BIGOFF", DiscountType.FIXED, 100f, 0f, null, true));
        memberships = mock(MembershipService.class);
        ReflectionTestUtils.setField(controller, "pricingService", new PricingService(memberships,
                new CouponService(coupons, Clock.fixed(Instant.parse("2026-06-01T12:00:00Z"), ZoneOffset.UTC))));
        ReflectionTestUtils.setField(controller, "timeout", 5L);
        stock = mock(ReservationService.class);
        when(stock.reserve(any(List.class))).thenReturn("res-1");
        ReflectionTestUtils.setField(controller, "reservationService", stock);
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
        // the pending order is cancelled with the coupon's own message
        verify(checkout).fail(anyString(), contains("minimum order of $25.00"));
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

    // ---- Premium membership ----

    @Test
    public void memberOrderGetsTenPercentOffAndFreeShipping() {
        customerIsPremium();

        CustomerOrder saved = controller.newOrder(order(null));

        // $20.00 - $2.00, no shipping
        assertEquals(18.00f, chargedAmount(), DELTA);
        assertTrue(saved.isPremium());
        assertEquals(20.00f, saved.getSubtotal(), DELTA);
        assertEquals(2.00f, saved.getMemberDiscount(), DELTA);
        assertEquals(0f, saved.getShipping(), DELTA);
        assertEquals(4.99f, saved.getShippingDiscount(), DELTA);
        assertEquals(18.00f, saved.getTotal(), DELTA);
    }

    @Test
    public void memberCouponStacksOnTheReducedSubtotal() {
        customerIsPremium();

        CustomerOrder saved = controller.newOrder(order("save10"));

        // 20.00 - 2.00 = 18.00, SAVE10 takes 1.80
        assertEquals(16.20f, chargedAmount(), DELTA);
        assertEquals(2.00f, saved.getMemberDiscount(), DELTA);
        assertEquals(1.80f, saved.getDiscount(), DELTA);
        assertEquals("SAVE10", saved.getCouponCode());
    }

    @Test
    public void nonMemberOrderRecordsNoPremiumSavings() {
        CustomerOrder saved = controller.newOrder(order(null));

        assertFalse(saved.isPremium());
        assertEquals(0f, saved.getMemberDiscount(), DELTA);
        assertEquals(0f, saved.getShippingDiscount(), DELTA);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void zeroTotalSkipsPaymentButStillSavesTheOrder() {
        customerIsPremium();

        CustomerOrder saved = controller.newOrder(order("BIGOFF"));

        assertEquals(0f, saved.getTotal(), DELTA);
        verify(async, never()).postResource(eq(config.getPaymentUri()), any(), any(ParameterizedTypeReference.class));
        verify(orders).save(saved);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void checkoutDoesNotShipTheOrderIsConfirmedUntilDispatch() {
        CustomerOrder saved = controller.newOrder(order(null));

        assertEquals("CONFIRMED", saved.getStatus());
        assertNotNull(saved.getConfirmedAt());
        assertNull(saved.getShipment());
        verify(async, never()).postResource(eq(config.getShippingUri()), any(), any(ParameterizedTypeReference.class));
    }

    @Test
    public void memberCouponQuoteUsesTheReducedSubtotal() {
        customerIsPremium();
        CouponQuoteRequest request = new CouponQuoteRequest();
        request.code = "SAVE10";
        request.items = ITEMS;
        request.customerId = "57a98d98e4b00679b4a830af";

        CouponQuoteResponse quote = controller.quoteCoupon(request);

        assertTrue(quote.premium);
        assertEquals(2.00f, quote.memberDiscount, DELTA);
        assertEquals(1.80f, quote.discount, DELTA);
        assertEquals(0f, quote.shipping, DELTA);
        assertEquals(16.20f, quote.total, DELTA);
        assertEquals(8.79f, quote.savings, DELTA);
    }

    // ---- Currencies ----

    @Test
    @SuppressWarnings("unchecked")
    public void orderInPoundsIsPricedChargedAndRecordedInPounds() {
        NewOrderResource resource = order("SAVE10");
        resource.currency = "gbp";

        CustomerOrder saved = controller.newOrder(resource);

        // 2 x $10.00 -> 2 x £7.90 = 15.80; SAVE10 1.58; shipping £3.94 -> 18.16
        ArgumentCaptor<Object> body = ArgumentCaptor.forClass(Object.class);
        verify(async).postResource(eq(config.getPaymentUri()), body.capture(), any(ParameterizedTypeReference.class));
        PaymentRequest charged = (PaymentRequest) body.getValue();
        assertEquals(18.16f, charged.getAmount(), DELTA);
        assertEquals("GBP", charged.getCurrency());
        assertEquals(0.79f, charged.getExchangeRate(), DELTA);

        assertEquals("GBP", saved.getCurrency());
        assertEquals(0.79f, saved.getExchangeRate(), DELTA);
        assertEquals(15.80f, saved.getSubtotal(), DELTA);
        assertEquals(1.58f, saved.getDiscount(), DELTA);
        assertEquals(3.94f, saved.getShipping(), DELTA);
        assertEquals(18.16f, saved.getTotal(), DELTA);
        Item line = saved.getItems().iterator().next();
        assertEquals(7.90f, line.getUnitPrice(), DELTA);   // the price as charged, not the USD catalogue price
        assertEquals(2, line.getQuantity());
    }

    @Test
    public void usdOrdersRecordUsd() {
        CustomerOrder saved = controller.newOrder(order(null));
        assertEquals("USD", saved.getCurrency());
        assertEquals(1f, saved.getExchangeRate(), DELTA);
        assertEquals(10.00f, saved.getItems().iterator().next().getUnitPrice(), DELTA);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void anUnsupportedCurrencyIsRefusedBeforeStockOrPayment() {
        NewOrderResource resource = order(null);
        resource.currency = "JPY";
        try {
            controller.newOrder(resource);
            fail("Expected UnsupportedCurrencyException");
        } catch (works.weave.socks.orders.services.UnsupportedCurrencyException expected) {
            // ok
        }
        verify(stock, never()).reserve(any(List.class));
        verify(async, never()).postResource(any(URI.class), any(), any(ParameterizedTypeReference.class));
    }

    @Test
    public void couponQuoteInEuros() {
        CouponQuoteRequest request = new CouponQuoteRequest();
        request.code = "SAVE10";
        request.items = ITEMS;
        request.currency = "EUR";

        CouponQuoteResponse quote = controller.quoteCoupon(request);

        // 2 x €9.20 = 18.40; 10% = 1.84; shipping €4.59
        assertEquals("EUR", quote.currency);
        assertEquals(18.40f, quote.subtotal, DELTA);
        assertEquals(1.84f, quote.discount, DELTA);
        assertEquals(4.59f, quote.shipping, DELTA);
        assertEquals(21.15f, quote.total, DELTA);
    }

    // ---- Stock ----

    @Test
    @SuppressWarnings("unchecked")
    public void stockIsReservedBeforePaymentAndKeptWhenTheOrderIsPlaced() {
        CustomerOrder saved = controller.newOrder(order(null));

        InOrder inOrder = inOrder(checkout, stock, async, orders);
        inOrder.verify(checkout).pending(any(CustomerOrder.class)); // the order exists, PENDING, before anything else
        inOrder.verify(stock).reserve(any(List.class));
        inOrder.verify(async).postResource(eq(config.getPaymentUri()), any(), any(ParameterizedTypeReference.class));
        inOrder.verify(orders).save(any(CustomerOrder.class));
        inOrder.verify(stock).placed("res-1");
        assertEquals("res-1", saved.getReservationId());
        verify(stock, never()).abandon(anyString(), any(List.class));
        verify(checkout, never()).fail(anyString(), anyString());
    }

    @Test
    public void thePendingOrderCarriesNoReservationOrPointsUntilConfirmed() {
        ArgumentCaptor<CustomerOrder> pending = ArgumentCaptor.forClass(CustomerOrder.class);

        CustomerOrder saved = controller.newOrder(order(null));

        verify(checkout).pending(pending.capture());
        assertEquals(saved.getId(), pending.getValue().getId());
        assertEquals("57a98d98e4b00679b4a830af", pending.getValue().getCustomerId());
        assertNotNull(pending.getValue().getDate());
        assertEquals("USD", pending.getValue().getCurrency());
        // so the stock and loyalty reconcilers treat it as "not placed" until it is confirmed
        assertNull(pending.getValue().getReservationId());
        assertNull(pending.getValue().getPointsAwarded());
        assertEquals(0L, pending.getValue().getPointsRedeemed());
        assertEquals("res-1", saved.getReservationId());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void stockUnavailableRefusesTheOrderAndLeavesTheReservationToTheReconciler() {
        doThrow(new StockUnavailableException("Stock could not be checked right now.", null))
                .when(stock).reserve(any(List.class));
        try {
            controller.newOrder(order(null));
            fail("Expected StockUnavailableException");
        } catch (StockUnavailableException expected) {
            // ok
        }
        verify(async, never()).postResource(any(URI.class), any(), any(ParameterizedTypeReference.class));
        verify(orders, never()).save(any(CustomerOrder.class));
        verify(checkout).fail(anyString(), eq("A service was unavailable"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void outOfStockRefusesTheOrderWithoutChargingShippingOrSaving() {
        doThrow(new OutOfStockException("Holy is out of stock.")).when(stock).reserve(any(List.class));
        try {
            controller.newOrder(order(null));
            fail("Expected OutOfStockException");
        } catch (OutOfStockException expected) {
            assertEquals("Holy is out of stock.", expected.getMessage());
        }
        verify(async, never()).postResource(any(URI.class), any(), any(ParameterizedTypeReference.class));
        verify(orders, never()).save(any(CustomerOrder.class));
        verify(stock, never()).abandon(anyString(), any(List.class)); // nothing was reserved
        verify(checkout).fail(anyString(), eq("Holy is out of stock."));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void declinedPaymentPutsTheStockBack() {
        doReturn(new AsyncResult<>(new PaymentResponse(false, "Payment declined"))).when(async)
                .postResource(eq(config.getPaymentUri()), any(), any(ParameterizedTypeReference.class));
        try {
            controller.newOrder(order(null));
            fail("Expected PaymentDeclinedException");
        } catch (IllegalStateException expected) {
            assertEquals("Payment declined", expected.getMessage());
        }
        verify(stock).abandon(eq("res-1"), any(List.class));
        verify(stock, never()).placed(anyString());
        verify(orders, never()).save(any(CustomerOrder.class));
        verify(checkout).fail(anyString(), eq("Payment declined"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void aDeclineReasonFromPaymentIsNotShownAsTheCancelReason() {
        // payment's own message is not written for shoppers; the order just says it was declined
        doReturn(new AsyncResult<>(new PaymentResponse(false, "Payment declined: amount exceeds 100.00"))).when(async)
                .postResource(eq(config.getPaymentUri()), any(), any(ParameterizedTypeReference.class));
        try {
            controller.newOrder(order(null));
            fail("Expected PaymentDeclinedException");
        } catch (IllegalStateException expected) {
            // ok: the HTTP answer is unchanged
        }
        verify(checkout).fail(anyString(), eq("Payment declined"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void failedSavePutsTheStockBack() {
        when(orders.save(any(CustomerOrder.class))).thenThrow(new RuntimeException("db down"));
        try {
            controller.newOrder(order(null));
            fail("Expected the save failure");
        } catch (RuntimeException expected) {
            // ok
        }
        verify(stock).abandon(eq("res-1"), any(List.class));
        verify(checkout).fail(anyString(), eq("A service was unavailable"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void invalidCouponNeverReservesStock() {
        try {
            controller.newOrder(order("NOPE"));
            fail("Expected InvalidCouponException");
        } catch (InvalidCouponException expected) {
            // ok
        }
        verify(stock, never()).reserve(any(List.class));
    }

    // ---- Invalid baskets never ship unpaid ----

    @SuppressWarnings("unchecked")
    private void basketIs(Item... items) throws Exception {
        doReturn(new AsyncResult<>(Arrays.asList(items))).when(async)
                .getDataList(eq(ITEMS), any(ParameterizedTypeReference.class));
    }

    @SuppressWarnings("unchecked")
    private void assertNothingChargedShippedOrSaved() {
        verify(async, never()).postResource(any(URI.class), any(), any(ParameterizedTypeReference.class));
        verify(orders, never()).save(any(CustomerOrder.class));
    }

    @Test
    public void negativeQuantityBasketIsRefusedBeforePaymentAndShipping() throws Exception {
        customerIsPremium();
        // Holy ($99.99) plus 20 x -$7.99 would price to 0 and previously skipped payment.
        basketIs(new Item(null, "holy", 1, 99.99f), new Item(null, "nerd-leg", -20, 7.99f));
        try {
            controller.newOrder(order(null));
            fail("Expected InvalidBasketException");
        } catch (InvalidBasketException expected) {
            // ok
        }
        assertNothingChargedShippedOrSaved();
    }

    @Test
    public void emptyBasketIsRefusedBeforePaymentAndShipping() throws Exception {
        customerIsPremium();
        basketIs();
        try {
            controller.newOrder(order(null));
            fail("Expected InvalidBasketException");
        } catch (InvalidBasketException expected) {
            assertEquals("Your basket is empty.", expected.getMessage());
        }
        assertNothingChargedShippedOrSaved();
    }

    @Test(expected = InvalidCouponException.class)
    public void quoteRequiresACode() {
        CouponQuoteRequest request = new CouponQuoteRequest();
        request.code = "  ";
        request.items = ITEMS;

        controller.quoteCoupon(request);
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
