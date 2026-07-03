# oidc-service-reference build plan

## Foundational Thesis

`oidc-service-reference` takes the BFF/OIDC foundation proven in
`oidc-reference` and hardens it inside a real-world business application: real
persistence with Postgres, a real frontend stack, real domain services, and real
resource authorization. Catalog, cart, checkout, order, and merchant workflows
should feel ordinary to build and use.

The identity, session, token, and authorization plumbing works invisibly in the
background. A developer building catalog/cart/checkout features never handles
tokens, never parses JWTs in controllers, and never re-solves ownership checks.
The copied BFF front-door and the three-gate ladder carry it:

```text
gateway session -> service JWT -> coarse scope/role
```

There is one authorization decision point (the application service). Coarse capability (RBAC)
comes from the token as scopes/roles, conferred by IdP group membership; cart and order add an
intrinsic `owner_sub` owner-identity check in the application service (non-owner 404).

The repo is the teaching: it proves the OIDC foundation is production-shaped
enough to disappear beneath a normal business application, with
security-verification harnesses proving the boundaries still hold.

## Context

`oidc-reference` proves the browser-token boundary through login:

- React SPA has no OAuth/OIDC client.
- Access and refresh tokens never reach the browser. The `id_token` never reaches browser
  JS, storage, SPA-readable JSON, SPA-visible cookies, or app logs; only the server's
  logout redirect to the IdP may carry `id_token_hint`.
- A confidential Auth Service owns Authorization Code + PKCE, token exchange,
  refresh, logout, and server-side session.
- APISIX resolves the opaque session and injects a bearer token.
- Local infra is Docker Compose, Keycloak, APISIX, Valkey, Spring Boot, and
  React.

This repo is the sibling that proves that foundation survives contact with a
normal business app. It is not an attack lab. It should feel like a business
ecommerce app first. Security is platform behavior underneath;
security-verification tests prove that platform still holds.

## Goal

Teach how a BFF/OIDC login becomes least-privilege, audience-bound,
resource-authorized calls across persistent ecommerce microservices. OIDC/BFF,
gateway token handling, service JWT validation, coarse scopes/roles (conferred by
IdP group membership), and intrinsic owner-identity checks are secure platform defaults
that disappear beneath ordinary feature work, with security-verification harnesses proving
each boundary.

## Product

Lead with the business app:

1. **Catalog browsing** - product list + details; anonymous or signed-in.
2. **Cart** - signed-in user adds/removes items and sees only their own cart.
3. **Checkout** - user checks out; order-service calls payment-service;
   idempotency prevents duplicate orders.
4. **Order history** - user sees their own orders; owner can read and cancel eligible orders
   (non-owner access is 404). Order access is authorized by scope + intrinsic ownership.
5. **Merchant catalog management** - merchant manages products as a normal admin
   workflow; the `catalog:write` capability comes from membership in the merchant group.

Each flow has invisible security: gateway resolves the session, service validates
the JWT, the coarse scope/role check passes (`catalog:write` for catalog writes; cart and order
add an owner-identity check), decision traced. Security Trace is harness/internal evidence for
those boundaries, not a core ecommerce product flow.

## Architecture

```text
React SPA
  -> APISIX API Gateway
    -> Auth Service /internal/resolve
    -> Catalog Service
    -> Cart Service
    -> Order Service
        -> Payment Service
    -> Trace endpoint

Auth Service -> Keycloak
Auth Service -> Valkey
Order Service -> Keycloak client_credentials
Order Service -> Payment Service
```

Core platform behavior:

1. Browser holds only an HttpOnly `__Host-sid` session cookie.
2. SPA calls only `/auth/*` and `/api/**`.
3. Gateway resolves the session with Auth Service.
4. Gateway strips unsafe inbound headers.
5. Gateway injects the server-side access token.
6. Domain services validate JWTs and scopes/roles.
7. Catalog writes are gated by the `catalog:write` capability (conferred by the merchant group);
   cart and order add an in-service owner-identity check for their intrinsic `owner_sub`.
8. Payment Service accepts only service-to-service calls from Order Service.

## Authorization Ladder

Every protected domain request passes three platform gates. Payment adds a
separate service-to-service gate.

1. **Gateway session gate**
   - Reads `__Host-sid`.
   - Calls Auth Service `/internal/resolve`.
   - Validates CSRF on state-changing requests.
   - Strips unsafe inbound headers.
   - Injects `Authorization: Bearer <access_token>`.
   - Creates or forwards `X-Trace-Id`.
   - Does not perform domain authorization.

2. **Service JWT gate**
   - Service validates issuer, RS256 signature, expiry, JWT type, and
     `aud=commerce-api`.
   - Accepted `typ` values are explicit: `JWT` and `at+JWT`.
   - Audience validation must accept Keycloak's single-audience string shape and
     multi-audience array shape.

3. **Coarse action gate (RBAC)**
   - Service checks JWT scopes/roles for action class, for example:
     `catalog:write`, `cart:read`, `cart:write`, `orders:read`,
     `orders:write`.
   - Roles/capabilities are conferred by IdP group membership (a user in the `merchants` group
     receives `catalog:write` in the token) and read from a configurable claim path, so the same
     code maps across providers (Entra `roles`/`groups`, Okta `groups`, Auth0
     permissions/namespaced roles, Cognito `cognito:groups`, Keycloak `realm_access.roles`).
   - Catalog writes are gated by this capability alone: a token with `catalog:write` may write,
     and a token without it is denied here. There is no per-resource check.

   After gate 3, cart and order add an in-service owner-identity check (not a separate platform
   gate): ownership is a server-set `owner_sub` attribute, so access is
   `resource.owner_sub == token subject` in the application service. A non-owner targeting a
   specific cart or order id gets 404.

4. **Payment service-to-service gate**
   - Payment Service validates `aud=payment-service`,
     `azp/client_id=order-service`, and `scope=payments:authorize`.

Important distinction:

- OIDC and JWT scopes/roles say the caller may ask for an action class (coarse capability, RBAC),
  conferred by IdP group membership.
- For catalog writes that capability is the whole check. For cart and order the application
  service adds an owner-identity check against the resource's intrinsic `owner_sub`.
- Payment S2S token proves the caller service, not direct user consent.

## Locked Decisions

