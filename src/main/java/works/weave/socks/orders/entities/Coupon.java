package works.weave.socks.orders.entities;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import works.weave.socks.orders.values.DiscountType;

import java.util.Calendar;
import java.util.Date;

// Create a coupon (internal admin API, not exposed through the front-end):
// curl -XPOST -H 'Content-type: application/json' http://localhost:8082/coupons -d '{"code": "SAVE10",
// "type": "PERCENTAGE", "value": 10, "minimumOrderValue": 0, "expiresAt": "2027-01-31T23:59:59.000+0000"}'

// curl http://localhost:8082/coupons/search/code?code=SAVE10

@JsonIgnoreProperties(ignoreUnknown = true)
@Document
public class Coupon {

    @Id
    private String id;

    /**
     * Stored upper-case; lookups are case-insensitive. Unique: the index is created by CouponSeeder after
     * startup rather than with @Indexed, so the service can still start while the database is unreachable.
     */
    private String code;

    private DiscountType type;

    private float value;

    /** Minimum item subtotal (before shipping) required to use this coupon. 0 means no minimum. */
    private float minimumOrderValue;

    /** Null means the coupon never expires. */
    private Date expiresAt;

    private boolean active = true;

    private Date createdAt = Calendar.getInstance().getTime();

    public Coupon() {
    }

    public Coupon(String code, DiscountType type, float value, float minimumOrderValue, Date expiresAt, boolean
            active) {
        this.code = code;
        this.type = type;
        this.value = value;
        this.minimumOrderValue = minimumOrderValue;
        this.expiresAt = expiresAt;
        this.active = active;
    }

    public static String normaliseCode(String code) {
        return code == null ? null : code.trim().toUpperCase();
    }

    @Override
    public String toString() {
        return "Coupon{" +
                "id='" + id + '\'' +
                ", code='" + code + '\'' +
                ", type=" + type +
                ", value=" + value +
                ", minimumOrderValue=" + minimumOrderValue +
                ", expiresAt=" + expiresAt +
                ", active=" + active +
                '}';
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public DiscountType getType() {
        return type;
    }

    public void setType(DiscountType type) {
        this.type = type;
    }

    public float getValue() {
        return value;
    }

    public void setValue(float value) {
        this.value = value;
    }

    public float getMinimumOrderValue() {
        return minimumOrderValue;
    }

    public void setMinimumOrderValue(float minimumOrderValue) {
        this.minimumOrderValue = minimumOrderValue;
    }

    public Date getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(Date expiresAt) {
        this.expiresAt = expiresAt;
    }

    public boolean isActive() {
        return active;
    }

    public void setActive(boolean active) {
        this.active = active;
    }

    public Date getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Date createdAt) {
        this.createdAt = createdAt;
    }
}
