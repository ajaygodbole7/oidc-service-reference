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

## Case catalogs

Each `*-cases.tsv` row holds the case id, its purpose, the command that runs it, the expected
result, and a remediation hint. The tsv files are the source; this README does not repeat them.

| Catalog | Runner | Cases |
| --- | --- | --- |
| `cart-security-cases.tsv` | `verify-cart-security-live.sh` | audience, cart owner isolation, server-minted ids, spoofed identity headers, browser bearer overwrite |
| `catalog-security-cases.tsv` | `verify-catalog-security-live.sh` | anonymous read only; writes need the `catalog:write` role |
| `order-payment-security-cases.tsv` | `verify-order-payment-security-live.sh` | payment isolation and checkout idempotency |
| `gateway-security-cases.tsv` | `verify-gateway-security-live.sh`, `verify-access-matrix-live.sh` | audit IP from the gateway, the access matrix |
| `auth-security-cases.tsv` | `verify-backchannel-logout-live.sh`, `scripts/e2e-auth.sh` | back-channel logout, no browser tokens |

Pass a case id to a runner to run only that case, for example
`sh tests/security/verify-cart-security-live.sh SEC-CART-OWNER-ISOLATION`.

## Evidence rules

- Print stable IDs, service/route availability, HTTP status classes, and masked token
  fingerprints only.
- Never print access tokens, refresh tokens, ID tokens, cookies, secrets, raw prompts, or full
  request/response bodies.
- Report concrete unavailable states such as `cart-service unavailable`,
  `catalog-service unavailable`, `APISIX /api/cart route missing`,
  `APISIX /api/catalog/products route missing`, or `test-fixture profile disabled`.
