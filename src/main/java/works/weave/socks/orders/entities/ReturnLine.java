package works.weave.socks.orders.entities;

/** One line of a return: which sock, how many, at the price it was bought at, and whether it came back damaged. */
public class ReturnLine {
    private String itemId;
    private int quantity;
    /** The unit price on the order, in the order's currency. */
    private float unitPrice;
    /** Set by staff when receiving: damaged socks are not put back into stock. */
    private boolean damaged;

    public ReturnLine() {
    }

    public ReturnLine(String itemId, int quantity, float unitPrice) {
        this.itemId = itemId;
        this.quantity = quantity;
        this.unitPrice = unitPrice;
    }

    @Override
    public String toString() {
        return "ReturnLine{itemId='" + itemId + "', quantity=" + quantity + ", unitPrice=" + unitPrice
                + ", damaged=" + damaged + '}';
    }

    public String getItemId() {
        return itemId;
    }

    public void setItemId(String itemId) {
        this.itemId = itemId;
    }

    public int getQuantity() {
        return quantity;
    }

    public void setQuantity(int quantity) {
        this.quantity = quantity;
    }

    public float getUnitPrice() {
        return unitPrice;
    }

    public void setUnitPrice(float unitPrice) {
        this.unitPrice = unitPrice;
    }

    public boolean isDamaged() {
        return damaged;
    }

    public void setDamaged(boolean damaged) {
        this.damaged = damaged;
    }
}
