package works.weave.socks.orders.services;

import com.mongodb.DBObject;
import com.mongodb.WriteResult;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.convert.DbRefResolver;
import org.springframework.data.mongodb.core.convert.MappingMongoConverter;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import works.weave.socks.orders.controllers.OrdersController;
import works.weave.socks.orders.entities.CustomerOrder;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;

import static org.junit.Assert.*;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.*;

public class UnitCheckoutOrders {
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final String ORDER = "6b2a3b1aca03a80007bbd1fb";

    private MongoOperations mongo;
    private CheckoutOrders checkout;

    @Before
    public void setUp() {
        mongo = mock(MongoOperations.class);
        MappingMongoConverter converter = new MappingMongoConverter(mock(DbRefResolver.class), new MongoMappingContext());
        converter.afterPropertiesSet();
        when(mongo.getConverter()).thenReturn(converter);
        checkout = new CheckoutOrders(mongo, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static CustomerOrder order() {
        CustomerOrder order = new CustomerOrder();
        order.setId(ORDER);
        order.setCustomerId("c1");
        order.setDate(new Date(0));
        return order;
    }

    private static WriteResult matched(int n) {
        WriteResult result = mock(WriteResult.class);
        when(result.getN()).thenReturn(n);
        return result;
    }

    @Test
    public void pendingInsertsRatherThanOverwrites() {
        CustomerOrder order = order();

        checkout.pending(order);

        assertEquals("PENDING", order.getStatus());
        verify(mongo).insert(order);
    }

    @Test
    public void confirmOnlyMatchesThePendingOrderAndKeepsItsDate() {
        CustomerOrder order = order();
        order.setReservationId("res-1");
        CustomerOrder stored = order();
        stored.setStatus("CONFIRMED");
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(CustomerOrder.class))).thenReturn(stored);

        assertSame(stored, checkout.confirm(order));

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).findAndModify(query.capture(), update.capture(), any(FindAndModifyOptions.class),
                eq(CustomerOrder.class));
        String criteria = query.getValue().getQueryObject().toString();
        assertTrue(criteria, criteria.contains(ORDER) && criteria.contains("PENDING"));
        // operators only: a replacement document would wipe every field it leaves out
        for (String key : update.getValue().getUpdateObject().keySet()) {
            assertTrue(key, key.startsWith("$"));
        }
        DBObject set = (DBObject) update.getValue().getUpdateObject().get("$set");
        assertEquals("CONFIRMED", set.get("status"));
        assertEquals(Date.from(NOW), set.get("confirmedAt"));
        assertEquals("res-1", set.get("reservationId"));
        assertFalse("the date it was placed is kept", set.containsField("date"));
        assertFalse(set.containsField("_id"));
    }

    @Test(expected = IllegalStateException.class)
    public void confirmingAnOrderNoLongerPendingFails() {
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(CustomerOrder.class))).thenReturn(null);

        checkout.confirm(order());
    }

    @Test
    public void aFailedCheckoutIsCancelledWithTheReasonAndNoRefund() {
        checkout.fail(ORDER, "Payment declined");

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).updateFirst(query.capture(), update.capture(), eq(CustomerOrder.class));
        assertTrue(query.getValue().getQueryObject().toString().contains("PENDING"));
        DBObject set = (DBObject) update.getValue().getUpdateObject().get("$set");
        assertEquals("CANCELLED", set.get("status"));
        assertEquals("Payment declined", set.get("cancelReason"));
        assertEquals("NOT_REQUIRED", set.get("refundStatus"));
        assertEquals(Date.from(NOW), set.get("cancelledAt"));
    }

    @Test
    public void failingToRecordAFailedCheckoutDoesNotHideTheOriginalError() {
        when(mongo.updateFirst(any(Query.class), any(Update.class), eq(CustomerOrder.class)))
                .thenThrow(new RuntimeException("db down"));

        checkout.fail(ORDER, "Payment declined"); // must not throw
    }

    @Test
    public void interruptReportsWhetherItCancelled() {
        WriteResult one = matched(1);
        WriteResult none = matched(0);
        when(mongo.updateFirst(any(Query.class), any(Update.class), eq(CustomerOrder.class))).thenReturn(one, none);

        assertTrue(checkout.interrupt(ORDER));
        assertFalse(checkout.interrupt(ORDER));
    }

    @Test
    public void reasonsShownToTheShopper() {
        OrdersController controller = new OrdersController();
        assertEquals("Payment declined",
                CheckoutOrders.reasonFor(controller.new PaymentDeclinedException("card says no: 4111")));
        assertEquals("Holy is out of stock.", CheckoutOrders.reasonFor(new OutOfStockException("Holy is out of stock.")));
        assertEquals("This coupon has expired.",
                CheckoutOrders.reasonFor(new InvalidCouponException("This coupon has expired.")));
        assertEquals("Not enough loyalty points", CheckoutOrders.reasonFor(new InsufficientPointsException("x")));
        assertEquals("A service was unavailable",
                CheckoutOrders.reasonFor(new java.util.concurrent.TimeoutException()));
        assertEquals("A service was unavailable", CheckoutOrders.reasonFor(new RuntimeException("NPE at line 3")));
    }
}
