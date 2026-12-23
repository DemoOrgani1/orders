[![Build Status](https://travis-ci.org/microservices-demo/orders.svg?branch=master)](https://travis-ci.org/microservices-demo/orders) [![Coverage Status](https://coveralls.io/repos/github/microservices-demo/orders/badge.svg?branch=master)](https://coveralls.io/github/microservices-demo/orders?branch=master)
[![](https://images.microbadger.com/badges/image/weaveworksdemos/orders.svg)](http://microbadger.com/images/weaveworksdemos/orders "Get your own image badge on microbadger.com")

# DEPRECATED: orders
A microservices-demo service that provides ordering capabilities.

This build is built, tested and released by travis.

# API Spec

Checkout the API Spec [here](http://microservices-demo.github.io/api/index?url=https://raw.githubusercontent.com/microservices-demo/orders/master/api-spec/orders.json)

# Build

## Jar
`mvn -DskipTests package`

## Docker
`GROUP=weaveworksdemos COMMIT=test ./scripts/build.sh`

# Test
`./test/test.sh < python testing file >`. For example: `./test/test.sh unit.py`

# Run
`mvn spring-boot:run`

# Use
`curl http://localhost:8082`

## Coupons

Coupons give a `FIXED` amount or a `PERCENTAGE` off the item subtotal (never shipping), one per order.
A coupon can have an optional `expiresAt` date (null = never expires), an optional `minimumOrderValue`
(compared with the item subtotal, after the Premium discount for members) and an `active` flag. Codes are stored upper-case and matched
case-insensitively at checkout. Two demo coupons are seeded when the collection is empty:
`SAVE10` (10% off) and `FIVEOFF` ($5 off orders of $25 or more).

The admin endpoints are internal (no authentication, not proxied by the front-end):

```
# create
curl -XPOST -H 'Content-type: application/json' http://localhost:8082/coupons \
  -d '{"code": "WINTER20", "type": "PERCENTAGE", "value": 20, "minimumOrderValue": 30, "expiresAt": "2027-01-31T23:59:59.000+0000"}'
# list / look up / disable
curl http://localhost:8082/coupons
curl http://localhost:8082/coupons/search/code?code=WINTER20
curl -XPATCH -H 'Content-type: application/json' http://localhost:8082/coupons/<id> -d '{"active": false}'
```

Preview a coupon against a cart (used by the front-end; 406 with `message` when the coupon cannot be used):

```
curl -XPOST -H 'Content-type: application/json' http://localhost:8082/coupons/quote \
  -d '{"code": "save10", "items": "http://carts/carts/<customerId>/items"}'
```

To use a coupon on an order, add `"coupon": "SAVE10"` to the `POST /orders` body. Orders then record
`subtotal`, `shipping`, `discount`, `couponCode` and the charged `total`.

## Premium membership

Premium members get 10% off the item subtotal and free shipping. Membership is free, stored here keyed by
customer id, and lasts until cancelled. Pricing order: member 10% first, then any coupon on the reduced
subtotal (its minimum is checked against that), shipping 0 for members. If the total comes to 0 no payment is
taken. Orders also record `premium`, `memberDiscount` and `shippingDiscount`.

Internal endpoints (the front-end only calls them for the logged-in customer):

```
curl http://localhost:8082/memberships/<customerId>             # status, premiumSavings, totalSavings, memberOrders
curl -XPUT http://localhost:8082/memberships/<customerId>       # join (idempotent)
curl -XDELETE http://localhost:8082/memberships/<customerId>    # cancel (idempotent)

# basket price preview (same arithmetic as checkout); coupon optional, 406 if it can't be used
curl -XPOST -H 'Content-type: application/json' http://localhost:8082/pricing/quote \
  -d '{"customerId": "<customerId>", "items": "http://carts/carts/<customerId>/items", "coupon": "SAVE10"}'
```

`POST /coupons/quote` also accepts an optional `customerId` so member previews use the reduced subtotal.

Baskets are validated before pricing: an item with a quantity below 1 or a negative price is refused with
406 (`InvalidBasketException`) by `/pricing/quote`, `/coupons/quote` and `POST /orders`, and `POST /orders`
also refuses an empty basket. This matters because a total of 0 skips payment.

## Stock and order status

Stock lives in the catalogue (`sock.count`). Placing an order prices the basket, then **reserves the stock for
every line all-or-nothing** (`POST catalogue/stock/reserve`) before taking payment. An out-of-stock sock refuses
the order with 406 naming it (e.g. "Holy is out of stock.") and nothing is charged; if payment is declined or a
later step fails the stock is released again. If the catalogue can't be reached the order is refused with 503.

#### Order status

```
PENDING ──► CONFIRMED ──► SHIPPED ──► DELIVERED
   │            │
   ▼            ▼
CANCELLED    CANCELLED
```

| Status | Meaning | Set by | Timestamp |
|---|---|---|---|
| `PENDING` | Checkout is reserving stock and taking payment | checkout, before stock or payment | `date` |
| `CONFIRMED` | Paid and saved; the shopper can still cancel | checkout, once paid | `confirmedAt` |
| `SHIPPED` | Handed to shipping | dispatch | `shippedAt` |
| `DELIVERED` | Arrived (staff, or estimated N days after shipping) | `POST /orders/<id>/deliver`, DeliveryScheduler | `deliveredAt` |
| `CANCELLED` | By the shopper while Confirmed, or because checkout failed | cancel, checkout, PendingOrderSweeper | `cancelledAt`, `cancelReason` |

Each change is a single atomic update that only matches the status it moves from, so nothing (stock, refunds,
points, shipments) happens twice.

**Checkout** saves the order `PENDING` as soon as the customer and basket are known, then prices it, reserves
stock, spends points and takes payment, and finally makes it `CONFIRMED` in one update. If any step fails, the
order becomes `CANCELLED` with a `cancelReason` the shopper sees ("Payment declined", "Holy is out of stock.", the
coupon's message, "Not enough loyalty points", "A service was unavailable") and `refundStatus: NOT_REQUIRED`
(nothing was charged). The HTTP answer to checkout is unchanged (406, 503, …). A `PENDING` order carries no
`reservationId` or points, so until it is confirmed the stock and loyalty reconcilers treat it like a checkout
that never saved an order. A checkout that crashes leaves its order `PENDING`; the **pending order sweeper** cancels
those as "Checkout interrupted" after `STOCK_PENDING_TIMEOUT_SECONDS` (default 300).

**Migration.** At every start, orders stored as `PLACED` (the previous lifecycle) become `CONFIRMED` with
`confirmedAt` = their order date, and orders without a status (saved before statuses, shipped at checkout) become
`SHIPPED`. It only matches the old values, so running it again, or on several instances, changes nothing. Restart
orders once after a rolling deploy so any `PLACED` order written by an old instance is migrated.

```
# shopper cancels their own CONFIRMED order; stock goes back (404 if not theirs, 409 if pending/shipped/cancelled)
curl -XPOST -H 'Content-type: application/json' http://localhost:8082/orders/<orderId>/cancel -d '{"customerId": "<customerId>"}'
# internal: dispatch a CONFIRMED order now (it can then no longer be cancelled)
curl -XPOST http://localhost:8082/orders/<orderId>/ship
# internal: mark a SHIPPED order delivered (409 if not shipped, already delivered or cancelled)
curl -XPOST http://localhost:8082/orders/<orderId>/deliver
```

**Rollback.** The previous release only knows `PLACED`, `SHIPPED` and `CANCELLED`. Before deploying it, run
`db.customerOrder.updateMany({status: {$in: ["CONFIRMED", "PENDING"]}}, {$set: {status: "PLACED"}})` and
`db.customerOrder.updateMany({status: "DELIVERED"}, {$set: {status: "SHIPPED"}})`. Failed-checkout orders can stay
`CANCELLED` (refund `NOT_REQUIRED`).

#### Stock is never lost

Each order's reservation has an id (`reservationId` on the order), so the catalogue takes its stock at most once
and a release gives back exactly what it took, at most once. Before the catalogue is asked, a `pendingReservation`
record is written; it is removed once the order is saved (or the reservation is refused or released). The
**stock reconciler** runs every `STOCK_RECONCILE_INTERVAL_MS` (default 60000) and:

- releases pending reservations older than `STOCK_PENDING_TIMEOUT_SECONDS` (default 300) that no saved order owns
  (checkout crashed, or the catalogue timed out and nobody knows whether stock was taken; releasing by id is safe
  either way);
- retries the release for cancelled orders whose stock wasn't restored (`stockRestored: false`), claiming each
  one first so only one orders instance retries it.

Cancelling releases by `reservationId`; orders placed before reservation ids release by their items.

### Dispatch

Checkout does **not** contact shipping. An order is handed to shipping when it is dispatched, which happens
automatically once it has been Confirmed for the cancellation window (`DISPATCH_WINDOW_SECONDS`, default 1800 =
30 minutes; checked every `DISPATCH_INTERVAL_MS`, default 60000), or earlier through `POST /orders/<id>/ship`.
Dispatch claims the order atomically (Confirmed → Shipped, recording `shippedAt`, so it can no longer be cancelled
and only one instance ships it), then sends the shipment.

- If shipping **definitely** refused (connection refused, or it answered with an error status) the order goes back
  to Confirmed and is retried with exponential backoff (`dispatchAttempts`, `nextDispatchAt`: 1, 2, 4 … minutes,
  at most 30), so one failing order can't hold up the others.
- If it is **unknown** whether shipping took it (a timeout), or shipping took it but recording that failed, the
  order stays Shipped with `shipmentConfirmed: false` and an `UNCONFIRMED SHIPMENT` log line. It is never sent
  twice and can't be cancelled; staff check it by hand (shipping keeps no record to reconcile against).
  Confirmed dispatches have `shipmentConfirmed: true`.

The generic Spring Data REST writes on orders (`POST /orders` without the checkout body, `PUT`, `PATCH`,
`DELETE /orders/{id}`) are not exported; orders are only read over REST and changed by checkout, cancel and
dispatch.
A cancelled order is therefore never sent to shipping. Orders placed before this change already had their
shipment sent at checkout and are not sent again.

Cancelled orders record `cancelledAt`, `cancelReason` and `stockRestored`. Neither cancelled nor pending orders
count towards Premium savings.

### Delivery

Shipping keeps no delivery record, so delivery is marked two ways: staff call `POST /orders/<id>/deliver`, and the
**delivery scheduler** marks a Shipped order Delivered `DELIVERY_AFTER_DAYS` after `shippedAt` (default 3; orders
shipped before `shippedAt` existed are timed from their order date), checking every `DELIVERY_INTERVAL_MS` (default
60000). Orders with `shipmentConfirmed: false` are left for staff. `DELIVERY_AFTER_DAYS=0` turns the scheduler off.

#### Currencies

Orders are priced, charged and recorded in USD, EUR, GBP or INR (`currency` on checkout, `/pricing/quote` and
`/coupons/quote`; default USD; anything else is 400). Prices are stored in USD and converted with fixed rates
(`CURRENCY_RATE_EUR`, `CURRENCY_RATE_GBP`, `CURRENCY_RATE_INR`, units per USD, defaults 0.92 / 0.79 / 83.00, at
most 6 decimals) by one rule: each **unit price** is `round(usd × rate, 2)` half up, and everything else is
worked out from those: subtotal, Premium 10%, coupons (fixed amounts and minimums converted the same way), shipping
(`round(4.99 × rate, 2)`), total. The order records `currency`, `exchangeRate` and its items at the converted
prices; payment gets `{amount, currency, exchangeRate}`, refunds are in the order's currency. Older orders have no
currency and are USD.

```
curl http://localhost:8082/currencies     # {"default":"USD","currencies":[{"code":"EUR","symbol":"€","rate":"0.92"},...]}
curl http://localhost:8082/currency-preferences/<customerId>                     # {"currency":"USD"}
curl -XPUT -H 'Content-type: application/json' http://localhost:8082/currency-preferences/<customerId> -d '{"currency":"EUR"}'
curl 'http://localhost:8082/memberships/<customerId>?currency=EUR'                # savings in EUR
```

Premium savings are reported in the requested currency: each order's savings are taken back to USD with that
order's own rate, then converted once.

#### Refunds

Cancelling an order refunds its items through payment (`POST payment/paymentRefund`); shipping is kept.
`refundAmount` = amount charged − shipping charged (Premium orders had free shipping, so they get everything
back). The refund id is the order id, and payment pays an id at most once, so retries are safe.

- `refundStatus`: `REFUNDED` (with `refundedAt`) once payment confirms; `PENDING` while it hasn't yet;
  `NOT_REQUIRED` when the items cost nothing. Null on orders cancelled before refunds existed.
- If payment is down or slow the cancellation still succeeds (stock restored); the refund stays `PENDING` and is
  retried every `REFUND_RETRY_INTERVAL_MS` (default 60000) with backoff per order (`refundAttempts`,
  `nextRefundAt`: 1, 2, 4 … minutes, at most 30). Each attempt claims the order atomically, so only one orders
  instance pays it.

These coupon, pricing, membership, stock and status endpoints are documented here rather than in `api-spec/orders.json`:
that spec drives the Dredd contract test, which resets the database for every request and has no coupon or
membership fixtures.

# Push
`GROUP=weaveworksdemos COMMIT=test ./scripts/push.sh`
