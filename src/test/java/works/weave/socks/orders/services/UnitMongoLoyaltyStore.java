package works.weave.socks.orders.services;

import com.mongodb.DBObject;
import com.mongodb.WriteResult;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import works.weave.socks.orders.entities.LoyaltyAccount;
import works.weave.socks.orders.entities.LoyaltyEntry;
import works.weave.socks.orders.repositories.LoyaltyEntryRepository;
import works.weave.socks.orders.values.LoyaltyEntryType;

import java.time.Instant;
import java.util.Date;

import static org.junit.Assert.*;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.*;

public class UnitMongoLoyaltyStore {
    private static final Instant NOW = Instant.parse("2026-12-21T10:00:00Z");
    private static final String CUSTOMER = "57a98d98e4b00679b4a830b2";
    private static final String ORDER = "6b28f29aca03a80007bbd1fb";
    private static final String REDEEM_ID = LoyaltyEntryType.entryId(ORDER, LoyaltyEntryType.REDEEM);
    private static final String EARN_ID = LoyaltyEntryType.entryId(ORDER, LoyaltyEntryType.EARN);

    private MongoOperations mongo;
    private LoyaltyEntryRepository entries;
    private MongoLoyaltyStore store;

    @Before
    public void setUp() {
        mongo = mock(MongoOperations.class);
        entries = mock(LoyaltyEntryRepository.class);
        store = new MongoLoyaltyStore(mongo, entries);
    }

    private static WriteResult matched(int n) {
        WriteResult result = mock(WriteResult.class);
        when(result.getN()).thenReturn(n);
        return result;
    }

    private void accountUpdateMatches(int n) {
        WriteResult result = matched(n);
        when(mongo.updateFirst(any(Query.class), any(Update.class), eq(LoyaltyAccount.class))).thenReturn(result);
    }

    private void accountHasApplied(boolean applied) {
        LoyaltyAccount account = applied ? new LoyaltyAccount(CUSTOMER) : null;
        when(mongo.findOne(any(Query.class), eq(LoyaltyAccount.class))).thenReturn(account);
    }

    // ---------------------------------------------------------------- apply: the query and update sent

