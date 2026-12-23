package works.weave.socks.orders.controllers;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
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
import works.weave.socks.orders.resources.NewOrderResource;
import works.weave.socks.orders.services.*;
import works.weave.socks.orders.values.PaymentRequest;
import works.weave.socks.orders.values.PaymentResponse;

import java.net.URI;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;
import static org.mockito.AdditionalAnswers.returnsFirstArg;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.anyLong;
import static org.mockito.Matchers.anyString;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.*;

/**
 * Checkout with loyalty points: spent before payment, given back if checkout fails, and the earned points awarded
 * once the order is saved, all under the order's own id.
 */
public class UnitOrdersControllerLoyalty {
    private static final float DELTA = 0.0001f;
    private static final String CUSTOMER_ID = "57a98d98e4b00679b4a830af";
    private static final URI CUSTOMER = URI.create("http://user/customers/" + CUSTOMER_ID);
    private static final URI ADDRESS = URI.create("http://user/addresses/1");
    private static final URI CARD = URI.create("http://user/cards/1");
    private static final URI ITEMS = URI.create("http://carts/carts/" + CUSTOMER_ID + "/items");

    private final OrdersConfigurationProperties config = new OrdersConfigurationProperties();
    private AsyncGetService async;
    private CustomerOrderRepository orders;
    private CheckoutOrders checkout;
    private MembershipService memberships;
    private ReservationService stock;
    private LoyaltyService loyalty;
    private OrderLoyalty orderLoyalty;
    private OrdersController controller;

    @Before
    @SuppressWarnings("unchecked")
    public void setUp() throws Exception {
        async = mock(AsyncGetService.class);
        orders = mock(CustomerOrderRepository.class);
        when(orders.save(any(CustomerOrder.class))).thenAnswer(returnsFirstArg());
        doReturn(new AsyncResult<>(new Resource<>(new Address()))).when(async)
                .getResource(eq(ADDRESS), any(TypeReferences.ResourceType.class));
        doReturn(new AsyncResult<>(new Resource<>(new Card()))).when(async)
                .getResource(eq(CARD), any(TypeReferences.ResourceType.class));
        doReturn(new AsyncResult<>(new Resource<>(new Customer(), new Link(CUSTOMER.toString())))).when(async)
                .getResource(eq(CUSTOMER), any(TypeReferences.ResourceType.class));
        // Two pairs of socks at $10.00: subtotal $20.00.
        doReturn(new AsyncResult<>(Arrays.asList(new Item(null, "sock", 2, 10.00f)))).when(async)
                .getDataList(eq(ITEMS), any(ParameterizedTypeReference.class));
        paymentAnswers(true);

        memberships = mock(MembershipService.class);
        loyalty = mock(LoyaltyService.class);
        when(loyalty.balance(CUSTOMER_ID)).thenReturn(1000L);
        orderLoyalty = mock(OrderLoyalty.class);
        stock = mock(ReservationService.class);
        when(stock.reserve(any(List.class))).thenReturn("res-1");

        controller = new OrdersController();
        ReflectionTestUtils.setField(controller, "config", config);
        ReflectionTestUtils.setField(controller, "asyncGetService", async);
        ReflectionTestUtils.setField(controller, "customerOrderRepository", orders);
        checkout = CheckoutOrdersStub.backedBy(orders);
        ReflectionTestUtils.setField(controller, "checkoutOrders", checkout);
        ReflectionTestUtils.setField(controller, "pricingService", new PricingService(memberships,
                new CouponService(mock(CouponRepository.class)), CurrencyService.defaults(), loyalty));
        ReflectionTestUtils.setField(controller, "timeout", 5L);
        ReflectionTestUtils.setField(controller, "reservationService", stock);
        ReflectionTestUtils.setField(controller, "loyaltyService", loyalty);
        ReflectionTestUtils.setField(controller, "orderLoyalty", orderLoyalty);
    }

    @SuppressWarnings("unchecked")
    private void paymentAnswers(boolean authorised) {
        doReturn(new AsyncResult<>(new PaymentResponse(authorised, authorised ? "ok" : "declined"))).when(async)
                .postResource(eq(config.getPaymentUri()), any(), any(ParameterizedTypeReference.class));
    }

