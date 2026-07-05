# AGENTS.md - order-service (Spring Boot)

Root AGENTS.md owns the shared invariants, build method, and hard rules. This file adds
only what is specific to order-service; it does not restate them.

## What this is
Order Service owns checkout, order read, and order cancel workflows. It validates the JWT (gate 2)
and checks the `orders:*` scope (gate 3) for browser-facing order APIs, then authorizes ownership
as intrinsic data (an in-service owner-identity check), and calls Payment Service through a port.

## Build & test (this module)
```sh
mvn -f order-service/pom.xml clean test
```

If `commerce-security-common` is not already installed locally, build it first from the
root reactor or install that module before running this module standalone.

## Boundary rules
- Controllers stay thin: translate HTTP requests into commands and responses only.
- `OrderApplicationService` owns gate 3 scope checks. Ownership for orders is an **owner-identity
  check** (`order.owner_sub == token subject`) applied after the scope gate: order ownership is
  intrinsic data (see root AGENTS.md locked decision). A non-owner read/cancel is reported as 404
  so ids cannot be enumerated.
- Order history is identity-scoped: `findPageByOwnerSub(token subject, ...)`, keyset-paged. The
  subject is from the validated token, so this is a scoped self-read, not an owner-id shortcut.
- Checkout resolves the current user's cart server-side (never a client cart id). The by-subject
  lookup is itself the cart authorization - the caller can only reach their own cart. After the
  order is persisted and linked, order-service clears that same cart id through cart-service's
  internal endpoint so a successful checkout consumes the cart.
- Idempotency is claimed before `PaymentClient` is called. Same key and same request returns
  the same order; same key and different request fails before payment.
- Payment is a port from this module's perspective. The real S2S token gate belongs to
  payment-service and the live order/payment harness.

## Security contract / SEC-* cases proven here
- `SEC-CHECKOUT-IDEMPOTENT-REPLAY`
- `SEC-CHECKOUT-IDEMPOTENCY-COLLISION`
- Order read/cancel is owner-only via the owner-identity check; owner cancel is covered by service
  tests, not a live `SEC-*` case yet. There is no support-read path (order access is owner-only;
  order ownership is intrinsic data).

## Gotchas
- Order persistence is Postgres-backed in this slice. Checkout idempotency uses a unique
  `(subject, idempotency_key)` claim row, then links the committed order in the
  `OrderCheckoutPersistence` transaction.
- `CartLookup` is a port; production wiring calls cart-service through client-credentials internal
  endpoints. The caller's cart is resolved by subject, and checkout consumes it by clearing the
  matching cart id after order persistence.
- Order access is authorized as data (owner-identity): the order's server-set `owner_sub` is
  checked against the authenticated subject in the application service's owner-identity check.
