package works.weave.socks.orders.services;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import works.weave.socks.orders.entities.CustomerOrder;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;

import static org.junit.Assert.*;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.anyString;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.*;

public class UnitDeliveryScheduler {
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");

    private MongoOperations mongo;
    private OrderStatusService statuses;
    private DeliveryScheduler scheduler;

    @Before
    public void setUp() {
        mongo = mock(MongoOperations.class);
        statuses = mock(OrderStatusService.class);
        scheduler = new DeliveryScheduler(mongo, statuses, 3, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static CustomerOrder order(String id) {
        CustomerOrder order = new CustomerOrder();
        order.setId(id);
        return order;
    }

    @Test
    public void looksForShippedOrdersShippedAtLeastThreeDaysAgoSkippingUnconfirmedShipments() {
        when(mongo.find(any(Query.class), eq(CustomerOrder.class))).thenReturn(Collections.<CustomerOrder>emptyList());

        scheduler.deliverDueOrders();

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(query.capture(), eq(CustomerOrder.class));
        String criteria = query.getValue().getQueryObject().toString();
        assertTrue(criteria, criteria.contains("\"status\" : \"SHIPPED\""));
        assertTrue(criteria, criteria.contains("shipmentConfirmed") && criteria.contains("$ne"));
        // timed from shippedAt, or from the order date for orders shipped before shippedAt existed
        assertTrue(criteria, criteria.contains("$or") && criteria.contains("shippedAt") && criteria.contains("date"));
        Date cutoff = Date.from(NOW.minusSeconds(3 * 24 * 60 * 60));
        assertTrue(criteria, criteria.contains(String.valueOf(cutoff.getTime()))
                || criteria.contains("2026-12-19T12:00:00"));
        assertEquals(DeliveryScheduler.BATCH, query.getValue().getLimit());
    }

    @Test
    public void deliversEachDueOrderAndSkipsOnesDeliveredMeanwhile() {
        when(mongo.find(any(Query.class), eq(CustomerOrder.class)))
                .thenReturn(Arrays.asList(order("a"), order("by-staff"), order("broken"), order("b")));
        when(statuses.deliver("by-staff")).thenThrow(new OrderStatusConflictException("already delivered"));
        when(statuses.deliver("broken")).thenThrow(new RuntimeException("db blip"));

        assertEquals(2, scheduler.deliverDueOrders());
        verify(statuses).deliver("a");
        verify(statuses).deliver("b");
    }

    @Test
    public void zeroDaysTurnsAutomaticDeliveryOff() {
        scheduler = new DeliveryScheduler(mongo, statuses, 0, Clock.fixed(NOW, ZoneOffset.UTC));

        assertEquals(0, scheduler.deliverDueOrders());
        verifyZeroInteractions(mongo);
        verify(statuses, never()).deliver(anyString());
    }

    @Test
    public void aFailedRunDoesNotThrowOutOfTheSchedule() {
        when(mongo.find(any(Query.class), eq(CustomerOrder.class))).thenThrow(new RuntimeException("db down"));

        scheduler.run(); // must not throw
    }
}
