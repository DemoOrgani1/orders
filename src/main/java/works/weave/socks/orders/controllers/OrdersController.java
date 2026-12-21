package works.weave.socks.orders.controllers;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.data.rest.webmvc.RepositoryRestController;
import org.springframework.hateoas.Resource;
import org.springframework.hateoas.mvc.TypeReferences;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import works.weave.socks.orders.config.OrdersConfigurationProperties;
import works.weave.socks.orders.entities.*;
import works.weave.socks.orders.repositories.CustomerOrderRepository;
import works.weave.socks.orders.resources.CouponQuoteRequest;
import works.weave.socks.orders.resources.CouponQuoteResponse;
import works.weave.socks.orders.resources.NewOrderResource;
import works.weave.socks.orders.services.AsyncGetService;
import works.weave.socks.orders.services.InvalidBasketException;
import works.weave.socks.orders.services.InvalidCouponException;
import works.weave.socks.orders.services.PricingService;
import works.weave.socks.orders.services.ReservationService;
import works.weave.socks.orders.services.OrderStatusService;
import works.weave.socks.orders.resources.CancelOrderRequest;
import works.weave.socks.orders.values.OrderStatus;
import works.weave.socks.orders.values.PaymentRequest;
import works.weave.socks.orders.values.PaymentResponse;
import works.weave.socks.orders.values.Pricing;

import java.io.IOException;
import java.util.Calendar;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


@RepositoryRestController
public class OrdersController {
    private final Logger LOG = LoggerFactory.getLogger(getClass());

    @Autowired
    private OrdersConfigurationProperties config;

    @Autowired
    private PricingService pricingService;

    @Autowired
    private ReservationService reservationService;

    @Autowired
    private OrderStatusService orderStatusService;

    @Autowired
    private AsyncGetService asyncGetService;

    @Autowired
    private CustomerOrderRepository customerOrderRepository;

    @Value(value = "${http.timeout:5}")
    private long timeout;

    @ResponseStatus(HttpStatus.CREATED)
    @RequestMapping(path = "/orders", consumes = MediaType.APPLICATION_JSON_VALUE, method = RequestMethod.POST)
    public
    @ResponseBody
    CustomerOrder newOrder(@RequestBody NewOrderResource item) {
        try {

            if (item.address == null || item.customer == null || item.card == null || item.items == null) {
                throw new InvalidOrderException("Invalid order request. Order requires customer, address, card and items.");
            }


            LOG.debug("Starting calls");
            Future<Resource<Address>> addressFuture = asyncGetService.getResource(item.address, new TypeReferences
                    .ResourceType<Address>() {
            });
            Future<Resource<Customer>> customerFuture = asyncGetService.getResource(item.customer, new TypeReferences
                    .ResourceType<Customer>() {
            });
            Future<Resource<Card>> cardFuture = asyncGetService.getResource(item.card, new TypeReferences
                    .ResourceType<Card>() {
            });
            Future<List<Item>> itemsFuture = asyncGetService.getDataList(item.items, new
                    ParameterizedTypeReference<List<Item>>() {
            });
            LOG.debug("End of calls.");

            // Price the order (Premium 10% + free shipping, then any coupon). An invalid coupon throws
            // InvalidCouponException (406) before payment is attempted.
            String customerId = parseId(customerFuture.get(timeout, TimeUnit.SECONDS).getId().getHref());
            List<Item> items = itemsFuture.get(timeout, TimeUnit.SECONDS);
            if (items == null || items.isEmpty()) {
                // Otherwise a member's empty basket prices at 0 and would ship without payment.
                throw new InvalidBasketException("Your basket is empty.");
            }
            Pricing pricing = pricingService.price(customerId, items, item.coupon);
            float amount = pricing.getTotal();

            // Take the stock before charging, all or nothing: an out-of-stock sock refuses the order (406, naming
            // it) without charging. Everything after this point puts the stock back if it fails. The reservation
            // has an id, so a reservation that times out is released later by the StockReconciler.
            String reservationId = reservationService.reserve(items);
            boolean placed = false;
            try {
                CustomerOrder saved = payShipAndSave(customerId, items, pricing, amount, reservationId,
                        addressFuture, customerFuture, cardFuture);
                placed = true;
                reservationService.placed(reservationId);
                return saved;
            } finally {
                if (!placed) {
                    reservationService.abandon(reservationId, items);
                }
            }
        } catch (TimeoutException e) {
            throw new IllegalStateException("Unable to create order due to timeout from one of the services.", e);
        } catch (InterruptedException | IOException | ExecutionException e) {
            throw new IllegalStateException("Unable to create order due to unspecified IO error.", e);
        }
    }