- **Token model: minted once at login.** IdP issues the user access token at the
  auth-code exchange. BFF holds it in `sess:{sid}`; gateway injects it as a
  phantom token. No per-hop token exchange and no resolve-time `resource`
  parameter in v1.
- **Audience.** One `commerce-api` audience on the user token for all
  user-facing services; separate `payment-service` audience for S2S. No
  per-user-service audience in v1.
- **Least privilege.** Coarse scopes/roles in the token (RBAC, conferred by IdP group membership)
  plus an intrinsic owner-identity check for cart and order. Catalog writes need only the
  `catalog:write` capability.
- **Roles via IdP group membership.** Roles/capabilities are conferred by group membership,
  carried in the token, and read from a configurable claim path so the same code maps across
  providers (Entra/Okta/Auth0/Cognito/Keycloak). Branch on standard OIDC claims, never the brand.
- **SpiceDB / ReBAC was explored and removed.** An earlier design put catalog store management (and
  briefly cart) in SpiceDB as a Zanzibar relationship store. It was removed in favor of the
  group-based RBAC model above, which is more relatable to the way real IdPs (Entra/Okta/Auth0/
  Cognito) confer roles through groups. The prior four-gate / SpiceDB state is at git tag
  `spicedb-rebac-reference`.
- **S2S.** Client credentials plus structured command for
  `order-service -> payment-service`.
- **Payment limitation.** Payment authorizes the caller service and trusts
  `userSub` as command data. RFC 8693 token exchange is documented future
  hardening for cryptographic user provenance.
- **Stack.** Java 26 / Spring Boot 4.1.0, React + TypeScript + Vite, TanStack
  Router, TanStack Query, Zod, Zustand, shadcn/ui, Radix, Tailwind, APISIX,
  Keycloak, Valkey, Postgres, Docker Compose.
- **Persistence.** Prove the first cart ladder with in-memory domain
  repositories. Add Postgres as a deferred persistence slice for catalog, cart,
  order, and payment domain data. Valkey stays for BFF sessions and short-TTL
  Security Trace; order/payment idempotency moves to Postgres when those
  services become persistent.
- **Error shape.** RFC 9457 `application/problem+json` everywhere, from the
  single `GlobalExceptionHandler` in `commerce-web-starter`. Each body carries
  `type`, `title`, `status`, `detail`, plus `errorCode`, `traceId`, and
  `timestamp` extensions.
- **Storage ids.** 13-char Crockford base32 TSIDs, time-sortable, minted
  server-side by `TsidGenerator` (no client-supplied ids). `*Id` value types wrap
  the `String`; id columns are `VARCHAR`.
- **Optimistic locking.** Cart, order, and payment aggregates carry a `@Version`
  column; a concurrent write surfaces as a 409.
- **Config.** Each service binds typed `@ConfigurationProperties` validated at
  boot. Secrets with no safe default fail closed at startup rather than shipping a
  placeholder.
- **List pagination.** Collection endpoints use keyset cursor pagination via
  `CursorPaginator`: a `limit` (defaulted and capped) and an opaque `cursor`,
  returning items plus `nextCursor`.
- **Anonymous catalog.** Gateway allowlists `GET /api/catalog/products` and
  product detail as auth-optional; catalog treats missing bearer as anonymous.
- **Provider agnostic.** Provider specifics stay in config, including the roles/groups claim path.
  Code branches on standard OIDC concepts, not provider brands.

## Version Pinning Policy

Start from the latest stable, compatible versions available when the scaffold is
created, then pin every generated artifact exactly. "Latest" means stable GA or
current stable package release; exclude milestones, release candidates, canaries,
nightlies, and early-access builds unless this plan explicitly opts into them.

These pins were verified on 2026-06-17 and are the starting stack for the first
scaffold:

| Area | Component | Pin |
| --- | --- | --- |
| Java runtime | OpenJDK | `26` |
| Backend BOM | Spring Boot parent | `4.1.0` |
| Frontend runtime | Node.js | `26.3.0` |
| Frontend package manager | pnpm | `11.7.0` |
| Frontend app | React / React DOM | `19.2.7` |
| Frontend app | TypeScript | `6.0.3` |
| Frontend app | Vite | `8.0.16` |
| Frontend app | `@vitejs/plugin-react` | `6.0.2` |
| Frontend routing/data | `@tanstack/react-router` | `1.170.16` |
| Frontend routing/data | `@tanstack/react-query` | `5.101.0` |
| Frontend APIs/types | Zod | `4.4.3` |
| Frontend APIs/types | Zustand | `5.0.14` |
| Frontend APIs/types | `openapi-typescript` | `7.13.0` |
| Frontend UI | Tailwind CSS | `4.3.1` |
| Frontend UI | shadcn CLI | `4.11.0` |
| Local IdP | Keycloak image | `quay.io/keycloak/keycloak:26.6.3` |
| Gateway | APISIX image | `apache/apisix:3.16.0-debian` |
| Session/trace store | Valkey image | `valkey/valkey:9.1.0` |
| Domain persistence | Postgres image | `postgres:18.4` |
| Domain persistence | PostgreSQL JDBC driver | `42.7.11` |
| Domain persistence | Flyway | `12.8.1` |
| Test harness | Testcontainers | `2.0.5` |
| Architecture gates | ArchUnit JUnit 5 | `1.4.2` |

Pinning rules:

- Committed Docker Compose files must use exact image tags, never `latest`.
- `package.json` must use exact versions, not `^`, `~`, `*`, `latest`, or
  workspace-generated loose ranges. Commit the pnpm lockfile.
- shadcn/ui components are copied into the repo. Pin the shadcn CLI when adding
  components, and pin each installed Radix package exactly in `package.json`.
- Maven uses an exact Spring Boot parent/BOM. Dependencies managed by that BOM
  stay BOM-managed; explicit versions are allowed only for tools/dependencies not
  managed by the chosen BOM.
- `.java-version`, `.sdkmanrc`, `.node-version`, `packageManager`, Maven Wrapper,
  Docker image tags, and test tool versions must agree with this table once those
  files exist.
- Before the scaffold slice generates code, refresh this table if the current
  date is later than 2026-06-17. After scaffold exists, version changes are their
  own upgrade slice: update pins, run the affected live verifier, and record the
  result in `PROGRESS.md`.
- Future-proofing comes from easy, verified upgrades. Do not trade reproducible
  local harnesses for floating dependency ranges.

