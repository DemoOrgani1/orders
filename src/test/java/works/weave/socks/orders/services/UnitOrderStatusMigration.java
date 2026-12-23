package works.weave.socks.orders.services;

import com.mongodb.DBObject;
import com.mongodb.WriteResult;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import works.weave.socks.orders.entities.CustomerOrder;

import java.util.Collections;
import java.util.Date;
import java.util.List;

import static org.junit.Assert.*;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.*;

public class UnitOrderStatusMigration {
    private static final Date PLACED_ON = new Date(1766000000000L);

    private MongoOperations mongo;
    private OrderStatusMigration migration;

    @Before
    public void setUp() {
        mongo = mock(MongoOperations.class);
        migration = new OrderStatusMigration(mongo);
    }

    private static WriteResult matched(int n) {
        WriteResult result = mock(WriteResult.class);
        when(result.getN()).thenReturn(n);
        return result;
    }

    private static CustomerOrder placed(String id) {
        CustomerOrder order = new CustomerOrder();
        order.setId(id);
        order.setStatus("PLACED");
        order.setDate(PLACED_ON);
        return order;
    }

    @Test
    public void placedBecomesConfirmedWithItsOrderDateAndMissingBecomesShipped() {
        WriteResult one = matched(1);
        WriteResult four = matched(4);
        when(mongo.find(any(Query.class), eq(CustomerOrder.class)))
                .thenReturn(Collections.singletonList(placed("a")));
        when(mongo.updateFirst(any(Query.class), any(Update.class), eq(CustomerOrder.class))).thenReturn(one);
        when(mongo.updateMulti(any(Query.class), any(Update.class), eq(CustomerOrder.class))).thenReturn(four);

        int[] counts = migration.migrate();

        assertArrayEquals(new int[]{1, 4}, counts);
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).updateFirst(query.capture(), update.capture(), eq(CustomerOrder.class));
        // only while still PLACED, so a second instance (or a second start) changes nothing
        String criteria = query.getValue().getQueryObject().toString();
        assertTrue(criteria, criteria.contains("\"a\"") && criteria.contains("PLACED"));
        DBObject set = (DBObject) update.getValue().getUpdateObject().get("$set");
        assertEquals("CONFIRMED", set.get("status"));
        assertEquals(PLACED_ON, set.get("confirmedAt"));

        ArgumentCaptor<Query> missing = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> shipped = ArgumentCaptor.forClass(Update.class);
        verify(mongo).updateMulti(missing.capture(), shipped.capture(), eq(CustomerOrder.class));
        assertTrue(missing.getValue().getQueryObject().toString(),
                missing.getValue().getQueryObject().containsField("status")
                        && missing.getValue().getQueryObject().get("status") == null);
        assertEquals("SHIPPED", ((DBObject) shipped.getValue().getUpdateObject().get("$set")).get("status"));
    }

    @Test
    public void runningAgainChangesNothing() {
        WriteResult none = matched(0);
        when(mongo.find(any(Query.class), eq(CustomerOrder.class))).thenReturn(Collections.<CustomerOrder>emptyList());
        when(mongo.updateMulti(any(Query.class), any(Update.class), eq(CustomerOrder.class))).thenReturn(none);

        assertArrayEquals(new int[]{0, 0}, migration.migrate());
        verify(mongo, never()).updateFirst(any(Query.class), any(Update.class), eq(CustomerOrder.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void aFullBatchWhereNothingChangedDoesNotLoopForever() {
        List<CustomerOrder> full = new java.util.ArrayList<>();
        for (int i = 0; i < OrderStatusMigration.BATCH; i++) {
            full.add(placed("o" + i));
        }
        WriteResult none = matched(0);
        when(mongo.find(any(Query.class), eq(CustomerOrder.class))).thenReturn(full);
        when(mongo.updateFirst(any(Query.class), any(Update.class), eq(CustomerOrder.class))).thenReturn(none);
        when(mongo.updateMulti(any(Query.class), any(Update.class), eq(CustomerOrder.class))).thenReturn(none);

        assertArrayEquals(new int[]{0, 0}, migration.migrate());
        verify(mongo, times(1)).find(any(Query.class), eq(CustomerOrder.class));
    }

    @Test
    public void aFailureDoesNotStopStartup() throws Exception {
        when(mongo.find(any(Query.class), eq(CustomerOrder.class))).thenThrow(new RuntimeException("db down"));

        migration.run(null); // must not throw
    }
}
