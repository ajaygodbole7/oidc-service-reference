# Security verification

The reference proves its security properties with runnable gates, not prose. Every check has a
stable id and bounded output; no tokens or secrets are printed. This document is the map.

## The gates

| Command | Scope | Stack |
| --- | --- | --- |
| `scripts/verify-all.sh` | Static: version pins, per-service unit and contract tests, architecture boundaries, draft security cases, and (when a stack is running) service health and the per-service Postgres databases. | none |
| `scripts/verify-architecture.sh` | Layering invariants by source inspection (also run inside `verify-all`). | none |
| `scripts/verify-frontend.sh` | Frontend lint, type-check, unit tests, build, and Playwright end-to-end. | live (e2e) |
| `scripts/verify-live-all.sh` | The live `SEC-*` cases for the browser token boundary, gateway audit IP, cart, catalog, and order/payment, in one stack bring-up. | live |

A complete pass runs all three layers: `verify-all.sh` (static gates), `verify-frontend.sh`
(frontend checks and browser e2e), and `verify-live-all.sh` (live backend security). The live
scripts alone have a static blind spot, and the static script does not exercise live
authorization, so neither substitutes for the other.

## The SEC catalog

Each live security case has a stable id, a purpose, the command to run it, the expected result,
and a remediation hint. The catalogs are checked in under `tests/security/`:
`cart-security-cases.tsv`, `catalog-security-cases.tsv`, `order-payment-security-cases.tsv`,
`gateway-security-cases.tsv`, `auth-security-cases.tsv`.

The live battery covers the browser token-boundary proof plus gateway, cart, catalog, and
order/payment cases across those catalogs. `SEC-NO-BROWSER-TOKENS` is driven by `scripts/e2e-auth.sh`;
`scripts/verify-live-all.sh` invokes it with the already-running stack so the documented live
acceptance includes the headline browser-token invariant.

Catalog writes are gated by the `catalog:write` capability at gate 3, conferred by the merchant
group. Cart and order authorize intrinsic ownership as data, so their proof is owner-isolation (a
non-owner gets 404), not a per-resource relationship check.

What the backend live suite proves, by area:

- **Token boundary:** `SEC-SPOOFED-IDENTITY-HEADERS`, `SEC-BROWSER-AUTHORIZATION-OVERWRITTEN`.
- **Audience:** `SEC-NON-COMMERCE-AUD`.
- **Back-channel logout:** `SEC-BACKCHANNEL-LOGOUT` (an IdP-initiated logout reaches auth-service
  as an OIDC back-channel `logout_token` and ends the BFF session; the same cookie then gets 401).
- **Gateway audit IP:** `SEC-AUDIT-IP-FROM-GATEWAY` (a forged `X-Forwarded-For` never reaches
  auth-service's audit log). auth-service trusts the leftmost entry, so this is a gateway property:
  APISIX 3.16 discards client `X-Forwarded-*` by default (no `trusted_addresses`), and the route
  config also overwrites `X-Forwarded-For` explicitly so the property survives gateway upgrades.
- **Cart owner isolation:** `SEC-CART-OWNER-ISOLATION` (a non-owner GET of a cart id gets 404),
  `SEC-NO-RESOURCE-HIJACK` (the create path ignores any client-supplied id).
- **Catalog capability:** `SEC-CATALOG-ANONYMOUS-READ-ONLY` (anonymous read; a non-merchant write
  is denied at the scope gate for a missing `catalog:write` capability; a merchant write
  succeeds).
- **Payment isolation:** `SEC-PAYMENT-NO-BROWSER-ROUTE`, `SEC-PAYMENT-WRONG-CLIENT`,
  `SEC-PAYMENT-REJECTS-USER-TOKEN`.
- **Checkout idempotency:** `SEC-CHECKOUT-IDEMPOTENT-REPLAY`, `SEC-CHECKOUT-IDEMPOTENCY-COLLISION`.

## Architecture checks

`verify-architecture.sh` enforces the layering by source-import inspection, so a structural
regression fails the build without a running stack:

- `ARCH-DOMAIN-PURE-*`, `ARCH-WEB-NO-PERSISTENCE-*`, `ARCH-GATES-AT-SERVICE-*` per service.
- `ARCH-GATE-SCOPE-PRESENT-*`: cart, catalog, and order must invoke the scope gate. Catalog writes
  are gated by scope alone; cart and order add an in-service owner-identity check for intrinsic
  ownership.
- `ARCH-STARTER-GENERIC`: the shared `commerce-web-starter` module imports no service package, so it
  stays reusable across all services.
- `ARCH-FE-*`: the SPA token boundary (no token names, no `Authorization` header, no direct IdP
  calls, no auth-state storage writes).

These run as source greps because the build JDK outpaces ArchUnit's bytecode parser; a source
gate is version-proof and dependency-free. The frontend's `architecture.test.ts` (under
`verify-frontend.sh`) covers the same SPA boundary with more depth.

## Evidence discipline

Harness output is stable check ids, status codes, and pass/fail only. No token, cookie, or
secret value is printed, including in the trace-evidence case, which exposes gate decisions and a
token fingerprint but never token material. Failures name the specific check and a remediation,
so a red gate points at the fix.