## Components

```text
frontend/                 # React SPA - no OIDC client, no tokens
api-gateway/              # APISIX + bff-session.lua
auth-service/             # OIDC client + /internal/resolve + session store
authorization-server/     # Keycloak realm (groups/roles + claim mapping)
commerce-security-common/ # shared security primitives
commerce-web-starter/      # shared web cross-cutting starter (errors, ids, pagination, trace)
services/
  catalog-service/
  cart-service/
  order-service/
  payment-service/
schema/
docs/
scripts/
tests/
  security/
```

## Reuse From `oidc-reference`

Copy/adapt:

- Auth Service `/internal/resolve`.
- `SessionRecord`, `SessionIndexes`, `RefreshLock`, `AuthProperties`,
  `SecretSentinelValidator`.
- `bff-session.lua`: resolve, strip, inject, CSRF, route allowlist.
- Lightweight JWT validator chain:
  `JwtIssuerValidator`, `JwtTypeValidator("JWT", "at+JWT")`, audience check,
  RS256 pin.
- `SignedCsrfSupport`, `csrf-fixture.json`, Java/Lua parity tests.
- `SecurityAudit`, extended with `resource=`.
- Verification scripts, e2e/Playwright harness, and `assertNoBrowserTokens`.

Net-new:

- `commerce-security-common`.
- `commerce-web-starter`.
- Keycloak groups/roles and the roles claim mapping.
- Catalog, cart, order, and payment services.
- Security Trace as verifier evidence.
- Ecommerce SPA screens.

## Shared Security Module

`commerce-security-common` is "just enough", not a framework. Keep it to these
primitives unless the vertical slice proves a need:

```text
CommercePrincipal                  # subject, scopes/roles, tokenFingerprint
CommerceJwtValidator               # validated JWT -> CommercePrincipal (roles from claim path)
ScopeAuthorizer                    # require(principal, scope)
DecisionTrace                      # allowed/denied(gate, resource)
```

Raw JWTs stay at the security boundary. Domain objects never receive raw tokens.
Per-service code wires these shared primitives; it does not duplicate them.

`commerce-web-starter` is the second small shared module: a Spring Boot
auto-configured starter (`CommerceWebAutoConfiguration`) for the web
cross-cutting concerns every service repeated. It provides one RFC 9457
`GlobalExceptionHandler` over a sealed `ApiException` hierarchy
(`ResourceNotFoundException` 404, `ConflictException` 409,
`BusinessRuleException` 422, `BadRequestException` 400,
`ServiceUnavailableException` 503), `ProblemDetailFactory`/`ProblemDetailWriter`,
a server-minted `TsidGenerator`, a keyset `CursorPaginator` plus `Page`, and a
`TraceIdFilter` (X-Trace-Id to MDC, ordered first). All four services depend on
it; their per-service `RestExceptionHandler` is deleted and domain exceptions
extend the shared bases. Same rule as the security module: just enough, not a
framework.

Use simple, focused JWT/JOSE libraries behind the module. Do not build the core
teaching path on heavyweight Spring OAuth2 Resource Server auto-configuration.
Spring filters/adapters are fine at the HTTP edge, but the gates must remain
visible in service code: application services explicitly call `ScopeAuthorizer`
(and, for cart and order, an owner-identity check) before domain operations.

## Frontend Scope

React + TypeScript + Vite. No Next.js, no SSR requirement, no server
components.

Frontend app stack:

```text
TanStack Router     # typed routes, params, search, loaders, route boundaries
TanStack Query      # server state, mutations, cache, invalidation
Zod                 # runtime validation for API responses, forms, search params
Zustand             # local UI-only state
shadcn/ui + Radix   # accessible, copy-owned UI primitives
Tailwind            # styling system and design tokens
```

API/type strategy:

- Spring/OpenAPI contracts are the backend source of truth.
- Generate TypeScript API types with `openapi-typescript` when backend contracts exist.
  Do not generate frontend API clients/hooks in v1; use repo-owned typed API helpers so
  browser code never sets bearer headers or handles tokens.
- Use Zod at trust boundaries: API response parsing, route search-param
  validation, and form validation.
- TanStack Query owns server state for `/auth/me`, catalog, cart, and orders.
- Zustand owns local UI-only state such as drawers, selected product image,
  theme/sidebar state, and command palette state.
- Zustand must not store authenticated user data, API cache, cart/order server
  data, tokens, or authorization decisions.

UI system rules:

- Use shadcn/ui components first, composed over Radix primitives.
- Add components through the shadcn CLI; components are checked into the repo as
  source.
- Use semantic Tailwind tokens and component variants before custom styling.
- Use lucide icons in buttons and controls when an icon exists.
- Every route must have polished loading, error, empty, and disabled states.
- The app should feel like a business ecommerce UI first; Security Trace is
  harness/internal evidence, not a core ecommerce screen.

User-facing screens:

- Product catalog.
- Product details.
- Cart.
- Checkout.
- Order history.
- Merchant catalog management.

Frontend calls:

```text
GET  /auth/me
GET  /auth/login?return_to=...
POST /auth/logout

GET    /api/catalog/products
GET    /api/catalog/products/{productId}
POST   /api/catalog/products
PUT    /api/catalog/products/{productId}
GET    /api/cart
GET    /api/carts/{cartId}
POST   /api/cart/items
DELETE /api/cart/items/{itemId}
POST   /api/orders/checkout
GET    /api/orders/{orderId}
POST   /api/orders/{orderId}/cancel
```

Frontend must never:

- create an OAuth/OIDC client
- read or write access tokens
- set bearer headers
- parse JWTs
- store tokens in `localStorage`, `sessionStorage`, IndexedDB, or JS-readable
  cookies

Frontend developer experience should look ordinary: route code calls typed API
helpers through TanStack Query mutations and queries. It never creates an OAuth
client, sets bearer headers, parses JWTs, or stores tokens.

## API Gateway Scope

Use APISIX, adapted from `oidc-reference`.

Responsibilities:

- Route allowlist:
  - `/auth/**` to Auth Service
  - `GET /api/catalog/products/**` auth-optional to Catalog Service
  - protected catalog writes to Catalog Service
  - `/api/cart/**` and `/api/carts/**` to Cart Service
  - `/api/orders/**` to Order Service
  - no browser route to Payment internals
