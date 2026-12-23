package works.weave.socks.orders.services;

import org.junit.Before;
import org.junit.Test;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.scheduling.annotation.AsyncResult;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import works.weave.socks.orders.config.OrdersConfigurationProperties;
import works.weave.socks.orders.entities.Shipment;
import works.weave.socks.orders.entities.CustomerOrder;
import works.weave.socks.orders.entities.Item;
import works.weave.socks.orders.repositories.CustomerOrderRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import static org.junit.Assert.*;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.*;

public class UnitOrderStatusService {
    private static final Instant NOW = Instant.parse("2026-12-21T12:00:00Z");
    private static final String ORDER = "6b28f29aca03a80007bbd1fb";
    private static final String OWNER = "57a98d98e4b00679b4a830b2";

    private MongoOperations mongo;
    private CustomerOrderRepository orders;
    private StockService stock;
    private AsyncGetService async;
    private final OrdersConfigurationProperties config = new OrdersConfigurationProperties();
    private OrderStatusService service;

    @Before
    public void setUp() {
        mongo = mock(MongoOperations.class);
        orders = mock(CustomerOrderRepository.class);
        stock = mock(StockService.class);
        async = mock(AsyncGetService.class);
        service = new OrderStatusService(mongo, orders, stock, async, config, 5L, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @SuppressWarnings("unchecked")
    private void shippingReplies(Shipment shipment) {
        doReturn(new AsyncResult<>(shipment)).when(async)
                .postResource(eq(config.getShippingUri()), any(), any(ParameterizedTypeReference.class));
    }

    private static CustomerOrder order(String status, String customerId) {
        CustomerOrder order = new CustomerOrder();
        order.setId(ORDER);
        order.setCustomerId(customerId);
        order.setStatus(status);
        order.setItems(Collections.singletonList(new Item(null, "holy", 1, 99.99f)));
        return order;
    }

    private void atomicUpdateReturns(CustomerOrder result) {
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(CustomerOrder.class))).thenReturn(result);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void cancellingALegacyOrderRestoresItsStockByItems() {
        atomicUpdateReturns(order("CANCELLED", OWNER));
        when(stock.release(any(String.class), any(List.class))).thenReturn(true);

        CustomerOrder cancelled = service.cancel(ORDER, OWNER);

        assertEquals("CANCELLED", cancelled.getStatus());
        assertTrue(cancelled.getStockRestored());
        verify(stock).release((String) isNull(), eq(Collections.singletonList(new Item(null, "holy", 1, 99.99f))));
        verify(mongo).updateFirst(any(Query.class), any(Update.class), eq(CustomerOrder.class));
    }

    // ---- refunds ----

    @Test
    @SuppressWarnings("unchecked")
    public void cancellingOpensTheRefundAndTriesItAtOnce() {
        RefundService refunds = mock(RefundService.class);
        service.setRefundService(refunds);
        atomicUpdateReturns(order("CANCELLED", OWNER));
        when(stock.release(any(String.class), any(List.class))).thenReturn(true);
        doAnswer(invocation -> {
            ((CustomerOrder) invocation.getArguments()[0]).setRefundStatus("PENDING");
            return null;
        }).when(refunds).open(any(CustomerOrder.class));
        CustomerOrder refunded = order("CANCELLED", OWNER);
        refunded.setRefundStatus("REFUNDED");
        refunded.setRefundedAt(Date.from(NOW));
        when(refunds.refund(ORDER)).thenReturn(refunded);

        CustomerOrder cancelled = service.cancel(ORDER, OWNER);

        assertEquals("CANCELLED", cancelled.getStatus());
        assertEquals("REFUNDED", cancelled.getRefundStatus());
        assertEquals(Date.from(NOW), cancelled.getRefundedAt());
        org.mockito.InOrder inOrder = inOrder(stock, refunds);
        inOrder.verify(stock).release(any(String.class), any(List.class)); // stock first
        inOrder.verify(refunds).open(any(CustomerOrder.class));
        inOrder.verify(refunds).refund(ORDER);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void aRefundFailureNeverFailsTheCancellation() {
        RefundService refunds = mock(RefundService.class);
        service.setRefundService(refunds);
        atomicUpdateReturns(order("CANCELLED", OWNER));
        when(stock.release(any(String.class), any(List.class))).thenReturn(true);
        doThrow(new RuntimeException("db hiccup")).when(refunds).open(any(CustomerOrder.class));

        CustomerOrder cancelled = service.cancel(ORDER, OWNER);

        assertEquals("CANCELLED", cancelled.getStatus());
        assertTrue(cancelled.getStockRestored());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void nothingToRefundMeansNoPaymentCall() {
        RefundService refunds = mock(RefundService.class);
        service.setRefundService(refunds);
        atomicUpdateReturns(order("CANCELLED", OWNER));
        doAnswer(invocation -> {
            ((CustomerOrder) invocation.getArguments()[0]).setRefundStatus("NOT_REQUIRED");
            return null;
        }).when(refunds).open(any(CustomerOrder.class));

        assertEquals("NOT_REQUIRED", service.cancel(ORDER, OWNER).getRefundStatus());
        verify(refunds, never()).refund(any(String.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void aCancelledOrderIsNeverHandedToShipping() {
        atomicUpdateReturns(null); // the dispatch claim only matches CONFIRMED orders
        when(orders.findOne(ORDER)).thenReturn(order("CANCELLED", OWNER));
        try {
            service.ship(ORDER);
            fail("Expected OrderStatusConflictException");
        } catch (OrderStatusConflictException expected) {
            // ok
        }
        verify(async, never()).postResource(any(java.net.URI.class), any(), any(ParameterizedTypeReference.class));
        org.mockito.ArgumentCaptor<Query> claim = org.mockito.ArgumentCaptor.forClass(Query.class);
        verify(mongo).findAndModify(claim.capture(), any(Update.class), any(FindAndModifyOptions.class),
                eq(CustomerOrder.class));
        assertTrue(claim.getValue().getQueryObject().toString().contains("CONFIRMED"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void cancellingAnOrderWithAReservationReleasesItById() {
        CustomerOrder placed = order("CANCELLED", OWNER);
        placed.setReservationId("res-1");
        atomicUpdateReturns(placed);
        when(stock.release(any(String.class), any(List.class))).thenReturn(true);

        assertTrue(service.cancel(ORDER, OWNER).getStockRestored());
        verify(stock).release(eq("res-1"), any(List.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void theAtomicUpdateOnlyMatchesThisCustomersConfirmedOrder() {
        atomicUpdateReturns(order("CANCELLED", OWNER));
        when(stock.release(any(String.class), any(List.class))).thenReturn(true);

        service.cancel(ORDER, OWNER);

        org.mockito.ArgumentCaptor<Query> query = org.mockito.ArgumentCaptor.forClass(Query.class);
        org.mockito.ArgumentCaptor<Update> update = org.mockito.ArgumentCaptor.forClass(Update.class);
        verify(mongo).findAndModify(query.capture(), update.capture(), any(FindAndModifyOptions.class),
                eq(CustomerOrder.class));
        String criteria = query.getValue().getQueryObject().toString();
        assertTrue(criteria, criteria.contains(ORDER));
        assertTrue(criteria, criteria.contains(OWNER));
        assertTrue(criteria, criteria.contains("CONFIRMED"));
        com.mongodb.DBObject set = (com.mongodb.DBObject) update.getValue().getUpdateObject().get("$set");
        assertEquals("CANCELLED", set.get("status"));
        assertEquals(Date.from(NOW), set.get("cancelledAt"));
        assertEquals("Cancelled by you", set.get("cancelReason"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void failedStockReleaseIsRecordedButTheOrderStaysCancelled() {
        atomicUpdateReturns(order("CANCELLED", OWNER));
        when(stock.release(any(String.class), any(List.class))).thenReturn(false);

        CustomerOrder cancelled = service.cancel(ORDER, OWNER);

        assertEquals("CANCELLED", cancelled.getStatus());
        assertFalse(cancelled.getStockRestored());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void cancellingTwiceIsAConflictAndRestoresNothing() {
        atomicUpdateReturns(null);
        when(orders.findOne(ORDER)).thenReturn(order("CANCELLED", OWNER));
        try {
            service.cancel(ORDER, OWNER);
            fail("Expected OrderStatusConflictException");
        } catch (OrderStatusConflictException e) {
            assertEquals("This order has already been cancelled.", e.getMessage());
        }
        verify(stock, never()).release(any(String.class), any(List.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void shippedAndLegacyOrdersCannotBeCancelled() {
        for (String status : new String[]{"SHIPPED", null}) {
            atomicUpdateReturns(null);
            when(orders.findOne(ORDER)).thenReturn(order(status, OWNER));
            try {
                service.cancel(ORDER, OWNER);
                fail("Expected OrderStatusConflictException for status " + status);
            } catch (OrderStatusConflictException e) {
                assertEquals("This order has already shipped and can't be cancelled.", e.getMessage());
            }
        }
        verify(stock, never()).release(any(String.class), any(List.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void deliveredAndPendingOrdersCannotBeCancelled() {
        atomicUpdateReturns(null);
        when(orders.findOne(ORDER)).thenReturn(order("DELIVERED", OWNER));
        try {
            service.cancel(ORDER, OWNER);
            fail("Expected OrderStatusConflictException");
        } catch (OrderStatusConflictException e) {
            assertEquals("This order has already been delivered and can't be cancelled.", e.getMessage());
        }
        when(orders.findOne(ORDER)).thenReturn(order("PENDING", OWNER));
        try {
            service.cancel(ORDER, OWNER);
            fail("Expected OrderStatusConflictException");
        } catch (OrderStatusConflictException e) {
            assertEquals("This order is still being placed and can't be cancelled yet.", e.getMessage());
        }
        verify(stock, never()).release(any(String.class), any(List.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void anotherCustomersOrderLooksNotFound() {
        atomicUpdateReturns(null);
        when(orders.findOne(ORDER)).thenReturn(order("CONFIRMED", "someone-else"));
        try {
            service.cancel(ORDER, OWNER);
            fail("Expected OrderNotFoundException");
        } catch (OrderNotFoundException expected) {
            // ok
        }
        verify(stock, never()).release(any(String.class), any(List.class));
    }

    @Test(expected = OrderNotFoundException.class)
    public void unknownOrderIsNotFound() {
        atomicUpdateReturns(null);
        service.cancel("nope", OWNER);
    }

    @Test(expected = OrderNotFoundException.class)
    public void missingCustomerIsNotFound() {
        service.cancel(ORDER, " ");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void dispatchingAConfirmedOrderHandsTheShipmentToShipping() {
        atomicUpdateReturns(order("SHIPPED", OWNER));
        Shipment shipment = new Shipment("ship-1", OWNER);
        shippingReplies(shipment);

        CustomerOrder shipped = service.ship(ORDER);

        // the claim moves CONFIRMED -> SHIPPED and records when
        org.mockito.ArgumentCaptor<Query> claimQuery = org.mockito.ArgumentCaptor.forClass(Query.class);
        org.mockito.ArgumentCaptor<Update> claimUpdate = org.mockito.ArgumentCaptor.forClass(Update.class);
        verify(mongo).findAndModify(claimQuery.capture(), claimUpdate.capture(), any(FindAndModifyOptions.class),
                eq(CustomerOrder.class));
        assertTrue(claimQuery.getValue().getQueryObject().toString().contains("CONFIRMED"));
        com.mongodb.DBObject claimSet = (com.mongodb.DBObject) claimUpdate.getValue().getUpdateObject().get("$set");
        assertEquals("SHIPPED", claimSet.get("status"));
        assertEquals(Date.from(NOW), claimSet.get("shippedAt"));

        assertEquals("SHIPPED", shipped.getStatus());
        assertEquals(shipment, shipped.getShipment());
        assertTrue(shipped.getShipmentConfirmed());
        org.mockito.ArgumentCaptor<Object> body = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(async).postResource(eq(config.getShippingUri()), body.capture(), any(ParameterizedTypeReference.class));
        assertEquals(OWNER, ((Shipment) body.getValue()).getName());
        verify(mongo).updateFirst(any(Query.class), any(Update.class), eq(CustomerOrder.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void dispatchingAnOrderThatAlreadyShippedAtCheckoutDoesNotSendItAgain() {
        CustomerOrder alreadySent = order("SHIPPED", OWNER);
        alreadySent.setShipment(new Shipment("old", OWNER));
        atomicUpdateReturns(alreadySent);

        assertEquals("SHIPPED", service.ship(ORDER).getStatus());
        verify(async, never()).postResource(any(java.net.URI.class), any(), any(ParameterizedTypeReference.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void connectionRefusedPutsTheOrderBackToConfirmedWithBackoff() {
        CustomerOrder claimed = order("SHIPPED", OWNER);
        claimed.setDispatchAttempts(2);
        atomicUpdateReturns(claimed);
        when(async.postResource(eq(config.getShippingUri()), any(), any(ParameterizedTypeReference.class)))
                .thenThrow(new ResourceAccessException("I/O error", new java.net.ConnectException("Connection refused")));
        try {
            service.ship(ORDER);
            fail("Expected ShippingUnavailableException");
        } catch (ShippingUnavailableException expected) {
            // ok
        }
        org.mockito.ArgumentCaptor<Query> query = org.mockito.ArgumentCaptor.forClass(Query.class);
        org.mockito.ArgumentCaptor<Update> update = org.mockito.ArgumentCaptor.forClass(Update.class);
        verify(mongo).updateFirst(query.capture(), update.capture(), eq(CustomerOrder.class));
        assertTrue(query.getValue().getQueryObject().toString(), query.getValue().getQueryObject().toString().contains("SHIPPED"));
        com.mongodb.DBObject set = (com.mongodb.DBObject) update.getValue().getUpdateObject().get("$set");
        assertEquals("CONFIRMED", set.get("status"));
        assertEquals(3, set.get("dispatchAttempts"));
        // it never left, so it has no shipping date
        assertTrue(update.getValue().getUpdateObject().toString(),
                ((com.mongodb.DBObject) update.getValue().getUpdateObject().get("$unset")).containsField("shippedAt"));
        // third refusal: 60s * 2^2
        assertEquals(Date.from(NOW.plusSeconds(240)), set.get("nextDispatchAt"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void anErrorStatusFromShippingIsADefiniteRefusal() throws Exception {
        atomicUpdateReturns(order("SHIPPED", OWNER));
        doReturn(failedFuture(new HttpServerErrorException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE)))
                .when(async).postResource(eq(config.getShippingUri()), any(), any(ParameterizedTypeReference.class));
        try {
            service.ship(ORDER);
            fail("Expected ShippingUnavailableException");
        } catch (ShippingUnavailableException expected) {
            // ok
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void aTimeoutKeepsTheOrderShippedUnconfirmedAndNeverPutsItBack() throws Exception {
        atomicUpdateReturns(order("SHIPPED", OWNER));
        java.util.concurrent.Future<Shipment> slow = mock(java.util.concurrent.Future.class);
        when(slow.get(anyLong(), any(java.util.concurrent.TimeUnit.class)))
                .thenThrow(new java.util.concurrent.TimeoutException());
        doReturn(slow).when(async).postResource(eq(config.getShippingUri()), any(), any(ParameterizedTypeReference.class));

        CustomerOrder result = service.ship(ORDER);

        assertEquals("SHIPPED", result.getStatus());
        assertFalse(result.getShipmentConfirmed());
        org.mockito.ArgumentCaptor<Update> update = org.mockito.ArgumentCaptor.forClass(Update.class);
        verify(mongo).updateFirst(any(Query.class), update.capture(), eq(CustomerOrder.class));
        String set = update.getValue().getUpdateObject().toString();
        assertTrue(set, set.contains("shipmentConfirmed"));
        assertFalse(set, set.contains("CONFIRMED"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void aReadTimeoutInsideTheHttpCallIsAlsoUncertain() {
        atomicUpdateReturns(order("SHIPPED", OWNER));
        when(async.postResource(eq(config.getShippingUri()), any(), any(ParameterizedTypeReference.class)))
                .thenThrow(new ResourceAccessException("I/O error", new java.net.SocketTimeoutException("Read timed out")));

        assertFalse(service.ship(ORDER).getShipmentConfirmed());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void failingToRecordAnAcceptedShipmentKeepsTheOrderShipped() {
        atomicUpdateReturns(order("SHIPPED", OWNER));
        shippingReplies(new Shipment("ship-1", OWNER));
        when(mongo.updateFirst(any(Query.class), any(Update.class), eq(CustomerOrder.class)))
                .thenThrow(new RuntimeException("db down"));

        CustomerOrder result = service.ship(ORDER);

        assertEquals("SHIPPED", result.getStatus());
        assertFalse(result.getShipmentConfirmed());
        verify(mongo, times(1)).updateFirst(any(Query.class), any(Update.class), eq(CustomerOrder.class));
    }

    @Test
    public void retryDelayDoublesUpToThirtyMinutes() {
        assertEquals(60, OrderStatusService.retryDelaySeconds(1));
        assertEquals(120, OrderStatusService.retryDelaySeconds(2));
        assertEquals(960, OrderStatusService.retryDelaySeconds(5));
        assertEquals(1800, OrderStatusService.retryDelaySeconds(6));
        assertEquals(1800, OrderStatusService.retryDelaySeconds(1000));
    }

    private static <T> java.util.concurrent.Future<T> failedFuture(Throwable cause) {
        java.util.concurrent.CompletableFuture<T> future = new java.util.concurrent.CompletableFuture<>();
        future.completeExceptionally(cause);
        return future;
    }

    @Test
    public void shippingACancelledOrderIsAConflict() {
        atomicUpdateReturns(null);
        when(orders.findOne(ORDER)).thenReturn(order("CANCELLED", OWNER));
        try {
            service.ship(ORDER);
            fail("Expected OrderStatusConflictException");
        } catch (OrderStatusConflictException e) {
            assertEquals("This order has already been cancelled.", e.getMessage());
        }
    }

    @Test(expected = OrderNotFoundException.class)
    public void shippingAnUnknownOrderIsNotFound() {
        atomicUpdateReturns(null);
        service.ship(ORDER);
    }

    // ---- delivery ----

    @Test
    public void deliveringAShippedOrderRecordsWhen() {
        atomicUpdateReturns(order("DELIVERED", OWNER));

        assertEquals("DELIVERED", service.deliver(ORDER).getStatus());

        org.mockito.ArgumentCaptor<Query> query = org.mockito.ArgumentCaptor.forClass(Query.class);
        org.mockito.ArgumentCaptor<Update> update = org.mockito.ArgumentCaptor.forClass(Update.class);
        verify(mongo).findAndModify(query.capture(), update.capture(), any(FindAndModifyOptions.class),
                eq(CustomerOrder.class));
        assertTrue(query.getValue().getQueryObject().toString().contains("\"status\" : \"SHIPPED\""));
        com.mongodb.DBObject set = (com.mongodb.DBObject) update.getValue().getUpdateObject().get("$set");
        assertEquals("DELIVERED", set.get("status"));
        assertEquals(Date.from(NOW), set.get("deliveredAt"));
    }

    @Test
    public void onlyShippedOrdersCanBeDelivered() {
        String[][] cases = {
                {"CONFIRMED", "This order hasn't shipped yet and can't be delivered."},
                {"PENDING", "This order hasn't shipped yet and can't be delivered."},
                {"DELIVERED", "This order has already been delivered."},
                {"CANCELLED", "This order has been cancelled and can't be delivered."},
        };
        for (String[] c : cases) {
            atomicUpdateReturns(null);
            when(orders.findOne(ORDER)).thenReturn(order(c[0], OWNER));
            try {
                service.deliver(ORDER);
                fail("Expected OrderStatusConflictException for " + c[0]);
            } catch (OrderStatusConflictException e) {
                assertEquals(c[1], e.getMessage());
            }
        }
    }

    @Test(expected = OrderNotFoundException.class)
    public void deliveringAnUnknownOrderIsNotFound() {
        atomicUpdateReturns(null);
        service.deliver(ORDER);
    }
}
