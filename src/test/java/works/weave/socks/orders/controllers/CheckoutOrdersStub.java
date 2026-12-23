package works.weave.socks.orders.controllers;

import works.weave.socks.orders.entities.CustomerOrder;
import works.weave.socks.orders.repositories.CustomerOrderRepository;
import works.weave.socks.orders.services.CheckoutOrders;

import java.util.Date;

import static org.mockito.AdditionalAnswers.returnsFirstArg;
import static org.mockito.Matchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A CheckoutOrders mock for controller tests: pending() returns the order as given; confirm() marks it CONFIRMED and
 * saves it through the (mocked) repository, so "orders.save was called" still means "the order was confirmed".
 * fail() records nothing; verify it to check the reason a failed checkout gives.
 */
final class CheckoutOrdersStub {
    private CheckoutOrdersStub() {
    }

    static CheckoutOrders backedBy(CustomerOrderRepository orders) {
        CheckoutOrders checkout = mock(CheckoutOrders.class);
        when(checkout.pending(any(CustomerOrder.class))).thenAnswer(returnsFirstArg());
        when(checkout.confirm(any(CustomerOrder.class))).thenAnswer(invocation -> {
            CustomerOrder order = (CustomerOrder) invocation.getArguments()[0];
            order.setStatus("CONFIRMED");
            order.setConfirmedAt(new Date());
            return orders.save(order);
        });
        return checkout;
    }
}