- Read session cookie.
- Redirect top-level unauthenticated navigation to
  `/auth/login?return_to=...`.
- Return `401` for unauthenticated fetch/XHR.
- Validate signed CSRF on state-changing requests.
- Call Auth Service `/internal/resolve`.
- Strip unsafe inbound headers:
  - `Authorization`
  - `Cookie`
  - `X-User`
  - `X-Roles`
  - `X-Groups`
  - `X-Forwarded-User`
  - `X-Forwarded-Email`
  - `X-Remote-User`
  - `X-Auth-Request-User`
- Inject `Authorization: Bearer <access_token>`.
- Add `Cache-Control: no-store`.
- Create or forward `X-Trace-Id`.

Gateway must not:

- parse domain resources
- make cart/order/catalog authorization decisions
- trust browser-provided identity headers
- route browser traffic to `/internal/payments/**`

## Auth Service Scope

Spring Boot confidential OIDC client adapted from `oidc-reference`.

Endpoints:

```text
GET  /auth/login?return_to=...
GET  /auth/callback/idp
GET  /auth/me
POST /auth/logout
POST /internal/resolve
```

`/internal/resolve` request:

```json
{
  "sid": "opaque-session-id"
}
```

`/internal/resolve` response:

```json
{
  "access_token": "...",
  "access_token_expires_at": "2026-06-16T12:00:00Z",
  "subject": "alice",
  "fingerprint": "sha256:..."
}
```

Responsibilities:

- Authorization Code + PKCE.
- Server-side session.
- Token exchange.
- Refresh token rotation handling.
- Refresh serialization.
- Logout.
- `/auth/me`.
- Internal resolver auth for gateway.

`/auth/me` returns a minimal browser-safe display projection only:

```json
{
  "authenticated": true,
  "subject": "alice",
  "displayName": "Alice",
  "roles": ["customer"],
  "csrf": {
    "headerName": "X-CSRF-Token"
  }
}
```

Rules:

- No access token, refresh token, ID token, raw JWT, raw claims object, session id,
  cookie value, or client secret.
- The no-browser-token harness must inspect `/auth/me` responses.

Do not add resource-specific token minting in v1.

## Authorization Server Scope

Use Keycloak as the local IdP and PingFederate stand-in.

Realm clients:

- `commerce-auth`: confidential client for Auth Service.
- `commerce-api-gateway`: confidential client for gateway internal calls.
- `order-service`: confidential client for Order Service client-credentials
  flow.
- `commerce-api`: user-facing API audience.
- `payment-service`: Payment Service audience.

Users:

- `alice`
- `bob`
- `support`
- `merchant`
- `admin`

Groups confer roles/capabilities (RBAC via group membership):

- `merchants` group -> `catalog:write` capability (the `merchant` user is a member).
- Customers get the `cart:*` and `orders:*` capabilities.

Scopes/capabilities:

```text
catalog:read
catalog:write
cart:read
cart:write
orders:read
orders:write
payments:authorize
```

Token expectations:

- User-facing access token has `aud=commerce-api`.
- Payment S2S token has `aud=payment-service`.
- Tokens use RS256 in v1.
- Services validate issuer, signature, expiry, type, audience, and scopes/roles.
- Roles/capabilities come from group membership and are carried in the token; services read them
  from a configurable claim path (locally `realm_access.roles`).

Document Cognito/Entra/Okta/Auth0 as scope-profile adapters (each conferring roles through group
membership on a configurable claim path); do not bake provider-specific code into services.

## Roles And Capabilities (RBAC via IdP group membership)

There is no separate authorization service. Coarse capabilities are conferred by IdP group
membership and carried in the token; services read them from a configurable claim path and check
them with `ScopeAuthorizer`.

- A user added to the `merchants` group receives the `catalog:write` capability in the token.
  Catalog writes are gated by that capability alone at gate 3 - there is no per-resource check.
- Customers receive the `cart:*` and `orders:*` capabilities. Cart and order additionally apply an
  in-service owner-identity check (`resource.owner_sub == token subject`, non-owner 404), because
  ownership is intrinsic data, not a capability.

Provider mapping (the reference branches on standard OIDC claims, never the brand):

| Provider | Group/role claim | Configured claim path |
| --- | --- | --- |
| Microsoft Entra ID (Azure AD) | `roles` (app roles) or `groups` | `roles` / `groups` |
| Okta | `groups` | `groups` |
| Auth0 | permissions, or a namespaced roles claim | `permissions` / `https://ns/roles` |
| Amazon Cognito | `cognito:groups` | `cognito:groups` |
| Keycloak (local stand-in) | `realm_access.roles` | `realm_access.roles` |

> Note: SpiceDB / ReBAC was explored and removed. An earlier design put catalog store management
> (and briefly cart) in SpiceDB as a Zanzibar relationship store; it was replaced by the
> group-based RBAC model above, which maps more directly onto how Entra/Okta/Auth0/Cognito confer
> roles through groups. Cart and order ownership is intrinsic data (server-set `owner_sub`,
> single-holder, immutable, equal to the token subject), checked as an owner-identity comparison in
> the application service. The prior four-gate / SpiceDB state is at git tag
> `spicedb-rebac-reference`.

## Spring Boot Service Structure

Services are domain-oriented and proportionate. Controllers are adapters;
application services orchestrate; domain objects own business invariants.

Canonical layout for each domain service:

```text
com.example.commerce.cart
  CartServiceApplication.java

com.example.commerce.cart.web
  CartController.java
  CartRequest.java
  CartResponse.java
  CommercePrincipalFilter.java
  # no RestExceptionHandler: commerce-web-starter's GlobalExceptionHandler maps errors

com.example.commerce.cart.service
  CartApplicationService.java
  AddItemCommand.java
  RemoveItemCommand.java

com.example.commerce.cart.domain
  Cart.java
  CartId.java
  CartItem.java
  ProductId.java
  Quantity.java
  Money.java
  CartRepository.java

com.example.commerce.cart.persistence
  CartRow.java
  CartRowRepository.java
  PostgresCartRepository.java
  InMemoryCartRepository.java

com.example.commerce.cart.client
  TraceClient.java

com.example.commerce.cart.config
  SecurityConfig.java
  CartProperties.java
```

Rules:

- `web`: controllers and request/response DTOs only; error mapping comes from
  `commerce-web-starter`'s `GlobalExceptionHandler`, not a per-service handler.
