# AGENTS.md - catalog-service (Spring Boot 4 / Java 26)

Root AGENTS.md owns the shared invariants, build method, and hard rules. This file adds
only what is specific to catalog-service; it does not restate them.

## What this is

Catalog domain service. Product reads are anonymous/read-only; product writes exercise
gates 2 and 3 after the gateway session gate has injected the service JWT:
service JWT -> `catalog:write` capability. The `catalog:write` capability is conferred by
membership in the merchant group (via the configured roles claim path) and carried in the token.
There is no per-resource check on a catalog write - the scope gate is the whole authorization.

## Build & test (this module)

Use the root reactor so the shared security module and catalog-service stay in sync:

```sh
JAVA_HOME=$HOME/.sdkman/candidates/java/26-amzn mvn -f pom.xml -pl catalog-service -am clean test
```

## Boundary rules

- Controllers are HTTP adapters only: translate request/response shapes and call one
  application-service use case.
- Anonymous `GET /api/catalog/products/**` must not require a JWT and must not expose
  management-only fields.
- Write use cases orchestrate the visible gate: `ScopeAuthorizer.requireScope(principal,
  CATALOG_WRITE)`, then domain mutation. No per-resource check.
- Repositories are Spring Data JDBC over Postgres (the persistence slice is done); the
  in-memory repository remains as a fast unit-test/dev fixture.
- Do not parse JWTs or inspect bearer strings in this module.

## Security contract / SEC-* cases proven here

- `SEC-CATALOG-ANONYMOUS-READ-ONLY`: anonymous callers can read list/detail and cannot
  create or update products; merchant writes require the `catalog:write` capability. A token
  without `catalog:write` is denied at the scope gate (the non-merchant write proof), and a
  merchant (whose token carries `catalog:write` from the merchant group) succeeds.

Module tests prove the service-level cases. Live gateway/browser-token checks remain
orchestrator-owned until the catalog slice is integrated through APISIX.

## Gotchas

- Root `PLAN.md` lists `services/catalog-service`, but the current working repo places
  service modules at the root beside `cart-service`.
- Trace evidence is bounded: product ids, store ids, subjects, scopes, and token
  fingerprints only.
