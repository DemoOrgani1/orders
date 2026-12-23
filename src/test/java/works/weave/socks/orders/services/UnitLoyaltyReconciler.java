package works.weave.socks.orders.services;

import org.junit.Before;
import org.junit.Test;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import works.weave.socks.orders.entities.CustomerOrder;
import works.weave.socks.orders.entities.LoyaltyEntry;
import works.weave.socks.orders.values.LoyaltyEntryType;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.Date;

import static org.junit.Assert.*;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.anyInt;
import static org.mockito.Matchers.anyString;
import static org.mockito.Matchers.argThat;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.*;

public class UnitLoyaltyReconciler {
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final String CUSTOMER = "57a98d98e4b00679b4a830b2";
    private static final String ORDER = "6b2a3b1aca03a80007bbd1fb";

    private MongoOperations mongo;
    private LoyaltyStore store;
    private LoyaltyService loyalty;
    private OrderLoyalty orderLoyalty;
    private LoyaltyReconciler reconciler;

    @Before
    public void setUp() {
        mongo = mock(MongoOperations.class);
        store = mock(LoyaltyStore.class);
        loyalty = mock(LoyaltyService.class);
        orderLoyalty = mock(OrderLoyalty.class);
        reconciler = new LoyaltyReconciler(mongo, store, loyalty, orderLoyalty, Clock.fixed(NOW, ZoneOffset.UTC));
        when(store.unapplied(any(Date.class), anyInt())).thenReturn(Collections.<LoyaltyEntry>emptyList());
        when(store.unsettledRedeems(any(Date.class), anyInt())).thenReturn(Collections.<LoyaltyEntry>emptyList());
        when(mongo.find(any(Query.class), eq(CustomerOrder.class))).thenReturn(Collections.<CustomerOrder>emptyList());
    }

    private static LoyaltyEntry entry(String type, long points) {
        return new LoyaltyEntry(CUSTOMER, ORDER, type, points, Date.from(NOW.minusSeconds(600)));
    }

    private static org.hamcrest.Matcher<Query> queryMentioning(final String text) {
        return new org.hamcrest.BaseMatcher<Query>() {
            @Override
            public boolean matches(Object item) {
                return item instanceof Query && ((Query) item).getQueryObject().toString().contains(text);
            }

            @Override
            public void describeTo(org.hamcrest.Description description) {
                description.appendText("a query mentioning " + text);
            }
        };
    }

    @Test
    public void nothingToDoDoesNothing() {
        assertEquals(0, reconciler.reconcile());
        verifyZeroInteractions(loyalty, orderLoyalty);
    }

    @Test
    public void anUnappliedEarnIsAppliedThroughTheAtMostOncePath() {
        LoyaltyEntry earn = entry(LoyaltyEntryType.EARN, 15);
        when(store.unapplied(any(Date.class), anyInt())).thenReturn(Collections.singletonList(earn));

        assertEquals(1, reconciler.applyUnapplied());

        verify(loyalty).apply(earn);
    }

    @Test
    public void anUnappliedSpendIsNeverTakenLate() {
        LoyaltyEntry redeem = entry(LoyaltyEntryType.REDEEM, -500);
        when(store.unapplied(any(Date.class), anyInt())).thenReturn(Collections.singletonList(redeem));
        when(store.isApplied(CUSTOMER, redeem.getId())).thenReturn(false);

        reconciler.applyUnapplied();

        verify(store).markRejected(redeem.getId());
        verify(loyalty, never()).apply(any(LoyaltyEntry.class));
    }

    @Test
    public void aSpendThatDidTakeIsMarkedApplied() {
        LoyaltyEntry redeem = entry(LoyaltyEntryType.REDEEM, -500);
        when(store.unapplied(any(Date.class), anyInt())).thenReturn(Collections.singletonList(redeem));
        when(store.isApplied(CUSTOMER, redeem.getId())).thenReturn(true);

        reconciler.applyUnapplied();

        verify(store).markApplied(redeem.getId());
        verify(store, never()).markRejected(anyString());
    }

    @Test
    public void unawardedOrdersAreAwarded() {
        CustomerOrder order = new CustomerOrder();
        order.setId(ORDER);
        order.setPointsAwarded(false);
        when(mongo.find(argThat(queryMentioning("pointsAwarded")), eq(CustomerOrder.class)))
                .thenReturn(Collections.singletonList(order));

        assertEquals(1, reconciler.awardUnawarded());

        verify(orderLoyalty).award(order);
    }

