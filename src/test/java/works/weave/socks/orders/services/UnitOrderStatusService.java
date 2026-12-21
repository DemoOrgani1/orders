package works.weave.socks.orders.services;

import org.junit.Before;
import org.junit.Test;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.scheduling.annotation.AsyncResult;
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
    public void cancellingAPlacedOrderRestoresItsStock() {
        atomicUpdateReturns(order("CANCELLED", OWNER));
        when(stock.release(any(List.class))).thenReturn(true);

        CustomerOrder cancelled = service.cancel(ORDER, OWNER);

        assertEquals("CANCELLED", cancelled.getStatus());
        assertTrue(cancelled.getStockRestored());
        verify(stock).release(eq(Collections.singletonList(new Item(null, "holy", 1, 99.99f))));
        verify(mongo).updateFirst(any(Query.class), any(Update.class), eq(CustomerOrder.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void theAtomicUpdateOnlyMatchesThisCustomersPlacedOrder() {
        atomicUpdateReturns(order("CANCELLED", OWNER));
        when(stock.release(any(List.class))).thenReturn(true);

        service.cancel(ORDER, OWNER);

        org.mockito.ArgumentCaptor<Query> query = org.mockito.ArgumentCaptor.forClass(Query.class);
        org.mockito.ArgumentCaptor<Update> update = org.mockito.ArgumentCaptor.forClass(Update.class);
        verify(mongo).findAndModify(query.capture(), update.capture(), any(FindAndModifyOptions.class),
                eq(CustomerOrder.class));
        String criteria = query.getValue().getQueryObject().toString();
        assertTrue(criteria, criteria.contains(ORDER));
        assertTrue(criteria, criteria.contains(OWNER));
        assertTrue(criteria, criteria.contains("PLACED"));
        String set = update.getValue().getUpdateObject().toString();
        assertTrue(set, set.contains("CANCELLED"));
        assertTrue(set, set.contains("cancelledAt"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void failedStockReleaseIsRecordedButTheOrderStaysCancelled() {
        atomicUpdateReturns(order("CANCELLED", OWNER));
        when(stock.release(any(List.class))).thenReturn(false);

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
        verify(stock, never()).release(any(List.class));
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
        verify(stock, never()).release(any(List.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void anotherCustomersOrderLooksNotFound() {
        atomicUpdateReturns(null);
        when(orders.findOne(ORDER)).thenReturn(order("PLACED", "someone-else"));
        try {
            service.cancel(ORDER, OWNER);
            fail("Expected OrderNotFoundException");
        } catch (OrderNotFoundException expected) {
            // ok
        }
        verify(stock, never()).release(any(List.class));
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
    public void dispatchingAPlacedOrderHandsTheShipmentToShipping() {
        atomicUpdateReturns(order("SHIPPED", OWNER));
        Shipment shipment = new Shipment("ship-1", OWNER);
        shippingReplies(shipment);

        CustomerOrder shipped = service.ship(ORDER);

        assertEquals("SHIPPED", shipped.getStatus());
        assertEquals(shipment, shipped.getShipment());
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
    public void shippingUnavailablePutsTheOrderBackToPlaced() {
        atomicUpdateReturns(order("SHIPPED", OWNER));
        when(async.postResource(eq(config.getShippingUri()), any(), any(ParameterizedTypeReference.class)))
                .thenThrow(new RuntimeException("connection refused"));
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
        assertTrue(update.getValue().getUpdateObject().toString(), update.getValue().getUpdateObject().toString().contains("PLACED"));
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
}
