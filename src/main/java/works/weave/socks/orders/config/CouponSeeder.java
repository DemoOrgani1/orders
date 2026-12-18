package works.weave.socks.orders.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;
import works.weave.socks.orders.entities.Coupon;
import works.weave.socks.orders.repositories.CouponRepository;
import works.weave.socks.orders.values.DiscountType;

/**
 * Seeds two demo coupons when the coupon collection is empty:
 * SAVE10 (10% off, no minimum) and FIVEOFF ($5 off orders of $25 or more).
 */
@Component
public class CouponSeeder implements CommandLineRunner {
    private final Logger LOG = LoggerFactory.getLogger(getClass());

    private final CouponRepository couponRepository;

    public CouponSeeder(CouponRepository couponRepository) {
        this.couponRepository = couponRepository;
    }

    @Override
    public void run(String... args) {
        try {
            if (couponRepository.count() > 0) {
                return;
            }
            couponRepository.save(new Coupon("SAVE10", DiscountType.PERCENTAGE, 10F, 0F, null, true));
            couponRepository.save(new Coupon("FIVEOFF", DiscountType.FIXED, 5F, 25F, null, true));
            LOG.info("Seeded demo coupons SAVE10 and FIVEOFF");
        } catch (RuntimeException e) {
            // Never stop the service from starting because seeding failed (e.g. database not ready yet).
            LOG.warn("Could not seed demo coupons", e);
        }
    }
}
