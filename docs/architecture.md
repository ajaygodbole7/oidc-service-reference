# Architecture

oidc-service-reference is a commerce backend with a Backend-for-Frontend (BFF) front door and a
three-gate authorization ladder on every business request. This document covers the components,
the request path, and the trust boundaries. The ladder is detailed in
[authorization-model.md](authorization-model.md); the token rules in
[token-model.md](token-model.md).

## At a glance

```mermaid
flowchart LR
  Browser["React SPA<br/>cookie only<br/>no tokens"] --> Gateway["APISIX<br/>session resolve<br/>CSRF<br/>bearer injection"]
  Gateway --> Auth["Auth Service<br/>confidential OIDC client"]
  Auth --> Keycloak["Keycloak<br/>users, groups, tokens"]
  Auth --> Valkey["Valkey<br/>BFF sessions"]
  Gateway --> Catalog["Catalog Service<br/>anonymous read<br/>catalog:write for merchants"]
  Gateway --> Cart["Cart Service<br/>JWT + scope + owner_sub"]
  Gateway --> Order["Order Service<br/>JWT + scope + owner_sub"]
  Order -->|"client_credentials<br/>aud=cart-service"| Cart
  Cart -->|"price lookup<br/>anonymous read"| Catalog
  Order -->|"client_credentials<br/>aud=payment-service"| Payment["Payment Service<br/>S2S only"]
  Catalog --> Postgres["Postgres<br/>catalog_db"]
  Cart --> PostgresCart["Postgres<br/>cart_db"]
  Order --> PostgresOrder["Postgres<br/>order_db"]
  Payment --> PostgresPayment["Postgres<br/>payment_db"]
```

## Checkout sequence

```mermaid
sequenceDiagram
  participant B as Browser
  participant G as APISIX
  participant A as Auth Service
  participant O as Order Service
  participant C as Cart Service
  participant P as Payment Service
  participant K as Keycloak
  participant DB as Postgres

  B->>G: POST /api/orders/checkout + session cookie + CSRF
  G->>A: resolve session
  A-->>G: user access token
  G->>O: injected bearer
  O->>O: validate commerce-api JWT
  O->>O: require orders:write
  O->>K: client_credentials for cart-service
  K-->>O: service token aud=cart-service
  O->>C: GET /internal/carts/by-subject/{sub}
  C->>C: validate order-service token + carts:read
  C-->>O: cart snapshot
  O->>K: client_credentials for payment-service
  K-->>O: service token aud=payment-service
  O->>P: authorize payment command
  P->>P: validate order-service token + payments:authorize
  P-->>O: authorized payment
  O->>DB: persist idempotency + order
  O->>C: DELETE /internal/carts/by-subject/{sub}/items?cartId={cartId}
  C->>C: validate order-service token + carts:write
  O-->>B: order confirmation
```

## Components

| Component | Role | Address |
| --- | --- | --- |
| Frontend (Vite SPA) | Cookie-authenticated UI. Talks only to `/auth/*` and `/api/**`. Holds no tokens. | :5173 (dev) |
| APISIX gateway | Browser ingress. Resolves the session cookie, injects the bearer, validates CSRF. | :9080 |
| Auth Service | Confidential OIDC client. Owns `/auth/*`, the OAuth round trip, sessions, `/internal/resolve`. | auth-service:8081 |
| Keycloak | Authorization server. Issues user and service tokens. | :8080 |
| Valkey | BFF session store. Only Auth Service reads and writes it. | valkey:6379 |
| Cart / Catalog / Order / Payment | Domain services. Each validates the JWT and checks scope; catalog writes need the `catalog:write` capability (conferred by the merchant group), while cart and order additionally authorize ownership as data. | :8083 / :8084 / :8086 / :8085 |
| Postgres | Per-service persistence (`cart_db`, `catalog_db`, `order_db`, `payment_db`). | postgres:5432 |

Keycloak, Valkey, Postgres, and APISIX are swappable vendors; application code never branches on
the brand.

