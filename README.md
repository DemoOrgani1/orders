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
(compared with the item subtotal) and an `active` flag. Codes are stored upper-case and matched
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

# Push
`GROUP=weaveworksdemos COMMIT=test ./scripts/push.sh`