- `service`: Spring `@Service` application orchestration.
- `domain`: business entities, value objects, repository interfaces,
  invariants.
- `persistence`: repository implementations.
- `client`: outbound clients to Payment, Trace, or Auth-related services.
- `config`: Spring configuration and properties.
- Shared security primitives come from `commerce-security-common`, and shared
  web cross-cutting (error handler, ids, pagination, trace) from
  `commerce-web-starter`, not per-service copies.

Controller/application-service contract:

- Controllers are HTTP adapters: authenticate principal, validate/translate request DTOs,
  call one application service use case, and return response/problem DTOs.
- Controllers do not parse JWTs, call repositories, or enforce resource ownership manually.
- Application services orchestrate the ladder in this order: scope check, then (for cart and
  order) the owner-identity check, domain operation, persistence. Catalog writes need only the
  scope check. Trace/evidence is recorded as each gate runs, including denials; domain and
  persistence success are recorded only after mutation succeeds.
- Create-on-first-write (cart first add) is the narrow exception to "owner check before domain
  operation": there is no existing resource to check ownership against. The create path is
  authenticated and scope-gated, resolves only by the current user's subject, generates the
  resource id server-side, sets `owner_sub` to `principal.subject()`, then persists. Every later
  access to that resource runs the owner-identity check (`resource.owner_sub == token subject`),
  and a non-owner gets 404.
- Domain objects enforce business invariants and do not depend on Spring Security, JWT,
  web, or persistence types.
- Repository interfaces stay in the domain; implementations stay in persistence.
- Raw JWTs never cross the security boundary into application/domain code.

Domain objects must enforce business invariants. Security helpers should not
leak raw JWTs into domain entities.

## Postgres Persistence Slice

Postgres is part of the target local stack, but it is not part of the first
cart authorization proof. The first cart vertical slice may use in-memory
repositories so the repo proves the three-gate ladder before taking on database
concerns.

Add Postgres after the cart ladder is proven and before the final platform
verification:

```text
One local Postgres container
Separate database or schema per service:
  catalog_service
  cart_service
  order_service
  payment_service
Flyway migrations per service
Spring Data JDBC for simple repository implementations
```

Persistence rules:

- Repository interfaces stay in each service's domain package.
- Postgres implementations live in each service's persistence package.
- Postgres stores product, cart, order, payment, and idempotency domain data.
- Valkey continues to store BFF sessions and short-TTL Security Trace entries.
- Order/payment idempotency must be transactionally tied to the relevant
  Postgres state once those services are persistent.
- Postgres unavailable or transaction failure must fail closed: no checkout, payment,
  catalog write, cart mutation, or order mutation is treated as allowed/successful when
  required persistence cannot commit.
- For catalog, the `catalog:write` capability at gate 3 remains the authorization; a Postgres
  column never stands in for it.
- For cart and order, the `owner_sub` column IS the intrinsic-ownership fact, but it is checked
  only in the application service (owner-identity for a targeted resource, identity-scoped for the
  self-list). No `WHERE owner_id = ?` predicate may decide access to a targeted resource; a
  non-owner gets 404.

## Catalog Service Scope

Endpoints:

```text
GET  /api/catalog/products?limit=&cursor=
GET  /api/catalog/products/{productId}
POST /api/catalog/products
PUT  /api/catalog/products/{productId}
```

Rules:

- Product list is cursor-paginated: `limit` defaults to 20 and is capped, `cursor`
  is the opaque keyset token, the response returns items plus `nextCursor`.
- Product list/detail is anonymous or authenticated optional, read-only, and must not
  expose management-only fields.
- `POST/PUT` require:
  - valid JWT with `aud=commerce-api`
  - the `catalog:write` capability (conferred by the merchant group; no per-resource check)

Domain model:

```text
Product
ProductId
Sku
ProductName
Money
InventoryStatus
StoreId
```

## Cart Service Scope

Endpoints:

```text
GET    /api/cart
GET    /api/carts/{cartId}
POST   /api/cart/items
DELETE /api/cart/items/{itemId}
```

Rules:

Cart ownership is intrinsic (server-set `owner_sub`, single-holder, immutable, equal to the token
subject), authorized by scope plus an owner-identity check in the application service. There is no
dynamic provisioning.

- `GET /api/cart`: resolve the current user's cart by subject, requiring `cart:read`. The by-subject
  resolution returns only the caller's own cart, so it is inherently owner-scoped.
- `POST /api/cart/items` creates the current user's cart on first add if no cart exists for
  `principal.subject()`. Creation is gated by authentication and `cart:write`. It generates the cart
  id server-side, sets `owner_sub` to `principal.subject()`, then persists. The client never
  chooses the id.
- The create path is reachable only through current-user by-sub resolution. Any endpoint or request
  shape containing a client-supplied `cartId` goes through the owner-identity check and cannot claim
  ownership of a cart the caller does not own.
- On a concurrent create-on-first-add race the request recovers by re-resolving to the winning row
  by subject; the loser row is discarded. There is no owner tuple to orphan.
- `GET /api/carts/{cartId}` requires:
  - `cart:read`
  - owner-identity check: `cart.owner_sub == {sub}`; a non-owner read is 404
- `POST/DELETE` require:
  - `cart:write`
  - owner-identity check: `cart.owner_sub == {sub}`; a non-owner write is 404

Domain invariants:

- quantity must be positive
- item must exist before removal
- cart total is computed from items
- cart owner is immutable after creation and equals the authenticated subject

## Order Service Scope

Endpoints:

```text
POST /api/orders/checkout
GET  /api/orders/{orderId}
POST /api/orders/{orderId}/cancel
```

Rules:

- checkout requires:
  - `orders:write`
  - idempotency key
  - current user cart resolved server-side by subject (the by-subject lookup is the cart
    authorization, since cart ownership is intrinsic)
  - payment authorization through Payment Service
- read requires:
  - `orders:read`
  - owner-identity check: `order.owner_sub == {sub}` (intrinsic ownership); a
    non-owner read is 404. History list is identity-scoped to `{sub}`.
- cancel requires:
  - `orders:write`
  - owner-identity check: `order.owner_sub == {sub}`; a non-owner cancel is 404

Domain invariants:

