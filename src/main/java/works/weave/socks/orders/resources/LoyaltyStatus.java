package works.weave.socks.orders.resources;

import java.util.Date;
import java.util.List;

/** Body of GET /loyalty/{customerId}: the balance, what it is worth, and recent movements (newest first). */
public class LoyaltyStatus {
    public String customerId;
    /** Points available; below 0 after earned points of a cancelled order were taken back once already spent. */
    public long balance;
    /** What the balance takes off items, in {@link #currency} (0 when the balance is 0 or below). */
    public float balanceValue;
    public String currency;
    /** 1 point per whole US dollar paid for items. */
    public long pointsPerDollar;
    /** 100 points take 1 US dollar off. */
    public long pointsPerDollarOff;
    public List<Movement> recent;

    public static class Movement {
        public String orderId;
        /** EARN, REDEEM, CLAWBACK or RETURN. */
        public String type;
        /** Signed change to the balance. */
        public long points;
        public Date date;
    }
}
