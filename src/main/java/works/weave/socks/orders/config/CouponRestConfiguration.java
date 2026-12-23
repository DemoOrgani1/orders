package works.weave.socks.orders.config;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.rest.core.annotation.HandleBeforeCreate;
import org.springframework.data.rest.core.annotation.HandleBeforeSave;
import org.springframework.data.rest.core.annotation.RepositoryEventHandler;
import org.springframework.data.rest.core.event.ValidatingRepositoryEventListener;
import org.springframework.data.rest.webmvc.config.RepositoryRestConfigurerAdapter;
import org.springframework.stereotype.Component;
import works.weave.socks.orders.entities.Coupon;

@Configuration
public class CouponRestConfiguration extends RepositoryRestConfigurerAdapter {

    @Autowired
    private CouponValidator couponValidator;

    @Override
    public void configureValidatingRepositoryEventListener(ValidatingRepositoryEventListener listener) {
        listener.addValidator("beforeCreate", couponValidator);
        listener.addValidator("beforeSave", couponValidator);
    }

    /**
     * Stores coupon codes upper-case so that lookups by code are case-insensitive.
     */
    @Component
    @RepositoryEventHandler(Coupon.class)
    public static class CouponCodeNormaliser {
        @HandleBeforeCreate
        @HandleBeforeSave
        public void normalise(Coupon coupon) {
            coupon.setCode(Coupon.normaliseCode(coupon.getCode()));
        }
    }
}
