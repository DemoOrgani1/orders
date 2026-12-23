package works.weave.socks.orders.entities;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.HashSet;
import java.util.Set;

/**
 * A customer's loyalty points balance. The id is the customer id, so there is one per customer.
 * <p>
 * The balance only ever changes through one single-document update that also adds the entry's id to
 * {@code appliedEntries}, and only matches while that id is not there yet. So an entry changes the balance at most
 * once, even when two instances apply it at the same moment or a retry repeats it. It grows by up to four ids per
 * order (EARN, REDEEM, CLAWBACK, RETURN); if that ever matters, ids of entries older than any possible retry can be
 * pulled out with a $pull, since by then they are marked applied on the entry itself.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@Document
public class LoyaltyAccount {

    @Id
    private String id;

    /** Points available. Can be below 0 after earned points were taken back from a cancelled order. */
    private long balance;

    @JsonIgnore
    private Set<String> appliedEntries = new HashSet<>();

    public LoyaltyAccount() {
    }

    public LoyaltyAccount(String customerId) {
        this.id = customerId;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public long getBalance() {
        return balance;
    }

    public void setBalance(long balance) {
        this.balance = balance;
    }

    @JsonIgnore
    public Set<String> getAppliedEntries() {
        return appliedEntries;
    }

    @JsonIgnore
    public void setAppliedEntries(Set<String> appliedEntries) {
        this.appliedEntries = appliedEntries;
    }
}
