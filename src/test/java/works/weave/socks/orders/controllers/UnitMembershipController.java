package works.weave.socks.orders.controllers;

import org.junit.Before;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;
import works.weave.socks.orders.entities.CustomerOrder;
import works.weave.socks.orders.entities.Membership;
import works.weave.socks.orders.repositories.CustomerOrderRepository;
import works.weave.socks.orders.resources.MembershipStatus;
import works.weave.socks.orders.services.MembershipService;

import java.util.Arrays;
import java.util.Collections;
import java.util.Date;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class UnitMembershipController {
    private static final float DELTA = 0.0001f;
    private static final String CUSTOMER = "57a98d98e4b00679b4a830b2";

    private MembershipService service;
    private CustomerOrderRepository orders;
    private MembershipController controller;

    @Before
    public void setUp() {
        service = mock(MembershipService.class);
        orders = mock(CustomerOrderRepository.class);
        when(orders.findByCustomerId(CUSTOMER)).thenReturn(Collections.<CustomerOrder>emptyList());
        controller = new MembershipController();
        ReflectionTestUtils.setField(controller, "membershipService", service);
        ReflectionTestUtils.setField(controller, "customerOrderRepository", orders);
    }

    private static CustomerOrder order(boolean premium, float memberDiscount, float couponDiscount,
                                       float shippingDiscount) {
        CustomerOrder order = new CustomerOrder();
        order.setPremium(premium);
        order.setMemberDiscount(memberDiscount);
        order.setDiscount(couponDiscount);
        order.setShippingDiscount(shippingDiscount);
        return order;
    }

    @Test
    public void customerWhoNeverJoinedIsNotPremiumAndHasNoSavings() {
        MembershipStatus status = controller.status(CUSTOMER);

        assertEquals(CUSTOMER, status.customerId);
        assertFalse(status.premium);
        assertNull(status.joinedAt);
        assertEquals(0f, status.totalSavings, DELTA);
        assertEquals(0, status.memberOrders);
    }

    @Test
    public void statusSumsPremiumAndCouponSavingsAcrossOrders() {
        Membership membership = new Membership(CUSTOMER);
        membership.setActive(true);
        membership.setJoinedAt(new Date(0));
        when(service.find(CUSTOMER)).thenReturn(membership);
        when(orders.findByCustomerId(CUSTOMER)).thenReturn(Arrays.asList(
                order(true, 1.80f, 1.62f, 4.99f),   // member + SAVE10
                order(true, 2.00f, 0f, 4.99f),      // member
                order(false, 0f, 1.80f, 0f)));      // before joining, SAVE10

        MembershipStatus status = controller.status(CUSTOMER);

        assertTrue(status.premium);
        assertEquals(new Date(0), status.joinedAt);
        assertEquals(13.78f, status.premiumSavings, DELTA);  // 1.80 + 4.99 + 2.00 + 4.99
        assertEquals(17.20f, status.totalSavings, DELTA);    // + 1.62 + 1.80
        assertEquals(2, status.memberOrders);
    }

    @Test
    public void cancelledOrdersDoNotCountAsSavings() {
        CustomerOrder kept = order(true, 1.80f, 1.62f, 4.99f);
        kept.setStatus("PLACED");
        CustomerOrder cancelled = order(true, 2.00f, 0f, 4.99f);
        cancelled.setStatus("CANCELLED");
        when(orders.findByCustomerId(CUSTOMER)).thenReturn(Arrays.asList(kept, cancelled));

        MembershipStatus status = controller.status(CUSTOMER);

        assertEquals(6.79f, status.premiumSavings, DELTA);
        assertEquals(8.41f, status.totalSavings, DELTA);
        assertEquals(1, status.memberOrders);
    }

    @Test
    public void joinDelegatesAndReturnsTheNewStatus() {
        Membership membership = new Membership(CUSTOMER);
        membership.setActive(true);
        when(service.find(CUSTOMER)).thenReturn(membership);

        MembershipStatus status = controller.join(CUSTOMER);

        verify(service).join(CUSTOMER);
        assertTrue(status.premium);
    }

    @Test
    public void cancelDelegatesAndReturnsTheNewStatus() {
        Membership membership = new Membership(CUSTOMER);
        membership.setActive(false);
        when(service.find(CUSTOMER)).thenReturn(membership);

        MembershipStatus status = controller.cancel(CUSTOMER);

        verify(service).cancel(CUSTOMER);
        assertFalse(status.premium);
    }

    @Test
    public void malformedCustomerIdsAreRejected() {
        for (String bad : new String[]{"", "a/b", "../x", "x y", "{$ne:1}",
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}) {
            try {
                controller.join(bad);
                fail("Expected 400 for '" + bad + "'");
            } catch (BadRequestException expected) {
                // ok
            }
        }
        verifyZeroInteractions(service);
    }
}
