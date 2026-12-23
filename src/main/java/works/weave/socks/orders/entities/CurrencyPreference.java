package works.weave.socks.orders.entities;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/** The currency a customer chose, remembered for their account. Not exported over REST (no repository). */
@Document
public class CurrencyPreference {

    /** The customer id. */
    @Id
    private String id;

    private String currency;

    private Date updatedAt;

    public CurrencyPreference() {
    }

    public CurrencyPreference(String id, String currency, Date updatedAt) {
        this.id = id;
        this.currency = currency;
        this.updatedAt = updatedAt;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public Date getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Date updatedAt) {
        this.updatedAt = updatedAt;
    }
}
