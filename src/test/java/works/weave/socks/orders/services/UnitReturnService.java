package works.weave.socks.orders.services;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import works.weave.socks.orders.entities.CustomerOrder;
import works.weave.socks.orders.entities.Item;
import works.weave.socks.orders.entities.OrderReturn;
import works.weave.socks.orders.repositories.CustomerOrderRepository;
import works.weave.socks.orders.resources.LineItem;
import works.weave.socks.orders.resources.ReturnsSummary;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.anyLong;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.*;

public class UnitReturnService {
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final long DAY = 24 * 3600;
    private static final String ORDER = "6b28f29aca03a80007bbd1fb";
    private static final String OWNER = "57a98d98e4b00679b4a830b2";

    private MongoOperations mongo;
    private CustomerOrderRepository orders;
    private ReservationService reservations;
    private ReturnService service;

    @Before
    public void setUp() {
        mongo = mock(MongoOperations.class);
        orders = mock(CustomerOrderRepository.class);
        reservations = mock(ReservationService.class);
        service = new ReturnService(mongo, orders, reservations, 30, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    /** Delivered `daysAgo` days ago: 3 x holy at 10.00 and 1 x crew at 5.00, in EUR. */
    private CustomerOrder delivered(long daysAgo) {
        CustomerOrder order = new CustomerOrder();
        order.setId(ORDER);
        order.setCustomerId(OWNER);
        order.setStatus("DELIVERED");
        order.setDeliveredAt(Date.from(NOW.minusSeconds(daysAgo * DAY)));
        order.setCurrency("EUR");
        order.setItems(Arrays.asList(new Item(null, "holy", 3, 10f), new Item(null, "crew", 1, 5f)));
        when(orders.findOne(ORDER)).thenReturn(order);
        return order;
    }

    private void claimSucceeds(int seq) {
        CustomerOrder claimed = new CustomerOrder();
        claimed.setId(ORDER);
        claimed.setReturnSeq(seq);
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(CustomerOrder.class))).thenReturn(claimed);
    }

    private static List<LineItem> lines(LineItem... lines) {
        return Arrays.asList(lines);
    }

    private static <T extends Throwable> T expect(Class<T> type, Runnable call) {
        try {
            call.run();
        } catch (Throwable t) {
            if (type.isInstance(t)) {
                return type.cast(t);
            }
            throw new AssertionError("expected " + type.getSimpleName() + ", got " + t, t);
        }
        throw new AssertionError("expected " + type.getSimpleName());
    }

    // ---- requesting a refund ----

    @Test
    public void aRefundClaimsTheQuantitiesAndSavesTheReturnWithTheOrdersPrices() {
        delivered(5);
        claimSucceeds(1);

        OrderReturn ret = service.request(ORDER, OWNER, "REFUND", "  Too small  ",
                lines(new LineItem("holy", 1), new LineItem("holy", 1)));

        assertEquals(ORDER + "-R1", ret.getId());
        assertEquals("REQUESTED", ret.getStatus());
        assertEquals("REFUND", ret.getType());
        assertEquals("Too small", ret.getReason());
        assertEquals("EUR", ret.getCurrency());
        assertEquals(Date.from(NOW), ret.getRequestedAt());
        assertEquals(1, ret.getLines().size());
        assertEquals("holy", ret.getLines().get(0).getItemId());
        assertEquals(2, ret.getLines().get(0).getQuantity());
        assertEquals(10f, ret.getLines().get(0).getUnitPrice(), 0.0001f);
        assertNull(ret.getReplacementReservationId());
        verify(mongo).insert(ret);
        verify(reservations, never()).reserve(any());
    }

