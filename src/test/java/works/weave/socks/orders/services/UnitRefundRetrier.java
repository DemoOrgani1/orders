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

import static org.junit.Assert.*;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.*;

public class UnitRefundRetrier {
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");

    private MongoOperations mongo;
    private RefundService refunds;
    private RefundRetrier retrier;

    @Before
    public void setUp() {
        mongo = mock(MongoOperations.class);
        refunds = mock(RefundService.class);
        retrier = new RefundRetrier(mongo, refunds, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static CustomerOrder order(String id, String refundStatus) {
        CustomerOrder order = new CustomerOrder();
        order.setId(id);
        order.setRefundStatus(refundStatus);
        return order;
    }

    @Test
    public void looksOnlyForDuePendingRefunds() {
        when(mongo.find(any(Query.class), eq(CustomerOrder.class))).thenReturn(Arrays.<CustomerOrder>asList());
        retrier.retryDueRefunds();

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(query.capture(), eq(CustomerOrder.class));
        String criteria = query.getValue().getQueryObject().toString();
        assertTrue(criteria, criteria.contains("\"refundStatus\" : \"PENDING\""));
        assertTrue(criteria, criteria.contains("nextRefundAt") && criteria.contains("$or"));
        assertEquals(RefundRetrier.BATCH, query.getValue().getLimit());
    }

    @Test
    public void retriesEachAndCountsTheRefunded() {
        when(mongo.find(any(Query.class), eq(CustomerOrder.class)))
                .thenReturn(Arrays.asList(order("a", "PENDING"), order("b", "PENDING"), order("c", "PENDING")));
        when(refunds.refund("a")).thenReturn(order("a", "REFUNDED"));
        when(refunds.refund("b")).thenReturn(order("b", "PENDING"));     // payment still down
        when(refunds.refund("c")).thenThrow(new RuntimeException("db down"));

        assertEquals(1, retrier.retryDueRefunds());
        verify(refunds).refund("a");
        verify(refunds).refund("b");
        verify(refunds).refund("c");
    }

    private static works.weave.socks.orders.entities.OrderReturn ret(String id, String refundStatus) {
        works.weave.socks.orders.entities.OrderReturn ret = new works.weave.socks.orders.entities.OrderReturn();
        ret.setId(id);
        ret.setRefundStatus(refundStatus);
        return ret;
    }

    @Test
    public void retriesDueReturnRefundsToo() {
        when(mongo.find(any(Query.class), eq(works.weave.socks.orders.entities.OrderReturn.class)))
                .thenReturn(Arrays.asList(ret("o-R1", "PENDING"), ret("o-R2", "PENDING")));
        when(refunds.refundReturn("o-R1")).thenReturn(ret("o-R1", "REFUNDED"));
        when(refunds.refundReturn("o-R2")).thenThrow(new RuntimeException("db down"));

        assertEquals(1, retrier.retryDueReturnRefunds());

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(query.capture(), eq(works.weave.socks.orders.entities.OrderReturn.class));
        String criteria = query.getValue().getQueryObject().toString();
        assertTrue(criteria, criteria.contains("\"refundStatus\" : \"PENDING\"") && criteria.contains("nextRefundAt"));
        verify(refunds).refundReturn("o-R2");
    }

    @Test
    public void aFailedOrderRunStillRetriesReturns() {
        when(mongo.find(any(Query.class), eq(CustomerOrder.class))).thenThrow(new RuntimeException("db down"));
        retrier.run();
        verify(mongo).find(any(Query.class), eq(works.weave.socks.orders.entities.OrderReturn.class));
    }

    @Test
    public void aFailedRunDoesNotStopTheSchedule() {
        when(mongo.find(any(Query.class), eq(CustomerOrder.class))).thenThrow(new RuntimeException("db down"));
        retrier.run(); // must not throw
    }
}
