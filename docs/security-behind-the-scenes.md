# Security behind the scenes

The three-gate ladder is mostly automatic. This document separates what a developer writes from
what the platform does on every request.

## What a frontend developer writes

A call to the backend, through the `callApi` helper in `frontend/src/auth.ts`:

```ts
const response = await callApi("/api/cart/items", {
  method: "POST",
  body: { productId, quantity },
});
```

That is the whole contract. `callApi` sends the request with `credentials: "include"`, so the
session cookie goes along, and on unsafe methods it copies the `XSRF-TOKEN` cookie into the
`X-XSRF-TOKEN` header. The SPA never sees a token, never sets `Authorization`, and never talks to
the IdP. A `401` means the session is gone (the app goes to `/auth/login`) or needs a fresh login
for a sensitive action (the app goes to `/auth/step-up`).

## What a backend developer writes

A thin controller that receives the already-validated principal, and an application service that
runs the coarse capability gate and, for cart and order, the owner-identity check:

```java
// controller (CartController): receive the validated principal, map, delegate
@PostMapping("/api/cart/items")
CartResponse addItem(
    @RequestAttribute("commercePrincipal") CommercePrincipal principal,   // set by gate 2
    @Valid @RequestBody CartRequest.AddItem request) {
  AddItemCommand command = /* mapped from the request body */;
  return CartResponse.from(service.addItem(principal, command));
}

// application service (CartApplicationService): the scope gate, the owner check, then the work
scopeAuthorizer.requireScope(principal, CART_WRITE);   // gate 3
requireOwner(principal, cart);                         // owner-identity check, non-owner -> 404
repository.save(cart);
```

The developer writes gate 3 explicitly, because the right scope is a business decision, and adds
the owner-identity check for cart and order. Cart ownership is intrinsic, so the owner check is
`cart.owner_sub == principal.subject()`, reported as 404 for a non-owner. Catalog writes need only
gate 3, so `CatalogApplicationService` calls
`scopeAuthorizer.requireRole(principal, CATALOG_WRITE)` and no per-resource check - the
`catalog:write` role conferred by the merchant group is the whole gate. Either way the
developer does not write JWT validation, session handling, or CSRF.

## What the platform does automatically

| Step | Where | Automatic behavior |
| --- | --- | --- |
| Session to token | APISIX `bff-session` | Validate CSRF on unsafe methods, resolve the session cookie via Auth Service `/internal/resolve`, inject the access token, strip client identity and `Authorization` headers. |
| Gate 2 (JWT) | `CommercePrincipalFilter` | Validate signature, `iss`, `exp`, `aud=commerce-api`; expose only the mapped `CommercePrincipal` (subject, scopes/roles from the configured claim path) to controllers. |
| Trace id | `TraceIdFilter` | Tag each request, log line, and problem body with a bounded `X-Trace-Id`. A denied gate logs its `DecisionTrace` at WARN, with no token material. |
| Error shape | `GlobalExceptionHandler`, `ProblemDetailWriter` | Map every failure to an RFC 9457 `application/problem+json` body (`type`, `title`, `status`, `detail`, `errorCode`, `traceId`), scrubbing security internals before they reach the client. |

A developer reaches the application-service body only after gates 1 and 2 have passed. Gate 3 is
one line; the owner-identity check for cart and order is one more. Everything else is the
platform's job, and that is the point: the security model is hard to get wrong because most of it
is not the feature author's code.

## What the error shape does not leak

Failures return a uniform RFC 9457 problem document, and the security-relevant part is what it
withholds. A denied catalog write maps to a `403` whose `detail` is the safe reason; the
`DecisionTrace` that explains the denial is logged server-side at WARN and never appears in the
body, so no authorization internals reach the caller. A cart or order request from a
non-owner deliberately returns `404 Not Found`, not a distinguishable `403`, so ownership cannot
be probed by comparing status codes. A token rejected inside the auth filter, before the dispatcher runs, never reaches the
`GlobalExceptionHandler` advice, so the filter writes the same shape through `ProblemDetailWriter`:
a `401` with a fixed `invalid token` detail and the same `type`, `errorCode`, and `traceId`. The
contract a client sees is identical whether the failure is raised in a controller or short-circuited
in a filter, and in neither case does it carry token material or an authorization trace.

On the *allow* path the application service still builds a `DecisionTrace` (scope present, owner
matched), but that trace is **verification-time evidence, not a runtime emission**: the service unit
tests read it off the `*Result` to prove the gate ran with the right reason and bounded evidence,
while at runtime only *denials* surface (server-side at WARN). This is deliberate — an allowed
request should not add a per-request authorization log line — so a successful decision is observed
through the tests and the live SEC harness, not the production logs. Surfacing allow-path traces at
runtime (a short-TTL, `X-Trace-Id`-keyed sink) is documented hardening, not a reference default.
