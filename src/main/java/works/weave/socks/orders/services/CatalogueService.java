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
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import works.weave.socks.orders.config.OrdersConfigurationProperties;
import works.weave.socks.orders.entities.Item;
import works.weave.socks.orders.resources.LineItem;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Prices socks ordered without a basket ("Buy now") from the catalogue. The price always comes from the
 * catalogue, never from the shopper's request.
 */
@Service
public class CatalogueService {
    private final Logger LOG = LoggerFactory.getLogger(getClass());
    private final ObjectMapper mapper = new ObjectMapper();
    /** Catalogue ids are UUIDs; anything else is refused before it reaches a URL. */
    private static final Pattern SOCK_ID = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");
    private static final String GONE = "This sock is no longer available.";

    private final RestTemplate restTemplate;
    private final OrdersConfigurationProperties config;

    @Autowired
    public CatalogueService(OrdersConfigurationProperties config, @Value("${http.timeout:5}") long timeoutSeconds) {
        // Its own client with timeouts, like StockService: a lookup must never hang checkout.
        this(config, restTemplateWithTimeout(timeoutSeconds));
    }

    public CatalogueService(OrdersConfigurationProperties config, RestTemplate restTemplate) {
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

    /** True when the id can be looked up (and put in a URL) safely. */
    public static boolean isSockId(String id) {
        return id != null && SOCK_ID.matcher(id).matches();
    }

    /**
     * The lines as order items, each at its catalogue price (USD). The lines must already be validated (sock id
     * and quantity of at least 1).
     *
     * @throws InvalidBasketException    a sock doesn't exist (406)
     * @throws StockUnavailableException the catalogue could not be reached or failed (503)
     */
    public List<Item> priceLines(List<LineItem> lines) {
        List<Item> items = new ArrayList<>();
        for (LineItem line : lines) {
            items.add(new Item(null, line.itemId, line.quantity, price(line.itemId)));
        }
        return items;
    }

    private float price(String itemId) {
        if (!isSockId(itemId)) {
            throw new InvalidBasketException(GONE);
        }
        String body;
        try {
            body = restTemplate.getForObject(config.getCatalogueItemUri(itemId), String.class);
        } catch (HttpStatusCodeException e) {
            // The catalogue means 404 for an unknown id but answers 500 {"error":"Do: not found"} in practice.
            if (e.getStatusCode() == HttpStatus.NOT_FOUND || notFound(e.getResponseBodyAsString())) {
                throw new InvalidBasketException(GONE);
            }
            throw new StockUnavailableException("Prices could not be checked right now. Please try again.", e);
        } catch (RestClientException e) {
            LOG.warn("Catalogue lookup failed for " + itemId, e);
            throw new StockUnavailableException("Prices could not be checked right now. Please try again.", e);
        }
        JsonNode sock;
        try {
            sock = mapper.readTree(body == null ? "" : body);
        } catch (IOException e) {
            throw new StockUnavailableException("Prices could not be checked right now. Please try again.", e);
        }
        if (sock == null || notFound(sock) || !itemId.equals(sock.path("id").asText(null))) {
            throw new InvalidBasketException(GONE);
        }
        JsonNode price = sock.path("price");
        if (!price.isNumber() || price.floatValue() < 0F || Float.isInfinite(price.floatValue())) {
            LOG.warn("Catalogue returned no usable price for " + itemId + ": " + body);
            throw new StockUnavailableException("Prices could not be checked right now. Please try again.", null);
        }
        return price.floatValue();
    }

    private boolean notFound(String body) {
        try {
            return notFound(mapper.readTree(body == null ? "" : body));
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean notFound(JsonNode node) {
        String error = node == null ? null : node.path("error").asText(null);
        return error != null && error.matches("(?s)(.*: )?not found");
    }
}