    @Test
    public void theClaimOnlyMatchesWhileEveryLineStillFits() {
        delivered(5);
        claimSucceeds(2);

        service.request(ORDER, OWNER, "REFUND", null, lines(new LineItem("holy", 2), new LineItem("crew", 1)));

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).findAndModify(query.capture(), update.capture(), any(FindAndModifyOptions.class),
                eq(CustomerOrder.class));
        String q = query.getValue().getQueryObject().toString();
        // holy: 3 bought, 2 wanted, so at most 1 may already be returned; crew: 1 bought, 1 wanted, so 0.
        assertTrue(q, q.contains("\"returnedQuantities.holy\" : { \"$lte\" : 1}"));
        assertTrue(q, q.contains("\"returnedQuantities.crew\" : { \"$lte\" : 0}"));
        assertTrue(q, q.contains("DELIVERED") && q.contains(OWNER));
        String u = update.getValue().getUpdateObject().toString();
        assertTrue(u, u.contains("\"returnedQuantities.holy\" : 2") && u.contains("\"returnedQuantities.crew\" : 1")
                && u.contains("\"returnSeq\" : 1"));
    }

    @Test
    public void aClaimLostToAnotherReturnIsAConflictAndSavesNothing() {
        delivered(5);
        // findAndModify matches nothing (default null): another request took them first.
        expect(OrderStatusConflictException.class,
                () -> service.request(ORDER, OWNER, "REFUND", null, lines(new LineItem("holy", 3))));
        verify(mongo, never()).insert(any(OrderReturn.class));
    }

    @Test
    public void moreThanIsLeftToReturnIsRefusedBeforeClaiming() {
        CustomerOrder order = delivered(5);
        Map<String, Integer> returned = new HashMap<>();
        returned.put("holy", 2);
        order.setReturnedQuantities(returned);

        OrderStatusConflictException e = expect(OrderStatusConflictException.class,
                () -> service.request(ORDER, OWNER, "REFUND", null, lines(new LineItem("holy", 2))));
        assertTrue(e.getMessage(), e.getMessage().contains("at most 1 more"));
        verify(mongo, never()).findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(CustomerOrder.class));
    }

    // ---- the window and the order's state ----

    @Test
    public void returnsAreAcceptedUpToThirtyDaysAfterDelivery() {
        delivered(30);
        claimSucceeds(1);
        assertNotNull(service.request(ORDER, OWNER, "REFUND", null, lines(new LineItem("crew", 1))));
    }

    @Test
    public void afterThirtyDaysTheWindowIsClosed() {
        CustomerOrder order = delivered(30);
        order.setDeliveredAt(Date.from(NOW.minusSeconds(30 * DAY + 1)));
        OrderStatusConflictException e = expect(OrderStatusConflictException.class,
                () -> service.request(ORDER, OWNER, "REFUND", null, lines(new LineItem("crew", 1))));
        assertTrue(e.getMessage(), e.getMessage().contains("30 days"));
    }

    @Test
    public void onlyDeliveredOrdersWithADeliveryDateCanBeReturned() {
        CustomerOrder order = delivered(1);
        for (String status : new String[]{"PENDING", "CONFIRMED", "SHIPPED", "CANCELLED"}) {
            order.setStatus(status);
            expect(OrderStatusConflictException.class,
                    () -> service.request(ORDER, OWNER, "REFUND", null, lines(new LineItem("crew", 1))));
        }
        order.setStatus("DELIVERED");
        order.setDeliveredAt(null);
        expect(OrderStatusConflictException.class,
                () -> service.request(ORDER, OWNER, "REFUND", null, lines(new LineItem("crew", 1))));
        verify(mongo, never()).insert(any(OrderReturn.class));
    }

    @Test
    public void anotherCustomersOrderLooksMissing() {
        delivered(1);
        expect(OrderNotFoundException.class,
                () -> service.request(ORDER, "someone-else", "REFUND", null, lines(new LineItem("crew", 1))));
        expect(OrderNotFoundException.class,
                () -> service.request(ORDER, null, "REFUND", null, lines(new LineItem("crew", 1))));
        expect(OrderNotFoundException.class, () -> service.summary(ORDER, "someone-else"));
    }

    @Test
    public void malformedRequestsAreRefused() {
        delivered(1);
        expect(InvalidReturnException.class,
                () -> service.request(ORDER, OWNER, "EXCHANGE", null, lines(new LineItem("crew", 1))));
        expect(InvalidReturnException.class, () -> service.request(ORDER, OWNER, "REFUND", null, null));
        expect(InvalidReturnException.class,
                () -> service.request(ORDER, OWNER, "REFUND", null, Collections.<LineItem>emptyList()));
        expect(InvalidReturnException.class,
                () -> service.request(ORDER, OWNER, "REFUND", null, lines(new LineItem("crew", 0))));
        expect(InvalidReturnException.class,
                () -> service.request(ORDER, OWNER, "REFUND", null, lines(new LineItem("../x", 1))));
        expect(InvalidReturnException.class,
                () -> service.request(ORDER, OWNER, "REFUND", null, lines(new LineItem("argyle", 1))));
        expect(InvalidReturnException.class, () -> service.request(ORDER, OWNER, "REFUND",
                new String(new char[501]).replace('\0', 'x'), lines(new LineItem("crew", 1))));
        verify(mongo, never()).insert(any(OrderReturn.class));
    }

    // ---- replacements ----

    @Test
    @SuppressWarnings("unchecked")
    public void aReplacementTakesItsStockAtOnceAndOwnsTheReservation() {
        delivered(5);
        claimSucceeds(1);
        when(reservations.reserve(any(List.class))).thenReturn("res-1");

        OrderReturn ret = service.request(ORDER, OWNER, "REPLACEMENT", null, lines(new LineItem("holy", 1)));

        assertEquals("res-1", ret.getReplacementReservationId());
        org.mockito.InOrder inOrder = inOrder(reservations, mongo);
        inOrder.verify(reservations).reserve(eq(Collections.singletonList(new Item(null, "holy", 1, 10f))));
        inOrder.verify(mongo).insert(ret);
        inOrder.verify(reservations).placed("res-1");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void anOutOfStockReplacementIsRefusedSuggestingARefundAndGivesTheClaimBack() {
        delivered(5);
        claimSucceeds(1);
        when(reservations.reserve(any(List.class))).thenThrow(new OutOfStockException("Holy is out of stock."));

        OrderStatusConflictException e = expect(OrderStatusConflictException.class,
                () -> service.request(ORDER, OWNER, "REPLACEMENT", null, lines(new LineItem("holy", 2))));

        assertEquals("Holy is out of stock. Ask for a refund instead.", e.getMessage());
        ArgumentCaptor<Update> unclaim = ArgumentCaptor.forClass(Update.class);
        verify(mongo).updateFirst(any(Query.class), unclaim.capture(), eq(CustomerOrder.class));
        assertTrue(unclaim.getValue().toString(), unclaim.getValue().getUpdateObject().toString()
                .contains("\"returnedQuantities.holy\" : -2"));
        verify(mongo, never()).insert(any(OrderReturn.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void ifTheReturnCannotBeSavedTheStockAndTheClaimAreGivenBack() {
        delivered(5);
        claimSucceeds(1);
        when(reservations.reserve(any(List.class))).thenReturn("res-1");
        doThrow(new RuntimeException("mongo down")).when(mongo).insert(any(OrderReturn.class));

        expect(RuntimeException.class,
                () -> service.request(ORDER, OWNER, "REPLACEMENT", null, lines(new LineItem("holy", 1))));

        verify(reservations).abandon(eq("res-1"), any(List.class));
        verify(mongo).updateFirst(any(Query.class), any(Update.class), eq(CustomerOrder.class));
        verify(reservations, never()).placed(any(String.class));
    }

    // ---- receiving ----

    private StockService stock;
    private RefundService refunds;
    private AsyncGetService async;
    private LoyaltyService loyalty;
    private final works.weave.socks.orders.config.OrdersConfigurationProperties config =
            new works.weave.socks.orders.config.OrdersConfigurationProperties();

    private void wireReceiving() {
        stock = mock(StockService.class);
        refunds = mock(RefundService.class);
        async = mock(AsyncGetService.class);
        loyalty = mock(LoyaltyService.class);
        service.wire(stock, refunds, async, config, 5L);
        service.setLoyaltyService(loyalty);
    }

    private static OrderReturn requested(String type, works.weave.socks.orders.entities.ReturnLine... lines) {
        OrderReturn ret = new OrderReturn();
        ret.setId(ORDER + "-R1");
        ret.setOrderId(ORDER);
        ret.setCustomerId(OWNER);
        ret.setType(type);
        ret.setStatus("REQUESTED");
        ret.setLines(Arrays.asList(lines));
        return ret;
    }

    /** findById sees `stored`; the REQUESTED -> RECEIVED update returns it RECEIVED with the given lines. */
    private void receivable(OrderReturn stored) {
        when(mongo.findById(stored.getId(), OrderReturn.class)).thenReturn(stored);
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(OrderReturn.class))).thenAnswer(invocation -> {
                    Update update = (Update) invocation.getArguments()[1];
                    // Inspected field by field: the raw update holds ReturnLine objects the driver can't print.
                    com.mongodb.DBObject set = (com.mongodb.DBObject) update.getUpdateObject().get("$set");
                    if (set == null || !"RECEIVED".equals(set.get("status"))) {
                        return null; // a dispatch claim: not used in these tests unless stubbed again
                    }
                    OrderReturn received = requested(stored.getType());
                    @SuppressWarnings("unchecked")
                    List<works.weave.socks.orders.entities.ReturnLine> lines =
                            (List<works.weave.socks.orders.entities.ReturnLine>) set.get("lines");
                    received.setLines(lines);
                    received.setStatus("RECEIVED");
                    return received;
                });
    }

    private static works.weave.socks.orders.entities.ReturnLine line(String id, int qty, float price) {
        return new works.weave.socks.orders.entities.ReturnLine(id, qty, price);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void receivingARefundRestocksOpensAndPaysItAndTakesBackPoints() {
        wireReceiving();
        CustomerOrder order = delivered(5);
        order.setTotal(36.49f);
        order.setShipping(4.99f);
        order.setPointsEarned(30);
        receivable(requested("REFUND", line("holy", 1, 10f)));
        when(mongo.find(any(Query.class), eq(OrderReturn.class))).thenReturn(Collections.<OrderReturn>emptyList());
        when(stock.restock(eq(ORDER + "-R1"), any(List.class))).thenReturn(true);
        OrderReturn paid = requested("REFUND");
        paid.setStatus("REFUNDED");
        paid.setRefundStatus("REFUNDED");
        when(refunds.refundReturn(ORDER + "-R1")).thenReturn(paid);

        OrderReturn result = service.receive(ORDER + "-R1", null);

        assertEquals("REFUNDED", result.getStatus());
        assertEquals(9.00f, result.getRefundAmount(), 0.0001f); // 10/35 of the 31.50 paid for items
        assertTrue(result.getStockRestored());
        assertTrue(result.getPointsClawedBack());
        verify(stock).restock(eq(ORDER + "-R1"), eq(Collections.singletonList(new Item(null, "holy", 1, 10f))));
        verify(loyalty).clawBack(OWNER, ORDER + "-R1", 8L); // floor(30 * 10/35)
    }

    @Test
    @SuppressWarnings("unchecked")
    public void damagedSocksAreNotRestocked() {
        wireReceiving();
        delivered(5);
        receivable(requested("REFUND", line("holy", 2, 10f), line("crew", 1, 5f)));
        when(mongo.find(any(Query.class), eq(OrderReturn.class))).thenReturn(Collections.<OrderReturn>emptyList());
        when(stock.restock(any(String.class), any(List.class))).thenReturn(true);

        service.receive(ORDER + "-R1", Collections.singletonList("holy"));

        ArgumentCaptor<List> items = ArgumentCaptor.forClass(List.class);
        verify(stock).restock(eq(ORDER + "-R1"), items.capture());
        assertEquals(Collections.singletonList(new Item(null, "crew", 1, 5f)), items.getValue());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void allDamagedMeansNothingToRestock() {
        wireReceiving();
        delivered(5);
        receivable(requested("REFUND", line("holy", 1, 10f)));
        when(mongo.find(any(Query.class), eq(OrderReturn.class))).thenReturn(Collections.<OrderReturn>emptyList());

        OrderReturn result = service.receive(ORDER + "-R1", Collections.singletonList("holy"));

        assertTrue(result.getStockRestored());
        verify(stock, never()).restock(any(String.class), any(List.class));
    }

    @Test
    public void aDamagedSockMustBeOnTheReturn() {
        wireReceiving();
        receivable(requested("REFUND", line("holy", 1, 10f)));
        expect(InvalidReturnException.class, () -> service.receive(ORDER + "-R1", Collections.singletonList("crew")));
    }

    @Test
    public void aReturnIsReceivedOnlyOnce() {
        wireReceiving();
        OrderReturn stored = requested("REFUND", line("holy", 1, 10f));
        when(mongo.findById(stored.getId(), OrderReturn.class)).thenReturn(stored);
        // The REQUESTED -> RECEIVED update matches nothing.
        expect(OrderStatusConflictException.class, () -> service.receive(ORDER + "-R1", null));
        expect(ReturnNotFoundException.class, () -> service.receive("nope", null));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void theLastRefundOfAnOrderGetsExactlyWhatIsLeft() {
        wireReceiving();
        CustomerOrder order = delivered(5);
        order.setTotal(36.49f);
        order.setShipping(4.99f);
        receivable(requested("REFUND", line("crew", 1, 5f)));
        OrderReturn earlier = requested("REFUND", line("holy", 3, 10f));
        earlier.setRefundAmount(26.99f); // a cent short of 27.00 through rounding
        when(mongo.find(any(Query.class), eq(OrderReturn.class))).thenReturn(Collections.singletonList(earlier));
        when(stock.restock(any(String.class), any(List.class))).thenReturn(true);

        OrderReturn result = service.receive(ORDER + "-R1", null);

        assertEquals(4.51f, result.getRefundAmount(), 0.0001f); // 31.50 - 26.99, not the 4.50 share
    }

    @Test
    @SuppressWarnings("unchecked")
    public void aRefundThatCannotBePaidYetStaysPendingAndTheReceiptStands() {
        wireReceiving();
        CustomerOrder order = delivered(5);
        order.setTotal(36.49f);
        order.setShipping(4.99f);
        receivable(requested("REFUND", line("holy", 1, 10f)));
        when(mongo.find(any(Query.class), eq(OrderReturn.class))).thenReturn(Collections.<OrderReturn>emptyList());
        when(stock.restock(any(String.class), any(List.class))).thenReturn(false);
        OrderReturn pending = requested("REFUND");
        pending.setStatus("RECEIVED");
        pending.setRefundStatus("PENDING");
        pending.setRefundAttempts(1);
        when(refunds.refundReturn(ORDER + "-R1")).thenReturn(pending);
        doThrow(new IllegalStateException("ledger down")).when(loyalty)
                .clawBack(any(String.class), any(String.class), anyLong());
        order.setPointsEarned(30);

        OrderReturn result = service.receive(ORDER + "-R1", null);

        assertEquals("RECEIVED", result.getStatus());
        assertEquals("PENDING", result.getRefundStatus());
        assertFalse(result.getStockRestored());
        assertNull(result.getPointsClawedBack()); // left for the reconciler
    }

    @Test
    @SuppressWarnings("unchecked")
    public void ifOpeningTheRefundFailsTheReceiptStandsAndNoPointsAreTaken() {
        wireReceiving();
        CustomerOrder order = delivered(5);
        order.setTotal(36.49f);
        order.setShipping(4.99f);
        order.setPointsEarned(30);
        receivable(requested("REFUND", line("holy", 1, 10f)));
        when(stock.restock(any(String.class), any(List.class))).thenReturn(true);
        when(mongo.find(any(Query.class), eq(OrderReturn.class))).thenThrow(new RuntimeException("mongo down"));

        OrderReturn result = service.receive(ORDER + "-R1", null);

        assertEquals("RECEIVED", result.getStatus());
        assertNull(result.getRefundStatus()); // left unopened for the ReturnReconciler
        verify(refunds, never()).refundReturn(any(String.class));
        verify(loyalty, never()).clawBack(any(String.class), any(String.class), anyLong());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void settlingAnUnopenedRefundLaterOpensAndPaysIt() {
        wireReceiving();
        CustomerOrder order = delivered(5);
        order.setTotal(36.49f);
        order.setShipping(4.99f);
        OrderReturn stuck = requested("REFUND", line("holy", 1, 10f));
        stuck.setStatus("RECEIVED");
        when(mongo.find(any(Query.class), eq(OrderReturn.class))).thenReturn(Collections.<OrderReturn>emptyList());

        service.settleRefund(stuck);

        assertEquals("PENDING", stuck.getRefundStatus());
        assertEquals(9.00f, stuck.getRefundAmount(), 0.0001f);
        verify(refunds).refundReturn(ORDER + "-R1");
    }

    @SuppressWarnings("unchecked")
    private void dispatchClaimSucceeds(OrderReturn claimed) {
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(OrderReturn.class))).thenReturn(claimed);
    }

    @SuppressWarnings("unchecked")
    private void shippingAnswers(java.util.concurrent.Future<works.weave.socks.orders.entities.Shipment> answer) {
        doReturn(answer).when(async).postResource(eq(config.getShippingUri()), any(),
                any(org.springframework.core.ParameterizedTypeReference.class));
    }

    @Test
    public void aReplacementIsHandedToShipping() {
        wireReceiving();
        OrderReturn claimed = requested("REPLACEMENT", line("holy", 1, 10f));
        claimed.setStatus("RECEIVED");
        dispatchClaimSucceeds(claimed);
        works.weave.socks.orders.entities.Shipment shipment = new works.weave.socks.orders.entities.Shipment(OWNER);
        shippingAnswers(new org.springframework.scheduling.annotation.AsyncResult<>(shipment));

        OrderReturn result = service.dispatchReplacement(ORDER + "-R1");

        assertEquals("REPLACEMENT_SHIPPED", result.getStatus());
        assertEquals(shipment, result.getShipment());
        assertTrue(result.getShipmentConfirmed());
        verify(loyalty, never()).clawBack(any(String.class), any(String.class), anyLong());
    }

    @Test
    public void aRefusedReplacementIsRetriedLater() {
        wireReceiving();
        OrderReturn claimed = requested("REPLACEMENT", line("holy", 1, 10f));
        claimed.setStatus("RECEIVED");
        dispatchClaimSucceeds(claimed);
        java.util.concurrent.CompletableFuture<works.weave.socks.orders.entities.Shipment> refused =
                new java.util.concurrent.CompletableFuture<>();
        refused.completeExceptionally(
                new org.springframework.web.client.HttpServerErrorException(org.springframework.http.HttpStatus.BAD_GATEWAY));
        shippingAnswers(refused);

        OrderReturn result = service.dispatchReplacement(ORDER + "-R1");

        assertEquals("RECEIVED", result.getStatus());
        assertEquals(Integer.valueOf(1), result.getDispatchAttempts());
        assertEquals(Date.from(NOW.plusSeconds(60)), result.getNextDispatchAt());
        assertNull(result.getShipmentConfirmed());
    }

    @Test
    public void aReplacementThatMayHaveShippedIsNeverSentAgain() {
        wireReceiving();
        OrderReturn claimed = requested("REPLACEMENT", line("holy", 1, 10f));
        claimed.setStatus("RECEIVED");
        dispatchClaimSucceeds(claimed);
        java.util.concurrent.CompletableFuture<works.weave.socks.orders.entities.Shipment> timedOut =
                new java.util.concurrent.CompletableFuture<>();
        timedOut.completeExceptionally(new org.springframework.web.client.ResourceAccessException("Read timed out"));
        shippingAnswers(timedOut);

        OrderReturn result = service.dispatchReplacement(ORDER + "-R1");

        assertEquals("REPLACEMENT_SHIPPED", result.getStatus());
        assertFalse(result.getShipmentConfirmed());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void receivingARefundGivesBackTheReturnedShareOfThePointsSpent() {
        wireReceiving();
        CustomerOrder order = delivered(5);
        order.setTotal(31.49f);   // 35 of socks, 5.00 paid with 500 points, 4.99 shipping
        order.setShipping(4.99f);
        order.setPointsRedeemed(500);
        order.setPointsDiscount(5f);
        receivable(requested("REFUND", line("holy", 1, 10f)));
        when(mongo.find(any(Query.class), eq(OrderReturn.class))).thenReturn(Collections.<OrderReturn>emptyList());
        when(stock.restock(any(String.class), any(List.class))).thenReturn(true);

        OrderReturn result = service.receive(ORDER + "-R1", null);

        assertEquals(Long.valueOf(142L), result.getPointsGivenBack()); // floor(500 * 10/35)
        verify(loyalty).giveBackForReturn(OWNER, ORDER + "-R1", 142L);
        assertTrue(result.getPointsClawedBack());
    }

    @Test
    public void theLastReturnGetsBackAllTheSpentPointsLeft() {
        CustomerOrder order = new CustomerOrder();
        order.setItems(Arrays.asList(new Item(null, "holy", 3, 10f), new Item(null, "crew", 1, 5f)));
        order.setPointsRedeemed(500);
        List<works.weave.socks.orders.entities.ReturnLine> crew = Collections.singletonList(line("crew", 1, 5f));
        assertEquals(71L, ReturnService.spentPointsShare(order, crew, 0L, false));   // floor(500 * 5/35)
        assertEquals(74L, ReturnService.spentPointsShare(order, crew, 426L, true));  // 500 - 426, not 71
        assertEquals(10L, ReturnService.spentPointsShare(order, crew, 490L, false)); // capped by what is left
        order.setPointsRedeemed(0);
        assertEquals(0L, ReturnService.spentPointsShare(order, crew, 0L, true));
    }

    @Test
    public void pointsAreTheReturnedShareRoundedDown() {
        CustomerOrder order = new CustomerOrder();
        order.setItems(Arrays.asList(new Item(null, "holy", 3, 10f), new Item(null, "crew", 1, 5f)));
        order.setPointsEarned(30);
        assertEquals(8L, ReturnService.pointsFor(order, Collections.singletonList(line("holy", 1, 10f))));
        assertEquals(30L, ReturnService.pointsFor(order,
                Arrays.asList(line("holy", 3, 10f), line("crew", 1, 5f))));
        order.setPointsEarned(0);
        assertEquals(0L, ReturnService.pointsFor(order, Collections.singletonList(line("holy", 1, 10f))));
    }

    // ---- cancelling and expiring ----

    /** The REQUESTED -> CANCELLED/EXPIRED update returns `ended`; the claimReleased claim succeeds. */
    private void endable(OrderReturn ended) {
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(OrderReturn.class))).thenReturn(ended);
        when(mongo.findAndModify(any(Query.class), any(Update.class), eq(OrderReturn.class))).thenReturn(ended);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void cancellingAReplacementReleasesItsStockAndGivesTheQuantitiesBack() {
        wireReceiving();
        OrderReturn ended = requested("REPLACEMENT", line("holy", 2, 10f));
        ended.setStatus("CANCELLED");
        ended.setReplacementReservationId("res-1");
        endable(ended);
        when(stock.release(eq("res-1"), any(List.class))).thenReturn(true);

        OrderReturn result = service.cancel(ORDER, ORDER + "-R1", OWNER);

        assertEquals("CANCELLED", result.getStatus());
        assertTrue(result.getStockRestored());
        assertTrue(result.getClaimReleased());
        verify(stock).release(eq("res-1"), eq(Collections.singletonList(new Item(null, "holy", 2, 10f))));
        ArgumentCaptor<Update> unclaim = ArgumentCaptor.forClass(Update.class);
        verify(mongo).updateFirst(any(Query.class), unclaim.capture(), eq(CustomerOrder.class));
        assertTrue(unclaim.getValue().getUpdateObject().toString()
                .contains("\"returnedQuantities.holy\" : -2"));
        ArgumentCaptor<Query> match = ArgumentCaptor.forClass(Query.class);
        verify(mongo).findAndModify(match.capture(), any(Update.class), any(FindAndModifyOptions.class),
                eq(OrderReturn.class));
        String q = match.getValue().getQueryObject().toString();
        assertTrue(q, q.contains("REQUESTED") && q.contains(OWNER) && q.contains(ORDER));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void cancellingARefundReturnHasNoStockToRelease() {
        wireReceiving();
        OrderReturn ended = requested("REFUND", line("holy", 1, 10f));
        ended.setStatus("CANCELLED");
        endable(ended);

        service.cancel(ORDER, ORDER + "-R1", OWNER);

        verify(stock, never()).release(any(String.class), any(List.class));
        verify(mongo).updateFirst(any(Query.class), any(Update.class), eq(CustomerOrder.class));
    }

    @Test
    public void onlyTheShoppersOwnRequestedReturnCanBeCancelled() {
        wireReceiving();
        OrderReturn received = requested("REFUND", line("holy", 1, 10f));
        received.setStatus("RECEIVED");
        when(mongo.findById(ORDER + "-R1", OrderReturn.class)).thenReturn(received);

        expect(OrderStatusConflictException.class, () -> service.cancel(ORDER, ORDER + "-R1", OWNER));
        expect(ReturnNotFoundException.class, () -> service.cancel(ORDER, ORDER + "-R1", "someone-else"));
        expect(ReturnNotFoundException.class, () -> service.cancel("another-order", ORDER + "-R1", OWNER));
        expect(ReturnNotFoundException.class, () -> service.cancel(ORDER, ORDER + "-R1", null));
        received.setStatus("CANCELLED");
        OrderStatusConflictException again = expect(OrderStatusConflictException.class,
                () -> service.cancel(ORDER, ORDER + "-R1", OWNER));
        assertTrue(again.getMessage(), again.getMessage().contains("already been cancelled"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void aFailedReleaseOrUnclaimIsLeftForTheReconciler() {
        wireReceiving();
        OrderReturn ended = requested("REPLACEMENT", line("holy", 1, 10f));
        ended.setStatus("CANCELLED");
        ended.setReplacementReservationId("res-1");
        endable(ended);
        when(stock.release(eq("res-1"), any(List.class))).thenReturn(false);
        when(mongo.updateFirst(any(Query.class), any(Update.class), eq(CustomerOrder.class)))
                .thenThrow(new RuntimeException("mongo down"));

        OrderReturn result = service.cancel(ORDER, ORDER + "-R1", OWNER);

        assertNotEquals(Boolean.TRUE, result.getStockRestored());
        assertNotEquals(Boolean.TRUE, result.getClaimReleased());
        // The claim on the return is undone so the reconciler can give the quantities back later.
        ArgumentCaptor<Update> undo = ArgumentCaptor.forClass(Update.class);
        verify(mongo, atLeastOnce()).updateFirst(any(Query.class), undo.capture(), eq(OrderReturn.class));
        assertTrue(undo.getAllValues().toString(), undo.getAllValues().stream()
                .anyMatch(u -> u.getUpdateObject().toString().contains("\"claimReleased\" : false")));
    }

    @Test
    public void quantitiesAreGivenBackAtMostOnce() {
        wireReceiving();
        OrderReturn ended = requested("REFUND", line("holy", 1, 10f));
        ended.setStatus("CANCELLED");
        // The claimReleased false -> true claim matches nothing: someone already gave them back.
        when(mongo.findAndModify(any(Query.class), any(Update.class), eq(OrderReturn.class))).thenReturn(null);

        service.release(ended);

        verify(mongo, never()).updateFirst(any(Query.class), any(Update.class), eq(CustomerOrder.class));
    }

    @Test
    public void returnsStillRequestedAfterTheCutoffExpire() {
        wireReceiving();
        OrderReturn old = requested("REFUND", line("holy", 1, 10f));
        when(mongo.find(any(Query.class), eq(OrderReturn.class))).thenReturn(Collections.singletonList(old));
        OrderReturn ended = requested("REFUND", line("holy", 1, 10f));
        ended.setStatus("EXPIRED");
        endable(ended);

        assertEquals(1, service.expireRequestedBefore(Date.from(NOW.minusSeconds(14 * DAY))));

        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).findAndModify(any(Query.class), update.capture(), any(FindAndModifyOptions.class),
                eq(OrderReturn.class));
        assertTrue(update.getValue().getUpdateObject().toString().contains("EXPIRED"));
        ArgumentCaptor<Query> due = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(due.capture(), eq(OrderReturn.class));
        assertEquals(Date.from(NOW.minusSeconds(14 * DAY)),
                ((com.mongodb.DBObject) due.getValue().getQueryObject().get("requestedAt")).get("$lte"));
    }

    @Test
    public void theStaffListIsOneStatusOldestFirst() {
        when(mongo.find(any(Query.class), eq(OrderReturn.class))).thenReturn(Collections.<OrderReturn>emptyList());
        service.withStatus("REQUESTED");
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(query.capture(), eq(OrderReturn.class));
        assertEquals("REQUESTED", query.getValue().getQueryObject().get("status"));
        assertEquals(200, query.getValue().getLimit());
        assertTrue(query.getValue().getSortObject().toString().contains("\"requestedAt\" : 1"));
        expect(InvalidReturnException.class, () -> service.withStatus("{\"$ne\":null}"));
    }

    @Test
    public void theExpirerUsesFourteenDays() {
        ReturnService returns = mock(ReturnService.class);
        new ReturnExpirer(returns, 14, Clock.fixed(NOW, ZoneOffset.UTC)).expireDue();
        verify(returns).expireRequestedBefore(Date.from(NOW.minusSeconds(14 * DAY)));
    }

    // ---- summary ----

    @Test
    public void theSummaryShowsWhatIsLeftAndUntilWhen() {
        CustomerOrder order = delivered(10);
        Map<String, Integer> returned = new HashMap<>();
        returned.put("crew", 1);
        order.setReturnedQuantities(returned);
        when(mongo.find(any(Query.class), eq(OrderReturn.class))).thenReturn(Collections.<OrderReturn>emptyList());

        ReturnsSummary summary = service.summary(ORDER, OWNER);

        assertTrue(summary.returnable);
        assertEquals(Date.from(NOW.plusSeconds(20 * DAY)), summary.returnableUntil);
        assertEquals(Integer.valueOf(3), summary.remaining.get("holy"));
        assertEquals(Integer.valueOf(0), summary.remaining.get("crew"));
    }

    @Test
    public void nothingIsReturnableOutsideTheWindowOrBeforeDelivery() {
        when(mongo.find(any(Query.class), eq(OrderReturn.class))).thenReturn(Collections.<OrderReturn>emptyList());
        CustomerOrder order = delivered(31);
        assertFalse(service.summary(ORDER, OWNER).returnable);
        order.setStatus("SHIPPED");
        ReturnsSummary shipped = service.summary(ORDER, OWNER);
        assertFalse(shipped.returnable);
        assertNull(shipped.returnableUntil);
    }
}