    @Test
    public void aSpendWhoseCheckoutNeverSavedTheOrderIsGivenBack() {
        LoyaltyEntry redeem = entry(LoyaltyEntryType.REDEEM, -500);
        redeem.setApplied(true);
        when(store.unsettledRedeems(any(Date.class), anyInt())).thenReturn(Collections.singletonList(redeem));
        when(mongo.findById(ORDER, CustomerOrder.class)).thenReturn(null);

        assertEquals(1, reconciler.returnOrphanedSpends());

        verify(loyalty).returnRedeemed(CUSTOMER, ORDER);
    }

    @Test
    public void aSpendWhoseOrderWasSavedIsSettledNotReturned() {
        LoyaltyEntry redeem = entry(LoyaltyEntryType.REDEEM, -500);
        redeem.setApplied(true);
        when(store.unsettledRedeems(any(Date.class), anyInt())).thenReturn(Collections.singletonList(redeem));
        when(mongo.findById(ORDER, CustomerOrder.class)).thenReturn(new CustomerOrder());

        reconciler.returnOrphanedSpends();

        verify(loyalty).settleRedeemed(ORDER);
        verify(loyalty, never()).returnRedeemed(anyString(), anyString());
    }

    private LoyaltyEntry orphanCandidate(CustomerOrder order) {
        LoyaltyEntry redeem = entry(LoyaltyEntryType.REDEEM, -500);
        redeem.setApplied(true);
        when(store.unsettledRedeems(any(Date.class), anyInt())).thenReturn(Collections.singletonList(redeem));
        when(mongo.findById(ORDER, CustomerOrder.class)).thenReturn(order);
        return redeem;
    }

    @Test
    public void aSpendOnAStillPendingOrderIsLeftForTheSweeper() {
        CustomerOrder pending = new CustomerOrder();
        pending.setStatus("PENDING");
        orphanCandidate(pending);

        assertEquals(0, reconciler.returnOrphanedSpends());

        verify(loyalty, never()).settleRedeemed(anyString());
        verify(loyalty, never()).returnRedeemed(anyString(), anyString());
    }

    @Test
    public void aSpendOnAFailedCheckoutIsGivenBack() {
        CustomerOrder failed = new CustomerOrder();
        failed.setStatus("CANCELLED");
        failed.setCancelReason("Payment declined"); // and no confirmedAt: it was never placed
        orphanCandidate(failed);

        reconciler.returnOrphanedSpends();

        verify(loyalty).returnRedeemed(CUSTOMER, ORDER);
        verify(loyalty, never()).settleRedeemed(anyString());
    }

    @Test
    public void aSpendOnAConfirmedOrderTheShopperCancelledIsSettled() {
        CustomerOrder cancelled = new CustomerOrder();
        cancelled.setStatus("CANCELLED");
        cancelled.setConfirmedAt(Date.from(NOW.minusSeconds(3600)));
        cancelled.setCancelReason("Cancelled by you");
        orphanCandidate(cancelled);

        reconciler.returnOrphanedSpends();

        // settled here; reverseCancelled gives the points back exactly once
        verify(loyalty).settleRedeemed(ORDER);
        verify(loyalty, never()).returnRedeemed(anyString(), anyString());
    }

    @Test
    public void unawardedSearchNeverMatchesPendingOrders() {
        reconciler.awardUnawarded();

        verify(mongo).find(argThat(queryMentioning("\"$ne\" : \"PENDING\"")), eq(CustomerOrder.class));
    }

    @Test
    public void cancelledOrdersStillOwingAReversalAreReversed() {
        CustomerOrder cancelled = new CustomerOrder();
        cancelled.setId(ORDER);
        when(mongo.find(argThat(queryMentioning("pointsClawedBack")), eq(CustomerOrder.class)))
                .thenReturn(Collections.singletonList(cancelled));

        assertEquals(1, reconciler.reverseCancelled());

        verify(orderLoyalty).reverseQuietly(cancelled);
    }

    @Test
    public void onlySpendsOlderThanTenMinutesAreTreatedAsOrphans() {
        reconciler.returnOrphanedSpends();

        verify(store).unsettledRedeems(eq(Date.from(NOW.minusSeconds(600))), anyInt());
    }

    @Test
    public void aFailureOnOneEntryDoesNotStopTheOthers() {
        LoyaltyEntry first = entry(LoyaltyEntryType.EARN, 15);
        LoyaltyEntry second = new LoyaltyEntry(CUSTOMER, "other-order", LoyaltyEntryType.RETURN, 200,
                Date.from(NOW.minusSeconds(600)));
        when(store.unapplied(any(Date.class), anyInt())).thenReturn(java.util.Arrays.asList(first, second));
        when(loyalty.apply(first)).thenThrow(new RuntimeException("db blip"));

        assertEquals(1, reconciler.applyUnapplied());

        verify(loyalty).apply(second);
    }
}