    private CustomerOrder payShipAndSave(String customerId, List<Item> items, Pricing pricing, float amount,
                                         String reservationId,
                                         Future<Resource<Address>> addressFuture,
                                         Future<Resource<Customer>> customerFuture,
                                         Future<Resource<Card>> cardFuture)
            throws InterruptedException, ExecutionException, TimeoutException {
            if (amount > 0F) {
                // Call payment service to make sure they've paid
                PaymentRequest paymentRequest = new PaymentRequest(
                        addressFuture.get(timeout, TimeUnit.SECONDS).getContent(),
                        cardFuture.get(timeout, TimeUnit.SECONDS).getContent(),
                        customerFuture.get(timeout, TimeUnit.SECONDS).getContent(),
                        amount);
                LOG.info("Sending payment request: " + paymentRequest);
                Future<PaymentResponse> paymentFuture = asyncGetService.postResource(
                        config.getPaymentUri(),
                        paymentRequest,
                        new ParameterizedTypeReference<PaymentResponse>() {
                        });
                PaymentResponse paymentResponse = paymentFuture.get(timeout, TimeUnit.SECONDS);
                LOG.info("Received payment response: " + paymentResponse);
                if (paymentResponse == null) {
                    throw new PaymentDeclinedException("Unable to parse authorisation packet");
                }
                if (!paymentResponse.isAuthorised()) {
                    throw new PaymentDeclinedException(paymentResponse.getMessage());
                }
            } else {
                // Payment rejects amounts <= 0; nothing to charge (e.g. Premium + a coupon covering everything).
                LOG.info("Order total is 0 for customer " + customerId + "; no payment taken");
            }

            // No shipment yet: it is handed to shipping at dispatch (OrderStatusService.ship), after the
            // cancellation window, so a cancelled order is never sent to shipping.
            CustomerOrder order = new CustomerOrder(
                    null,
                    customerId,
                    customerFuture.get(timeout, TimeUnit.SECONDS).getContent(),
                    addressFuture.get(timeout, TimeUnit.SECONDS).getContent(),
                    cardFuture.get(timeout, TimeUnit.SECONDS).getContent(),
                    items,
                    null,
                    Calendar.getInstance().getTime(),
                    amount);
            order.setSubtotal(pricing.getSubtotal());
            order.setShipping(pricing.getShipping());
            order.setDiscount(pricing.getDiscount());
            order.setCouponCode(pricing.getCouponCode());
            order.setPremium(pricing.isPremium());
            order.setMemberDiscount(pricing.getMemberDiscount());
            order.setShippingDiscount(pricing.getShippingDiscount());
            order.setStatus(OrderStatus.PLACED);
            order.setReservationId(reservationId);
            LOG.debug("Received data: " + order.toString());

            CustomerOrder savedOrder = customerOrderRepository.save(order);
            LOG.debug("Saved order: " + savedOrder);

            return savedOrder;
    }

