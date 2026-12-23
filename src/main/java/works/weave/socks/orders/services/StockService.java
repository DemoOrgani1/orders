package works.weave.socks.orders.services;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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

    /** The internal token (INTERNAL_TOKEN) sent to the catalogue's restock; none when blank. */
    private String internalToken;

    @Value("${orders.internal-token:}")
    public void setInternalToken(String internalToken) {
        this.internalToken = internalToken;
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
     * @throws StockUnavailableException the catalogue could not be reached or failed; the reservation may or may
     *                                   not have happened. With a reservation id, releasing that id later is safe
     *                                   either way (the StockReconciler does it)
     */
    public void reserve(List<Item> items) {
        reserve(null, items);
    }

    /**
     * As {@link #reserve(List)}, under a reservation id: the catalogue takes the stock at most once for that id,
     * so a retry can't take it twice, and {@link #release(String, List)} gives back exactly what it took.
     */
    public void reserve(String reservationId, List<Item> items) {
        Map<String, Object> body = request(reservationId, items);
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
        return release(null, items);
    }

    /**
     * Releases a reservation. With a reservation id the catalogue puts back exactly what that reservation took,
     * at most once, and an id it never reserved is a successful no-op; the items are then not sent. Without an id
     * (orders placed before reservation ids) the items are put back. Best-effort: never throws.
     *
     * @return true if the catalogue confirmed the release
     */
    public boolean release(String reservationId, List<Item> items) {
        Map<String, Object> body;
        try {
            body = reservationId != null
                    ? Collections.<String, Object>singletonMap("reservationId", reservationId)
                    : request(null, items);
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

    /**
     * Puts returned socks back into stock, once per restock id (the return id): a retry after a timeout restocks
     * nothing more. Best-effort: never throws.
     *
     * @return true if the catalogue confirmed it
     */
    public boolean restock(String restockId, List<Item> items) {
        Map<String, Object> body;
        try {
            body = request(null, items);
        } catch (RuntimeException e) {
            LOG.warn("Nothing to restock for " + restockId + ": " + items, e);
            return false;
        }
        body.put("restockId", restockId);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (internalToken != null && !internalToken.trim().isEmpty()) {
            headers.set(InternalAuth.HEADER, internalToken.trim());
        }
        try {
            restTemplate.postForEntity(config.getStockRestockUri(), new HttpEntity<>(body, headers), String.class);
            return true;
        } catch (RestClientException e) {
            LOG.error("RETURNED STOCK NOT RESTOCKED yet for " + body, e);
            return false;
        }
    }

    /**
     * {"reservationId":..,"items":[{"id":..,"quantity":..}]} with quantities added up per sock, in basket order;
     * no reservationId when it is null.
     */
    static Map<String, Object> request(String reservationId, List<Item> items) {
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
        Map<String, Object> body = new LinkedHashMap<>();
        if (reservationId != null) {
            body.put("reservationId", reservationId);
        }
        body.put("items", lines);
        return body;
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
