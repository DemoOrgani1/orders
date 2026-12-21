package works.weave.socks.orders.entities;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Collection;
import java.util.Date;

/**
 * A stock reservation that checkout has asked the catalogue for but that no saved order owns yet. Written before
 * the reservation is sent and removed once the order is saved, or once the reservation is refused or released.
 * One left behind (a crash, or a catalogue timeout where nobody knows whether the stock was taken) is released by
 * the StockReconciler: a release by reservation id is safe whether or not the reservation happened.
 * Not exported over REST (there is no repository for it).
 */
@Document
public class PendingReservation {

    /** The reservation id sent to the catalogue. */
    @Id
    private String id;

    @Indexed
    private Date createdAt;

    /** What was asked for, for the logs. */
    private Collection<Item> items;

    public PendingReservation() {
    }

    public PendingReservation(String id, Date createdAt, Collection<Item> items) {
        this.id = id;
        this.createdAt = createdAt;
        this.items = items;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public Date getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Date createdAt) {
        this.createdAt = createdAt;
    }

    public Collection<Item> getItems() {
        return items;
    }

    public void setItems(Collection<Item> items) {
        this.items = items;
    }

    @Override
    public String toString() {
        return "PendingReservation{id='" + id + "', createdAt=" + createdAt + ", items=" + items + '}';
    }
}
