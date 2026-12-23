package works.weave.socks.orders.repositories;

import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.rest.core.annotation.RepositoryRestResource;
import works.weave.socks.orders.entities.Membership;

/**
 * Not exported by Spring Data REST: memberships only change through MembershipController
 * (/memberships/{customerId}), never through a generic CRUD API.
 */
@RepositoryRestResource(exported = false)
public interface MembershipRepository extends MongoRepository<Membership, String> {
    /**
     * The customer's membership record. There should be one per customer (unique index, ensured at startup),
     * but the index is created best-effort; "first" keeps a stray duplicate from breaking the customer's
     * pricing and checkout with IncorrectResultSizeDataAccessException.
     */
    Membership findFirstByCustomerIdOrderByIdAsc(String customerId);
}
