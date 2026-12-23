package works.weave.socks.orders.controllers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import works.weave.socks.orders.entities.Item;
import works.weave.socks.orders.resources.PricingQuoteRequest;
import works.weave.socks.orders.services.AsyncGetService;
import works.weave.socks.orders.services.PricingService;
import works.weave.socks.orders.values.Pricing;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Basket price preview: the same breakdown checkout will charge (Premium 10% + free shipping, then any coupon).
 * A plain @RestController: Spring Data REST's controller mapping only serves paths of exported repositories.
 */
@RestController
public class PricingController {

    @Autowired
    private PricingService pricingService;

    @Autowired
    private AsyncGetService asyncGetService;

    @Value(value = "${http.timeout:5}")
    private long timeout;

    /**
     * 200 with the breakdown (including loyalty points spent and earned); 406 with "message" when the coupon
     * cannot be used; 400 without items or with negative points.
     */
    @RequestMapping(path = "/pricing/quote", consumes = MediaType.APPLICATION_JSON_VALUE, method = RequestMethod.POST)
    public Pricing quote(@RequestBody PricingQuoteRequest request) {
        if (request.items == null) {
            throw new BadRequestException("Pricing quote requires items.");
        }
        long points = request.points == null ? 0L : request.points;
        if (points < 0) {
            throw new BadRequestException("Points to spend must not be negative.");
        }
        try {
            List<Item> items = asyncGetService.getDataList(request.items, new
                    ParameterizedTypeReference<List<Item>>() {
            }).get(timeout, TimeUnit.SECONDS);
            return pricingService.price(request.customerId, items, request.coupon, request.currency, points);
        } catch (TimeoutException e) {
            throw new IllegalStateException("Unable to price basket due to timeout from the carts service.", e);
        } catch (InterruptedException | IOException | ExecutionException e) {
            throw new IllegalStateException("Unable to price basket due to unspecified IO error.", e);
        }
    }
}