Two shared modules are compiled into the four domain services rather than run as their own
processes:

| Module | Provides |
| --- | --- |
| `commerce-security-common` | The gate-2 and gate-3 primitives: `CommercePrincipal`, `CommerceJwtValidator` (user tokens), `ServiceJwtValidator` (service tokens), `ScopeAuthorizer`, `DecisionTrace`, and the `SecretSentinel` boot guard. |
| `commerce-web-starter` | A Spring Boot auto-configured starter (`CommerceWebAutoConfiguration`) for the cross-cutting web concerns: the single RFC 9457 `GlobalExceptionHandler`, the sealed `ApiException` hierarchy, `ProblemDetailFactory`/`ProblemDetailWriter`, `TsidGenerator`, the keyset `CursorPaginator`/`Page`, and `TraceIdFilter`. |

The error contract across every service is RFC 9457 ProblemDetail (`application/problem+json`): a
`type` URI built from the per-error slug, plus `title`, `status`, `detail`, and the shared
`errorCode`, `traceId`, and `timestamp` extensions. Both the controller advice and the auth
filters build it through the same `ProblemDetailFactory`, so an advice-emitted and a
filter-emitted response carry the same shape.

## Request path

A browser request to a protected endpoint:

1. The SPA sends `fetch("/api/...", { credentials: "include" })`. The only credential is the
   opaque session cookie (`__Host-sid` over HTTPS; a plain `sid` on local HTTP).
2. APISIX matches the route and runs the `bff-session` plugin. The plugin calls Auth Service
   `POST /internal/resolve` with the session id, gets back the access token, strips any
   client-supplied identity or `Authorization` headers, injects the real bearer, and validates
   the signed double-submit CSRF token on unsafe methods.
3. The request reaches the domain service, which validates the JWT (gate 2) and checks scope
   (gate 3) before business logic. Catalog writes need only the `catalog:write` capability
   (conferred by the merchant group) at gate 3; cart and order add an owner-identity check against
   the resource's `owner_sub` inside the application service.
4. The service reads or writes Postgres and returns. No token travels back to the browser.

Anonymous catalog reads (`GET /api/catalog/products`) skip `bff-session`: they carry no bearer
and the service treats them as anonymous. Every write, and every cart and order route, runs JWT
validation and the scope gate.

## Trust boundaries

- **Browser to gateway.** The browser is untrusted. It holds a session cookie, never a token.
  Identity and `Authorization` headers from the browser are stripped at the gateway.
- **Gateway to services.** The gateway is the only injector of the user bearer. Services trust
  the JWT only after validating it (gate 2).
- **Service to service.** Order calls Cart and Payment with its own client-credentials tokens
  (`aud=cart-service`, `aud=payment-service`), never the user's token. Payment and the cart
  `/internal/**` routes are not reachable through the browser gateway. Cart reads product prices
  from Catalog's anonymous read API, so that call carries no token.

## Server-to-server calls

Checkout makes two authenticated service calls. Order Service gets client-credentials tokens
from Keycloak as `client_id=order-service`: one for Cart (`aud=cart-service`, to read and then
clear the caller's cart) and one for Payment (`aud=payment-service`, scope
`payments:authorize`). It calls both directly on the internal network. Payment validates that the token
audience is `payment-service` and rejects any user (`commerce-api`) token. See
[token-model.md](token-model.md).

## Persistence and authorization

Each service owns a Postgres database and persists domain data through repository interfaces,
with Spring Data JDBC implementations behind them. Catalog writes are gated by the `catalog:write`
capability (conferred by the merchant group) at gate 3, with no per-resource check. Cart and order
ownership is intrinsic (server-set `owner_sub`), so cart and order access is an owner-identity
check in the application service (see [authorization-model.md](authorization-model.md)); the owner
column is consulted only there, for the caller's own resources (as an owner-identity match on a
targeted resource, or an identity-scoped self-list). A non-owner targeting a cart or order id gets
404. `scripts/verify-architecture.sh` enforces the layering.
