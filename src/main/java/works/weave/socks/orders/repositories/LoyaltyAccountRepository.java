package works.weave.socks.orders.repositories;

import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.rest.core.annotation.RepositoryRestResource;
import works.weave.socks.orders.entities.LoyaltyAccount;

/** Not exported by Spring Data REST: balances only change through LoyaltyService's atomic update. */
@RepositoryRestResource(exported = false)
public interface LoyaltyAccountRepository extends MongoRepository<LoyaltyAccount, String> {
}
