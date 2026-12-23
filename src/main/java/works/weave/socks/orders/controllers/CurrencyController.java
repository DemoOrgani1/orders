package works.weave.socks.orders.controllers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import works.weave.socks.orders.entities.CurrencyPreference;
import works.weave.socks.orders.services.CurrencyService;

import java.util.Collections;
import java.util.Date;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Currencies, internal API (the front-end proxies GET /currencies, and only ever reads or writes the logged-in
 * customer's preference):
 * GET /currencies                         -> {"default":"USD","currencies":[{"code","symbol","rate"}]}
 * GET /currency-preferences/{customerId}  -> {"currency": "EUR"} (USD when never chosen)
 * PUT /currency-preferences/{customerId}  {"currency":"EUR"} -> remembered for the account
 */
@RestController
public class CurrencyController {
    private static final Pattern CUSTOMER_ID = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    @Autowired
    private CurrencyService currencyService;

    @Autowired
    private MongoOperations mongo;

    @RequestMapping(path = "/currencies", method = RequestMethod.GET)
    public Map<String, Object> currencies() {
        return currencyService.describe();
    }

    @RequestMapping(path = "/currency-preferences/{customerId}", method = RequestMethod.GET)
    public Map<String, String> preference(@PathVariable String customerId) {
        CurrencyPreference preference = mongo.findById(validId(customerId), CurrencyPreference.class);
        String currency = preference == null ? CurrencyService.USD : preference.getCurrency();
        try {
            currency = currencyService.normalise(currency);
        } catch (RuntimeException e) {
            currency = CurrencyService.USD; // a currency no longer supported
        }
        return Collections.singletonMap("currency", currency);
    }

    @RequestMapping(path = "/currency-preferences/{customerId}", method = RequestMethod.PUT,
            consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, String> remember(@PathVariable String customerId, @RequestBody Map<String, String> body) {
        String id = validId(customerId);
        String currency = currencyService.normalise(body == null ? null : body.get("currency"));
        mongo.upsert(new Query(Criteria.where("id").is(id)),
                new Update().set("currency", currency).set("updatedAt", new Date()), CurrencyPreference.class);
        return Collections.singletonMap("currency", currency);
    }

    private static String validId(String customerId) {
        if (customerId == null || !CUSTOMER_ID.matcher(customerId).matches()) {
            throw new BadRequestException("Invalid customer id.");
        }
        return customerId;
    }
}
