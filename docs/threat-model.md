# Threat model

oidc-service-reference defends a commerce backend behind a Backend-for-Frontend front door and a
three-gate authorization ladder. This document lists the concrete threats the platform is built to
stop, the control or gate that stops each one, and the live `SEC-*` case that proves the control
holds. The gates are detailed in [authorization-model.md](authorization-model.md), the token rules
in [token-model.md](token-model.md), and the verification harness in
[security-verification.md](security-verification.md).

Each control denies by default. Each threat maps to a check that runs against the live stack, not
to a claim. The check id is the proof; the catalog and commands live in
[security-verification.md](security-verification.md).

## Threats and controls

| Threat | Control | Proof |
| --- | --- | --- |
| Token theft from the browser (XSS, malicious extension, web-storage scrape) | No access, refresh, or id token ever reaches the browser. The browser holds one opaque session cookie (`__Host-sid` over HTTPS); tokens live only in the server-side session store and are injected by the gateway after the browser is out of the picture (gate 1, token boundary). | `SEC-NO-BROWSER-TOKENS` |
| CSRF on a state-changing request | Signed double-submit `XSRF-TOKEN` cookie bound to the session. The SPA echoes it in `X-XSRF-TOKEN` on unsafe methods; the gateway validates it (gate 1) before it resolves the session. | `SEC-ACCESS-MATRIX` (the `-no-csrf`, `-bad-csrf`, and `forged-sid` cells) |
| IDOR / horizontal privilege escalation (acting on another user's cart or order) | Cart and order ownership is intrinsic: access is an owner-identity check (`resource.owner_sub == token subject`) and a non-owner read/modify/cancel returns 404, so ids cannot be probed. Resource ids are server-generated; the create path ignores any client-supplied id. Catalog writes are gated by the `catalog:write` capability (conferred by the merchant group) at gate 3. | `SEC-CART-OWNER-ISOLATION`, `SEC-NO-RESOURCE-HIJACK` |
| Enumeration via a list endpoint (cursor leaking ids the caller cannot see) | Order history is identity-scoped to the authenticated token subject (`WHERE owner_sub = :subject`), so the page and its cursor only ever contain the caller's own order ids. A non-owner reading or cancelling a specific cart or order gets 404, not a distinguishable 403. | `SEC-CART-OWNER-ISOLATION`, `list_orders_*` (order-service) |
| Over-broad or wrong token (a caller acting beyond its capability) | The coarse capability (scope/role) is conferred by IdP group membership and checked at gate 3: a token without `catalog:write` cannot write products, so a non-merchant is denied. For cart and order, a valid scope without owning the resource is denied at the owner-identity check (as 404). A token minted for the wrong audience is denied at gate 2. | `SEC-CATALOG-ANONYMOUS-READ-ONLY`, `SEC-NON-COMMERCE-AUD` |
| Spoofed identity headers or a browser-supplied bearer | The gateway strips client-supplied identity and `Authorization` headers and injects the real bearer. A browser-supplied bearer is overwritten, not trusted. | `SEC-SPOOFED-IDENTITY-HEADERS`, `SEC-BROWSER-AUTHORIZATION-OVERWRITTEN` |
| Cross-service abuse of the payment API | Payment Service has no browser route and validates `aud=payment-service`. It accepts only Order Service client-credentials tokens (`azp` is `order-service`, scope `payments:authorize`) and rejects any user `commerce-api` token. | `SEC-PAYMENT-NO-BROWSER-ROUTE`, `SEC-PAYMENT-WRONG-CLIENT`, `SEC-PAYMENT-REJECTS-USER-TOKEN` |
| Replay or double-charge at checkout | Checkout claims the idempotency key and body before calling payment. Same key with the same body returns the same order without re-authorizing payment; same key with a different body is rejected before payment is called. | `SEC-CHECKOUT-IDEMPOTENT-REPLAY`, `SEC-CHECKOUT-IDEMPOTENCY-COLLISION` |

## Notes on the controls

The browser is untrusted. It holds a session cookie and nothing else. Identity and
`Authorization` headers from the browser are stripped at the gateway, so a token cannot be smuggled
inward and a token cannot leak outward. `SEC-NO-BROWSER-TOKENS` asserts the boundary end to end
across login, cart, checkout, and logout; the only place an `id_token` may appear is the server's
logout redirect to the IdP, as `id_token_hint`.

Coarse capability and ownership answer different questions. A capability (scope/role, conferred by
IdP group membership) says the caller may perform a class of operation; the ownership check says
the caller may act on a specific object it owns. For catalog writes, the capability is the whole
check: a token carrying `catalog:write` (from the merchant group) may write, and a token without
it is denied at gate 3. For cart and order, the capability is not enough on its own - an
owner-identity comparison follows, and a non-owner targeting a specific cart or order id gets a
404, so ownership is never leaked as a distinguishable 403.

Resource ids are generated server-side. A cart is created on first add: the service generates the
id, sets `owner_sub` to the authenticated subject, and persists. Ownership is an intrinsic
attribute, so no ownership is dynamically provisioned; the create path ignores any client-supplied
id (`SEC-NO-RESOURCE-HIJACK`). Every later access to that cart runs the owner-identity check, and
a non-owner gets 404 (`SEC-CART-OWNER-ISOLATION`).

Checkout makes two service-to-service calls. Order Service gets its own client-credentials tokens
from Keycloak and calls Cart (`aud=cart-service`) and Payment (`aud=payment-service`) on the
internal network. The user's token never travels on those calls, and neither Payment nor the cart
`/internal/**` routes are reachable through the browser gateway, so a user cannot drive them
directly. Cart also reads prices from Catalog's anonymous read API, which needs no token.

## Out of scope

- **No real payment processor.** Payment Service authorizes against a stub; nothing settles money.
- **No multi-tenant model.** There is a single store and one merchant group in v1.
- **Deployment and infrastructure hardening.** Connection pooling, high availability, service
  mesh, secret management, supply-chain pinning, and the like are deployment concerns and live in
  [production-hardening.md](production-hardening.md), not in this model.
