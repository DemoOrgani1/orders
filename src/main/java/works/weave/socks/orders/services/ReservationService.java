package works.weave.socks.orders.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;
import works.weave.socks.orders.entities.Item;
import works.weave.socks.orders.entities.PendingReservation;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;

/**
 * Checkout's stock reservation, made so that stock is never lost: every reservation has an id, and until an order
 * owns it, a PendingReservation records it. If checkout dies or the catalogue times out, the StockReconciler later
 * releases the id, which is safe whether or not the catalogue actually took the stock.
 */
@Service
public class ReservationService {
    private final Logger LOG = LoggerFactory.getLogger(getClass());

    private final MongoOperations mongo;
    private final StockService stockService;
    private final Clock clock;

    @Autowired
    public ReservationService(MongoOperations mongo, StockService stockService) {
        this(mongo, stockService, Clock.systemUTC());
    }

    public ReservationService(MongoOperations mongo, StockService stockService, Clock clock) {
        this.mongo = mongo;
        this.stockService = stockService;
        this.clock = clock;
    }

    /**
     * Takes the stock for the basket, all or nothing, and returns the reservation id to save on the order.
     *
     * @throws OutOfStockException       nothing was reserved (nothing pending is left behind)
     * @throws InvalidBasketException    nothing was reserved
     * @throws StockUnavailableException unknown whether it was reserved; the pending record stays, so the
     *                                   reconciler releases it
     */
    public String reserve(List<Item> items) {
        String reservationId = UUID.randomUUID().toString();
        // Recorded first: if this fails, nothing has been asked of the catalogue yet.
        mongo.insert(new PendingReservation(reservationId, Date.from(clock.instant()), new ArrayList<>(items)));
        try {
            stockService.reserve(reservationId, items);
        } catch (OutOfStockException | InvalidBasketException e) {
            forget(reservationId); // definitely refused: nothing was taken
            throw e;
        }
        return reservationId;
    }

    /** The order holding this reservation was saved: the order owns it now. */
    public void placed(String reservationId) {
        forget(reservationId); // if this fails, the reconciler sees the order owns it and only drops the record
    }

    /** Checkout failed after reserving: give the stock back now, or leave it to the reconciler if that fails. */
    public void abandon(String reservationId, List<Item> items) {
        if (stockService.release(reservationId, items)) {
            forget(reservationId);
        } else {
            LOG.warn("Reservation " + reservationId + " not released yet; the stock reconciler will retry");
        }
    }

    void forget(String reservationId) {
        try {
            mongo.remove(new Query(Criteria.where("id").is(reservationId)), PendingReservation.class);
        } catch (RuntimeException e) {
            LOG.warn("Could not remove pending reservation " + reservationId + "; the reconciler will tidy it", e);
        }
    }
}
