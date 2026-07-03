# AGENTS.md - cart-service (Spring Boot 4 / Java 26)

Root AGENTS.md owns the shared invariants, build method, and hard rules. This file adds
only what is specific to cart-service; it does not restate them.

## What this is

Cart domain service. It exercises gates 2 and 3 of the three-gate ladder after the
gateway session gate has injected the service JWT: service JWT -> `cart:*` scope -> trace, plus
an in-service owner-identity check. Cart ownership is intrinsic (server-set `owner_sub`), so after
the scope gate the application service applies an owner-identity check (`cart.owner_sub ==
principal.subject()`), reported as 404 for a non-owner.

## Build & test (this module)

Use the root reactor so the shared security module and cart-service stay in sync:

```sh
JAVA_HOME=$HOME/.sdkman/candidates/java/26-amzn mvn -f pom.xml -pl cart-service -am clean test
```

## Boundary rules

- Controllers are HTTP adapters only: translate request/response shapes and call one
  application-service use case.
- Application services orchestrate the visible gate: `ScopeAuthorizer` (gate 3), then the
  owner-identity check (`cart.owner_sub == principal.subject()`), then domain mutation/read.
- `GET /api/cart` resolves the caller's cart by subject; `GET /api/carts/{cartId}` and the
  mutating routes load the cart and then apply the owner-identity check. A non-owner is reported
  as 404 so cart ids cannot be enumerated.
- First add-to-cart creates the cart: generate the id server-side, set `owner_sub` to
  `principal.subject()`, persist. No dynamic provisioning. The client never chooses the id.
- Ownership is intrinsic data, but the owner column is consulted only in the application service
  for the owner-identity check; there is no `WHERE owner_id = ?` shortcut for a targeted cart.
- Repositories are Spring Data JDBC over Postgres (the persistence slice is done);
  `InMemoryCartRepository` remains as a fast unit-test/dev fixture.
- Do not parse JWTs or inspect bearer strings in this module.

## Security contract / SEC-* cases proven here

- `SEC-CART-OWNER-ISOLATION`: a non-owner GET of another user's cart id returns 404 (owner-identity
  check, no enumeration).
- `SEC-NO-RESOURCE-HIJACK`: the create path ignores any client-supplied cart id and uses only a
  server-generated id with `owner_sub` set to the caller.
- `SEC-SPOOFED-IDENTITY-HEADERS`, `SEC-BROWSER-AUTHORIZATION-OVERWRITTEN`, `SEC-NON-COMMERCE-AUD`
  (token-boundary and audience cases exercised on cart routes).

Cart has no relationship/SpiceDB cases: ownership is intrinsic data, proven by the owner-isolation
case above. (SpiceDB/ReBAC was explored and removed; the prior state is at git tag
`spicedb-rebac-reference`.)

Module tests prove these service-level cases. Live gateway/JWT/browser-token checks remain
orchestrator-owned.

## Gotchas

- The root reactor includes `commerce-security-common`; prefer the reactor command over
  installing sibling jars into the local Maven cache.
- Trace evidence is bounded: cart ids, subjects, scopes, and token fingerprints only.