- same idempotency key plus same body returns the same order
- same idempotency key plus different body is rejected
- cancelled order cannot be paid again
- confirmed order records payment authorization id
- checkout must claim and persist the idempotency key/body before calling payment; concurrent
  same-key requests must collapse to one payment authorization, and collisions fail before
  payment is called

## Payment Service Scope

Internal only.

Endpoint:

```text
POST /internal/payments/authorize
```

Request:

```json
{
  "orderId": "ord-123",
  "userSub": "alice",
  "amount": 4299,
  "currency": "USD",
  "idempotencyKey": "checkout-abc"
}
```

Rules:

- no browser route
- requires client credentials token
- validates `aud=payment-service`
- validates `azp/client_id=order-service`
- validates `scope=payments:authorize`
- requires idempotency key

Payment authorizes Order Service and trusts `userSub` as command data from Order
Service. It does not cryptographically prove direct user consent. RFC 8693 token
exchange is future hardening.

## Decision Trace

Purpose: provide bounded, masked verifier evidence for the three-gate ladder
without exposing raw tokens. Use Valkey with a short TTL, keyed by `X-Trace-Id`.

Every request gets:

```text
X-Trace-Id: trace-123
```

Trace shape:

```json
{
  "traceId": "trace-123",
  "request": "POST /api/cart/items",
  "browser": {
    "tokenVisible": false,
    "sessionCookiePresent": true
  },
  "gateway": {
    "route": "/api/cart/**",
    "resolvedSession": true,
    "injectedTokenFingerprint": "sha256:...",
    "strippedHeaders": ["authorization", "x-user"]
  },
  "service": {
    "name": "cart-service",
    "audienceCheck": "pass commerce-api",
    "scopeCheck": "pass cart:write",
    "ownerCheck": "owner-identity: cart.owner_sub == alice",
    "decision": "allow"
  }
}
```

For a catalog write there is no owner check: the `catalog:write` capability at gate 3 (conferred by
the merchant group) is the whole authorization, so the trace records the scope decision and no
`ownerCheck`.

Access:

- Trace IDs come from the request/response `X-Trace-Id`.
- Trace read access is harness/internal only and enabled under local/test profiles.
- Trace evidence is consumed by verifier scripts and tests; it is not a public
  user-facing API.

Trace must never include:

- raw access token
- refresh token
- ID token
- session cookie value
- client secrets

## Security Verification

These are automated tests and harness checks. They prove platform boundaries;
they are not the product narrative.

Harness practices:

- Every check has a stable ID, purpose, command, expected result, and remediation note.
- Fixture controls are local/test-profile only and fail closed outside that profile.
- Mutating harness actions such as fixture seed reset and trace clear require an explicit
  local/test profile; read-only evidence is the default.
- Evidence is bounded and masked: fingerprints, trace IDs, claims summaries, health status,
  and failure reasons are allowed; tokens, secrets, cookies, and raw prompts are not.
- Failures must be actionable: report the missing service, failed gate, expected decision,
  and next investigation hint. Examples: "Keycloak not healthy", "APISIX route missing",
  "catalog:write capability absent".
- Service-health summaries for Keycloak, APISIX, Valkey, and Postgres belong in
  `agent-init.sh`, `verify-all.sh`, and verifier output.
- Architecture rules are harness gates, preferably ArchUnit tests, not UI panels.

Required scenario IDs:

- **SEC-NO-BROWSER-TOKENS — No browser tokens**
   - Login, cart, checkout, logout flow leaves no tokens in browser storage,
     SPA-readable JSON, JS-readable cookies, or app logs. The only allowed
     `id_token` appearance is server logout redirect as `id_token_hint`.

- **SEC-NON-COMMERCE-AUD — Non-commerce token rejected**
   - Token with `aud != commerce-api` is rejected by user-facing services.

- **SEC-CATALOG-ANONYMOUS-READ-ONLY — Catalog anonymous read-only**
   - Anonymous callers can read catalog list/detail, cannot create or update products, and
     never receive management-only fields.

- **SEC-CART-OWNER-ISOLATION — Cart owner isolation**
   - Alice has `cart:read` but requests Bob's cart id. The owner-identity check fails and the
     response is 404 (not a distinguishable 403), so cart ids cannot be enumerated. Cart ownership
     is intrinsic, so this is an in-service owner-identity check.

- **SEC-NO-RESOURCE-HIJACK — No attacker-chosen resource claim**
   - A caller cannot create or claim an existing/attacker-chosen cart id. The create
     path ignores any request/body value that resembles a cart id and uses only a
     server-generated id with `owner_sub` set to the caller; access to another cart id remains 404.

> Removed when SpiceDB / ReBAC was removed (prior state at git tag `spicedb-rebac-reference`):
> the cart-relationship/dynamic-provisioning cases (`SEC-SCOPE-WITHOUT-RELATIONSHIP`,
> `SEC-RELATIONSHIP-WITHOUT-SCOPE`, `SEC-OWNERSHIP-PROVISIONED-FOR-CALLER`,
> `SEC-PROVISIONING-FAILS-CLOSED`) and the catalog relationship cases (`SEC-SPICEDB-UNAVAILABLE`,
> `SEC-RELATIONSHIP-REMOVAL-IMMEDIATE`). Cart is covered by `SEC-CART-OWNER-ISOLATION` above, and
> catalog write authorization is now the coarse capability gate: `SEC-CATALOG-ANONYMOUS-READ-ONLY`
> proves a token without `catalog:write` is denied at gate 3, and a merchant (whose token carries
> `catalog:write` from the merchant group) succeeds.

- **SEC-SPOOFED-IDENTITY-HEADERS — Spoofed identity headers**
   - Browser sends `X-User: admin`. Gateway strips it. Trace shows the stripped
     header.

- **SEC-BROWSER-AUTHORIZATION-OVERWRITTEN — Browser Authorization header**
   - Browser sends fake bearer. Gateway overwrites it. Service sees only the
     injected token fingerprint.

- **SEC-PAYMENT-NO-BROWSER-ROUTE — Payment direct from browser**
   - Browser cannot reach payment internal route.

- **SEC-PAYMENT-WRONG-CLIENT — Order-to-payment wrong client**
   - Payment rejects token where `azp != order-service`.

- **SEC-PAYMENT-REJECTS-USER-TOKEN — User token rejected by payment**
   - User token `aud=commerce-api` is rejected by Payment Service expecting
     `payment-service`.

