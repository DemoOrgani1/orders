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
import works.weave.socks.orders.entities.PendingReservation;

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

public class UnitStockReconciler {
    private static final Instant NOW = Instant.parse("2026-12-21T12:00:00Z");

    private MongoOperations mongo;
    private StockService stock;
    private StockReconciler reconciler;

    @Before
    public void setUp() {
        mongo = mock(MongoOperations.class);
        stock = mock(StockService.class);
        reconciler = new StockReconciler(mongo, stock, 300, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private void pending(PendingReservation... reservations) {
        when(mongo.find(any(Query.class), eq(PendingReservation.class))).thenReturn(java.util.Arrays.asList(reservations));
    }

    private static PendingReservation reservation(String id) {
        return new PendingReservation(id, Date.from(NOW.minusSeconds(600)), null);
    }

    @Test
    public void onlyReservationsOlderThanTheTimeoutAreLookedAt() {
        pending();
        reconciler.releaseAbandonedReservations();

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(query.capture(), eq(PendingReservation.class));
        String criteria = query.getValue().getQueryObject().toString();
        assertTrue(criteria, criteria.contains("createdAt") && criteria.contains("$lte"));
        assertEquals(Date.from(NOW.minusSeconds(300)),
                ((com.mongodb.DBObject) query.getValue().getQueryObject().get("createdAt")).get("$lte"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void anAbandonedReservationIsReleasedByIdAndForgotten() {
        pending(reservation("res-1"));
        when(mongo.exists(any(Query.class), eq(CustomerOrder.class))).thenReturn(false);
        when(stock.release(eq("res-1"), any(List.class))).thenReturn(true);

        assertEquals(1, reconciler.releaseAbandonedReservations());
        verify(mongo).remove(any(Query.class), eq(PendingReservation.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void aReservationOwnedByASavedOrderIsNeverReleased() {
        pending(reservation("res-1"));
        when(mongo.exists(any(Query.class), eq(CustomerOrder.class))).thenReturn(true);

        assertEquals(0, reconciler.releaseAbandonedReservations());
        verify(stock, never()).release(any(String.class), any(List.class));
        verify(mongo).remove(any(Query.class), eq(PendingReservation.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void aReservationOwnedByAReturnsReplacementIsNeverReleased() {
        pending(reservation("res-1"));
        when(mongo.exists(any(Query.class), eq(CustomerOrder.class))).thenReturn(false);
        when(mongo.exists(any(Query.class), eq(works.weave.socks.orders.entities.OrderReturn.class))).thenReturn(true);

        assertEquals(0, reconciler.releaseAbandonedReservations());
        verify(stock, never()).release(any(String.class), any(List.class));
        verify(mongo).remove(any(Query.class), eq(PendingReservation.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void aFailedReleaseIsKeptForTheNextRun() {
        pending(reservation("res-1"));
        when(stock.release(eq("res-1"), any(List.class))).thenReturn(false);

        assertEquals(0, reconciler.releaseAbandonedReservations());
        verify(mongo, never()).remove(any(Query.class), eq(PendingReservation.class));
    }

    private static CustomerOrder cancelledUnrestored(String reservationId) {
        CustomerOrder order = new CustomerOrder();
        order.setId("o1");
        order.setStatus("CANCELLED");
        order.setStockRestored(false);
        order.setReservationId(reservationId);
        order.setItems(Collections.singletonList(new Item(null, "holy", 1, 99.99f)));
        return order;
    }

    @Test
    @SuppressWarnings("unchecked")
    public void aFailedRestoreIsClaimedRetriedAndMarkedRestored() {
        CustomerOrder order = cancelledUnrestored("res-1");
        when(mongo.find(any(Query.class), eq(CustomerOrder.class))).thenReturn(Collections.singletonList(order));
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(CustomerOrder.class))).thenReturn(order);
        when(stock.release(eq("res-1"), any(List.class))).thenReturn(true);

        assertEquals(1, reconciler.retryFailedRestores());

        ArgumentCaptor<Query> claim = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> claimUpdate = ArgumentCaptor.forClass(Update.class);
        verify(mongo).findAndModify(claim.capture(), claimUpdate.capture(), any(FindAndModifyOptions.class),
                eq(CustomerOrder.class));
        String criteria = claim.getValue().getQueryObject().toString();
        assertTrue(criteria, criteria.contains("stockRestored") && criteria.contains("restoreClaimedUntil"));
        assertTrue(claimUpdate.getValue().getUpdateObject().toString().contains("restoreClaimedUntil"));

        ArgumentCaptor<Update> done = ArgumentCaptor.forClass(Update.class);
        verify(mongo).updateFirst(any(Query.class), done.capture(), eq(CustomerOrder.class));
        assertTrue(done.getValue().getUpdateObject().toString(),
                done.getValue().getUpdateObject().toString().contains("\"stockRestored\" : true"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void anOrderClaimedByAnotherInstanceIsSkipped() {
        when(mongo.find(any(Query.class), eq(CustomerOrder.class)))
                .thenReturn(Collections.singletonList(cancelledUnrestored("res-1")));
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(CustomerOrder.class))).thenReturn(null);

        assertEquals(0, reconciler.retryFailedRestores());
        verify(stock, never()).release(any(String.class), any(List.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void aRestoreThatFailsAgainStaysUnrestored() {
        CustomerOrder order = cancelledUnrestored(null);
        when(mongo.find(any(Query.class), eq(CustomerOrder.class))).thenReturn(Collections.singletonList(order));
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(CustomerOrder.class))).thenReturn(order);
        when(stock.release(any(String.class), any(List.class))).thenReturn(false);

        assertEquals(0, reconciler.retryFailedRestores());
        verify(mongo, never()).updateFirst(any(Query.class), any(Update.class), eq(CustomerOrder.class));
    }

    @Test
    public void runSurvivesADatabaseFailure() {
        when(mongo.find(any(Query.class), eq(PendingReservation.class))).thenThrow(new RuntimeException("db down"));
        when(mongo.find(any(Query.class), eq(CustomerOrder.class))).thenThrow(new RuntimeException("db down"));

        reconciler.run(); // must not throw, or the schedule would stop
    }
}
