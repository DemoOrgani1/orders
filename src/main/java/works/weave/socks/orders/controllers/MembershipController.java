package works.weave.socks.orders.controllers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import works.weave.socks.orders.entities.CustomerOrder;
import works.weave.socks.orders.entities.Membership;
import works.weave.socks.orders.repositories.CustomerOrderRepository;
import works.weave.socks.orders.resources.MembershipStatus;
import works.weave.socks.orders.services.MembershipService;
import works.weave.socks.orders.services.PricingService;
import works.weave.socks.orders.values.OrderStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Premium membership, internal API (the front-end only ever calls it for the logged-in customer):
 * GET shows status and savings, PUT joins, DELETE cancels. Join and cancel are idempotent.
 */
@RestController
@RequestMapping("/memberships")
public class MembershipController {
    private static final Pattern CUSTOMER_ID = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    @Autowired
    private MembershipService membershipService;

    @Autowired
    private CustomerOrderRepository customerOrderRepository;

    @RequestMapping(path = "/{customerId}", method = RequestMethod.GET)
    public MembershipStatus status(@PathVariable String customerId) {
        return statusOf(validId(customerId));
    }

    @RequestMapping(path = "/{customerId}", method = RequestMethod.PUT)
    public MembershipStatus join(@PathVariable String customerId) {
        membershipService.join(validId(customerId));
        return statusOf(customerId);
    }

    @RequestMapping(path = "/{customerId}", method = RequestMethod.DELETE)
    public MembershipStatus cancel(@PathVariable String customerId) {
        membershipService.cancel(validId(customerId));
        return statusOf(customerId);
    }

    private MembershipStatus statusOf(String customerId) {
        Membership membership = membershipService.find(customerId);
        MembershipStatus status = new MembershipStatus();
        status.customerId = customerId;
        status.premium = membership != null && membership.isActive();
        status.joinedAt = membership == null ? null : membership.getJoinedAt();
        status.cancelledAt = membership == null ? null : membership.getCancelledAt();

        BigDecimal premiumSavings = BigDecimal.ZERO.setScale(2);
        BigDecimal couponSavings = BigDecimal.ZERO.setScale(2);
        int memberOrders = 0;
        List<CustomerOrder> orders = customerOrderRepository.findByCustomerId(customerId);
        if (orders != null) {
            for (CustomerOrder order : orders) {
                if (OrderStatus.CANCELLED.equals(order.getStatus())) {
                    continue; // a cancelled order saved the customer nothing
                }
                if (order.isPremium()) {
                    memberOrders++;
                }
                premiumSavings = premiumSavings
                        .add(PricingService.money(order.getMemberDiscount()))
                        .add(PricingService.money(order.getShippingDiscount()));
                couponSavings = couponSavings.add(PricingService.money(order.getDiscount()));
            }
        }
        status.premiumSavings = premiumSavings.floatValue();
        status.totalSavings = premiumSavings.add(couponSavings).floatValue();
        status.memberOrders = memberOrders;
        return status;
    }

    private static String validId(String customerId) {
        if (customerId == null || !CUSTOMER_ID.matcher(customerId).matches()) {
            throw new BadRequestException("Invalid customer id.");
        }
        return customerId;
    }
}
