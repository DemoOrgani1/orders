package works.weave.socks.orders.services;

import org.junit.Before;
import org.junit.Test;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import works.weave.socks.orders.entities.CustomerOrder;

import static org.junit.Assert.*;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.anyLong;
import static org.mockito.Matchers.anyString;
import static org.mockito.Matchers.argThat;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.*;

public class UnitOrderLoyalty {
    private static final String ORDER = "6b2a3b1aca03a80007bbd1fb";
    private static final String CUSTOMER = "57a98d98e4b00679b4a830b2";

    private LoyaltyService loyalty;
    private MongoOperations mongo;
    private OrderLoyalty orderLoyalty;

    @Before
    public void setUp() {
        loyalty = mock(LoyaltyService.class);
        mongo = mock(MongoOperations.class);
        orderLoyalty = new OrderLoyalty(loyalty, mongo);
    }

    private static CustomerOrder order(long earned, long redeemed) {
        CustomerOrder order = new CustomerOrder();
        order.setId(ORDER);
        order.setCustomerId(CUSTOMER);
        order.setPointsEarned(earned);
        order.setPointsRedeemed(redeemed);
        return order;
    }

    private void verifyFlagSet(String flag) {
        verify(mongo).updateFirst(any(Query.class),
                argThat(new org.hamcrest.BaseMatcher<Update>() {
                    @Override
                    public boolean matches(Object item) {
                        return item instanceof Update
                                && ((Update) item).getUpdateObject().toString().contains(flag);
                    }

                    @Override
                    public void describeTo(org.hamcrest.Description description) {
                        description.appendText("an update setting " + flag);
                    }
                }), eq(CustomerOrder.class));
    }

    @Test
    public void awardingRecordsTheEarnedPointsAndMarksTheOrder() {
        CustomerOrder order = order(15, 0);

        orderLoyalty.award(order);

        verify(loyalty).earn(CUSTOMER, ORDER, 15L);
        verifyFlagSet("pointsAwarded");
        assertEquals(Boolean.TRUE, order.getPointsAwarded());
    }

    @Test
    public void anOrderThatEarnsNothingIsMarkedWithoutAnEntry() {
        orderLoyalty.award(order(0, 0));

        verify(loyalty, never()).earn(anyString(), anyString(), anyLong());
        verifyFlagSet("pointsAwarded");
    }

    @Test
    public void aFailedAwardLeavesTheOrderForTheReconciler() {
        doThrow(new RuntimeException("db down")).when(loyalty).earn(anyString(), anyString(), anyLong());
        CustomerOrder order = order(15, 0);

        orderLoyalty.awardQuietly(order);

        verify(mongo, never()).updateFirst(any(Query.class), any(Update.class), eq(CustomerOrder.class));
        assertNull(order.getPointsAwarded());
    }

    @Test
    public void cancellingTakesBackWhatWasEarnedAndGivesBackWhatWasSpent() {
        CustomerOrder cancelled = order(15, 500);

        orderLoyalty.reverseQuietly(cancelled);

        verify(loyalty).clawBack(CUSTOMER, ORDER, 15L);
        verify(loyalty).returnRedeemed(CUSTOMER, ORDER);
        verifyFlagSet("pointsClawedBack");
        verifyFlagSet("pointsReturned");
        assertEquals(Boolean.TRUE, cancelled.getPointsClawedBack());
        assertEquals(Boolean.TRUE, cancelled.getPointsReturned());
    }

    @Test
    public void aFailedTakeBackStillGivesBackTheSpentPoints() {
        doThrow(new RuntimeException("db down")).when(loyalty).clawBack(anyString(), anyString(), anyLong());
        CustomerOrder cancelled = order(15, 500);

        orderLoyalty.reverseQuietly(cancelled);

        verify(loyalty).returnRedeemed(CUSTOMER, ORDER);
        assertNull(cancelled.getPointsClawedBack());
        assertEquals(Boolean.TRUE, cancelled.getPointsReturned());
    }

    @Test
    public void anOrderWithoutPointsNeedsNoEntries() {
        orderLoyalty.reverseQuietly(order(0, 0));

        verify(loyalty, never()).clawBack(anyString(), anyString(), anyLong());
        verify(loyalty, never()).returnRedeemed(anyString(), anyString());
    }
}
