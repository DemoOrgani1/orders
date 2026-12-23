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

import static org.junit.Assert.*;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.*;

public class UnitDispatchScheduler {
    private static final Instant NOW = Instant.parse("2026-12-21T12:00:00Z");

    private MongoOperations mongo;
    private OrderStatusService statuses;
    private DispatchScheduler scheduler;

    @Before
    public void setUp() {
        mongo = mock(MongoOperations.class);
        statuses = mock(OrderStatusService.class);
        scheduler = new DispatchScheduler(mongo, statuses, 1800, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static CustomerOrder order(String id) {
        CustomerOrder order = new CustomerOrder();
        order.setId(id);
        return order;
    }

    @Test
    public void looksOnlyForConfirmedOrdersOlderThanTheWindowOldestFirst() {
        when(mongo.find(any(Query.class), eq(CustomerOrder.class))).thenReturn(Collections.<CustomerOrder>emptyList());

        scheduler.dispatchDueOrders();

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(query.capture(), eq(CustomerOrder.class));
        String criteria = query.getValue().getQueryObject().toString();
        assertTrue(criteria, criteria.contains("\"status\" : \"CONFIRMED\""));
        assertTrue(criteria, criteria.contains("$lte"));
        // cutoff = now - 30 minutes
        assertEquals(java.util.Date.from(NOW.minusSeconds(1800)),
                ((com.mongodb.DBObject) query.getValue().getQueryObject().get("date")).get("$lte"));
        assertEquals(DispatchScheduler.BATCH, query.getValue().getLimit());
        assertTrue(query.getValue().getSortObject().toString(), query.getValue().getSortObject().toString().contains("date"));
        // orders in backoff are skipped until nextDispatchAt
        assertTrue(criteria, criteria.contains("$or") && criteria.contains("nextDispatchAt"));
        assertTrue(criteria, criteria.contains(String.valueOf(java.util.Date.from(NOW).getTime()))
                || criteria.contains("2026-12-21T12:00:00"));
    }

    @Test
    public void dispatchesEachDueOrder() {
        when(mongo.find(any(Query.class), eq(CustomerOrder.class))).thenReturn(Arrays.asList(order("a"), order("b")));

        assertEquals(2, scheduler.dispatchDueOrders());
        verify(statuses).ship("a");
        verify(statuses).ship("b");
    }

    @Test
    public void anOrderCancelledMeanwhileOrShippingDownDoesNotStopTheOthers() {
        when(mongo.find(any(Query.class), eq(CustomerOrder.class)))
                .thenReturn(Arrays.asList(order("cancelled"), order("down"), order("ok")));
        when(statuses.ship("cancelled")).thenThrow(new OrderStatusConflictException("This order has already been cancelled."));
        when(statuses.ship("down")).thenThrow(new ShippingUnavailableException("down", null));

        assertEquals(1, scheduler.dispatchDueOrders());
        verify(statuses).ship("ok");
    }

    @Test
    public void aFailedRunDoesNotThrowOutOfTheSchedule() {
        when(mongo.find(any(Query.class), eq(CustomerOrder.class))).thenThrow(new RuntimeException("db down"));

        scheduler.run(); // must not throw
    }
}
