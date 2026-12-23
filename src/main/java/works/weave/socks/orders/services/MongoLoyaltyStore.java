package works.weave.socks.orders.services;

import com.mongodb.WriteResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;
import works.weave.socks.orders.entities.LoyaltyAccount;
import works.weave.socks.orders.entities.LoyaltyEntry;
import works.weave.socks.orders.repositories.LoyaltyEntryRepository;
import works.weave.socks.orders.values.LoyaltyEntryType;

import java.util.Date;
import java.util.List;

/**
 * MongoDB storage for loyalty points. No multi-document transactions are needed: every guarantee is a
 * single-document operation (a unique _id on entries, and one conditional update on the account).
 */
@Component
public class MongoLoyaltyStore implements LoyaltyStore {
    private final MongoOperations mongo;
    private final LoyaltyEntryRepository entries;

    @Autowired
    public MongoLoyaltyStore(MongoOperations mongo, LoyaltyEntryRepository entries) {
        this.mongo = mongo;
        this.entries = entries;
    }

    @Override
    public boolean insertEntry(LoyaltyEntry entry) {
        try {
            mongo.insert(entry);
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    @Override
    public LoyaltyEntry findEntry(String entryId) {
        return mongo.findById(entryId, LoyaltyEntry.class);
    }

    @Override
    public ApplyResult apply(String customerId, String entryId, long delta, boolean requireBalance) {
        ensureAccount(customerId);
        WriteResult result = mongo.updateFirst(applyQuery(customerId, entryId, delta, requireBalance),
                applyUpdate(entryId, delta), LoyaltyAccount.class);
        if (result != null && result.getN() > 0) {
            return ApplyResult.APPLIED;
        }
        if (isApplied(customerId, entryId)) {
            return ApplyResult.ALREADY_APPLIED;
        }
        if (!requireBalance) {
            // Nothing else can stop an unconditional change: the account vanished or a read lagged. Not the
            // shopper's balance; the entry stays unapplied and is retried by the LoyaltyReconciler.
            throw new IllegalStateException("Loyalty account " + customerId + " did not take entry " + entryId);
        }
        return ApplyResult.INSUFFICIENT;
    }

    /** Matches the account only while it has not applied entryId (and, for a covered spend, can afford it). */
    static Query applyQuery(String customerId, String entryId, long delta, boolean requireBalance) {
        Criteria criteria = Criteria.where("_id").is(customerId).and("appliedEntries").ne(entryId);
        if (requireBalance) {
            criteria = criteria.and("balance").gte(-delta);
        }
        return new Query(criteria);
    }

    static Update applyUpdate(String entryId, long delta) {
        return new Update().inc("balance", delta).addToSet("appliedEntries", entryId);
    }

    private void ensureAccount(String customerId) {
        try {
            mongo.upsert(new Query(Criteria.where("_id").is(customerId)),
                    new Update().setOnInsert("balance", 0L), LoyaltyAccount.class);
        } catch (DuplicateKeyException e) {
            // Two first-ever upserts raced; the other one created it, which is all we need.
        }
    }

    @Override
    public boolean isApplied(String customerId, String entryId) {
        Query query = new Query(Criteria.where("_id").is(customerId).and("appliedEntries").is(entryId));
        query.fields().include("_id");
        return mongo.findOne(query, LoyaltyAccount.class) != null;
    }

    @Override
    public void markApplied(String entryId) {
        // Applied wins over rejected: the balance did change, so a give-back must be able to find it.
        mongo.updateFirst(byId(entryId), new Update().set("applied", true).set("rejected", false), LoyaltyEntry.class);
    }

    @Override
    public void markRejected(String entryId) {
        mongo.updateFirst(byId(entryId), new Update().set("rejected", true), LoyaltyEntry.class);
    }

    @Override
    public void markSettled(String entryId) {
        mongo.updateFirst(byId(entryId), new Update().set("settled", true), LoyaltyEntry.class);
    }

    @Override
    public long balance(String customerId) {
        LoyaltyAccount account = mongo.findById(customerId, LoyaltyAccount.class);
        return account == null ? 0L : account.getBalance();
    }

    @Override
    public List<LoyaltyEntry> recent(String customerId, int limit) {
        return entries.findByCustomerIdOrderByCreatedAtDesc(customerId, new PageRequest(0, limit));
    }

    @Override
    public List<LoyaltyEntry> unapplied(Date createdBefore, int limit) {
        return mongo.find(new Query(Criteria.where("applied").ne(true).and("rejected").ne(true)
                        .and("createdAt").lt(createdBefore))
                .with(new Sort(Sort.Direction.ASC, "createdAt")).limit(limit), LoyaltyEntry.class);
    }

    @Override
    public List<LoyaltyEntry> unsettledRedeems(Date createdBefore, int limit) {
        return mongo.find(new Query(Criteria.where("type").is(LoyaltyEntryType.REDEEM).and("applied").is(true)
                        .and("settled").ne(true).and("createdAt").lt(createdBefore))
                .with(new Sort(Sort.Direction.ASC, "createdAt")).limit(limit), LoyaltyEntry.class);
    }

    private static Query byId(String id) {
        return new Query(Criteria.where("_id").is(id));
    }
}
