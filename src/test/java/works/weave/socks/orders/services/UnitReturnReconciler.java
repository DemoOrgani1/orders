package works.weave.socks.orders.services;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import works.weave.socks.orders.entities.OrderReturn;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;

import static org.junit.Assert.*;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.*;

public class UnitReturnReconciler {
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");

    private MongoOperations mongo;
    private ReturnService returns;
    private ReturnReconciler reconciler;

    @Before
    public void setUp() {
        mongo = mock(MongoOperations.class);
        returns = mock(ReturnService.class);
        reconciler = new ReturnReconciler(mongo, returns, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static OrderReturn ret(String id, String status) {
        OrderReturn ret = new OrderReturn();
        ret.setId(id);
        ret.setStatus(status);
        return ret;
    }

    private void found(OrderReturn... found) {
        when(mongo.find(any(Query.class), eq(OrderReturn.class))).thenReturn(Arrays.asList(found));
    }

    private String query() {
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(query.capture(), eq(OrderReturn.class));
        return query.getValue().getQueryObject().toString();
    }

    @Test
    public void unrestoredReceivedReturnsAreRestockedAgain() {
        OrderReturn a = ret("o-R1", "RECEIVED");
        OrderReturn b = ret("o-R2", "REFUNDED");
        found(a, b);
        when(returns.restock(a)).thenReturn(true);
        when(returns.restock(b)).thenReturn(false);

        assertEquals(1, reconciler.retryRestocks());
        String q = query();
        assertTrue(q, q.contains("\"stockRestored\" : false") && q.contains("\"$in\"") && q.contains("RECEIVED")
                && !q.contains("CANCELLED"));
    }

    @Test
    public void dueReplacementsAreDispatched() {
        found(ret("o-R1", "RECEIVED"), ret("o-R2", "RECEIVED"));
        when(returns.dispatchReplacement("o-R1")).thenReturn(ret("o-R1", "REPLACEMENT_SHIPPED"));
        when(returns.dispatchReplacement("o-R2")).thenReturn(ret("o-R2", "RECEIVED")); // refused again

        assertEquals(1, reconciler.retryDispatches());
        String q = query();
        assertTrue(q, q.contains("REPLACEMENT") && q.contains("shipmentConfirmed") && q.contains("nextDispatchAt"));
    }

    @Test
    public void pointsNotTakenBackYetAreRetried() {
        OrderReturn a = ret("o-R1", "REFUNDED");
        found(a);
        when(returns.clawBackPoints(a)).thenReturn(true);

        assertEquals(1, reconciler.retryClawbacks());
        String q = query();
        assertTrue(q, q.contains("\"type\" : \"REFUND\"") && q.contains("pointsClawedBack"));
    }

    @Test
    public void refundsNeverOpenedBecauseReceivingWasInterruptedAreOpened() {
        OrderReturn stuck = ret("o-R1", "RECEIVED");
        OrderReturn broken = ret("o-R2", "RECEIVED");
        found(stuck, broken);
        doAnswer(invocation -> {
            ((OrderReturn) invocation.getArguments()[0]).setRefundStatus("PENDING");
            return null;
        }).when(returns).settleRefund(stuck);
        doThrow(new RuntimeException("db down")).when(returns).settleRefund(broken);

        assertEquals(1, reconciler.retryUnopenedRefunds());
        String q = query();
        assertTrue(q, q.contains("\"type\" : \"REFUND\"") && q.contains("\"status\" : \"RECEIVED\"")
                && q.contains("\"refundStatus\" : { \"$exists\" : false}"));
    }

    @Test
    public void pointsAreOnlyTakenBackOnceTheRefundIsOpen() {
        found();
        reconciler.retryClawbacks();
        String q = query();
        assertTrue(q, q.contains("\"refundStatus\" : { \"$exists\" : true}"));
    }

    @Test
    public void oneFailingStepDoesNotStopTheOthers() {
        when(mongo.find(any(Query.class), eq(OrderReturn.class))).thenThrow(new RuntimeException("db down"));
        reconciler.run(); // must not throw
        verify(mongo, times(5)).find(any(Query.class), eq(OrderReturn.class));
    }

    @Test
    public void cancelledOrExpiredReturnsNotFullyReleasedAreReleasedAgain() {
        OrderReturn a = ret("o-R1", "CANCELLED");
        OrderReturn b = ret("o-R2", "EXPIRED");
        found(a, b);
        doAnswer(invocation -> {
            a.setStockRestored(true);
            a.setClaimReleased(true);
            return null;
        }).when(returns).release(a);
        doThrow(new RuntimeException("catalogue down")).when(returns).release(b);

        assertEquals(1, reconciler.retryReleases());
        String q = query();
        assertTrue(q, q.contains("CANCELLED") && q.contains("EXPIRED") && q.contains("claimReleased")
                && q.contains("stockRestored"));
    }
}
