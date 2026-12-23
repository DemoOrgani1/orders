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
import works.weave.socks.orders.resources.LineItem;
import works.weave.socks.orders.resources.NewOrderResource;
import works.weave.socks.orders.services.*;
import works.weave.socks.orders.values.DiscountType;
import works.weave.socks.orders.values.PaymentRequest;
import works.weave.socks.orders.values.PaymentResponse;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;
import static org.mockito.AdditionalAnswers.returnsFirstArg;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.anyListOf;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.*;

/**
 * "Buy now": an order for socks named in the request (lineItems), priced from the catalogue, with no basket read.
 */
public class UnitOrdersControllerBuyNow {
    private static final float DELTA = 0.0001f;
    private static final String CUSTOMER_ID = "57a98d98e4b00679b4a830af";
    private static final URI CUSTOMER = URI.create("http://user/customers/" + CUSTOMER_ID);
    private static final URI ADDRESS = URI.create("http://user/addresses/1");
    private static final URI CARD = URI.create("http://user/cards/1");
    private static final URI ITEMS = URI.create("http://carts/carts/" + CUSTOMER_ID + "/items");
    private static final String SOCK = "3395a43e-2d88-40de-b95f-e00e1502085b";

    private final OrdersConfigurationProperties config = new OrdersConfigurationProperties();
    private AsyncGetService async;
    private CustomerOrderRepository orders;
    private MembershipService memberships;
    private ReservationService stock;
    private CatalogueService catalogue;
    private OrdersController controller;

    @Before
    @SuppressWarnings("unchecked")
    public void setUp() throws Exception {
        async = mock(AsyncGetService.class);
        orders = mock(CustomerOrderRepository.class);
        CouponRepository coupons = mock(CouponRepository.class);
        when(orders.save(any(CustomerOrder.class))).thenAnswer(returnsFirstArg());
        when(coupons.findByCode("SAVE10"))
                .thenReturn(new Coupon("SAVE10", DiscountType.PERCENTAGE, 10f, 0f, null, true));

        doReturn(new AsyncResult<>(new Resource<>(new Address()))).when(async)
                .getResource(eq(ADDRESS), any(TypeReferences.ResourceType.class));
        doReturn(new AsyncResult<>(new Resource<>(new Card()))).when(async)
                .getResource(eq(CARD), any(TypeReferences.ResourceType.class));
        doReturn(new AsyncResult<>(new Resource<>(new Customer(), new Link(CUSTOMER.toString())))).when(async)
                .getResource(eq(CUSTOMER), any(TypeReferences.ResourceType.class));
        doReturn(new AsyncResult<>(new PaymentResponse(true, "ok"))).when(async)
                .postResource(eq(config.getPaymentUri()), any(), any(ParameterizedTypeReference.class));

        // The catalogue says the sock costs $10.00, whatever the request might claim.
        catalogue = mock(CatalogueService.class);
        when(catalogue.priceLines(anyListOf(LineItem.class))).thenAnswer(invocation -> {
            List<LineItem> lines = (List<LineItem>) invocation.getArguments()[0];
            return Collections.singletonList(new Item(null, lines.get(0).itemId, lines.get(0).quantity, 10.00f));
        });

        controller = new OrdersController();
        ReflectionTestUtils.setField(controller, "config", config);
        ReflectionTestUtils.setField(controller, "asyncGetService", async);
        ReflectionTestUtils.setField(controller, "customerOrderRepository", orders);
        ReflectionTestUtils.setField(controller, "checkoutOrders", CheckoutOrdersStub.backedBy(orders));
        ReflectionTestUtils.setField(controller, "catalogueService", catalogue);
        memberships = mock(MembershipService.class);
        ReflectionTestUtils.setField(controller, "pricingService", new PricingService(memberships,
                new CouponService(coupons, Clock.fixed(Instant.parse("2026-06-01T12:00:00Z"), ZoneOffset.UTC))));
        ReflectionTestUtils.setField(controller, "timeout", 5L);
        stock = mock(ReservationService.class);
        when(stock.reserve(any(List.class))).thenReturn("res-1");
        ReflectionTestUtils.setField(controller, "reservationService", stock);
    }

    private static NewOrderResource buyNow(String itemId, Integer quantity) {
        NewOrderResource resource = new NewOrderResource();
        resource.customer = CUSTOMER;
        resource.address = ADDRESS;
        resource.card = CARD;
        resource.lineItems = Collections.singletonList(new LineItem(itemId, quantity));
        return resource;
    }

