package works.weave.socks.orders.repositories;

import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.data.rest.core.annotation.RepositoryRestResource;
import org.springframework.data.rest.core.annotation.RestResource;
import works.weave.socks.orders.entities.Coupon;

/**
 * Internal admin API for coupons at /coupons (create, list, get, patch, delete).
 * The front-end does not proxy these endpoints; shoppers only reach POST /coupons/quote.
 */
@RepositoryRestResource(path = "coupons", itemResourceRel = "coupon")
public interface CouponRepository extends MongoRepository<Coupon, String> {
    /** Expects an already-normalised (upper-case) code; see {@link Coupon#normaliseCode(String)}. */
    @RestResource(path = "code")
    Coupon findByCode(@Param("code") String code);
}
