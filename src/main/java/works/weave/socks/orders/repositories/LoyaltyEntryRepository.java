package works.weave.socks.orders.repositories;

import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.rest.core.annotation.RepositoryRestResource;
import works.weave.socks.orders.entities.LoyaltyEntry;

import java.util.List;

/**
 * Not exported by Spring Data REST: points only move through checkout, cancellation and the LoyaltyReconciler,
 * and are read through LoyaltyController.
 */
@RepositoryRestResource(exported = false)
public interface LoyaltyEntryRepository extends MongoRepository<LoyaltyEntry, String> {
    List<LoyaltyEntry> findByCustomerIdOrderByCreatedAtDesc(String customerId, Pageable page);
}
