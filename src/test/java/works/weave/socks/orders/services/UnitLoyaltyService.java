package works.weave.socks.orders.services;

import org.junit.Before;
import org.junit.Test;
import works.weave.socks.orders.entities.LoyaltyEntry;
import works.weave.socks.orders.values.LoyaltyEntryType;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;
import java.util.stream.Collectors;

import static org.junit.Assert.*;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.anyBoolean;
import static org.mockito.Matchers.anyLong;
import static org.mockito.Matchers.anyString;
import static org.mockito.Mockito.*;

public class UnitLoyaltyService {
    private static final Instant NOW = Instant.parse("2026-12-21T10:00:00Z");
    private static final String CUSTOMER = "57a98d98e4b00679b4a830b2";
    private static final String OTHER_CUSTOMER = "57a98d98e4b00679b4a830b5";
    private static final String ORDER = "6b28f29aca03a80007bbd1fb";
    private static final String OTHER_ORDER = "6b28f29aca03a80007bbd1fc";

    private InMemoryLoyaltyStore store;
    private LoyaltyService service;

    @Before
    public void setUp() {
        store = new InMemoryLoyaltyStore();
        service = new LoyaltyService(store, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    // ---------------------------------------------------------------- earn

    @Test
    public void earningAddsThePointsAndRecordsAnAppliedEntry() {
        LoyaltyEntry entry = service.earn(CUSTOMER, ORDER, 25);

        assertEquals(25L, service.balance(CUSTOMER));
        assertEquals(LoyaltyEntryType.entryId(ORDER, LoyaltyEntryType.EARN), entry.getId());
        assertEquals(LoyaltyEntryType.EARN, entry.getType());
        assertEquals(CUSTOMER, entry.getCustomerId());
        assertEquals(ORDER, entry.getOrderId());
        assertEquals(25L, entry.getPoints());
        assertEquals(Date.from(NOW), entry.getCreatedAt());
        assertTrue(entry.isApplied());
        assertTrue(store.stored(entry.getId()).isApplied());
        assertFalse(store.stored(entry.getId()).isRejected());
    }

    @Test
    public void earningTwiceForTheSameOrderAddsOnce() {
        service.earn(CUSTOMER, ORDER, 25);
        LoyaltyEntry again = service.earn(CUSTOMER, ORDER, 25);

        assertEquals(25L, service.balance(CUSTOMER));
        assertEquals(1, store.entryCount());
        assertEquals(1, store.balanceChanges());
        assertTrue(again.isApplied());
    }

    @Test
    public void earningAgainWithADifferentAmountKeepsTheFirstAmount() {
        service.earn(CUSTOMER, ORDER, 25);
        LoyaltyEntry again = service.earn(CUSTOMER, ORDER, 99);

        assertEquals(25L, again.getPoints());
        assertEquals(25L, service.balance(CUSTOMER));
    }

    @Test
    public void earningForTwoOrdersAddsBoth() {
        service.earn(CUSTOMER, ORDER, 25);
        service.earn(CUSTOMER, OTHER_ORDER, 10);

        assertEquals(35L, service.balance(CUSTOMER));
    }

    @Test
    public void zeroPointsRecordNothingAndDoNotTouchTheStore() {
        LoyaltyStore mockStore = mock(LoyaltyStore.class);
        LoyaltyService withMock = new LoyaltyService(mockStore, Clock.fixed(NOW, ZoneOffset.UTC));

        assertNull(withMock.earn(CUSTOMER, ORDER, 0));
        assertNull(withMock.redeem(CUSTOMER, ORDER, 0));
        assertNull(withMock.clawBack(CUSTOMER, ORDER, 0));
        verifyZeroInteractions(mockStore);
    }

    @Test
    public void negativePointsAreRejectedForEveryKindOfEntry() {
        expectThrows(IllegalArgumentException.class, () -> service.earn(CUSTOMER, ORDER, -1));
        expectThrows(IllegalArgumentException.class, () -> service.redeem(CUSTOMER, ORDER, -1));
        expectThrows(IllegalArgumentException.class, () -> service.clawBack(CUSTOMER, ORDER, -1));

        assertEquals(0, store.entryCount());
        assertEquals(0L, service.balance(CUSTOMER));
    }

    @Test
    public void blankCustomerOrOrderIsRejectedWithoutTouchingTheStore() {
        LoyaltyStore mockStore = mock(LoyaltyStore.class);
        LoyaltyService withMock = new LoyaltyService(mockStore, Clock.fixed(NOW, ZoneOffset.UTC));

        for (String blank : new String[]{null, "", "   "}) {
            expectThrows(IllegalArgumentException.class, () -> withMock.earn(blank, ORDER, 10));
            expectThrows(IllegalArgumentException.class, () -> withMock.earn(CUSTOMER, blank, 10));
            expectThrows(IllegalArgumentException.class, () -> withMock.redeem(blank, ORDER, 10));
            expectThrows(IllegalArgumentException.class, () -> withMock.redeem(CUSTOMER, blank, 10));
            expectThrows(IllegalArgumentException.class, () -> withMock.clawBack(blank, ORDER, 10));
            expectThrows(IllegalArgumentException.class, () -> withMock.clawBack(CUSTOMER, blank, 10));
        }
        verifyZeroInteractions(mockStore);
    }

    @Test
    public void blankCustomerHasNoBalanceAndNoEntries() {
        assertEquals(0L, service.balance(null));
        assertEquals(0L, service.balance("  "));
        assertTrue(service.recent(null, 10).isEmpty());
        assertTrue(service.recent("", 10).isEmpty());
    }

    // ---------------------------------------------------------------- redeem

    @Test
    public void redeemingWithinTheBalanceTakesThePoints() {
        service.earn(CUSTOMER, ORDER, 500);

        LoyaltyEntry entry = service.redeem(CUSTOMER, OTHER_ORDER, 300);

        assertEquals(200L, service.balance(CUSTOMER));
        assertEquals(LoyaltyEntryType.REDEEM, entry.getType());
        assertEquals(-300L, entry.getPoints());
        assertTrue(entry.isApplied());
        assertFalse(entry.isRejected());
    }

    @Test
    public void redeemingExactlyTheWholeBalanceLeavesZero() {
        service.earn(CUSTOMER, ORDER, 500);

        service.redeem(CUSTOMER, OTHER_ORDER, 500);

        assertEquals(0L, service.balance(CUSTOMER));
    }

    @Test
    public void redeemingTwiceForTheSameOrderTakesOnce() {
        service.earn(CUSTOMER, ORDER, 500);

        service.redeem(CUSTOMER, OTHER_ORDER, 300);
        service.redeem(CUSTOMER, OTHER_ORDER, 300);

        assertEquals(200L, service.balance(CUSTOMER));
    }

    @Test
    public void redeemingMoreThanTheBalanceIsRefusedAndRecordedAsRejected() {
        service.earn(CUSTOMER, ORDER, 100);
        String redeemId = LoyaltyEntryType.entryId(OTHER_ORDER, LoyaltyEntryType.REDEEM);

        expectThrows(InsufficientPointsException.class, () -> service.redeem(CUSTOMER, OTHER_ORDER, 101));

        assertEquals(100L, service.balance(CUSTOMER));
        assertTrue(store.stored(redeemId).isRejected());
        assertFalse(store.stored(redeemId).isApplied());
    }

    @Test
    public void retryingARefusedRedeemIsRefusedAgainAndTakesNothing() {
        service.earn(CUSTOMER, ORDER, 100);
        expectThrows(InsufficientPointsException.class, () -> service.redeem(CUSTOMER, OTHER_ORDER, 101));

        expectThrows(InsufficientPointsException.class, () -> service.redeem(CUSTOMER, OTHER_ORDER, 101));

        assertEquals(100L, service.balance(CUSTOMER));
        assertEquals(1, store.balanceChanges()); // only the EARN
    }

    @Test
    public void redeemingWithoutAnyAccountIsRefused() {
        expectThrows(InsufficientPointsException.class, () -> service.redeem(CUSTOMER, ORDER, 1));

        assertEquals(0L, service.balance(CUSTOMER));
    }

    // ---------------------------------------------------------------- claw back

    @Test
    public void clawingBackMayTakeTheBalanceBelowZero() {
        service.earn(CUSTOMER, ORDER, 100);
        service.redeem(CUSTOMER, OTHER_ORDER, 80);

        LoyaltyEntry entry = service.clawBack(CUSTOMER, ORDER, 100);

        assertEquals(-80L, service.balance(CUSTOMER));
        assertEquals(-100L, entry.getPoints());
        assertTrue(entry.isApplied());
    }

    @Test
    public void clawingBackTwiceForTheSameOrderTakesOnce() {
        service.clawBack(CUSTOMER, ORDER, 40);
        service.clawBack(CUSTOMER, ORDER, 40);

        assertEquals(-40L, service.balance(CUSTOMER));
        assertEquals(1, store.balanceChanges());
    }

    // ---------------------------------------------------------------- return redeemed

    @Test
    public void returningRedeemedPointsGivesBackExactlyWhatWasTakenAndSettlesTheRedeem() {
        service.earn(CUSTOMER, ORDER, 500);
        service.redeem(CUSTOMER, OTHER_ORDER, 200);

        LoyaltyEntry returned = service.returnRedeemed(CUSTOMER, OTHER_ORDER);

        assertEquals(500L, service.balance(CUSTOMER));
        assertEquals(LoyaltyEntryType.RETURN, returned.getType());
        assertEquals(200L, returned.getPoints());
        assertTrue(returned.isApplied());
        assertTrue(store.stored(LoyaltyEntryType.entryId(OTHER_ORDER, LoyaltyEntryType.REDEEM)).isSettled());
    }

    @Test
    public void returningRedeemedPointsTwiceGivesThemBackOnce() {
        service.earn(CUSTOMER, ORDER, 500);
        service.redeem(CUSTOMER, OTHER_ORDER, 200);

        service.returnRedeemed(CUSTOMER, OTHER_ORDER);
        service.returnRedeemed(CUSTOMER, OTHER_ORDER);

        assertEquals(500L, service.balance(CUSTOMER));
        assertEquals(3, store.balanceChanges()); // EARN, REDEEM, RETURN
    }

    @Test
    public void returningWithoutAnyRedeemDoesNothing() {
        service.earn(CUSTOMER, ORDER, 500);

        assertNull(service.returnRedeemed(CUSTOMER, OTHER_ORDER));

        assertEquals(500L, service.balance(CUSTOMER));
        assertNull(store.stored(LoyaltyEntryType.entryId(OTHER_ORDER, LoyaltyEntryType.RETURN)));
    }

    @Test
    public void returningARefusedRedeemDoesNothing() {
        service.earn(CUSTOMER, ORDER, 50);
        expectThrows(InsufficientPointsException.class, () -> service.redeem(CUSTOMER, OTHER_ORDER, 100));

        assertNull(service.returnRedeemed(CUSTOMER, OTHER_ORDER));

        assertEquals(50L, service.balance(CUSTOMER));
        assertNull(store.stored(LoyaltyEntryType.entryId(OTHER_ORDER, LoyaltyEntryType.RETURN)));
    }

    @Test
    public void returningARedeemThatWasRecordedButNeverTakenRejectsItAndGivesNothing() {
        service.earn(CUSTOMER, ORDER, 500);
        String redeemId = LoyaltyEntryType.entryId(OTHER_ORDER, LoyaltyEntryType.REDEEM);
        store.insertEntry(new LoyaltyEntry(CUSTOMER, OTHER_ORDER, LoyaltyEntryType.REDEEM, -200, Date.from(NOW)));

        assertNull(service.returnRedeemed(CUSTOMER, OTHER_ORDER));

        assertEquals(500L, service.balance(CUSTOMER));
        assertTrue(store.stored(redeemId).isRejected());
        assertNull(store.stored(LoyaltyEntryType.entryId(OTHER_ORDER, LoyaltyEntryType.RETURN)));
    }

    @Test
    public void aRedeemRejectedByReturnIsNeverTakenLater() {
        service.earn(CUSTOMER, ORDER, 500);
        store.insertEntry(new LoyaltyEntry(CUSTOMER, OTHER_ORDER, LoyaltyEntryType.REDEEM, -200, Date.from(NOW)));
        service.returnRedeemed(CUSTOMER, OTHER_ORDER);

        expectThrows(InsufficientPointsException.class, () -> service.redeem(CUSTOMER, OTHER_ORDER, 200));

        assertEquals(500L, service.balance(CUSTOMER));
    }

    @Test
    public void returningARedeemTheAccountAppliedButTheEntryNeverSawGivesThePointsBack() {
        // The instance stopped between the balance update and marking the entry applied.
        service.earn(CUSTOMER, ORDER, 500);
        String redeemId = LoyaltyEntryType.entryId(OTHER_ORDER, LoyaltyEntryType.REDEEM);
        store.insertEntry(new LoyaltyEntry(CUSTOMER, OTHER_ORDER, LoyaltyEntryType.REDEEM, -200, Date.from(NOW)));
        assertEquals(LoyaltyStore.ApplyResult.APPLIED, store.apply(CUSTOMER, redeemId, -200, true));
        assertFalse(store.stored(redeemId).isApplied());

        LoyaltyEntry returned = service.returnRedeemed(CUSTOMER, OTHER_ORDER);

        assertEquals(200L, returned.getPoints());
        assertEquals(500L, service.balance(CUSTOMER));
        assertFalse(store.stored(redeemId).isRejected());
        assertTrue(store.stored(redeemId).isSettled());
    }

    // ---------------------------------------------------------------- fixes found while writing these tests

    @Test
    public void aSpendThatLandsAfterItsGiveBackGaveUpIsGivenBackAndRefused() {
        // A give-back ran between recording the spend and applying it, saw nothing taken, and marked it rejected.
        InMemoryLoyaltyStore racing = new InMemoryLoyaltyStore() {
            @Override
            public synchronized LoyaltyStore.ApplyResult apply(String customerId, String entryId, long delta,
                                                               boolean requireBalance) {
                if (entryId.endsWith(":" + LoyaltyEntryType.REDEEM)) {
                    markRejected(entryId);
                }
                return super.apply(customerId, entryId, delta, requireBalance);
            }
        };
        LoyaltyService racingService = new LoyaltyService(racing, Clock.fixed(NOW, ZoneOffset.UTC));
        racingService.earn(CUSTOMER, ORDER, 500);

        expectThrows(InsufficientPointsException.class, () -> racingService.redeem(CUSTOMER, OTHER_ORDER, 200));

        assertEquals(500L, racingService.balance(CUSTOMER));
        assertNotNull(racing.stored(LoyaltyEntryType.entryId(OTHER_ORDER, LoyaltyEntryType.RETURN)));
    }

    @Test
    public void onlyASpendCanBeRejectedForBalanceAnythingElseStaysForARetry() {
        LoyaltyStore mockStore = mock(LoyaltyStore.class);
        when(mockStore.insertEntry(any(LoyaltyEntry.class))).thenReturn(true);
        when(mockStore.apply(anyString(), anyString(), anyLong(), anyBoolean()))
                .thenReturn(LoyaltyStore.ApplyResult.INSUFFICIENT);
        LoyaltyService withMock = new LoyaltyService(mockStore, Clock.fixed(NOW, ZoneOffset.UTC));

        IllegalStateException e = expectThrows(IllegalStateException.class, () -> withMock.earn(CUSTOMER, ORDER, 10));

        assertFalse(e instanceof InsufficientPointsException);
        verify(mockStore, never()).markRejected(anyString());
        verify(mockStore, never()).markApplied(anyString());
    }

    @Test
    public void pointsSpentByOneCustomerAreNeverReturnedToAnother() {
        service.earn(CUSTOMER, ORDER, 500);
        service.redeem(CUSTOMER, OTHER_ORDER, 200);

        expectThrows(IllegalStateException.class, () -> service.returnRedeemed(OTHER_CUSTOMER, OTHER_ORDER));

        assertEquals(300L, service.balance(CUSTOMER));
        assertEquals(0L, service.balance(OTHER_CUSTOMER));
    }

    // ---------------------------------------------------------------- recorded but unapplied

    @Test
    public void anEntryRecordedButNotAppliedIsAppliedOnceByALaterCall() {
        String earnId = LoyaltyEntryType.entryId(ORDER, LoyaltyEntryType.EARN);
        store.insertEntry(new LoyaltyEntry(CUSTOMER, ORDER, LoyaltyEntryType.EARN, 30, Date.from(NOW)));
        assertEquals(0L, service.balance(CUSTOMER));

        LoyaltyEntry first = service.earn(CUSTOMER, ORDER, 30);
        LoyaltyEntry second = service.earn(CUSTOMER, ORDER, 30);

        assertEquals(30L, service.balance(CUSTOMER));
        assertEquals(1, store.balanceChanges());
        assertTrue(first.isApplied());
        assertTrue(second.isApplied());
        assertTrue(store.stored(earnId).isApplied());
    }

    @Test
    public void aLaterCallAppliesTheRecordedAmountNotItsOwn() {
        store.insertEntry(new LoyaltyEntry(CUSTOMER, ORDER, LoyaltyEntryType.EARN, 30, Date.from(NOW)));

        service.earn(CUSTOMER, ORDER, 99);

        assertEquals(30L, service.balance(CUSTOMER));
    }

    @Test
    public void anEntryForTheSameOrderOwnedByAnotherCustomerIsAnError() {
        service.earn(CUSTOMER, ORDER, 10);

        IllegalStateException e = expectThrows(IllegalStateException.class,
                () -> service.earn(OTHER_CUSTOMER, ORDER, 10));

        assertFalse("must not look like a balance problem", e instanceof InsufficientPointsException);
        assertEquals(10L, service.balance(CUSTOMER));
        assertEquals(0L, service.balance(OTHER_CUSTOMER));
    }

    // ---------------------------------------------------------------- concurrency

    @Test
    public void sixteenConcurrentEarnsForOneOrderAddThePointsOnce() throws Exception {
        List<Future<LoyaltyEntry>> results = together(16, i -> () -> service.earn(CUSTOMER, ORDER, 25));

        for (Future<LoyaltyEntry> result : results) {
            LoyaltyEntry entry = result.get(10, TimeUnit.SECONDS); // rethrows any failure
            assertNotNull(entry);
            assertEquals(25L, entry.getPoints());
            assertTrue(entry.isApplied());
        }
        assertEquals(25L, service.balance(CUSTOMER));
        assertEquals(1, store.balanceChanges());
        assertEquals(1, store.entryCount());
    }

    @Test
    public void sixteenConcurrentRedeemsForDifferentOrdersNeverOverspend() throws Exception {
        service.earn(CUSTOMER, "seed-order", 500);

        List<Future<LoyaltyEntry>> results = together(16, i -> () -> service.redeem(CUSTOMER, "order-" + i, 100));

        int succeeded = 0;
        int refused = 0;
        for (Future<LoyaltyEntry> result : results) {
            try {
                assertNotNull(result.get(10, TimeUnit.SECONDS));
                succeeded++;
            } catch (ExecutionException e) {
                if (!(e.getCause() instanceof InsufficientPointsException)) {
                    throw new AssertionError("Unexpected failure", e.getCause());
                }
                refused++;
            }
        }
        assertEquals(5, succeeded);
        assertEquals(11, refused);
        assertEquals(0L, service.balance(CUSTOMER));
        assertTrue("balance went below 0", store.lowestBalance(CUSTOMER) >= 0);
        assertEquals(11, store.rejectedCount());
    }

    // ---------------------------------------------------------------- pointsEarnedFor

    @Test
    public void nothingIsEarnedForZeroNegativeOrNonNumbers() {
        assertEquals(0L, LoyaltyService.pointsEarnedFor(0));
        assertEquals(0L, LoyaltyService.pointsEarnedFor(-5.0));
        assertEquals(0L, LoyaltyService.pointsEarnedFor(Double.NaN));
        assertEquals(0L, LoyaltyService.pointsEarnedFor(Double.POSITIVE_INFINITY));
        assertEquals(0L, LoyaltyService.pointsEarnedFor(0.99));
    }

    @Test
    public void onlyWholeDollarsEarn() {
        assertEquals(24L, LoyaltyService.pointsEarnedFor(24.99));
        assertEquals(25L, LoyaltyService.pointsEarnedFor(25.0));
        assertEquals(1L, LoyaltyService.pointsEarnedFor(1.0));
    }

    @Test
    public void aWholeDollarAmountWithFloatingPointErrorStillEarnsTheWholeDollar() {
        assertEquals(25L, LoyaltyService.pointsEarnedFor(24.9999999));
    }

    // ---------------------------------------------------------------- helpers

    private interface Action {
        void run() throws Exception;
    }

    private static <T extends Throwable> T expectThrows(Class<T> type, Action action) {
        try {
            action.run();
        } catch (Throwable t) {
            if (type.isInstance(t)) {
                return type.cast(t);
            }
            throw new AssertionError("Expected " + type.getSimpleName() + " but got " + t, t);
        }
        fail("Expected " + type.getSimpleName() + " to be thrown");
        return null;
    }

    /** Starts all tasks at the same moment (behind a start gate) and waits for them to finish. */
    private static List<Future<LoyaltyEntry>> together(int threads, IntFunction<Callable<LoyaltyEntry>> task)
            throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<LoyaltyEntry>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                Callable<LoyaltyEntry> work = task.apply(i);
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return work.call();
                }));
            }
            assertTrue("threads did not start", ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            pool.shutdown();
            assertTrue("threads did not finish", pool.awaitTermination(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        return futures;
    }

    /**
     * Reproduces the conditional semantics LoyaltyStore documents, each method atomic. Entries are stored and
     * returned as copies, as a database would, so the service cannot pass by mutating its own objects.
     */
    static class InMemoryLoyaltyStore implements LoyaltyStore {
        private final Map<String, LoyaltyEntry> entries = new HashMap<>();
        private final Map<String, Long> balances = new HashMap<>();
        private final Map<String, Set<String>> appliedEntries = new HashMap<>();
        private final Map<String, Long> lowestBalances = new HashMap<>();
        private int balanceChanges;

        @Override
        public synchronized boolean insertEntry(LoyaltyEntry entry) {
            if (entries.containsKey(entry.getId())) {
                return false;
            }
            entries.put(entry.getId(), copy(entry));
            return true;
        }

        @Override
        public synchronized LoyaltyEntry findEntry(String entryId) {
            LoyaltyEntry entry = entries.get(entryId);
            return entry == null ? null : copy(entry);
        }

        @Override
        public synchronized LoyaltyStore.ApplyResult apply(String customerId, String entryId, long delta,
                                                           boolean requireBalance) {
            Set<String> applied = appliedEntries.computeIfAbsent(customerId, k -> new HashSet<>());
            balances.putIfAbsent(customerId, 0L);
            long balance = balances.get(customerId);
            if (applied.contains(entryId)) {
                return LoyaltyStore.ApplyResult.ALREADY_APPLIED;
            }
            if (requireBalance && balance < -delta) {
                return LoyaltyStore.ApplyResult.INSUFFICIENT;
            }
            balance += delta;
            balances.put(customerId, balance);
            applied.add(entryId);
            lowestBalances.merge(customerId, balance, Math::min);
            balanceChanges++;
            return LoyaltyStore.ApplyResult.APPLIED;
        }

        @Override
        public synchronized boolean isApplied(String customerId, String entryId) {
            Set<String> applied = appliedEntries.get(customerId);
            return applied != null && applied.contains(entryId);
        }

        @Override
        public synchronized void markApplied(String entryId) {
            LoyaltyEntry entry = entries.get(entryId);
            if (entry != null) {
                entry.setApplied(true);
            }
        }

        @Override
        public synchronized void markRejected(String entryId) {
            LoyaltyEntry entry = entries.get(entryId);
            if (entry != null) {
                entry.setRejected(true);
            }
        }

        @Override
        public synchronized void markSettled(String entryId) {
            LoyaltyEntry entry = entries.get(entryId);
            if (entry != null) {
                entry.setSettled(true);
            }
        }

        @Override
        public synchronized long balance(String customerId) {
            return balances.getOrDefault(customerId, 0L);
        }

        @Override
        public synchronized List<LoyaltyEntry> recent(String customerId, int limit) {
            return entries.values().stream()
                    .filter(e -> customerId.equals(e.getCustomerId()))
                    .sorted(Comparator.comparing(LoyaltyEntry::getCreatedAt).reversed())
                    .limit(limit)
                    .map(InMemoryLoyaltyStore::copy)
                    .collect(Collectors.toList());
        }

        @Override
        public synchronized List<LoyaltyEntry> unapplied(Date createdBefore, int limit) {
            return entries.values().stream()
                    .filter(e -> !e.isApplied() && !e.isRejected() && e.getCreatedAt().before(createdBefore))
                    .sorted(Comparator.comparing(LoyaltyEntry::getCreatedAt))
                    .limit(limit)
                    .map(InMemoryLoyaltyStore::copy)
                    .collect(Collectors.toList());
        }

        @Override
        public synchronized List<LoyaltyEntry> unsettledRedeems(Date createdBefore, int limit) {
            return entries.values().stream()
                    .filter(e -> LoyaltyEntryType.REDEEM.equals(e.getType()) && e.isApplied() && !e.isSettled()
                            && e.getCreatedAt().before(createdBefore))
                    .sorted(Comparator.comparing(LoyaltyEntry::getCreatedAt))
                    .limit(limit)
                    .map(InMemoryLoyaltyStore::copy)
                    .collect(Collectors.toList());
        }

        synchronized LoyaltyEntry stored(String entryId) {
            return findEntry(entryId);
        }

        synchronized int entryCount() {
            return entries.size();
        }

        synchronized int rejectedCount() {
            return (int) entries.values().stream().filter(LoyaltyEntry::isRejected).count();
        }

        synchronized int balanceChanges() {
            return balanceChanges;
        }

        synchronized long lowestBalance(String customerId) {
            return lowestBalances.getOrDefault(customerId, 0L);
        }

        private static LoyaltyEntry copy(LoyaltyEntry source) {
            LoyaltyEntry copy = new LoyaltyEntry(source.getCustomerId(), source.getOrderId(), source.getType(),
                    source.getPoints(), source.getCreatedAt());
            copy.setId(source.getId());
            copy.setApplied(source.isApplied());
            copy.setRejected(source.isRejected());
            copy.setSettled(source.isSettled());
            return copy;
        }
    }
}
