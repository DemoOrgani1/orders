package works.weave.socks.orders.controllers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import works.weave.socks.orders.entities.LoyaltyEntry;
import works.weave.socks.orders.resources.LoyaltyStatus;
import works.weave.socks.orders.services.CurrencyService;
import works.weave.socks.orders.services.LoyaltyService;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.regex.Pattern;

/**
 * Loyalty points, internal read-only API (the front-end only ever calls it for the logged-in customer). Points only
 * move through checkout and cancellation; there is deliberately no endpoint that changes a balance.
 */
@RestController
@RequestMapping("/loyalty")
public class LoyaltyController {
    static final int RECENT = 20;
    private static final Pattern CUSTOMER_ID = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");
    private static final BigDecimal POINTS_PER_USD_OFF = BigDecimal.valueOf(LoyaltyService.POINTS_PER_USD_OFF);

    @Autowired
    private LoyaltyService loyaltyService;

    @Autowired(required = false)
    private CurrencyService currencyService;

    /** 200 with the status; 400 for a malformed customer id. Amounts in ?currency= (default USD). */
    @RequestMapping(path = "/{customerId}", method = RequestMethod.GET)
    public LoyaltyStatus status(@PathVariable String customerId,
                                @RequestParam(value = "currency", required = false) String currency) {
        if (customerId == null || !CUSTOMER_ID.matcher(customerId).matches()) {
            throw new BadRequestException("Invalid customer id.");
        }
        CurrencyService currencies = currencyService == null ? CurrencyService.defaults() : currencyService;
        String code = currencies.normalise(currency);

        LoyaltyStatus status = new LoyaltyStatus();
        status.customerId = customerId;
        status.balance = loyaltyService.balance(customerId);
        BigDecimal usd = BigDecimal.valueOf(Math.max(0L, status.balance)).divide(POINTS_PER_USD_OFF, 2,
                BigDecimal.ROUND_HALF_UP);
        status.balanceValue = currencies.convert(usd, code).floatValue();
        status.currency = code;
        status.pointsPerDollar = LoyaltyService.POINTS_PER_USD;
        status.pointsPerDollarOff = LoyaltyService.POINTS_PER_USD_OFF;
        status.recent = new ArrayList<>();
        for (LoyaltyEntry entry : loyaltyService.recent(customerId, RECENT)) {
            if (entry.isRejected()) {
                continue; // never moved any points
            }
            LoyaltyStatus.Movement movement = new LoyaltyStatus.Movement();
            movement.orderId = entry.getOrderId();
            movement.type = entry.getType();
            movement.points = entry.getPoints();
            movement.date = entry.getCreatedAt();
            status.recent.add(movement);
        }
        return status;
    }
}
