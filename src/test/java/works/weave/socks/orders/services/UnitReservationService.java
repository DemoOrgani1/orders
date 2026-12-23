package works.weave.socks.orders.services;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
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

public class UnitReservationService {
    private static final Instant NOW = Instant.parse("2026-12-21T12:00:00Z");
    private static final List<Item> BASKET = Collections.singletonList(new Item(null, "holy", 1, 99.99f));

    private MongoOperations mongo;
    private StockService stock;
    private ReservationService service;

    @Before
    public void setUp() {
        mongo = mock(MongoOperations.class);
        stock = mock(StockService.class);
        service = new ReservationService(mongo, stock, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    public void thePendingRecordIsWrittenBeforeTheCatalogueIsAsked() {
        String id = service.reserve(BASKET);

        assertNotNull(id);
        ArgumentCaptor<PendingReservation> pending = ArgumentCaptor.forClass(PendingReservation.class);
        InOrder inOrder = inOrder(mongo, stock);
        inOrder.verify(mongo).insert(pending.capture());
        inOrder.verify(stock).reserve(id, BASKET);
        assertEquals(id, pending.getValue().getId());
        assertEquals(Date.from(NOW), pending.getValue().getCreatedAt());
        verify(mongo, never()).remove(any(Query.class), eq(PendingReservation.class));
    }

    @Test
    public void eachReservationGetsItsOwnId() {
        assertNotEquals(service.reserve(BASKET), service.reserve(BASKET));
    }

    @Test
    public void aDefiniteRefusalLeavesNothingPending() {
        doThrow(new OutOfStockException("Holy is out of stock.")).when(stock).reserve(any(String.class), eq(BASKET));
        try {
            service.reserve(BASKET);
            fail("Expected OutOfStockException");
        } catch (OutOfStockException expected) {
            // ok
        }
        verify(mongo).remove(any(Query.class), eq(PendingReservation.class));
    }

    @Test
    public void anUncertainFailureKeepsThePendingRecordForTheReconciler() {
        doThrow(new StockUnavailableException("timeout", null)).when(stock).reserve(any(String.class), eq(BASKET));
        try {
            service.reserve(BASKET);
            fail("Expected StockUnavailableException");
        } catch (StockUnavailableException expected) {
            // ok
        }
        verify(mongo, never()).remove(any(Query.class), eq(PendingReservation.class));
    }

    @Test
    public void ifThePendingRecordCannotBeWrittenTheCatalogueIsNeverAsked() {
        doThrow(new RuntimeException("db down")).when(mongo).insert(any(PendingReservation.class));
        try {
            service.reserve(BASKET);
            fail("Expected the database failure");
        } catch (RuntimeException expected) {
            // ok
        }
        verify(stock, never()).reserve(any(String.class), any(List.class));
    }

    @Test
    public void placedForgetsThePendingRecordAndToleratesFailure() {
        doThrow(new RuntimeException("db down")).when(mongo).remove(any(Query.class), eq(PendingReservation.class));

        service.placed("res-1"); // must not throw: the order is already saved
    }

    @Test
    public void abandonReleasesByIdAndForgetsOnlyOnSuccess() {
        when(stock.release("res-1", BASKET)).thenReturn(true);
        service.abandon("res-1", BASKET);
        verify(mongo).remove(any(Query.class), eq(PendingReservation.class));

        reset(mongo);
        when(stock.release("res-2", BASKET)).thenReturn(false);
        service.abandon("res-2", BASKET);
        verify(mongo, never()).remove(any(Query.class), eq(PendingReservation.class));
    }
}