- **SEC-CHECKOUT-IDEMPOTENT-REPLAY — Duplicate checkout**
    - Same idempotency key plus same body returns same order and does not
      double-authorize payment.

- **SEC-CHECKOUT-IDEMPOTENCY-COLLISION — Idempotency collision**
    - Same idempotency key plus different body is rejected.

## Testing Plan

Unit tests:

- JWT converter/validator tests (including roles read from the configured claim path)
- scope authorization tests
- `CommercePrincipal` mapping tests
- domain invariant tests
- idempotency tests
- payment command validation tests
- ArchUnit-style architecture tests for web/service/domain/persistence/security boundaries

Contract tests:

- Auth Service `/internal/resolve`
- gateway header stripping and bearer injection
- service audience rejection
- payment S2S token validation
- roles/capabilities claim mapping (group membership -> `catalog:write` in the token)

Integration tests:

- cart owner isolation (non-owner cart access is 404; intrinsic owner-identity)
- catalog management (`catalog:write` capability from the merchant group; non-merchant write denied at gate 3)
- order checkout
- order-to-payment call
- payment rejecting browser/user token

Browser e2e:

- login
- browse catalog
- add to cart
- checkout
- view order (owner reads and cancels own order; non-owner is 404)
- merchant catalog update
- Security Trace evidence is available for verifier assertions
- no browser tokens

The verification gate should be `verify-all.sh`-style: unit + contract +
integration + e2e + security-verification.

## Build Order

Vertical slice first, then parallel fan-out:

1. **Scaffold from `oidc-reference`**
   - Copy/adapt Auth Service, APISIX gateway, frontend shell, Keycloak realm,
     compose, scripts, and harness.
   - Bring up Keycloak, Valkey, APISIX, Auth Service, and frontend shell.

2. **Add authorization substrate**
   - Add Keycloak groups/roles and the roles claim mapping (group membership -> capability).
   - Add `commerce-security-common` (JWT validation reading roles from the configured claim path,
     `ScopeAuthorizer`).

3. **Build Cart Service vertical slice**
   - JWT validation.
   - scope gate.
   - owner-identity resource check (cart ownership is intrinsic).
   - trace writes.
   - cart UI.
   - security checks `SEC-NO-BROWSER-TOKENS` and `SEC-NON-COMMERCE-AUD`.
   - security checks `SEC-CART-OWNER-ISOLATION`, `SEC-NO-RESOURCE-HIJACK`,
     `SEC-SPOOFED-IDENTITY-HEADERS`, and `SEC-BROWSER-AUTHORIZATION-OVERWRITTEN`.
   - architecture checks for controller/service/domain/persistence/security boundaries.
   - no-browser-tokens guard remains green.

After this slice is green, the cart implementation becomes the reusable service template for the
scope gate and intrinsic-ownership check. The catalog slice is the template for a capability-only
write gate. The orchestrator should fan out catalog, order, payment, frontend workflow, and
harness work in parallel with explicit write scopes instead of continuing as a single sequential
agent.

4. **Build Catalog Service**
   - anonymous reads.
   - merchant writes gated by the `catalog:write` capability (conferred by the merchant group) at
     gate 3; no per-resource check.
   - security check `SEC-CATALOG-ANONYMOUS-READ-ONLY`.

5. **Build Order Service and Payment Service**
   - checkout.
   - S2S client credentials.
   - idempotency.
   - owner-only order read and cancel (non-owner is 404; intrinsic ownership; support
     sharing is out of scope since order ownership is not a shared relationship).
   - security checks `SEC-PAYMENT-NO-BROWSER-ROUTE`,
     `SEC-PAYMENT-WRONG-CLIENT`, `SEC-PAYMENT-REJECTS-USER-TOKEN`,
     `SEC-CHECKOUT-IDEMPOTENT-REPLAY`, and `SEC-CHECKOUT-IDEMPOTENCY-COLLISION`.

6. **Add Postgres persistence**
   - Add local Postgres to Compose.
   - Add per-service database/schema and Flyway migrations.
   - Replace in-memory domain repositories with Spring Data JDBC/Postgres
     implementations behind the existing repository interfaces.
   - Move order/payment idempotency into Postgres transactions.
   - Keep Valkey for BFF sessions and short-TTL Security Trace.
   - Re-run the cart/catalog/order/payment gates to prove persistence did not bypass the
     authorization (the `catalog:write` capability for catalog, the owner-identity check for cart
     and order).

7. **Complete platform verification**
   - full local `verify-all.sh` security-verification suite.
   - Security Trace evidence.
   - harness check catalog with stable IDs, commands, expected results, and remediation.
   - final docs.

Parallel fan-out ownership after cart:

```text
catalog-service agent       -> services/catalog-service plus catalog API tests
order-service agent         -> services/order-service plus checkout/order tests
payment-service agent       -> services/payment-service plus S2S/payment tests
frontend workflow agent     -> frontend ecommerce routes/screens/query wiring
harness/security agent      -> tests/security, verify-all.sh, SEC-* catalog, ArchUnit gates
persistence agent           -> Postgres/Flyway/Spring Data JDBC slice, after service APIs stabilize
orchestrator                -> shared contracts, integration, final verifier, PROGRESS.md
```

Agents may work in parallel only within their ownership scopes. Shared contracts
(`commerce-security-common`, the Keycloak realm groups/roles and claim path, gateway routes,
endpoint shapes, `SEC-*` IDs, and harness output format) are orchestrator-owned.

## Per-Slice Acceptance Matrix

Each slice is done only when its acceptance gate is green in a run the
orchestrator watched. `PROGRESS.md` must record the exact command(s), result, and
remaining blockers. Every module slice also ships that module's `AGENTS.md` +
`CLAUDE.md` stub (root `AGENTS.md` → "Per-module agent config").