    @SuppressWarnings("unchecked")
    private float chargedAmount() {
        ArgumentCaptor<Object> body = ArgumentCaptor.forClass(Object.class);
        verify(async).postResource(eq(config.getPaymentUri()), body.capture(), any(ParameterizedTypeReference.class));
        return ((PaymentRequest) body.getValue()).getAmount();
    }

    @Test
    @SuppressWarnings("unchecked")
    public void buyNowIsPricedFromTheCatalogueAndNeverReadsTheBasket() throws Exception {
        CustomerOrder saved = controller.newOrder(buyNow(SOCK, 2));

        // 2 x $10.00 + $4.99 shipping
        assertEquals(24.99f, chargedAmount(), DELTA);
        assertEquals(20.00f, saved.getSubtotal(), DELTA);
        assertEquals(CUSTOMER_ID, saved.getCustomerId());
        verify(async, never()).getDataList(any(URI.class), any(ParameterizedTypeReference.class));

        ArgumentCaptor<List> reserved = ArgumentCaptor.forClass(List.class);
        verify(stock).reserve(reserved.capture());
        Item line = (Item) reserved.getValue().get(0);
        assertEquals(SOCK, line.getItemId());
        assertEquals(2, line.getQuantity());
        verify(stock).placed("res-1");
    }

    @Test
    public void buyNowGetsPremiumAndTheCoupon() {
        when(memberships.isPremium(CUSTOMER_ID)).thenReturn(true);
        NewOrderResource request = buyNow(SOCK, 3);
        request.coupon = "save10";

        CustomerOrder saved = controller.newOrder(request);

        // $30.00 - $3.00 member = $27.00; SAVE10 takes $2.70; free shipping.
        assertEquals(24.30f, chargedAmount(), DELTA);
        assertTrue(saved.isPremium());
        assertEquals("SAVE10", saved.getCouponCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void basketAndLineItemsTogetherAreRefused() {
        NewOrderResource request = buyNow(SOCK, 1);
        request.items = ITEMS;
        try {
            controller.newOrder(request);
            fail("Expected BadRequestException");
        } catch (BadRequestException e) {
            assertTrue(e.getMessage().contains("not both"));
        }
        verifyZeroInteractions(catalogue, stock);
    }

    @Test
    public void emptyLineItemsAreRefused() {
        NewOrderResource request = buyNow(SOCK, 1);
        request.lineItems = Collections.emptyList();
        assertRefused(request, "at least one sock");
    }

    @Test
    public void quantityBelowOneIsRefused() {
        assertRefused(buyNow(SOCK, 0), "at least 1");
        assertRefused(buyNow(SOCK, -2), "at least 1");
        assertRefused(buyNow(SOCK, null), "at least 1");
    }

    @Test
    public void unsafeSockIdIsRefused() {
        assertRefused(buyNow("../stock/release", 1), "valid id");
        assertRefused(buyNow(null, 1), "valid id");
    }

    @Test
    public void neitherBasketNorLineItemsIsStillAnInvalidOrder() {
        NewOrderResource request = buyNow(SOCK, 1);
        request.lineItems = null;
        try {
            controller.newOrder(request);
            fail("Expected InvalidOrderException");
        } catch (OrdersController.InvalidOrderException e) {
            assertTrue(e.getMessage().contains("requires customer, address, card and items"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void unknownSockStopsTheOrderBeforeStockOrPayment() {
        doThrow(new InvalidBasketException("This sock is no longer available."))
                .when(catalogue).priceLines(anyListOf(LineItem.class));
        try {
            controller.newOrder(buyNow(SOCK, 1));
            fail("Expected InvalidBasketException");
        } catch (InvalidBasketException e) {
            assertEquals("This sock is no longer available.", e.getMessage());
        }
        verifyZeroInteractions(stock);
        verify(async, never()).postResource(any(URI.class), any(), any(ParameterizedTypeReference.class));
        verify(orders, never()).save(any(CustomerOrder.class));
    }

    @SuppressWarnings("unchecked")
    private void assertRefused(NewOrderResource request, String messagePart) {
        try {
            controller.newOrder(request);
            fail("Expected BadRequestException");
        } catch (BadRequestException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(messagePart));
        }
        verify(async, never()).postResource(any(URI.class), any(), any(ParameterizedTypeReference.class));
        verifyZeroInteractions(catalogue, stock);
    }
}
