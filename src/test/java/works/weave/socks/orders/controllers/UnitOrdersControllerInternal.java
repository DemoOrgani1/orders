package works.weave.socks.orders.controllers;

import org.junit.Before;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;
import works.weave.socks.orders.entities.CustomerOrder;
import works.weave.socks.orders.entities.OrderReturn;
import works.weave.socks.orders.resources.CancelOrderRequest;
import works.weave.socks.orders.resources.ReceiveReturnRequest;
import works.weave.socks.orders.services.InternalAuth;
import works.weave.socks.orders.services.OrderStatusService;
import works.weave.socks.orders.services.ReturnService;

import java.util.Collections;

import static org.junit.Assert.*;
import static org.mockito.Matchers.any;
import static org.mockito.Mockito.*;

/** Staff/internal endpoints need the internal token; the shopper's return cancel does not. */
public class UnitOrdersControllerInternal {
    private static final String ORDER = "6b28f29aca03a80007bbd1fb";

    private OrderStatusService statuses;
    private ReturnService returns;
    private OrdersController controller;

    private void withToken(String token) {
        statuses = mock(OrderStatusService.class);
        returns = mock(ReturnService.class);
        controller = new OrdersController();
        ReflectionTestUtils.setField(controller, "orderStatusService", statuses);
        ReflectionTestUtils.setField(controller, "returnService", returns);
        ReflectionTestUtils.setField(controller, "internalAuth", new InternalAuth(token));
    }

    @Before
    public void setUp() {
        withToken("s3cret");
    }

    private static void refused(Runnable call) {
        try {
            call.run();
            fail("expected 401");
        } catch (InternalAuth.InternalTokenRequiredException expected) {
            // ok
        }
    }

    @Test
    public void withoutTheTokenNothingHappens() {
        for (String bad : new String[]{null, "", "wrong", "s3cret ", "S3CRET"}) {
            refused(() -> controller.shipOrder(ORDER, bad));
            refused(() -> controller.deliverOrder(ORDER, bad));
            refused(() -> controller.receiveReturn(ORDER + "-R1", new ReceiveReturnRequest(), bad));
            refused(() -> controller.returnsByStatus(null, bad));
        }
        verifyZeroInteractions(statuses, returns);
    }

    @Test
    public void withTheTokenTheyWork() {
        when(statuses.ship(ORDER)).thenReturn(new CustomerOrder());
        when(statuses.deliver(ORDER)).thenReturn(new CustomerOrder());
        when(returns.receive(ORDER + "-R1", null)).thenReturn(new OrderReturn());
        when(returns.withStatus("REQUESTED")).thenReturn(Collections.<OrderReturn>emptyList());

        assertNotNull(controller.shipOrder(ORDER, "s3cret"));
        assertNotNull(controller.deliverOrder(ORDER, "s3cret"));
        assertNotNull(controller.receiveReturn(ORDER + "-R1", null, "s3cret"));
        assertNotNull(controller.returnsByStatus(null, "s3cret"));
        verify(returns).withStatus("REQUESTED"); // waiting to arrive, by default
    }

    @Test
    public void withNoTokenConfiguredTheyStayOpen() {
        withToken("");
        when(statuses.deliver(ORDER)).thenReturn(new CustomerOrder());
        assertNotNull(controller.deliverOrder(ORDER, null));
        assertEquals(null, new InternalAuth("  ").token());
    }

    @Test
    public void theShopperCancelsTheirOwnReturnWithoutTheToken() {
        when(returns.cancel(ORDER, ORDER + "-R1", "cust-1")).thenReturn(new OrderReturn());
        CancelOrderRequest request = new CancelOrderRequest();
        request.customerId = "cust-1";
        assertNotNull(controller.cancelReturn(ORDER, ORDER + "-R1", request));
        verify(returns).cancel(ORDER, ORDER + "-R1", "cust-1");
        verify(returns, never()).receive(any(String.class), any());
    }
}
