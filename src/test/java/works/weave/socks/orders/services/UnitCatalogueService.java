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
import works.weave.socks.orders.resources.LineItem;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

public class UnitCatalogueService {
    private static final String HOLY = "03fef6ac-1896-4ce8-bd69-b798f85c6e0b";
    private static final String COLOURFUL = "3395a43e-2d88-40de-b95f-e00e1502085b";

    private MockRestServiceServer catalogue;
    private CatalogueService service;

    @Before
    public void setUp() {
        RestTemplate restTemplate = new RestTemplate();
        catalogue = MockRestServiceServer.createServer(restTemplate);
        service = new CatalogueService(new OrdersConfigurationProperties(), restTemplate);
    }

    private static String sock(String id, String price) {
        return "{\"id\":\"" + id + "\",\"name\":\"Sock\",\"price\":" + price + ",\"count\":10}";
    }

    @Test
    public void eachLineIsPricedFromTheCatalogue() {
        catalogue.expect(requestTo("http://catalogue/catalogue/" + HOLY)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(sock(HOLY, "99.99"), MediaType.APPLICATION_JSON));
        catalogue.expect(requestTo("http://catalogue/catalogue/" + COLOURFUL))
                .andRespond(withSuccess(sock(COLOURFUL, "18"), MediaType.APPLICATION_JSON));

        List<Item> items = service.priceLines(Arrays.asList(new LineItem(HOLY, 2), new LineItem(COLOURFUL, 1)));

        catalogue.verify();
        assertEquals(2, items.size());
        assertEquals(HOLY, items.get(0).getItemId());
        assertEquals(2, items.get(0).getQuantity());
        assertEquals(99.99f, items.get(0).getUnitPrice(), 0.0001f);
        assertEquals(18f, items.get(1).getUnitPrice(), 0.0001f);
    }

    @Test
    public void notFoundIsAnInvalidBasket() {
        catalogue.expect(requestTo("http://catalogue/catalogue/" + HOLY)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        assertGone();
    }

    @Test
    public void catalogues500NotFoundIsAnInvalidBasket() {
        catalogue.expect(requestTo("http://catalogue/catalogue/" + HOLY))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":\"Do: not found\",\"status_code\":500}"));
        assertGone();
    }

    @Test
    public void otherCatalogueFailureIsUnavailable() {
        catalogue.expect(requestTo("http://catalogue/catalogue/" + HOLY))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body("{\"error\":\"database down\"}"));
        try {
            service.priceLines(Collections.singletonList(new LineItem(HOLY, 1)));
            fail("Expected StockUnavailableException");
        } catch (StockUnavailableException e) {
            assertTrue(e.getMessage().contains("could not be checked"));
        }
    }

    @Test
    public void aDifferentSockInTheAnswerIsNotTrusted() {
        catalogue.expect(requestTo("http://catalogue/catalogue/" + HOLY))
                .andRespond(withSuccess(sock(COLOURFUL, "1"), MediaType.APPLICATION_JSON));
        assertGone();
    }

    @Test
    public void unsafeIdNeverReachesTheCatalogue() {
        try {
            service.priceLines(Collections.singletonList(new LineItem("../stock/release", 1)));
            fail("Expected InvalidBasketException");
        } catch (InvalidBasketException e) {
            assertEquals("This sock is no longer available.", e.getMessage());
        }
        catalogue.verify();
    }

    private void assertGone() {
        try {
            service.priceLines(Collections.singletonList(new LineItem(HOLY, 1)));
            fail("Expected InvalidBasketException");
        } catch (InvalidBasketException e) {
            assertEquals("This sock is no longer available.", e.getMessage());
        }
    }
}
