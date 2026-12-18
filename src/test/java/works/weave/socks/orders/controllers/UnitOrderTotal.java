package works.weave.socks.orders.controllers;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class UnitOrderTotal {
    private static final float DELTA = 0.0001f;

    @Test
    public void totalWithoutDiscountIsSubtotalPlusShipping() {
        assertEquals(24.98f, OrdersController.calculateTotal(19.99f, 0f), DELTA);
    }

    @Test
    public void discountIsTakenOffSubtotalButShippingIsStillCharged() {
        assertEquals(22.98f, OrdersController.calculateTotal(19.99f, 2.00f), DELTA);
    }

    @Test
    public void fullDiscountLeavesOnlyShipping() {
        assertEquals(OrdersController.SHIPPING, OrdersController.calculateTotal(3.50f, 3.50f), DELTA);
    }

    @Test
    public void floatNoiseInSubtotalIsRoundedToCents() {
        assertEquals(29.99f, OrdersController.calculateTotal(24.999998f, 0f), DELTA);
    }
}
