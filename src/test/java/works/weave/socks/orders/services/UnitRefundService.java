package works.weave.socks.orders.services;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import works.weave.socks.orders.config.OrdersConfigurationProperties;
import works.weave.socks.orders.entities.CustomerOrder;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;

import static org.junit.Assert.*;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

public class UnitRefundService {
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final String ORDER = "6b28f29aca03a80007bbd1fb";
    private static final String REFUND_URI = "http://payment/paymentRefund";
    private static final float DELTA = 0.0001f;

    private MongoOperations mongo;
    private MockRestServiceServer payment;
    private RefundService service;

    @Before
    public void setUp() {
        mongo = mock(MongoOperations.class);
        RestTemplate restTemplate = new RestTemplate();
        payment = MockRestServiceServer.createServer(restTemplate);
        service = new RefundService(mongo, new OrdersConfigurationProperties(), restTemplate,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static CustomerOrder paid(float total, float shipping) {
        CustomerOrder order = new CustomerOrder();
        order.setId(ORDER);
        order.setStatus("CANCELLED");
        order.setTotal(total);
        order.setShipping(shipping);
        return order;
    }

    private static CustomerOrder pending(float amount, Integer attempts) {
        CustomerOrder order = paid(amount, 0);
        order.setRefundStatus("PENDING");
        order.setRefundAmount(amount);
        order.setRefundAttempts(attempts);
        return order;
    }

    private void claimReturns(CustomerOrder order) {
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(CustomerOrder.class))).thenReturn(order);
    }

    // ---- the amount: items only, shipping kept ----

    @Test
    public void refundIsWhatWasPaidMinusShipping() {
        assertEquals(18.00f, RefundService.refundAmount(paid(22.99f, 4.99f)), DELTA);    // $18 sock + $4.99 shipping
        assertEquals(16.20f, RefundService.refundAmount(paid(21.19f, 4.99f)), DELTA);    // SAVE10: 16.20 + 4.99
    }

    @Test
    public void premiumOrdersHadFreeShippingSoGetEverythingBack() {
        assertEquals(14.58f, RefundService.refundAmount(paid(14.58f, 0f)), DELTA);
    }

    @Test
    public void nothingPaidForTheItemsMeansNothingToRefund() {
        assertEquals(0f, RefundService.refundAmount(paid(0f, 0f)), DELTA);
        assertEquals(0f, RefundService.refundAmount(paid(4.99f, 4.99f)), DELTA);
    }

