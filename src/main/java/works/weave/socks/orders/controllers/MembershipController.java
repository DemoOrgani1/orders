package works.weave.socks.orders.controllers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import works.weave.socks.orders.entities.CustomerOrder;
import works.weave.socks.orders.entities.Membership;
import works.weave.socks.orders.repositories.CustomerOrderRepository;
import works.weave.socks.orders.resources.MembershipStatus;
import works.weave.socks.orders.services.CurrencyService;
import works.weave.socks.orders.services.MembershipService;
import works.weave.socks.orders.services.PricingService;
import works.weave.socks.orders.values.OrderStatus;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Premium membership, internal API (the front-end only ever calls it for the logged-in customer):
 * GET shows status and savings, PUT joins, DELETE cancels. Join and cancel are idempotent.
 * Savings are reported in the currency asked for (?currency=, default USD).
 */
@RestController
@RequestMapping("/memberships")
public class MembershipController {
    private static final Pattern CUSTOMER_ID = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    @Autowired
    private MembershipService membershipService;

    @Autowired
    private CustomerOrderRepository customerOrderRepository;

    @Autowired(required = false)
    private CurrencyService currencyService;

    @RequestMapping(path = "/{customerId}", method = RequestMethod.GET)
    public MembershipStatus status(@PathVariable String customerId,
                                   @RequestParam(value = "currency", required = false) String currency) {
        String code = currencies().normalise(currency);
        return statusOf(validId(customerId), code);
    }

    @RequestMapping(path = "/{customerId}", method = RequestMethod.PUT)
    public MembershipStatus join(@PathVariable String customerId,
                                 @RequestParam(value = "currency", required = false) String currency) {
        String code = currencies().normalise(currency);
        membershipService.join(validId(customerId));
        return statusOf(customerId, code);
    }

    @RequestMapping(path = "/{customerId}", method = RequestMethod.DELETE)
    public MembershipStatus cancel(@PathVariable String customerId,
                                   @RequestParam(value = "currency", required = false) String currency) {
        String code = currencies().normalise(currency);
        membershipService.cancel(validId(customerId));
        return statusOf(customerId, code);
    }

    /** In USD. */
    public MembershipStatus status(String customerId) {
        return status(customerId, null);
    }

    /** In USD. */
    public MembershipStatus join(String customerId) {
        return join(customerId, null);
    }

    /** In USD. */
    public MembershipStatus cancel(String customerId) {
        return cancel(customerId, null);
    }

    private CurrencyService currencies() {
        return currencyService != null ? currencyService : CurrencyService.defaults();
    }

    /**
     * Each order's savings are in the order's own currency: they are taken back to USD with the rate recorded on
     * that order, summed, and converted once into the requested currency.
     */
    private MembershipStatus statusOf(String customerId, String currency) {
        Membership membership = membershipService.find(customerId);
        MembershipStatus status = new MembershipStatus();
        status.customerId = customerId;
        status.premium = membership != null && membership.isActive();
        status.joinedAt = membership == null ? null : membership.getJoinedAt();
        status.cancelledAt = membership == null ? null : membership.getCancelledAt();

        BigDecimal premiumUsd = BigDecimal.ZERO;
        BigDecimal couponUsd = BigDecimal.ZERO;
        int memberOrders = 0;
        List<CustomerOrder> orders = customerOrderRepository.findByCustomerId(customerId);
        if (orders != null) {
            for (CustomerOrder order : orders) {
                if (!OrderStatus.isPaidAndActive(order.getStatus())) {
                    continue; // a cancelled or still-pending order saved the customer nothing
                }
                if (order.isPremium()) {
                    memberOrders++;
                }
                premiumUsd = premiumUsd.add(toUsd(PricingService.money(order.getMemberDiscount())
                        .add(PricingService.money(order.getShippingDiscount())), order));
                couponUsd = couponUsd.add(toUsd(PricingService.money(order.getDiscount()), order));
            }
        }
        BigDecimal rate = currencies().rate(currency);
        BigDecimal premiumSavings = premiumUsd.multiply(rate).setScale(2, RoundingMode.HALF_UP);
        BigDecimal totalSavings = premiumUsd.add(couponUsd).multiply(rate).setScale(2, RoundingMode.HALF_UP);
        status.premiumSavings = premiumSavings.floatValue();
        status.totalSavings = totalSavings.floatValue();
        status.memberOrders = memberOrders;
        status.currency = currency;
        return status;
    }

    /** An amount in the order's currency, in USD (orders without a currency are USD). */
    static BigDecimal toUsd(BigDecimal amount, CustomerOrder order) {
        Float rate = order.getExchangeRate();
        if (order.getCurrency() == null || CurrencyService.USD.equals(order.getCurrency()) || rate == null
                || !(rate > 0F)) {
            return amount;
        }
        return amount.divide(new BigDecimal(Float.toString(rate)), 8, RoundingMode.HALF_UP);
    }

    private static String validId(String customerId) {
        if (customerId == null || !CUSTOMER_ID.matcher(customerId).matches()) {
            throw new BadRequestException("Invalid customer id.");
        }
        return customerId;
    }
}