    private static NewOrderResource order(Long points) {
        NewOrderResource resource = new NewOrderResource();
        resource.customer = CUSTOMER;
        resource.address = ADDRESS;
        resource.card = CARD;
        resource.items = ITEMS;
        resource.points = points;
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
    public void pointsAreSpentBeforePaymentUnderTheOrdersOwnIdAndTheRestEarns() {
        CustomerOrder saved = controller.newOrder(order(500L));

        assertNotNull(saved.getId());
        assertEquals(19.99f, chargedAmount(), DELTA); // 20.00 - 5.00 + 4.99
        assertEquals(19.99f, saved.getTotal(), DELTA);
        assertEquals(500L, saved.getPointsRedeemed());
        assertEquals(5.00f, saved.getPointsDiscount(), DELTA);
        assertEquals(15L, saved.getPointsEarned());
        assertEquals(Boolean.FALSE, saved.getPointsAwarded()); // set by OrderLoyalty.award (mocked here)

        InOrder inOrder = inOrder(loyalty, async, orders, orderLoyalty);
        inOrder.verify(loyalty).redeem(CUSTOMER_ID, saved.getId(), 500L);
        inOrder.verify(async).postResource(eq(config.getPaymentUri()), any(), any(ParameterizedTypeReference.class));
        inOrder.verify(orders).save(saved);
        inOrder.verify(loyalty).settleRedeemed(saved.getId());
        inOrder.verify(orderLoyalty).awardQuietly(saved);
        verify(loyalty, never()).returnRedeemed(anyString(), anyString());
    }

    @Test
    public void withoutPointsNothingIsSpentAndWholeDollarsAreEarned() {
        CustomerOrder saved = controller.newOrder(order(null));

        assertEquals(24.99f, chargedAmount(), DELTA);
        assertEquals(0L, saved.getPointsRedeemed());
        assertEquals(20L, saved.getPointsEarned());
        verify(loyalty, never()).redeem(anyString(), anyString(), anyLong());
        verify(orderLoyalty).awardQuietly(saved);
    }

    @Test
    public void aDeclinedPaymentGivesThePointsBackForThatOrderAndAwardsNothing() {
        paymentAnswers(false);
        ArgumentCaptor<String> orderId = ArgumentCaptor.forClass(String.class);

        try {
            controller.newOrder(order(500L));
            fail("expected the payment to be declined");
        } catch (OrdersController.PaymentDeclinedException expected) {
            // 406
        }

        verify(loyalty).redeem(eq(CUSTOMER_ID), orderId.capture(), eq(500L));
        verify(loyalty, times(1)).returnRedeemed(CUSTOMER_ID, orderId.getValue());
        verify(orderLoyalty, never()).awardQuietly(any(CustomerOrder.class));
        verify(stock).abandon(eq("res-1"), any(List.class));
        verify(orders, never()).save(any(CustomerOrder.class));
        verify(checkout).fail(orderId.getValue(), "Payment declined");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void pointsNoLongerCoveredRefuseTheOrderBeforePayment() {
        doThrow(new InsufficientPointsException("not enough")).when(loyalty)
                .redeem(anyString(), anyString(), anyLong());

        try {
            controller.newOrder(order(500L));
            fail("expected the points to be refused");
        } catch (InsufficientPointsException expected) {
            // 406
        }

        verify(async, never()).postResource(eq(config.getPaymentUri()), any(), any(ParameterizedTypeReference.class));
        verify(stock).abandon(eq("res-1"), any(List.class));
        verify(orders, never()).save(any(CustomerOrder.class));
        verify(checkout).fail(anyString(), eq("Not enough loyalty points"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void negativePointsAreABadRequestAndReserveNothing() {
        try {
            controller.newOrder(order(-1L));
            fail("expected a bad request");
        } catch (BadRequestException expected) {
            // 400
        }
        verify(stock, never()).reserve(any(List.class));
        verify(loyalty, never()).redeem(anyString(), anyString(), anyLong());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void aMemberWhosePointsCoverEverythingPaysNothing() {
        when(memberships.isPremium(CUSTOMER_ID)).thenReturn(true);
        when(loyalty.balance(CUSTOMER_ID)).thenReturn(5000L);

        CustomerOrder saved = controller.newOrder(order(5000L));

        // 20.00 - 2.00 member = 18.00 -> 1800 points; members ship free.
        assertEquals(1800L, saved.getPointsRedeemed());
        assertEquals(0f, saved.getTotal(), DELTA);
        assertEquals(0L, saved.getPointsEarned());
        verify(async, never()).postResource(eq(config.getPaymentUri()), any(), any(ParameterizedTypeReference.class));
        verify(loyalty).redeem(CUSTOMER_ID, saved.getId(), 1800L);
    }
}
