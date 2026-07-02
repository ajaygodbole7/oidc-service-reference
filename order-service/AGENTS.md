# AGENTS.md - order-service (Spring Boot)

Root AGENTS.md owns the shared invariants, build method, and hard rules. This file adds
only what is specific to order-service; it does not restate them.

## What this is
Order Service owns checkout, order read, and order cancel workflows. It validates the JWT (gate 2)
and checks the `orders:*` scope (gate 3) for browser-facing order APIs, authorizes ownership as
intrinsic data (gate 4 = owner-identity check), and calls Payment Service through a port. Order
uses **no SpiceDB at all**: orders are absent from the SpiceDB schema.

## Build & test (this module)
```sh
mvn -f order-service/pom.xml clean test
```

If `commerce-security-common` is not already installed locally, build it first from the
root reactor or install that module before running this module standalone.

## Boundary rules
- Controllers stay thin: translate HTTP requests into commands and responses only.
- `OrderApplicationService` owns gate 3 scope checks. Gate 4 for orders is an **owner-identity
  check** (`order.owner_sub == token subject`), not a SpiceDB relationship: order ownership is
  intrinsic, so orders are absent from the SpiceDB schema (see root AGENTS.md locked decision). A
  non-owner read/cancel is reported as 404 so ids cannot be enumerated.
- Order history is identity-scoped: `findPageByOwnerSub(token subject, ...)`, keyset-paged. The
  subject is from the validated token, so this is a scoped self-read, not an owner-id shortcut.
- Checkout resolves the current user's cart server-side (never a client cart id). The by-subject
  lookup is itself the cart authorization - the caller can only reach their own cart - so there is
  no SpiceDB cart read gate. Cart ownership is intrinsic (checked in cart-service by owner-identity);
  order-service makes no SpiceDB call.
- Idempotency is claimed before `PaymentClient` is called. Same key and same request returns
  the same order; same key and different request fails before payment.
- Payment is a port from this module's perspective. The real S2S token gate belongs to
  payment-service and the live order/payment harness.

## Security contract / SEC-* cases proven here
- `SEC-CHECKOUT-IDEMPOTENT-REPLAY`
- `SEC-CHECKOUT-IDEMPOTENCY-COLLISION`
- `SEC-ORDER-OWNER-CANCEL` (owner may cancel; a non-owner cancel is 404)
- Order read/cancel is owner-only via the owner-identity check; there is no support-read path
  (support sharing was judged out of scope - orders are not in SpiceDB).

## Gotchas
- Order persistence is Postgres-backed in this slice. Checkout idempotency uses a unique
  `(subject, idempotency_key)` claim row, then links the committed order in the
  `OrderCheckoutPersistence` transaction.
- `CartLookup` remains a local fixture/port in order-service; the caller's cart is resolved by
  subject, which is the cart authorization (no SpiceDB call from order-service).
- Order access is authorized as data (owner-identity), not through SpiceDB. Do not reintroduce
  `order#...` (or `cart#...`) relationships: ownership is intrinsic and would duplicate `owner_sub`
  at scale.