    /**
     * The shopper cancels their own order while it is still PLACED; its stock goes back to the catalogue.
     * 404 if the order doesn't exist or isn't theirs; 409 if it already shipped or was already cancelled.
     */
    @RequestMapping(path = "/orders/{id}/cancel", consumes = MediaType.APPLICATION_JSON_VALUE, method = RequestMethod.POST)
    public
    @ResponseBody
    CustomerOrder cancelOrder(@PathVariable("id") String id, @RequestBody CancelOrderRequest request) {
        return orderStatusService.cancel(id, request == null ? null : request.customerId);
    }

    /** Internal (staff/tests): marks a PLACED order as shipped, after which it can no longer be cancelled. */
    @RequestMapping(path = "/orders/{id}/ship", method = RequestMethod.POST)
    public
    @ResponseBody
    CustomerOrder shipOrder(@PathVariable("id") String id) {
        return orderStatusService.ship(id);
    }

    private String parseId(String href) {
        Pattern idPattern = Pattern.compile("[\\w-]+$");
        Matcher matcher = idPattern.matcher(href);
        if (!matcher.find()) {
            throw new IllegalStateException("Could not parse user ID from: " + href);
        }
        return matcher.group(0);
    }

//    TODO: Add link to shipping
//    @RequestMapping(method = RequestMethod.GET, value = "/orders")
//    public @ResponseBody
//    ResponseEntity<?> getOrders() {
//        List<CustomerOrder> customerOrders = customerOrderRepository.findAll();
//
//        Resources<CustomerOrder> resources = new Resources<>(customerOrders);
//
//        resources.forEach(r -> r);
//
//        resources.add(linkTo(methodOn(ShippingController.class, CustomerOrder.getShipment::ge)).withSelfRel());
//
//        // add other links as needed
//
//        return ResponseEntity.ok(resources);
//    }

    /**
     * Previews a coupon against the items in a cart, for the given customer (optional: Premium members get
     * their 10% first and the coupon applies to the rest). Same arithmetic as {@link #newOrder}.
     * An invalid coupon returns 406 with the reason in "message".
     */
    @RequestMapping(path = "/coupons/quote", consumes = MediaType.APPLICATION_JSON_VALUE, method = RequestMethod.POST)
    public
    @ResponseBody
    CouponQuoteResponse quoteCoupon(@RequestBody CouponQuoteRequest request) {
        if (request.items == null) {
            throw new InvalidOrderException("Coupon quote requires items.");
        }
        if (request.code == null || request.code.trim().isEmpty()) {
            throw new InvalidCouponException("Please enter a coupon code.");
        }
        try {
            List<Item> items = asyncGetService.getDataList(request.items, new
                    ParameterizedTypeReference<List<Item>>() {
            }).get(timeout, TimeUnit.SECONDS);
            Pricing pricing = pricingService.price(request.customerId, items, request.code);

            CouponQuoteResponse response = new CouponQuoteResponse();
            response.code = pricing.getCouponCode();
            response.type = pricing.getCouponType();
            response.value = pricing.getCouponValue();
            response.subtotal = pricing.getSubtotal();
            response.discount = pricing.getDiscount();
            response.shipping = pricing.getShipping();
            response.total = pricing.getTotal();
            response.premium = pricing.isPremium();
            response.memberDiscount = pricing.getMemberDiscount();
            response.shippingDiscount = pricing.getShippingDiscount();
            response.savings = pricing.getSavings();
            return response;
        } catch (TimeoutException e) {
            throw new IllegalStateException("Unable to quote coupon due to timeout from the carts service.", e);
        } catch (InterruptedException | IOException | ExecutionException e) {
            throw new IllegalStateException("Unable to quote coupon due to unspecified IO error.", e);
        }
    }

    @ResponseStatus(value = HttpStatus.NOT_ACCEPTABLE)
    public class PaymentDeclinedException extends IllegalStateException {
        public PaymentDeclinedException(String s) {
            super(s);
        }
    }

    @ResponseStatus(value = HttpStatus.NOT_ACCEPTABLE)
    public class InvalidOrderException extends IllegalStateException {
        public InvalidOrderException(String s) {
            super(s);
        }
    }
}
