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
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.*;

public class UnitPendingOrderSweeper {
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");

    private MongoOperations mongo;
    private CheckoutOrders checkout;
    private PendingOrderSweeper sweeper;

    @Before
    public void setUp() {
        mongo = mock(MongoOperations.class);
        checkout = mock(CheckoutOrders.class);
        sweeper = new PendingOrderSweeper(mongo, checkout, 300, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static CustomerOrder order(String id) {
        CustomerOrder order = new CustomerOrder();
        order.setId(id);
        return order;
    }

    @Test
    public void looksOnlyForPendingOrdersOlderThanTheTimeout() {
        when(mongo.find(any(Query.class), eq(CustomerOrder.class))).thenReturn(Collections.<CustomerOrder>emptyList());

        sweeper.sweep();

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(query.capture(), eq(CustomerOrder.class));
        assertTrue(query.getValue().getQueryObject().toString(),
                query.getValue().getQueryObject().toString().contains("\"status\" : \"PENDING\""));
        assertEquals(Date.from(NOW.minusSeconds(300)),
                ((com.mongodb.DBObject) query.getValue().getQueryObject().get("date")).get("$lt"));
        assertEquals(PendingOrderSweeper.BATCH, query.getValue().getLimit());
    }

    @Test
    public void cancelsEachStuckOrderAndCountsOnlyThoseItCancelled() {
        when(mongo.find(any(Query.class), eq(CustomerOrder.class)))
                .thenReturn(Arrays.asList(order("a"), order("confirmed-meanwhile"), order("broken"), order("b")));
        when(checkout.interrupt("a")).thenReturn(true);
        when(checkout.interrupt("confirmed-meanwhile")).thenReturn(false);
        when(checkout.interrupt("broken")).thenThrow(new RuntimeException("db blip"));
        when(checkout.interrupt("b")).thenReturn(true);

        assertEquals(2, sweeper.sweep());
        verify(checkout).interrupt("b"); // one failure doesn't stop the rest
    }

    @Test
    public void aFailedRunDoesNotThrowOutOfTheSchedule() {
        when(mongo.find(any(Query.class), eq(CustomerOrder.class))).thenThrow(new RuntimeException("db down"));

        sweeper.run(); // must not throw
    }
}