| Slice | Acceptance gate |
| --- | --- |
| Scaffold from `oidc-reference` | Copied/adapted BFF front-door boots locally; baseline auth flow runs through gateway; generated manifests use exact version pins from this plan; `SEC-NO-BROWSER-TOKENS` passes; initial `scripts/verify-all.sh` exists and reports the current scaffold state honestly with stable check IDs, bounded/masked output, service-health summary, and explicit pending/skipped states for checks not implemented yet. |
| Authorization substrate | Keycloak groups/roles and the roles claim mapping are in place; a member of the `merchants` group receives `catalog:write` in the token; `commerce-security-common` reads roles from the configured claim path; `ScopeAuthorizer` unit tests pass and a missing capability denies. |
| Cart vertical slice | Cart UI and cart-service run through gateway; JWT, scope, and the owner-identity resource check are traced (cart ownership is intrinsic); `SEC-NO-BROWSER-TOKENS`, `SEC-NON-COMMERCE-AUD`, `SEC-CART-OWNER-ISOLATION`, `SEC-NO-RESOURCE-HIJACK`, `SEC-SPOOFED-IDENTITY-HEADERS`, and `SEC-BROWSER-AUTHORIZATION-OVERWRITTEN` pass live; architecture checks for controller/service/domain/persistence/security boundaries pass; no-browser-token guard remains green. |
| Catalog service | Anonymous product reads work without bearer; merchant writes require the `catalog:write` capability (conferred by the merchant group) at gate 3; non-merchant writes deny at gate 3; `SEC-CATALOG-ANONYMOUS-READ-ONLY` passes; catalog gates pass through `verify-all.sh`. |
| Order + payment services | Checkout, owner-only order read and cancel (non-owner is 404; intrinsic ownership), and payment S2S flow pass; payment is internal-only and not exposed through browser APISIX routes; Payment Service accepts only Order Service client-credentials tokens with `aud=payment-service`, `azp/client_id=order-service`, and `payments:authorize`; user/browser `commerce-api` tokens are rejected by payment; checkout claims the idempotency key/body before calling payment; same-key/same-body replay returns the same order without double-authorizing payment; same-key/different-body collision rejects before payment is called; `SEC-PAYMENT-NO-BROWSER-ROUTE`, `SEC-PAYMENT-WRONG-CLIENT`, `SEC-PAYMENT-REJECTS-USER-TOKEN`, `SEC-CHECKOUT-IDEMPOTENT-REPLAY`, and `SEC-CHECKOUT-IDEMPOTENCY-COLLISION` pass live; architecture checks remain green. |
| Postgres persistence | Postgres starts in Compose; per-service Flyway migrations run; repository implementations persist domain data without changing controllers/domain APIs; order/payment idempotency is transactionally tied to Postgres; prior cart/catalog/order/payment security gates remain green. |
| Complete platform verification | Full `verify-all.sh` gate passes: unit, contract, integration, browser e2e, no-browser-token guard, architecture checks, and all `SEC-*` security-verification checks; harness output uses stable check IDs, bounded/masked evidence, actionable failure reasons, and service-health summaries; final docs describe business flows, security behind the scenes, authorization model, verification, and production hardening. |

## Documentation

Create:

```text
docs/architecture.md
docs/business-flows.md
docs/token-model.md
docs/authorization-model.md
docs/domain-modeling.md
docs/security-behind-the-scenes.md
docs/security-verification.md
docs/threat-model.md
docs/production-hardening.md
```

`domain-modeling.md` must state:

- controllers are web adapters
- Spring services orchestrate use cases
- domain objects enforce business invariants
- persistence implementations stay behind repository interfaces
- security helpers do not leak raw tokens into domain objects
- Application services use `ScopeAuthorizer` for the coarse capability gate, and cart and order
  apply an in-service owner-identity check

`security-behind-the-scenes.md` should show what frontend and backend developers
write, and what OIDC/security infrastructure does automatically.

`production-hardening.md` documents, but does not build:

- mTLS/SPIFFE
- service mesh
- RFC 8693 token exchange
- event bus
- Kubernetes
- multi-region
- production database operations beyond the local Postgres reference
- observability/SIEM integration
- supply-chain pinning
- non-Keycloak IdP scope-profile adapter (Cognito/Entra/Okta/Auth0; roles via group membership on a configurable claim path)

## Non-Goals

No Kubernetes. No service mesh. No Kafka or event bus in v1. No real payment
processor. No public-client SPA OAuth. No browser tokens. No business
authorization in the gateway. No multi-tenant model in v1. No per-service
user-token audience in v1. No RFC 8693 token exchange in v1. No
resource-specific token minting in `/internal/resolve`. No
`admin-because-the-JWT-role-says-so` shortcut for resource access. No giant
security framework.

## Assumptions And Defaults

- Single tenant.
- Java 26.
- Spring Boot 4.1.0.
- React + TypeScript + Vite.
- TanStack Router and TanStack Query.
- Zod for runtime validation.
- Zustand for local UI-only state.
- shadcn/ui + Radix + Tailwind for polished UI primitives.
- APISIX gateway.
- Keycloak local IdP.
- Valkey for BFF sessions and Security Trace TTL storage.
- Postgres added after the first cart ladder proof for domain persistence.
- RBAC via IdP group membership -> capability in the token (configurable claim path).
- In-memory domain repositories only for the initial vertical slice.
- `aud=commerce-api` for user-facing services.
- `aud=payment-service` for payment S2S.
- RS256 only in v1.
- `application/problem+json` for errors.
- Docker Compose only.

## Local Environment Gotchas

- This Mac runs near-full disk. Check `df -h /System/Volumes/Data` before any
  stack build.
- APISIX cold-start can be flaky on a loaded Docker. Prefer Compose
  health-gating and avoid rapid `down -> up` churn.
- Run `mvnw clean test` before trusting a tally; stale surefire reports can
  invent phantom results.
- `rg` is a Claude shell shim invisible to `sh`; do not require `rg` in POSIX
  verify scripts.
- On Spring Boot / Nimbus / Spring Security bumps, re-run the suites and
  re-check multi-aud `azp` and JWS `typ` acceptance. Keep these enforced in
  code, not delegated to library defaults.

## End-To-End Definition Of Done

- `docker compose up` starts Keycloak, Valkey, Postgres, APISIX, Auth Service,
  frontend, and services after the persistence slice lands.
- Business flow: Alice logs in, browses catalog, adds to cart, checks out,
  order-service calls payment, views and can cancel her own order (a non-owner gets 404);
  merchant manages catalog via the `catalog:write` capability conferred by the merchant group.
- The Security Trace shows, per request: browser token absent, session resolved,
  injected bearer fingerprint, scope decision, owner decision (cart/order), no raw token.
- `tests/security/` is green through the local `verify-all.sh` gate.
- A `verify-all.sh`-style gate runs unit, contract, integration, e2e, and
  security-verification.
