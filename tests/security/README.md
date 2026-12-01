# Security Harness

This directory owns the slice security checks. The files are intentionally local-first and
verifier-shaped: stable check IDs, bounded evidence, actionable unavailable states, and
fail-closed expected results.

The cases prove the **three-gate ladder** and the intrinsic owner-identity checks that sit next
to it — there is no separate resource-authorization engine. Each `/api/**` request clears:

1. **Gateway session** (APISIX resolves the session cookie, injects the bearer, strips unsafe
   headers, validates CSRF).
2. **Service JWT** (`aud=commerce-api`, signature, `iss`, `exp`).
3. **Coarse scope/role** — the operation's capability (`cart:write`, `catalog:write`,
   `orders:read`, …). Capabilities are conferred by IdP group membership and read from a
   configurable claim path.

Cart and order additionally check an intrinsic, server-set `owner_sub` data attribute inside the
application service (a non-owner targeting a specific id gets **404**, so ids cannot be
enumerated). Catalog writes need only the `catalog:write` capability at gate 3.

Run the live runners against the stack (they start or reuse it), or all of them at once with
`sh scripts/verify-live-all.sh`:

```sh
sh tests/security/verify-cart-security-live.sh
sh tests/security/verify-catalog-security-live.sh
sh tests/security/verify-order-payment-security-live.sh
```

`access-matrix.tsv` is the whole-surface view: every endpoint against every caller, with the
expected status taken from the policy. `verify-access-matrix-live.sh` runs it live
(`SEC-ACCESS-MATRIX`), and `scripts/verify-access-matrix-coverage.sh` (run by `verify-all.sh`)
fails if any controller mapping or APISIX route has no row. See
[docs/security-verification.md](../../docs/security-verification.md#the-access-matrix).

The case catalogs (`*-cases.tsv`) are checked for shape and unique ids by `scripts/verify-all.sh`
(`HARNESS-SEC-CATALOG`). The cart live runner starts or reuses the local stack, enables the
cart-service `test-fixture` profile only for harness endpoints, and restores the default local
Auth Service scopes after any audience/scope mutation case. Every runner prints stable IDs and
pass/fail states only — no tokens, cookies, secrets, or full response bodies.

## Cart case catalog

Gates 1–3 plus the intrinsic `owner_sub` check.

| ID | Purpose | Live command | Expected result |
| --- | --- | --- | --- |
| `SEC-NON-COMMERCE-AUD` | A token minted for another audience cannot call cart APIs. | `sh tests/security/verify-cart-security-live.sh SEC-NON-COMMERCE-AUD` | Gateway/session may pass, but the cart service rejects `aud != commerce-api` before any domain work (gate 2). |
| `SEC-CART-OWNER-ISOLATION` | A valid, scoped user cannot read another user's cart. | `sh tests/security/verify-cart-security-live.sh SEC-CART-OWNER-ISOLATION` | JWT and `cart:read` pass, but the `owner_sub` check denies access to a cart the caller does not own — returned as **404** so ids cannot be enumerated. |
| `SEC-NO-RESOURCE-HIJACK` | Callers cannot claim an attacker-chosen or existing cart id. | `sh tests/security/verify-cart-security-live.sh SEC-NO-RESOURCE-HIJACK` | The cart id is server-minted on first add with `owner_sub` set to the caller; request/body data cannot select it, and another owner's id still denies (404). |
| `SEC-SPOOFED-IDENTITY-HEADERS` | Browser-supplied identity headers cannot impersonate a user. | `sh tests/security/verify-cart-security-live.sh SEC-SPOOFED-IDENTITY-HEADERS` | APISIX strips unsafe identity headers; the service trace shows the trusted principal only. |
| `SEC-BROWSER-AUTHORIZATION-OVERWRITTEN` | A browser-supplied `Authorization` header is not trusted. | `sh tests/security/verify-cart-security-live.sh SEC-BROWSER-AUTHORIZATION-OVERWRITTEN` | APISIX overwrites any browser bearer; the service sees only the gateway-injected token fingerprint. |

## Catalog case catalog

Gates 1–3; catalog writes are gated by capability alone (no owner check).

| ID | Purpose | Live command | Expected result |
| --- | --- | --- | --- |
| `SEC-CATALOG-ANONYMOUS-READ-ONLY` | Catalog browsing is anonymous read-only; writes need the `catalog:write` capability. | `sh tests/security/verify-catalog-security-live.sh SEC-CATALOG-ANONYMOUS-READ-ONLY` | Anonymous callers read list/detail without a token; an authenticated non-merchant write is denied at the scope gate (403); a merchant write succeeds (201) with `catalog:write` — conferred by the `/merchants` group and read from `realm_access.roles`, not requested as a login scope. |

## Order and payment case catalog

Gates 1–3 for order, plus server-to-server (S2S) authorization and idempotency for payment.

| ID | Purpose | Live command | Expected result |
| --- | --- | --- | --- |
| `SEC-PAYMENT-NO-BROWSER-ROUTE` | Payment has no browser-reachable route. | `sh tests/security/verify-order-payment-security-live.sh SEC-PAYMENT-NO-BROWSER-ROUTE` | The gateway exposes no `/api/**` route to payment; a browser request returns 404. |
| `SEC-PAYMENT-WRONG-CLIENT` | Payment rejects a caller that is not the order service. | `sh tests/security/verify-order-payment-security-live.sh SEC-PAYMENT-WRONG-CLIENT` | A client-credentials token from a non-order-service client is rejected (401). |
| `SEC-PAYMENT-REJECTS-USER-TOKEN` | Payment rejects user tokens; it accepts only its own audience. | `sh tests/security/verify-order-payment-security-live.sh SEC-PAYMENT-REJECTS-USER-TOKEN` | `ServiceJwtValidator` rejects any token whose `aud != payment-service`. |
| `SEC-CHECKOUT-IDEMPOTENT-REPLAY` | A replayed checkout returns the same order, not a duplicate. | `sh tests/security/verify-order-payment-security-live.sh SEC-CHECKOUT-IDEMPOTENT-REPLAY` | The same idempotency key + same body returns the original order id. |
| `SEC-CHECKOUT-IDEMPOTENCY-COLLISION` | A reused key with a different body is rejected before payment. | `sh tests/security/verify-order-payment-security-live.sh SEC-CHECKOUT-IDEMPOTENCY-COLLISION` | The same key + different body is rejected (409) before any payment call. |

## Token boundary (frontend)

| ID | Purpose | Live command | Expected result |
| --- | --- | --- | --- |
| `SEC-NO-BROWSER-TOKENS` | No token material ever reaches the browser. | `sh scripts/e2e-auth.sh` | Across the authenticated BFF flow, no access/refresh/`id_token` appears in storage, cookies, the DOM, or SPA-readable JSON. |

## Evidence rules

- Print stable IDs, service/route availability, HTTP status classes, trace IDs, and masked
  token fingerprints only.
- Never print access tokens, refresh tokens, ID tokens, cookies, secrets, raw prompts, or full
  request/response bodies.
- Report concrete unavailable states such as `cart-service unavailable`,
  `catalog-service unavailable`, `APISIX /api/cart route missing`,
  `APISIX /api/catalog/products route missing`, or `local/test mutation profile disabled`.
