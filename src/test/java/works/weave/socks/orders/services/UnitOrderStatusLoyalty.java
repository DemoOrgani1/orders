package works.weave.socks.orders.services;

import org.junit.Before;
import org.junit.Test;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import works.weave.socks.orders.config.OrdersConfigurationProperties;
import works.weave.socks.orders.entities.CustomerOrder;
import works.weave.socks.orders.entities.Item;
import works.weave.socks.orders.repositories.CustomerOrderRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.*;

/** Cancelling an order reverses its loyalty points; a refused cancellation leaves them alone. */
public class UnitOrderStatusLoyalty {
    private static final String ORDER = "6b2a3b1aca03a80007bbd1fb";
    private static final String OWNER = "57a98d98e4b00679b4a830b2";

    private MongoOperations mongo;
    private CustomerOrderRepository orders;
    private OrderLoyalty orderLoyalty;
    private OrderStatusService service;

    @Before
    @SuppressWarnings("unchecked")
    public void setUp() {
        mongo = mock(MongoOperations.class);
        orders = mock(CustomerOrderRepository.class);
        StockService stock = mock(StockService.class);
        when(stock.release(any(String.class), any(List.class))).thenReturn(true);
        orderLoyalty = mock(OrderLoyalty.class);
        service = new OrderStatusService(mongo, orders, stock, mock(AsyncGetService.class),
                new OrdersConfigurationProperties(), 5L,
                Clock.fixed(Instant.parse("2026-12-22T12:00:00Z"), ZoneOffset.UTC));
        service.setOrderLoyalty(orderLoyalty);
    }

    private static CustomerOrder order(String status) {
        CustomerOrder order = new CustomerOrder();
        order.setId(ORDER);
        order.setCustomerId(OWNER);
        order.setStatus(status);
        order.setItems(Collections.singletonList(new Item(null, "holy", 1, 99.99f)));
        order.setPointsEarned(99);
        order.setPointsRedeemed(300);
        return order;
    }

    @Test
    public void cancellingReversesThePointsOnce() {
        CustomerOrder cancelled = order("CANCELLED");
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(CustomerOrder.class))).thenReturn(cancelled);

        service.cancel(ORDER, OWNER);

        verify(orderLoyalty, times(1)).reverseQuietly(cancelled);
    }

    @Test
    public void aSecondCancelIsRefusedAndReversesNothing() {
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(CustomerOrder.class))).thenReturn(null);
        when(orders.findOne(ORDER)).thenReturn(order("CANCELLED"));

        try {
            service.cancel(ORDER, OWNER);
            fail("expected a conflict");
        } catch (OrderStatusConflictException expected) {
            // 409
        }
        verify(orderLoyalty, never()).reverseQuietly(any(CustomerOrder.class));
    }

    @Test
    public void aShippedOrderKeepsItsPoints() {
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(CustomerOrder.class))).thenReturn(null);
        when(orders.findOne(ORDER)).thenReturn(order("SHIPPED"));

        try {
            service.cancel(ORDER, OWNER);
            fail("expected a conflict");
        } catch (OrderStatusConflictException expected) {
            // 409
        }
        verify(orderLoyalty, never()).reverseQuietly(any(CustomerOrder.class));
    }
}
