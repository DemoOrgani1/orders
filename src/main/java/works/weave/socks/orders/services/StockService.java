package works.weave.socks.orders.services;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import works.weave.socks.orders.config.OrdersConfigurationProperties;
import works.weave.socks.orders.entities.Item;

import java.util.*;

/**
 * Reserves and releases stock in the catalogue, which owns stock (sock.count). Reservations are all-or-nothing:
 * either every line is taken or nothing is.
 */
@Service
public class StockService {
    private final Logger LOG = LoggerFactory.getLogger(getClass());
    private final ObjectMapper mapper = new ObjectMapper();

    private final RestTemplate restTemplate;
    private final OrdersConfigurationProperties config;

    @Autowired
    public StockService(OrdersConfigurationProperties config, @Value("${http.timeout:5}") long timeoutSeconds) {
        // Its own client with timeouts: a reservation must never hang checkout (the shared client has none).
        this(config, restTemplateWithTimeout(timeoutSeconds));
    }

    public StockService(OrdersConfigurationProperties config, RestTemplate restTemplate) {
        this.config = config;
        this.restTemplate = restTemplate;
    }

    private static RestTemplate restTemplateWithTimeout(long timeoutSeconds) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        int millis = (int) Math.min(Integer.MAX_VALUE, timeoutSeconds * 1000L);
        factory.setConnectTimeout(millis);
        factory.setReadTimeout(millis);
        return new RestTemplate(factory);
    }

    /**
     * Takes stock for every line of the basket, all or nothing.
     *
     * @throws OutOfStockException       some sock is short; nothing was reserved (message names the socks)
     * @throws InvalidBasketException    a sock no longer exists or the request was invalid
     * @throws StockUnavailableException the catalogue could not be reached or failed; on a timeout the reservation
     *                                   may or may not have happened, so it is NOT released (logged instead)
     */
    public void reserve(List<Item> items) {
        Map<String, Object> body = request(items);
        try {
            restTemplate.postForEntity(config.getStockReserveUri(), body, String.class);
        } catch (HttpStatusCodeException e) {
            if (e.getStatusCode() == HttpStatus.CONFLICT) {
                throw new OutOfStockException(outOfStockMessage(e.getResponseBodyAsString()));
            }
            if (e.getStatusCode() == HttpStatus.NOT_FOUND) {
                throw new InvalidBasketException("A sock in your basket is no longer available.");
            }
            if (e.getStatusCode() == HttpStatus.BAD_REQUEST) {
                throw new InvalidBasketException("Your basket could not be reserved.");
            }
            throw new StockUnavailableException("Stock could not be checked right now. Please try again.", e);
        } catch (ResourceAccessException e) {
            LOG.warn("Stock reservation timed out or failed to connect; it may or may not have been taken: " + body, e);
            throw new StockUnavailableException("Stock could not be checked right now. Please try again.", e);
        }
    }

    /**
     * Puts stock back for every line (a failed or cancelled order). Best-effort: never throws.
     *
     * @return true if the catalogue confirmed the release
     */
    public boolean release(List<Item> items) {
        Map<String, Object> body;
        try {
            body = request(items);
        } catch (RuntimeException e) {
            LOG.warn("Nothing to release for " + items, e);
            return false;
        }
        try {
            restTemplate.postForEntity(config.getStockReleaseUri(), body, String.class);
            return true;
        } catch (RestClientException e) {
            LOG.error("STOCK NOT RESTORED, release failed for " + body, e);
            return false;
        }
    }

    /** {"items":[{"id":..,"quantity":..}]} with quantities added up per sock, in basket order. */
    static Map<String, Object> request(List<Item> items) {
        Map<String, Integer> totals = new LinkedHashMap<>();
        if (items != null) {
            for (Item item : items) {
                if (item.getItemId() == null || item.getQuantity() < 1) {
                    throw new InvalidBasketException("Each item in your basket needs a quantity of at least 1.");
                }
                totals.merge(item.getItemId(), item.getQuantity(), Integer::sum);
            }
        }
        if (totals.isEmpty()) {
            throw new InvalidBasketException("Your basket is empty.");
        }
        List<Map<String, Object>> lines = new ArrayList<>();
        for (Map.Entry<String, Integer> total : totals.entrySet()) {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("id", total.getKey());
            line.put("quantity", total.getValue());
            lines.add(line);
        }
        return Collections.<String, Object>singletonMap("items", lines);
    }

    /** "Holy is out of stock." / "Only 2 of Colourful left." from catalogue's 409 body. */
    String outOfStockMessage(String responseBody) {
        List<String> parts = new ArrayList<>();
        try {
            JsonNode shortages = mapper.readTree(responseBody).path("items");
            for (JsonNode shortage : shortages) {
                String name = shortage.path("name").asText("A sock in your basket");
                int available = shortage.path("available").asInt(0);
                parts.add(available <= 0 ? name + " is out of stock." : "Only " + available + " of " + name + " left.");
            }
        } catch (Exception e) {
            LOG.warn("Could not read out-of-stock details: " + responseBody, e);
        }
        return parts.isEmpty() ? "Some items in your basket are out of stock." : String.join(" ", parts);
    }
}
