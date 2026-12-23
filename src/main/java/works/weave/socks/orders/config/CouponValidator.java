package works.weave.socks.orders.config;

import org.springframework.stereotype.Component;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;
import works.weave.socks.orders.entities.Coupon;
import works.weave.socks.orders.values.DiscountType;

import java.util.regex.Pattern;

/**
 * Rejects malformed coupons on create and update through the /coupons REST resource.
 * Registered in {@link CouponRestConfiguration}; failures become a 400 with the field errors.
 */
@Component
public class CouponValidator implements Validator {
    private static final Pattern CODE_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{3,32}$");

    @Override
    public boolean supports(Class<?> clazz) {
        return Coupon.class.equals(clazz);
    }

    @Override
    public void validate(Object target, Errors errors) {
        Coupon coupon = (Coupon) target;

        String code = coupon.getCode() == null ? null : coupon.getCode().trim();
        if (code == null || !CODE_PATTERN.matcher(code).matches()) {
            errors.rejectValue("code", "coupon.code.invalid",
                    "Code must be 3-32 characters: letters, digits, '-' or '_'.");
        }
        if (coupon.getType() == null) {
            errors.rejectValue("type", "coupon.type.required", "Type must be FIXED or PERCENTAGE.");
        }
        if (!(coupon.getValue() > 0) || Float.isInfinite(coupon.getValue())) {
            errors.rejectValue("value", "coupon.value.invalid", "Value must be greater than 0.");
        } else if (coupon.getType() == DiscountType.PERCENTAGE && coupon.getValue() > 100) {
            errors.rejectValue("value", "coupon.value.percentage", "A percentage discount cannot exceed 100.");
        }
        if (!(coupon.getMinimumOrderValue() >= 0) || Float.isInfinite(coupon.getMinimumOrderValue())) {
            errors.rejectValue("minimumOrderValue", "coupon.minimum.invalid",
                    "Minimum order value cannot be negative.");
        }
    }
}
