# AGENTS.md - order-service (Spring Boot)

Root AGENTS.md owns the shared invariants, build method, and hard rules. This file adds
only what is specific to order-service; it does not restate them.

## What this is
Order Service owns checkout, order read, and order cancel workflows. It exercises the
four-gate ladder for browser-facing order APIs and calls Payment Service through a port.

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
- Checkout resolves the current user's cart server-side (never a client cart id) and DOES call the
  SpiceDB cart read gate (`ResourceAuthorizer.requireAllowed(cart#read)`) before payment - that is
  the only SpiceDB call in order-service, and it fails closed if SpiceDB is unavailable.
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
- `CartLookup` remains a local fixture/port in order-service; cart ownership is still
  enforced by the explicit SpiceDB cart read gate before payment.
- Order access is authorized as data (owner-identity), not through SpiceDB. Do not reintroduce
  `order#...` relationships: ownership is intrinsic and would duplicate `owner_sub` at scale.
