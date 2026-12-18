package works.weave.socks.orders.config;

import org.junit.Test;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.Errors;
import works.weave.socks.orders.entities.Coupon;
import works.weave.socks.orders.values.DiscountType;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class UnitCouponValidator {
    private final CouponValidator validator = new CouponValidator();

    private static Coupon valid() {
        return new Coupon("SAVE10", DiscountType.PERCENTAGE, 10f, 0f, null, true);
    }

    private Errors validate(Coupon coupon) {
        Errors errors = new BeanPropertyBindingResult(coupon, "coupon");
        validator.validate(coupon, errors);
        return errors;
    }

    private void assertOnlyFieldError(Coupon coupon, String field) {
        Errors errors = validate(coupon);
        assertEquals("errors: " + errors.getAllErrors(), 1, errors.getErrorCount());
        assertEquals(field, errors.getFieldError().getField());
    }

    @Test
    public void supportsOnlyCoupons() {
        assertTrue(validator.supports(Coupon.class));
        assertFalse(validator.supports(Object.class));
    }

    @Test
    public void validCouponHasNoErrors() {
        assertFalse(validate(valid()).hasErrors());
    }

    @Test
    public void lowerCaseCodeWithDashAndUnderscoreIsAccepted() {
        Coupon coupon = valid();
        coupon.setCode("spring_sale-26");
        assertFalse(validate(coupon).hasErrors());
    }

    @Test
    public void nullCodeIsRejected() {
        Coupon coupon = valid();
        coupon.setCode(null);
        assertOnlyFieldError(coupon, "code");
    }

    @Test
    public void tooShortCodeIsRejected() {
        Coupon coupon = valid();
        coupon.setCode("AB");
        assertOnlyFieldError(coupon, "code");
    }

    @Test
    public void tooLongCodeIsRejected() {
        Coupon coupon = valid();
        coupon.setCode("ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456"); // 33 chars
        assertOnlyFieldError(coupon, "code");
    }

    @Test
    public void codeWithIllegalCharactersIsRejected() {
        Coupon coupon = valid();
        coupon.setCode("SAVE 10%");
        assertOnlyFieldError(coupon, "code");
    }

    @Test
    public void nullTypeIsRejected() {
        Coupon coupon = valid();
        coupon.setType(null);
        assertOnlyFieldError(coupon, "type");
    }

    @Test
    public void zeroValueIsRejected() {
        Coupon coupon = valid();
        coupon.setValue(0f);
        assertOnlyFieldError(coupon, "value");
    }

    @Test
    public void negativeValueIsRejected() {
        Coupon coupon = valid();
        coupon.setValue(-5f);
        assertOnlyFieldError(coupon, "value");
    }

    @Test
    public void nanValueIsRejected() {
        Coupon coupon = valid();
        coupon.setValue(Float.NaN);
        assertOnlyFieldError(coupon, "value");
    }

    @Test
    public void percentageOver100IsRejected() {
        Coupon coupon = valid();
        coupon.setValue(101f);
        assertOnlyFieldError(coupon, "value");
    }

    @Test
    public void percentageOf100IsAccepted() {
        Coupon coupon = valid();
        coupon.setValue(100f);
        assertFalse(validate(coupon).hasErrors());
    }

    @Test
    public void fixedValueOver100IsAccepted() {
        Coupon coupon = new Coupon("BIGOFF", DiscountType.FIXED, 150f, 0f, null, true);
        assertFalse(validate(coupon).hasErrors());
    }

    @Test
    public void negativeMinimumIsRejected() {
        Coupon coupon = valid();
        coupon.setMinimumOrderValue(-1f);
        assertOnlyFieldError(coupon, "minimumOrderValue");
    }

    @Test
    public void everyProblemIsReported() {
        Coupon coupon = new Coupon(null, null, -1f, -1f, null, true);
        Errors errors = validate(coupon);
        assertEquals(4, errors.getErrorCount());
        assertNull(errors.getGlobalError());
    }
}
