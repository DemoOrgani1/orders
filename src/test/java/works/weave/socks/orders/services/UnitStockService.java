package works.weave.socks.orders.services;

import org.junit.Before;
import org.junit.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import works.weave.socks.orders.config.OrdersConfigurationProperties;
import works.weave.socks.orders.entities.Item;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

public class UnitStockService {
    private static final String RESERVE = "http://catalogue/stock/reserve";
    private static final String RELEASE = "http://catalogue/stock/release";

    private MockRestServiceServer catalogue;
    private StockService stock;

    @Before
    public void setUp() {
        RestTemplate restTemplate = new RestTemplate();
        catalogue = MockRestServiceServer.createServer(restTemplate);
        stock = new StockService(new OrdersConfigurationProperties(), restTemplate);
    }

    private static List<Item> basket() {
        // Two lines for the same sock are sent as one line of 2.
        return Arrays.asList(new Item(null, "holy", 1, 99.99f), new Item(null, "colourful", 1, 18f),
                new Item(null, "holy", 1, 99.99f));
    }

    @Test
    public void restockSendsTheReturnIdAndTheSocks() {
        catalogue.expect(requestTo("http://catalogue/stock/restock")).andExpect(method(HttpMethod.POST))
                .andExpect(content().string("{\"items\":[{\"id\":\"holy\",\"quantity\":2},{\"id\":\"colourful\","
                        + "\"quantity\":1}],\"restockId\":\"o1-R1\"}"))
                .andRespond(withSuccess("{\"status\":\"ok\"}", MediaType.APPLICATION_JSON));
        assertTrue(stock.restock("o1-R1", basket()));
        catalogue.verify();
    }

    @Test
    public void restockSendsTheInternalTokenWhenOneIsSet() {
        stock.setInternalToken("s3cret");
        catalogue.expect(requestTo("http://catalogue/stock/restock")).andExpect(header("X-Internal-Token", "s3cret"))
                .andRespond(withSuccess("{\"status\":\"ok\"}", MediaType.APPLICATION_JSON));
        assertTrue(stock.restock("o1-R1", basket()));
        catalogue.verify();
    }

    @Test
    public void aFailedRestockIsReportedNotThrown() {
        catalogue.expect(requestTo("http://catalogue/stock/restock")).andRespond(withServerError());
        assertFalse(stock.restock("o1-R1", basket()));
        assertFalse(stock.restock("o1-R1", Collections.<Item>emptyList()));
    }

    @Test
    public void reserveSendsOneLinePerSockWithQuantitiesAddedUp() {
        catalogue.expect(requestTo(RESERVE)).andExpect(method(HttpMethod.POST))
                .andExpect(content().string("{\"items\":[{\"id\":\"holy\",\"quantity\":2},{\"id\":\"colourful\",\"quantity\":1}]}"))
                .andRespond(withSuccess("{\"status\":\"ok\"}", MediaType.APPLICATION_JSON));

        stock.reserve(basket());

        catalogue.verify();
    }

    @Test
    public void outOfStockNamesEachShortSock() {
        catalogue.expect(requestTo(RESERVE)).andRespond(withStatus(HttpStatus.CONFLICT)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":\"out of stock\",\"items\":["
                        + "{\"id\":\"holy\",\"name\":\"Holy\",\"requested\":2,\"available\":0},"
                        + "{\"id\":\"colourful\",\"name\":\"Colourful\",\"requested\":5,\"available\":2}]}"));
        try {
            stock.reserve(basket());
            fail("Expected OutOfStockException");
        } catch (OutOfStockException e) {
            assertEquals("Holy is out of stock. Only 2 of Colourful left.", e.getMessage());
        }
    }

    @Test
    public void outOfStockWithAnUnreadableBodyStillRefuses() {
        catalogue.expect(requestTo(RESERVE)).andRespond(withStatus(HttpStatus.CONFLICT).body("not json"));
        try {
            stock.reserve(basket());
            fail("Expected OutOfStockException");
        } catch (OutOfStockException e) {
            assertEquals("Some items in your basket are out of stock.", e.getMessage());
        }
    }

    @Test(expected = InvalidBasketException.class)
    public void unknownSockIsAnInvalidBasket() {
        catalogue.expect(requestTo(RESERVE)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        stock.reserve(basket());
    }

    @Test(expected = StockUnavailableException.class)
    public void catalogueFailureMeansStockCouldNotBeChecked() {
        catalogue.expect(requestTo(RESERVE)).andRespond(withServerError());
        stock.reserve(basket());
    }

    @Test
    public void emptyOrInvalidBasketsAreRefusedWithoutCallingCatalogue() {
        for (List<Item> items : Arrays.asList(Collections.<Item>emptyList(),
                Collections.singletonList(new Item(null, "holy", 0, 1f)))) {
            try {
                stock.reserve(items);
                fail("Expected InvalidBasketException for " + items);
            } catch (InvalidBasketException expected) {
                // ok
            }
        }
        catalogue.verify(); // no requests expected
    }

    @Test
    public void releaseReportsSuccess() {
        catalogue.expect(requestTo(RELEASE)).andExpect(method(HttpMethod.POST))
                .andExpect(content().string("{\"items\":[{\"id\":\"holy\",\"quantity\":2},{\"id\":\"colourful\",\"quantity\":1}]}"))
                .andRespond(withSuccess("{\"status\":\"ok\"}", MediaType.APPLICATION_JSON));

        assertTrue(stock.release(basket()));
        catalogue.verify();
    }

    @Test
    public void releaseFailureIsReportedNotThrown() {
        catalogue.expect(requestTo(RELEASE)).andRespond(withServerError());

        assertFalse(stock.release(basket()));
    }

    @Test
    public void keyedReserveSendsTheReservationId() {
        catalogue.expect(requestTo(RESERVE))
                .andExpect(content().string("{\"reservationId\":\"res-1\",\"items\":[{\"id\":\"holy\",\"quantity\":2},{\"id\":\"colourful\",\"quantity\":1}]}"))
                .andRespond(withSuccess("{\"status\":\"ok\"}", MediaType.APPLICATION_JSON));

        stock.reserve("res-1", basket());

        catalogue.verify();
    }

    @Test
    public void keyedReleaseSendsOnlyTheReservationId() {
        catalogue.expect(requestTo(RELEASE))
                .andExpect(content().string("{\"reservationId\":\"res-1\"}"))
                .andRespond(withSuccess("{\"status\":\"ok\"}", MediaType.APPLICATION_JSON));

        assertTrue(stock.release("res-1", Collections.<Item>emptyList()));
        catalogue.verify();
    }

    @Test
    public void legacyReleaseWithoutAnIdSendsTheItems() {
        catalogue.expect(requestTo(RELEASE))
                .andExpect(content().string("{\"items\":[{\"id\":\"holy\",\"quantity\":2},{\"id\":\"colourful\",\"quantity\":1}]}"))
                .andRespond(withSuccess("{\"status\":\"ok\"}", MediaType.APPLICATION_JSON));

        assertTrue(stock.release(null, basket()));
        catalogue.verify();
    }

    @Test
    public void releasingNothingIsANoOp() {
        assertFalse(stock.release(Collections.<Item>emptyList()));
        catalogue.verify();
    }
}
