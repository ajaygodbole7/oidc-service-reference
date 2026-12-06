# Security verification

The reference proves its security properties with runnable gates, not prose. Every check has a
stable id and bounded output; no tokens or secrets are printed. This document is the map.

## The gates

| Command | Scope | Stack |
| --- | --- | --- |
| `scripts/verify-all.sh` | Static: version pins, per-service unit and contract tests, architecture boundaries, frontend lint, type-check and unit tests, security case catalogs, access-matrix coverage, doc drift, and (when a stack is running) service health and the per-service Postgres databases. | none |
| `scripts/verify-architecture.sh` | Layering invariants by source inspection (also run inside `verify-all`). | none |
| `scripts/verify-frontend.sh` | Frontend lint, type-check, unit tests, build, and Playwright end-to-end. `verify-all` runs the first three with `static`. | live (e2e) |
| `scripts/verify-live-all.sh` | The live `SEC-*` cases for the browser token boundary, gateway audit IP, cart, catalog, order/payment, and the full access matrix, in one stack bring-up. | live |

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
- **Whole surface:** `SEC-ACCESS-MATRIX` (below).

## The access matrix

The cases above prove one example of each attack. `SEC-ACCESS-MATRIX` proves the whole surface:
`tests/security/access-matrix.tsv` lists every reachable endpoint against every caller, with the
expected status written from the policy in `docs/authorization-model.md`, not from
what the code returns today.

- **Surfaces:** every APISIX route, every controller mapping in the four services and auth-service,
  including the internal S2S endpoints and `/internal/resolve`.
- **Callers through the gateway:** anonymous, a forged session id, a browser `Authorization`
  header with and without a session, alice (owner), admin and merchant (non-owners), merchant for
  `catalog:write`, and missing or wrong CSRF.
- **Callers that skip the gateway** (straight to the service on the internal network): no token,
  a garbage token, an unsigned `alg=none` token with otherwise-valid claims, spoofed identity
  headers, and client-credentials tokens from the right client, the wrong audience, and a non-order
  client.
- **Open-redirect guard:** `/auth/login` and `/auth/step-up` refuse absolute and scheme-relative
  `return_to` values.

Each live cell must match its status and carry no token material. A cell that can't be driven
live points at the unit test or e2e spec that covers it (`unit:` or `e2e:`), and the runner fails
if that pointer doesn't exist. These are the allowed paths that would change seed data
(checkout, cancel, merchant edit), and JWT claim checks that need an IdP-signed bad token
(expired, wrong issuer, wrong `typ`, blank `sub`, other client, HS256 key confusion), which the
local IdP will not mint on demand.

`HARNESS-ACCESS-MATRIX-COVERAGE` (`scripts/verify-access-matrix-coverage.sh`, run by
`verify-all.sh`) fails the static gate when a controller mapping or APISIX route has no row, so a
new endpoint cannot ship without a decided answer for who may call it.

Run it against a running stack and Vite: `sh tests/security/verify-access-matrix-live.sh`.

## Architecture checks

`verify-architecture.sh` enforces the layering by source-import inspection, so a structural
regression fails the build without a running stack:

- `ARCH-DOMAIN-PURE-*`, `ARCH-WEB-NO-PERSISTENCE-*`, `ARCH-GATES-AT-SERVICE-*` per service.
- `ARCH-GATE-SCOPE-PRESENT-*`: cart, catalog, and order must invoke the scope gate. Catalog writes
  need the `catalog:write` role alone; cart and order add an in-service owner-identity check for
  intrinsic ownership.
- `ARCH-NO-OWNER-SHORTCUT`: `owner_sub` appears only in the column mapping and the two
  identity-scoped self-lookups (the caller's cart, the caller's order history). A query that filters
  a targeted resource by owner fails the build; the owner check belongs in the application service.
- `ARCH-NO-JWT-PARSING-IN-SERVICES` and `ARCH-NO-RS-STARTER`: domain services validate tokens only
  through `commerce-security-common`, never by parsing a JWT or through Spring Resource Server
  defaults.
- `ARCH-PROVIDER-AGNOSTIC`: Java code names no IdP brand or provider claim layout; provider
  specifics live in configuration.
- `ARCH-STARTER-GENERIC`: the shared `commerce-web-starter` module imports no service package, so it
  stays reusable across all services.
- `ARCH-FE-*`: the SPA token boundary (no token names, no `Authorization` header, no direct IdP
  calls, no auth-state storage writes).

These run as source greps because the build JDK outpaces ArchUnit's bytecode parser; a source
gate is version-proof and dependency-free. The frontend's `architecture.test.ts` (under
`verify-frontend.sh`) covers the same SPA boundary with more depth.

`verify-contract-drift.sh` also checks the resolve timeout budget (`SECURITY.md` S-5): Auth
Service's IdP connect + read timeouts must sum below the gateway's resolve read timeout.
`verify-doc-drift.sh` (`HARNESS-DOC-DRIFT`) fails when a doc names a repo path or `SEC-*` id that
does not exist.

## Evidence discipline

Harness output is stable check ids, status codes, and pass/fail only. No token, cookie, or
secret value is printed. Where a gate decision is shown, it carries a token fingerprint, never
token material. Failures name the specific check and a remediation,
so a red gate points at the fix.
