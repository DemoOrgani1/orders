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
import works.weave.socks.orders.resources.LineItem;
import works.weave.socks.orders.resources.NewOrderResource;
import works.weave.socks.orders.resources.NewReturnRequest;
import works.weave.socks.orders.resources.ReceiveReturnRequest;
import works.weave.socks.orders.resources.ReturnsSummary;
import works.weave.socks.orders.services.ReturnService;
import works.weave.socks.orders.services.InternalAuth;
import works.weave.socks.orders.values.ReturnStatus;
import works.weave.socks.orders.services.AsyncGetService;
import works.weave.socks.orders.services.CatalogueService;
import works.weave.socks.orders.services.CheckoutOrders;
import works.weave.socks.orders.services.InvalidBasketException;
import works.weave.socks.orders.services.InvalidCouponException;
import works.weave.socks.orders.services.LoyaltyService;
import works.weave.socks.orders.services.OrderLoyalty;
import org.bson.types.ObjectId;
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
    private CatalogueService catalogueService;

    @Autowired
    private CustomerOrderRepository customerOrderRepository;

    @Autowired
    private CheckoutOrders checkoutOrders;

    @Autowired
    private ReturnService returnService;

    @Autowired
    private InternalAuth internalAuth;

    @Autowired(required = false)
    private LoyaltyService loyaltyService;

    @Autowired(required = false)
    private OrderLoyalty orderLoyalty;

    @Value(value = "${http.timeout:5}")
    private long timeout;

    @ResponseStatus(HttpStatus.CREATED)
    @RequestMapping(path = "/orders", consumes = MediaType.APPLICATION_JSON_VALUE, method = RequestMethod.POST)
    public
    @ResponseBody
    CustomerOrder newOrder(@RequestBody NewOrderResource item) {
        try {

            boolean direct = item.lineItems != null;
            if (direct && item.items != null) {
                throw new BadRequestException("Give either a basket (items) or the socks to order (lineItems), not both.");
            }
            if (item.address == null || item.customer == null || item.card == null || (item.items == null && !direct)) {
                throw new InvalidOrderException("Invalid order request. Order requires customer, address, card and items.");
            }
            if (direct) {
                validateLineItems(item.lineItems);
            }
            // The currency the order is priced, charged and recorded in; an unsupported one is refused (400).
            String currency = pricingService.currencies().normalise(item.currency);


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
            // A basket is read from carts; socks bought directly ("Buy now") are priced from the catalogue.
            Future<List<Item>> itemsFuture = direct ? null : asyncGetService.getDataList(item.items, new
                    ParameterizedTypeReference<List<Item>>() {
            });
            LOG.debug("End of calls.");

            // Price the order (Premium 10% + free shipping, then any coupon). An invalid coupon throws
            // InvalidCouponException (406) before payment is attempted.
            String customerId = parseId(customerFuture.get(timeout, TimeUnit.SECONDS).getId().getHref());
            List<Item> items = direct
                    ? catalogueService.priceLines(item.lineItems)
                    : itemsFuture.get(timeout, TimeUnit.SECONDS);
            if (items == null || items.isEmpty()) {
                // Otherwise a member's empty basket prices at 0 and would ship without payment.
                throw new InvalidBasketException("Your basket is empty.");
            }
            long pointsRequested = item.points == null ? 0L : item.points;
            if (pointsRequested < 0) {
                throw new BadRequestException("Points to spend must not be negative.");
            }
            // Known before saving, so the loyalty ledger can name the order its points belong to.
            String orderId = new ObjectId().toHexString();

            // From here on the order exists, as PENDING, so the shopper can see it being placed. If anything below
            // fails it is cancelled with the reason (nothing charged) and the original error is passed on as before.
            CustomerOrder pending = new CustomerOrder(orderId, customerId, null, null, null,
                    pricingService.convertItems(items, currency), null, Calendar.getInstance().getTime(), 0F);
            pending.setCurrency(currency);
            checkoutOrders.pending(pending);
            boolean confirmed = false;
            try {
                // Without the ledger, points can't be taken, so they must not be priced either.
                Pricing pricing = pricingService.price(customerId, items, item.coupon, currency,
                        loyaltyService == null ? 0L : pointsRequested);
                float amount = pricing.getTotal();
                long pointsRedeemed = loyaltyService == null ? 0L : pricing.getPointsRedeemed();

                // Take the stock before charging, all or nothing: an out-of-stock sock refuses the order (406,
                // naming it) without charging. Everything after this point puts the stock back if it fails. The
                // reservation has an id, so a reservation that times out is released later by the StockReconciler.
                String reservationId = reservationService.reserve(items);
                boolean placed = false;
                try {
                    // Spend the points before charging, only if the balance still covers them (406 otherwise). If
                    // anything after this fails, they are given back below (and by the LoyaltyReconciler if this
                    // instance stops first).
                    if (pointsRedeemed > 0) {
                        loyaltyService.redeem(customerId, orderId, pointsRedeemed);
                    }
                    CustomerOrder saved = payAndConfirm(orderId, customerId, items, pricing, amount, reservationId,
                            addressFuture, customerFuture, cardFuture);
                    placed = true;
                    confirmed = true;
                    reservationService.placed(reservationId);
                    settlePoints(saved, pointsRedeemed);
                    return saved;
                } finally {
                    if (!placed) {
                        reservationService.abandon(reservationId, items);
                        if (pointsRedeemed > 0) {
                            givePointsBack(customerId, orderId);
                        }
                    }
                }
            } catch (Exception e) {
                if (!confirmed) {
                    checkoutOrders.fail(orderId, CheckoutOrders.reasonFor(e));
                }
                throw e;
            }
        } catch (TimeoutException e) {
            throw new IllegalStateException("Unable to create order due to timeout from one of the services.", e);
        } catch (InterruptedException | IOException | ExecutionException e) {
            throw new IllegalStateException("Unable to create order due to unspecified IO error.", e);
        }
    }

    /** Socks ordered directly: at least one line, each a catalogue id with a whole quantity of at least 1 (400). */
    private static void validateLineItems(List<LineItem> lines) {
        if (lines.isEmpty()) {
            throw new BadRequestException("Choose at least one sock to order.");
        }
        for (LineItem line : lines) {
            if (line == null || !CatalogueService.isSockId(line.itemId)) {
                throw new BadRequestException("Each sock to order needs a valid id.");
            }
            if (line.quantity == null || line.quantity < 1) {
                throw new BadRequestException("Quantity must be a whole number of at least 1.");
            }
        }
    }

    /** The order is saved: the points spent on it stay spent, and the points it earned are awarded (once). */
    private void settlePoints(CustomerOrder saved, long pointsRedeemed) {
        if (loyaltyService == null || orderLoyalty == null) {
            return;
        }
        if (pointsRedeemed > 0) {
            try {
                loyaltyService.settleRedeemed(saved.getId());
            } catch (RuntimeException e) {
                LOG.warn("Could not mark the points spent on order " + saved.getId() + " as settled; the loyalty "
                        + "reconciler will", e);
            }
        }
        orderLoyalty.awardQuietly(saved);
    }

    /** Checkout failed after the points were spent: give them back (at most once). */
    private void givePointsBack(String customerId, String orderId) {
        try {
            loyaltyService.returnRedeemed(customerId, orderId);
        } catch (RuntimeException e) {
            LOG.error("Checkout of order " + orderId + " failed and the loyalty points spent on it could not be "
                    + "given back yet; the loyalty reconciler will retry", e);
        }
    }

    private CustomerOrder payAndConfirm(String orderId, String customerId, List<Item> items, Pricing pricing,
                                         float amount,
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
                        amount, pricing.getCurrency(), pricing.getExchangeRate());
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
                    orderId,
                    customerId,
                    customerFuture.get(timeout, TimeUnit.SECONDS).getContent(),
                    addressFuture.get(timeout, TimeUnit.SECONDS).getContent(),
                    cardFuture.get(timeout, TimeUnit.SECONDS).getContent(),
                    // item prices as charged, in the order's currency
                    pricingService.convertItems(items, pricing.getCurrency()),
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
            order.setReservationId(reservationId);
            order.setCurrency(pricing.getCurrency());
            order.setExchangeRate(pricing.getExchangeRate());
            if (loyaltyService != null) {
                order.setPointsRedeemed(pricing.getPointsRedeemed());
                order.setPointsDiscount(pricing.getPointsDiscount());
            }
            order.setPointsEarned(pricing.getPointsEarned());
            order.setPointsAwarded(false);
            LOG.debug("Received data: " + order.toString());

            // PENDING -> CONFIRMED (status and confirmedAt set by CheckoutOrders), keeping the date it was placed.
            CustomerOrder savedOrder = checkoutOrders.confirm(order);
            LOG.debug("Confirmed order: " + savedOrder);

            return savedOrder;
    }

    /**
     * The shopper cancels their own order while it is still CONFIRMED; its stock goes back to the catalogue.
     * 404 if the order doesn't exist or isn't theirs; 409 if it already shipped or was already cancelled.
     */
    @RequestMapping(path = "/orders/{id}/cancel", consumes = MediaType.APPLICATION_JSON_VALUE, method = RequestMethod.POST)
    public
    @ResponseBody
    CustomerOrder cancelOrder(@PathVariable("id") String id, @RequestBody CancelOrderRequest request) {
        return orderStatusService.cancel(id, request == null ? null : request.customerId);
    }

    /** Internal (staff/tests): marks a CONFIRMED order as shipped, after which it can no longer be cancelled. */
    @RequestMapping(path = "/orders/{id}/ship", method = RequestMethod.POST)
    public
    @ResponseBody
    CustomerOrder shipOrder(@PathVariable("id") String id,
                            @RequestHeader(value = InternalAuth.HEADER, required = false) String token) {
        internalAuth.require(token);
        return orderStatusService.ship(id);
    }

    /**
     * Internal (staff/tests): marks a SHIPPED order as delivered. 404 unknown order; 409 not shipped yet, already
     * delivered or cancelled. Shipped orders are also delivered automatically (DeliveryScheduler).
     */
    @RequestMapping(path = "/orders/{id}/deliver", method = RequestMethod.POST)
    public
    @ResponseBody
    CustomerOrder deliverOrder(@PathVariable("id") String id,
                               @RequestHeader(value = InternalAuth.HEADER, required = false) String token) {
        internalAuth.require(token);
        return orderStatusService.deliver(id);
    }

    /**
     * The shopper returns some socks from their delivered order, for a refund or a replacement (within the return
     * window). 201 the return; 400 malformed; 404 not found or not theirs; 409 not delivered, window closed, more
     * than is left to return, or not enough stock for a replacement.
     */
    @ResponseStatus(HttpStatus.CREATED)
    @RequestMapping(path = "/orders/{id}/returns", consumes = MediaType.APPLICATION_JSON_VALUE, method = RequestMethod.POST)
    public
    @ResponseBody
    OrderReturn requestReturn(@PathVariable("id") String id, @RequestBody NewReturnRequest request) {
        if (request == null) {
            throw new BadRequestException("Choose at least one sock to return.");
        }
        return returnService.request(id, request.customerId, request.type, request.reason, request.lines);
    }

    /**
     * The shopper cancels their own return while it is still requested: replacement socks go back into stock and the
     * items can be returned again. 404 no such return on this order or not theirs; 409 already received or ended.
     */
    @RequestMapping(path = "/orders/{id}/returns/{returnId}/cancel", consumes = MediaType.APPLICATION_JSON_VALUE,
            method = RequestMethod.POST)
    public
    @ResponseBody
    OrderReturn cancelReturn(@PathVariable("id") String id, @PathVariable("returnId") String returnId,
                             @RequestBody CancelOrderRequest request) {
        return returnService.cancel(id, returnId, request == null ? null : request.customerId);
    }

    /** The order's returns, newest first, and what can still be returned until when. 404 not found or not theirs. */
    @RequestMapping(path = "/orders/{id}/returns", method = RequestMethod.GET)
    public
    @ResponseBody
    ReturnsSummary orderReturns(@PathVariable("id") String id,
                                @RequestParam(value = "customerId", required = false) String customerId) {
        return returnService.summary(id, customerId);
    }

    /**
     * Internal (staff/tests): the parcel for a return arrived. Non-damaged socks go back into stock, then the refund
     * is paid or the replacement is sent. Body optional: {"damaged": [itemId]}. 404 unknown return; 400 a damaged
     * sock not on the return; 409 already received. Deliberately not proxied by the front-end.
     */
    @RequestMapping(path = "/returns/{id}/receive", method = RequestMethod.POST)
    public
    @ResponseBody
    OrderReturn receiveReturn(@PathVariable("id") String id,
                              @RequestBody(required = false) ReceiveReturnRequest request,
                              @RequestHeader(value = InternalAuth.HEADER, required = false) String token) {
        internalAuth.require(token);
        return returnService.receive(id, request == null ? null : request.damaged);
    }

    /**
     * Internal (staff page): returns in a status, oldest first, at most 200; REQUESTED (waiting to arrive) by default.
     * 400 unknown status; 401 without the internal token (when one is configured).
     */
    @RequestMapping(path = "/returns", method = RequestMethod.GET)
    public
    @ResponseBody
    List<OrderReturn> returnsByStatus(@RequestParam(value = "status", required = false) String status,
                                      @RequestHeader(value = InternalAuth.HEADER, required = false) String token) {
        internalAuth.require(token);
        return returnService.withStatus(status == null ? ReturnStatus.REQUESTED : status);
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
            Pricing pricing = pricingService.price(request.customerId, items, request.code, request.currency);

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
            response.currency = pricing.getCurrency();
            response.exchangeRate = pricing.getExchangeRate();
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
