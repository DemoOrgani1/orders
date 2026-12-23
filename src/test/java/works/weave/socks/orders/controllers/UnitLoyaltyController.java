package works.weave.socks.orders.controllers;

import org.junit.Before;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;
import works.weave.socks.orders.entities.LoyaltyEntry;
import works.weave.socks.orders.resources.LoyaltyStatus;
import works.weave.socks.orders.services.CurrencyService;
import works.weave.socks.orders.services.LoyaltyService;
import works.weave.socks.orders.values.LoyaltyEntryType;

import java.util.Arrays;
import java.util.Date;

import static org.junit.Assert.*;
import static org.mockito.Matchers.anyInt;
import static org.mockito.Matchers.anyString;
import static org.mockito.Mockito.*;

public class UnitLoyaltyController {
    private static final String CUSTOMER = "57a98d98e4b00679b4a830b2";

    private LoyaltyService loyalty;
    private LoyaltyController controller;

    @Before
    public void setUp() {
        loyalty = mock(LoyaltyService.class);
        controller = new LoyaltyController();
        ReflectionTestUtils.setField(controller, "loyaltyService", loyalty);
        ReflectionTestUtils.setField(controller, "currencyService", CurrencyService.defaults());
    }

    @Test
    public void showsTheBalanceItsValueAndRecentMovementsWithoutRefusedSpends() {
        when(loyalty.balance(CUSTOMER)).thenReturn(1250L);
        LoyaltyEntry earn = new LoyaltyEntry(CUSTOMER, "o1", LoyaltyEntryType.EARN, 25, new Date());
        LoyaltyEntry refused = new LoyaltyEntry(CUSTOMER, "o2", LoyaltyEntryType.REDEEM, -5000, new Date());
        refused.setRejected(true);
        when(loyalty.recent(CUSTOMER, LoyaltyController.RECENT)).thenReturn(Arrays.asList(earn, refused));

        LoyaltyStatus status = controller.status(CUSTOMER, null);

        assertEquals(1250L, status.balance);
        assertEquals(12.50f, status.balanceValue, 0.0001f);
        assertEquals("USD", status.currency);
        assertEquals(1, status.recent.size());
        assertEquals("EARN", status.recent.get(0).type);
        assertEquals(25L, status.recent.get(0).points);
    }

    @Test
    public void theValueIsInTheAskedCurrencyAndNeverNegative() {
        when(loyalty.balance(CUSTOMER)).thenReturn(1000L);
        assertEquals(9.20f, controller.status(CUSTOMER, "EUR").balanceValue, 0.0001f);

        when(loyalty.balance(CUSTOMER)).thenReturn(-40L);
        LoyaltyStatus negative = controller.status(CUSTOMER, null);
        assertEquals(-40L, negative.balance);
        assertEquals(0f, negative.balanceValue, 0.0001f);
    }

    @Test
    public void malformedCustomerIdsAreRefused() {
        for (String bad : new String[]{"", "../x", "a b", "{\"$ne\":null}"}) {
            try {
                controller.status(bad, null);
                fail("expected 400 for " + bad);
            } catch (BadRequestException expected) {
                // 400
            }
        }
        verify(loyalty, never()).balance(anyString());
        verify(loyalty, never()).recent(anyString(), anyInt());
    }
}
