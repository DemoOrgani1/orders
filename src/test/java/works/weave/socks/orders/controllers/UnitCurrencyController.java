package works.weave.socks.orders.controllers;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.test.util.ReflectionTestUtils;
import works.weave.socks.orders.entities.CurrencyPreference;
import works.weave.socks.orders.services.CurrencyService;
import works.weave.socks.orders.services.UnsupportedCurrencyException;

import java.util.Collections;
import java.util.Map;

import static org.junit.Assert.*;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.*;

public class UnitCurrencyController {
    private static final String CUSTOMER = "57a98d98e4b00679b4a830b2";

    private MongoOperations mongo;
    private CurrencyController controller;

    @Before
    public void setUp() {
        mongo = mock(MongoOperations.class);
        controller = new CurrencyController();
        ReflectionTestUtils.setField(controller, "currencyService", CurrencyService.defaults());
        ReflectionTestUtils.setField(controller, "mongo", mongo);
    }

    @Test
    public void listsTheCurrencies() {
        Map<String, Object> result = controller.currencies();
        assertEquals("USD", result.get("default"));
        assertNotNull(result.get("currencies"));
    }

    @Test
    public void aCustomerWhoNeverChoseGetsUsd() {
        assertEquals("USD", controller.preference(CUSTOMER).get("currency"));
    }

    @Test
    public void theChosenCurrencyIsRememberedForTheAccount() {
        assertEquals("GBP", controller.remember(CUSTOMER, Collections.singletonMap("currency", "gbp")).get("currency"));

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).upsert(query.capture(), update.capture(), eq(CurrencyPreference.class));
        assertTrue(query.getValue().getQueryObject().toString().contains(CUSTOMER));
        assertTrue(update.getValue().getUpdateObject().toString().contains("GBP"));

        when(mongo.findById(CUSTOMER, CurrencyPreference.class))
                .thenReturn(new CurrencyPreference(CUSTOMER, "GBP", null));
        assertEquals("GBP", controller.preference(CUSTOMER).get("currency"));
    }

    @Test
    public void anUnsupportedCurrencyIsNotRemembered() {
        try {
            controller.remember(CUSTOMER, Collections.singletonMap("currency", "JPY"));
            fail("Expected UnsupportedCurrencyException");
        } catch (UnsupportedCurrencyException expected) {
            // ok
        }
        verify(mongo, never()).upsert(any(Query.class), any(Update.class), eq(CurrencyPreference.class));
    }

    @Test(expected = BadRequestException.class)
    public void malformedCustomerIdsAreRejected() {
        controller.preference("../x");
    }
}
