package works.weave.socks.orders.resources;

/**
 * One line of an order placed without a basket ("Buy now"): which sock and how many. There is deliberately no
 * price: orders looks it up in the catalogue.
 */
public class LineItem {
    public String itemId;
    public Integer quantity;

    public LineItem() {
    }

    public LineItem(String itemId, Integer quantity) {
        this.itemId = itemId;
        this.quantity = quantity;
    }

    @Override
    public String toString() {
        return "LineItem{itemId='" + itemId + "', quantity=" + quantity + '}';
    }
}
