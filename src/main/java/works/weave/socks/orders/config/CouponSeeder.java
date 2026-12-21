package works.weave.socks.orders.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.stereotype.Component;
import works.weave.socks.orders.entities.Coupon;
import works.weave.socks.orders.entities.Membership;
import works.weave.socks.orders.repositories.CouponRepository;
import works.weave.socks.orders.values.DiscountType;

/**
 * After startup: ensures the unique indexes (coupon codes, one membership per customer), then seeds two
 * demo coupons when the collection is empty: SAVE10 (10% off, no minimum) and FIVEOFF ($5 off orders of
 * $25 or more). Failures are logged, never fatal, so the service starts even if the database is not ready.
 */
@Component
public class CouponSeeder implements CommandLineRunner {
    private final Logger LOG = LoggerFactory.getLogger(getClass());

    private final CouponRepository couponRepository;
    private final MongoOperations mongoOperations;

    public CouponSeeder(CouponRepository couponRepository, MongoOperations mongoOperations) {
        this.couponRepository = couponRepository;
        this.mongoOperations = mongoOperations;
    }

    @Override
    public void run(String... args) {
        try {
            mongoOperations.indexOps(Membership.class).ensureIndex(
                    new Index().on("customerId", Sort.Direction.ASC).unique().named("membership_customer_unique"));
        } catch (RuntimeException e) {
            LOG.warn("Could not ensure the membership index; will not retry until restart", e);
        }
        try {
            mongoOperations.indexOps(Coupon.class).ensureIndex(
                    new Index().on("code", Sort.Direction.ASC).unique().named("coupon_code_unique"));

            if (couponRepository.count() > 0) {
                return;
            }
            couponRepository.save(new Coupon("SAVE10", DiscountType.PERCENTAGE, 10F, 0F, null, true));
            couponRepository.save(new Coupon("FIVEOFF", DiscountType.FIXED, 5F, 25F, null, true));
            LOG.info("Seeded demo coupons SAVE10 and FIVEOFF");
        } catch (RuntimeException e) {
            LOG.warn("Could not prepare coupons (unique index / demo seed); will not retry until restart", e);
        }
    }
}
