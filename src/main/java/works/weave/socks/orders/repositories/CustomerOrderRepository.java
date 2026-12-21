package works.weave.socks.orders.repositories;

import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.data.rest.core.annotation.RepositoryRestResource;
import org.springframework.data.rest.core.annotation.RestResource;
import works.weave.socks.orders.entities.CustomerOrder;

import java.util.List;

/**
 * Orders are read over REST (GET /orders, /orders/{id}, /orders/search/customerId). Writes are not exported:
 * the generic Spring Data REST POST/PUT/PATCH/DELETE could change an order's status or stock fields directly.
 * Orders are created only by the checkout endpoint and changed only by cancel and dispatch (OrdersController).
 */
@RepositoryRestResource(path = "orders", itemResourceRel = "order")
public interface CustomerOrderRepository extends MongoRepository<CustomerOrder, String> {
    @RestResource(path = "customerId")
    List<CustomerOrder> findByCustomerId(@Param("custId") String id);

    @Override
    @RestResource(exported = false)
    <S extends CustomerOrder> S save(S entity);

    @Override
    @RestResource(exported = false)
    void delete(String id);

    @Override
    @RestResource(exported = false)
    void delete(CustomerOrder entity);
}