    @Test
    public void openRecordsAPendingRefundOnlyOnce() {
        CustomerOrder order = paid(22.99f, 4.99f);

        service.open(order);

        assertEquals("PENDING", order.getRefundStatus());
        assertEquals(18.00f, order.getRefundAmount(), DELTA);
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).updateFirst(query.capture(), any(Update.class), eq(CustomerOrder.class));
        String criteria = query.getValue().getQueryObject().toString();
        assertTrue(criteria, criteria.contains("CANCELLED") && criteria.contains("refundStatus"));
    }

    @Test
    public void openMarksAFreeOrderNotRequired() {
        CustomerOrder order = paid(0f, 0f);
        service.open(order);
        assertEquals("NOT_REQUIRED", order.getRefundStatus());
    }

    // ---- returns: the amount ----

    /** 3 x holy at 10 and 1 x crew at 5 (list 35); paid 31.50 for items (10% off) + 4.99 shipping. */
    private static CustomerOrder deliveredWithDiscount() {
        CustomerOrder order = paid(36.49f, 4.99f);
        order.setStatus("DELIVERED");
        order.setItems(java.util.Arrays.asList(new works.weave.socks.orders.entities.Item(null, "holy", 3, 10f),
                new works.weave.socks.orders.entities.Item(null, "crew", 1, 5f)));
        return order;
    }

    private static java.util.List<works.weave.socks.orders.entities.ReturnLine> line(String id, int qty, float price) {
        return java.util.Collections.singletonList(new works.weave.socks.orders.entities.ReturnLine(id, qty, price));
    }

    @Test
    public void aReturnGetsItsShareOfWhatWasPaidForTheItemsNotShipping() {
        // 1 holy is 10/35 of the 31.50 paid for items: 9.00.
        assertEquals(9.00f, RefundService.returnRefundAmount(deliveredWithDiscount(), line("holy", 1, 10f), 0f,
                false), DELTA);
        // crew: 5/35 of 31.50 = 4.50.
        assertEquals(4.50f, RefundService.returnRefundAmount(deliveredWithDiscount(), line("crew", 1, 5f), 0f,
                false), DELTA);
    }

    @Test
    public void returnsNeverAddUpToMoreThanWasPaidAndTheLastGetsTheRemainder() {
        CustomerOrder order = deliveredWithDiscount();
        // After 27.00 refunded for 3 holy, the last return (crew) gets exactly what is left.
        assertEquals(4.50f, RefundService.returnRefundAmount(order, line("crew", 1, 5f), 27.00f, true), DELTA);
        // Rounding drift: even a prorated share is capped by what is left.
        assertEquals(1.00f, RefundService.returnRefundAmount(order, line("crew", 1, 5f), 30.50f, false), DELTA);
        assertEquals(0f, RefundService.returnRefundAmount(order, line("crew", 1, 5f), 31.50f, true), DELTA);
    }

    @Test
    public void aFreeOrderRefundsNothing() {
        CustomerOrder order = deliveredWithDiscount();
        order.setTotal(4.99f);
        assertEquals(0f, RefundService.returnRefundAmount(order, line("holy", 1, 10f), 0f, false), DELTA);
    }

    // ---- returns: paying ----

    private void returnClaimReturns(works.weave.socks.orders.entities.OrderReturn ret) {
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(works.weave.socks.orders.entities.OrderReturn.class))).thenReturn(ret);
    }

    private static works.weave.socks.orders.entities.OrderReturn pendingReturn(float amount) {
        works.weave.socks.orders.entities.OrderReturn ret = new works.weave.socks.orders.entities.OrderReturn();
        ret.setId(ORDER + "-R1");
        ret.setStatus("RECEIVED");
        ret.setRefundStatus("PENDING");
        ret.setRefundAmount(amount);
        ret.setCurrency("EUR");
        return ret;
    }

    @Test
    public void aReturnIsRefundedUnderItsOwnIdAndMarkedRefunded() {
        returnClaimReturns(pendingReturn(9.00f));
        payment.expect(requestTo(REFUND_URI))
                .andExpect(content().string("{\"refundId\":\"" + ORDER + "-R1\",\"amount\":9.0,\"currency\":\"EUR\"}"))
                .andRespond(withSuccess("{\"refunded\":true}", MediaType.APPLICATION_JSON));

        works.weave.socks.orders.entities.OrderReturn result = service.refundReturn(ORDER + "-R1");

        payment.verify();
        assertEquals("REFUNDED", result.getRefundStatus());
        assertEquals("REFUNDED", result.getStatus());
        assertEquals(Date.from(NOW), result.getCompletedAt());
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).updateFirst(any(Query.class), update.capture(),
                eq(works.weave.socks.orders.entities.OrderReturn.class));
        String set = update.getValue().getUpdateObject().toString();
        assertTrue(set, set.contains("\"status\" : \"REFUNDED\"") && set.contains("refundedAt"));
    }

    @Test
    public void aReturnRefundThatFailsStaysPendingWithBackoff() {
        returnClaimReturns(pendingReturn(9.00f));
        payment.expect(requestTo(REFUND_URI)).andRespond(withServerError());

        works.weave.socks.orders.entities.OrderReturn result = service.refundReturn(ORDER + "-R1");

        assertEquals("PENDING", result.getRefundStatus());
        assertEquals("RECEIVED", result.getStatus());
        assertEquals(Integer.valueOf(1), result.getRefundAttempts());
        assertEquals(Date.from(NOW.plusSeconds(60)), result.getNextRefundAt());
    }

    @Test
    public void aReturnRefundSomeoneElseHoldsDoesNothing() {
        assertNull(service.refundReturn(ORDER + "-R1"));
        payment.verify(); // no request made
    }

    // ---- paying it ----

    @Test
    public void aSuccessfulRefundSendsTheOrderIdAndAmountAndIsRecorded() {
        claimReturns(pending(18.00f, null));
        payment.expect(requestTo(REFUND_URI)).andExpect(method(HttpMethod.POST))
                .andExpect(content().string("{\"refundId\":\"" + ORDER + "\",\"amount\":18.0,\"currency\":\"USD\"}"))
                .andRespond(withSuccess("{\"refunded\":true,\"refundId\":\"" + ORDER + "\",\"amount\":18}",
                        MediaType.APPLICATION_JSON));

        CustomerOrder result = service.refund(ORDER);

        payment.verify();
        assertEquals("REFUNDED", result.getRefundStatus());
        assertEquals(Date.from(NOW), result.getRefundedAt());
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).updateFirst(any(Query.class), update.capture(), eq(CustomerOrder.class));
        String set = update.getValue().getUpdateObject().toString();
        assertTrue(set, set.contains("REFUNDED") && set.contains("refundedAt"));
    }

    @Test
    public void aRefundIsPaidInTheOrdersCurrency() {
        CustomerOrder order = pending(14.22f, null);
        order.setCurrency("GBP");
        order.setExchangeRate(0.79f);
        claimReturns(order);
        payment.expect(requestTo(REFUND_URI))
                .andExpect(content().string("{\"refundId\":\"" + ORDER + "\",\"amount\":14.22,\"currency\":\"GBP\"}"))
                .andRespond(withSuccess("{\"refunded\":true}", MediaType.APPLICATION_JSON));

        assertEquals("REFUNDED", service.refund(ORDER).getRefundStatus());
        payment.verify();
    }

    @Test
    public void paymentDownLeavesItPendingWithBackoff() {
        claimReturns(pending(18.00f, 1));
        payment.expect(requestTo(REFUND_URI)).andRespond(withServerError());

        CustomerOrder result = service.refund(ORDER);

        assertEquals("PENDING", result.getRefundStatus());
        assertEquals(Integer.valueOf(2), result.getRefundAttempts());
        assertEquals(Date.from(NOW.plusSeconds(120)), result.getNextRefundAt()); // second failure: 2 minutes
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).updateFirst(any(Query.class), update.capture(), eq(CustomerOrder.class));
        String set = update.getValue().getUpdateObject().toString();
        assertFalse(set, set.contains("REFUNDED"));
        assertTrue(set, set.contains("nextRefundAt"));
    }

    @Test
    public void anAnswerThatIsNotARefundStaysPending() {
        claimReturns(pending(18.00f, null));
        payment.expect(requestTo(REFUND_URI)).andRespond(withSuccess("{\"refunded\":false}", MediaType.APPLICATION_JSON));

        assertEquals("PENDING", service.refund(ORDER).getRefundStatus());
    }

    @Test
    public void withoutTheClaimNothingIsPaid() {
        claimReturns(null); // not pending any more, or another instance is paying it
        assertNull(service.refund(ORDER));
        payment.verify(); // no request expected
    }

    @Test
    public void theClaimOnlyMatchesAPendingRefundWhoseClaimHasExpired() {
        claimReturns(null);
        service.refund(ORDER);
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).findAndModify(query.capture(), any(Update.class), any(FindAndModifyOptions.class),
                eq(CustomerOrder.class));
        String criteria = query.getValue().getQueryObject().toString();
        assertTrue(criteria, criteria.contains("PENDING") && criteria.contains("refundClaimedUntil")
                && criteria.contains(ORDER));
    }
}