    @Test
    public void applyOnlyMatchesAnAccountThatHasNotAppliedTheEntryAndCoversTheSpend() {
        accountUpdateMatches(1);

        store.apply(CUSTOMER, REDEEM_ID, -300, true);

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).updateFirst(query.capture(), any(Update.class), eq(LoyaltyAccount.class));
        DBObject criteria = query.getValue().getQueryObject();
        assertEquals(criteria.toString(), CUSTOMER, criteria.get("_id"));
        assertEquals(criteria.toString(), REDEEM_ID, ((DBObject) criteria.get("appliedEntries")).get("$ne"));
        assertEquals(criteria.toString(), 300L, ((DBObject) criteria.get("balance")).get("$gte"));
    }

    @Test
    public void applyWithoutRequiredBalanceHasNoBalanceCondition() {
        accountUpdateMatches(1);

        store.apply(CUSTOMER, EARN_ID, 25, false);

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).updateFirst(query.capture(), any(Update.class), eq(LoyaltyAccount.class));
        DBObject criteria = query.getValue().getQueryObject();
        assertEquals(criteria.toString(), CUSTOMER, criteria.get("_id"));
        assertEquals(criteria.toString(), EARN_ID, ((DBObject) criteria.get("appliedEntries")).get("$ne"));
        assertFalse(criteria.toString(), criteria.containsField("balance"));
    }

    @Test
    public void applyChangesTheBalanceAndRemembersTheEntryInOneUpdate() {
        accountUpdateMatches(1);

        store.apply(CUSTOMER, REDEEM_ID, -300, true);

        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).updateFirst(any(Query.class), update.capture(), eq(LoyaltyAccount.class));
        DBObject changes = update.getValue().getUpdateObject();
        assertEquals(changes.toString(), -300L, ((DBObject) changes.get("$inc")).get("balance"));
        assertEquals(changes.toString(), REDEEM_ID, ((DBObject) changes.get("$addToSet")).get("appliedEntries"));
    }

    @Test
    public void applyFirstMakesSureTheAccountExistsWithoutTouchingAnExistingBalance() {
        accountUpdateMatches(1);

        store.apply(CUSTOMER, EARN_ID, 25, false);

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        InOrder inOrder = inOrder(mongo);
        inOrder.verify(mongo).upsert(query.capture(), update.capture(), eq(LoyaltyAccount.class));
        inOrder.verify(mongo).updateFirst(any(Query.class), any(Update.class), eq(LoyaltyAccount.class));
        assertEquals(CUSTOMER, query.getValue().getQueryObject().get("_id"));
        DBObject changes = update.getValue().getUpdateObject();
        assertEquals(changes.toString(), 0L, ((DBObject) changes.get("$setOnInsert")).get("balance"));
        assertFalse(changes.toString(), changes.containsField("$set"));
        assertFalse(changes.toString(), changes.containsField("$inc"));
    }

    // ---------------------------------------------------------------- apply: the result

    @Test
    public void applyIsAppliedWhenTheUpdateMatched() {
        accountUpdateMatches(1);

        assertEquals(LoyaltyStore.ApplyResult.APPLIED, store.apply(CUSTOMER, EARN_ID, 25, false));
        verify(mongo, never()).findOne(any(Query.class), eq(LoyaltyAccount.class));
    }

    @Test
    public void applyIsAlreadyAppliedWhenNothingMatchedAndTheAccountHasTheEntry() {
        accountUpdateMatches(0);
        accountHasApplied(true);

        assertEquals(LoyaltyStore.ApplyResult.ALREADY_APPLIED, store.apply(CUSTOMER, REDEEM_ID, -300, true));

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).findOne(query.capture(), eq(LoyaltyAccount.class));
        DBObject criteria = query.getValue().getQueryObject();
        assertEquals(criteria.toString(), CUSTOMER, criteria.get("_id"));
        assertEquals(criteria.toString(), REDEEM_ID, criteria.get("appliedEntries"));
    }

    @Test
    public void applyIsInsufficientWhenNothingMatchedAndTheAccountLacksTheEntry() {
        accountUpdateMatches(0);
        accountHasApplied(false);

        assertEquals(LoyaltyStore.ApplyResult.INSUFFICIENT, store.apply(CUSTOMER, REDEEM_ID, -300, true));
    }

    @Test(expected = IllegalStateException.class)
    public void anUnconditionalChangeThatMatchedNothingIsAFaultNotABalanceProblem() {
        accountUpdateMatches(0);
        accountHasApplied(false);

        store.apply(CUSTOMER, EARN_ID, 25, false);
    }

    @Test
    public void applyStillWorksWhenAConcurrentFirstUpsertCreatedTheAccount() {
        when(mongo.upsert(any(Query.class), any(Update.class), eq(LoyaltyAccount.class)))
                .thenThrow(new DuplicateKeyException("E11000 duplicate key"));
        accountUpdateMatches(1);

        assertEquals(LoyaltyStore.ApplyResult.APPLIED, store.apply(CUSTOMER, EARN_ID, 25, false));
        verify(mongo).updateFirst(any(Query.class), any(Update.class), eq(LoyaltyAccount.class));
    }

    // ---------------------------------------------------------------- isApplied

    @Test
    public void isAppliedIsTrueOnlyWhenTheAccountListsTheEntry() {
        accountHasApplied(true);
        assertTrue(store.isApplied(CUSTOMER, EARN_ID));

        accountHasApplied(false);
        assertFalse(store.isApplied(CUSTOMER, EARN_ID));
    }

    // ---------------------------------------------------------------- insertEntry

    @Test
    public void insertingANewEntryStoresIt() {
        LoyaltyEntry entry = new LoyaltyEntry(CUSTOMER, ORDER, LoyaltyEntryType.EARN, 25, Date.from(NOW));

        assertTrue(store.insertEntry(entry));
        verify(mongo).insert(entry);
    }

    @Test
    public void insertingAnEntryWhoseIdExistsReturnsFalse() {
        LoyaltyEntry entry = new LoyaltyEntry(CUSTOMER, ORDER, LoyaltyEntryType.EARN, 25, Date.from(NOW));
        doThrow(new DuplicateKeyException("E11000 duplicate key")).when(mongo).insert(entry);

        assertFalse(store.insertEntry(entry));
    }

    @Test(expected = DataAccessResourceFailureException.class)
    public void otherInsertFailuresAreNotMistakenForDuplicates() {
        LoyaltyEntry entry = new LoyaltyEntry(CUSTOMER, ORDER, LoyaltyEntryType.EARN, 25, Date.from(NOW));
        doThrow(new DataAccessResourceFailureException("down")).when(mongo).insert(entry);

        store.insertEntry(entry);
    }

    // ---------------------------------------------------------------- mark*

    @Test
    public void markingSetsTheMatchingFlagOnTheEntryById() {
        store.markApplied(EARN_ID);
        store.markRejected(REDEEM_ID);
        store.markSettled(REDEEM_ID);

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo, times(3)).updateFirst(query.capture(), update.capture(), eq(LoyaltyEntry.class));

        assertEquals(EARN_ID, query.getAllValues().get(0).getQueryObject().get("_id"));
        assertEquals(Boolean.TRUE, set(update.getAllValues().get(0)).get("applied"));
        assertEquals(REDEEM_ID, query.getAllValues().get(1).getQueryObject().get("_id"));
        assertEquals(Boolean.TRUE, set(update.getAllValues().get(1)).get("rejected"));
        assertEquals(REDEEM_ID, query.getAllValues().get(2).getQueryObject().get("_id"));
        assertEquals(Boolean.TRUE, set(update.getAllValues().get(2)).get("settled"));
    }

    private static DBObject set(Update update) {
        return (DBObject) update.getUpdateObject().get("$set");
    }

    // ---------------------------------------------------------------- balance

    @Test
    public void balanceIsZeroWithoutAnAccount() {
        when(mongo.findById(CUSTOMER, LoyaltyAccount.class)).thenReturn(null);

        assertEquals(0L, store.balance(CUSTOMER));
    }

    @Test
    public void balanceIsTheAccountsBalance() {
        LoyaltyAccount account = new LoyaltyAccount(CUSTOMER);
        account.setBalance(-42);
        when(mongo.findById(CUSTOMER, LoyaltyAccount.class)).thenReturn(account);

        assertEquals(-42L, store.balance(CUSTOMER));
    }
}
