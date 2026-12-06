# oidc-service-reference

A local-first teaching reference for building a real commerce app on a Backend-for-Frontend
(BFF) OIDC foundation.

The point of the repo is simple: product engineers should be able to build catalog, cart,
checkout, order history, and merchant workflows without handling browser tokens, parsing JWTs in
controllers, or re-solving authorization on every feature. The platform carries that work through a
verified three-gate ladder:

```text
gateway session -> service JWT -> scope/role
```

This repo adapts the proven BFF/OIDC front door from
[`oidc-reference`](https://github.com/ajaygodbole7/oidc-reference), then adds real frontend screens,
real domain services, Postgres persistence, client-credentials service calls, and security
verification harnesses that prove the boundaries still hold.

**How it was built:** I set the design and the security rules; AI coding agents (Claude Code and
Codex) wrote most of the code in a test-first loop, and nothing counted as done until the live
security checks passed. The loop's plan and progress log live in git history; today the gates
under `scripts/` and `tests/security/` are the source of truth.
The [plain-English explainer](docs/idea-in-plain-english.md) was drafted by an independent agent
review of the code and checked against it.

## What This Proves

- The browser holds only an opaque, HttpOnly session cookie (`__Host-sid` over HTTPS; a bare `sid`
  over local HTTP). Access tokens, refresh tokens, and
  `id_token` never enter SPA-readable state.
- APISIX resolves the session and injects the bearer token; services still validate the JWT
  themselves.
- Coarse capabilities come from IdP group membership as scopes/roles, read through a configurable
  claim path. The local Keycloak `/merchants` group confers `catalog:write`.
- Cart and order ownership are intrinsic data (`owner_sub`) checked in the application service.
  Non-owner access to a targeted cart/order returns 404.
- Order calls cart/payment server-to-server with client-credentials tokens. Payment has no browser
  route and rejects user tokens.
- Postgres, Flyway, optimistic locking, idempotency, RFC 9457 errors, and keyset pagination are in
  the reference path, not hand-waved.
- The harnesses are part of the teaching: static gates, live `SEC-*` gates, and browser E2E prove the
  model end to end.

## System Diagram

```mermaid
flowchart LR
  Browser["React SPA<br/>cookie only<br/>no tokens"] -->|"GET /auth/*<br/>fetch /api/**"| Gateway["APISIX gateway<br/>session resolve<br/>CSRF<br/>bearer injection"]
  Gateway -->|"internal resolve"| Auth["Auth Service<br/>confidential OIDC client"]
  Auth --> Valkey["Valkey<br/>server-side sessions"]
  Auth --> Keycloak["Keycloak<br/>users, groups, tokens"]
  Gateway --> Cart["Cart Service<br/>JWT + scope + owner_sub"]
  Gateway --> Catalog["Catalog Service<br/>anonymous read<br/>catalog:write for merchants"]
  Gateway --> Order["Order Service<br/>JWT + scope + owner_sub<br/>checkout orchestration"]
  Order -->|"client_credentials<br/>aud=cart-service"| Cart
  Order -->|"client_credentials<br/>aud=payment-service"| Payment["Payment Service<br/>S2S only"]
  Cart -->|"price lookup<br/>anonymous read"| Catalog
  Cart --> Postgres["Postgres<br/>per-service DBs"]
  Catalog --> Postgres
  Order --> Postgres
  Payment --> Postgres
```

## Request Flow

```mermaid
sequenceDiagram
  participant B as Browser SPA
  participant G as APISIX
  participant A as Auth Service
  participant S as Domain Service
  participant DB as Postgres

  B->>G: /api/... with __Host session cookie
  G->>A: POST /internal/resolve
  A-->>G: access token from server-side session
  G->>G: strip unsafe identity and Authorization headers
  G->>S: inject bearer + trace id
  S->>S: gate 2 validate JWT
  S->>S: gate 3 require scope/role
  S->>S: cart/order check owner_sub when needed
  S->>DB: read/write domain state
  S-->>B: RFC 9457 errors or business response, never token material
```

## Quick Start

Prerequisites:

- Docker Desktop or compatible Docker runtime
- Node.js `26.3.0`
- pnpm `11.7.0` through Corepack
- Java `26`
- `curl`

```sh
sh scripts/bootstrap.sh
sh scripts/up.sh
cd frontend && corepack pnpm run dev
```

Open [http://127.0.0.1:5173](http://127.0.0.1:5173).

Seeded local users:

| User | Password | Role |
| --- | --- | --- |
| `alice` | `alice` | customer |
| `admin` | `admin` | customer + `admin` realm role |
| `merchant` | `merchant` | member of `/merchants`, receives the `catalog:write` role |

Each user's token `sub` is their immutable Keycloak user id (pinned in the realm file so seed data
can name its owner), never a user attribute.

Local endpoints:

| Endpoint | Purpose |
| --- | --- |
| `http://127.0.0.1:5173` | Vite SPA |
| `http://127.0.0.1:9080` | APISIX browser ingress |
| `http://localhost:8080` | Keycloak admin console (`admin` / `admin`) |

Stop the stack when done:

```sh
sh scripts/down.sh
```

For local operations, recovery, and disk guidance, see [docs/runbook.md](docs/runbook.md).

## Verify It

Run the static gates first, then live/browser gates when Docker is healthy and there is enough disk
headroom.

| Command | What it proves |
| --- | --- |
| `sh scripts/verify-all.sh` | Static verifier: version pins, unit/contract tests, architecture gates, security harness catalogs. |
| `sh scripts/verify-frontend.sh` | Frontend lint, type-check, Vitest, production build, browser token-boundary E2E. |
| `sh scripts/verify-live-all.sh` | Full live security acceptance against Compose: browser token boundary, cart, catalog, order/payment, checkout idempotency, and the access matrix (every endpoint against every caller). |
| `E2E_FULL_STACK=1 pnpm exec playwright test tests/e2e --workers=1` | Full browser workflow suite against an already-running stack and Vite server. |

`verify-live-all.sh` is intentionally heavy. It builds/boots the stack once and then runs every live
`SEC-*` gate with bounded evidence, including `SEC-NO-BROWSER-TOKENS`. Reuse an already-running
stack with:

```sh
LIVE_ALL_SKIP_UP=1 sh scripts/verify-live-all.sh
```

## Security Gates

```mermaid
flowchart TD
  Start["/api request"] --> Gate1["Gate 1<br/>gateway session<br/>cookie -> server-side token"]
  Gate1 --> Gate2["Gate 2<br/>service JWT<br/>signature, issuer, exp, aud, typ,<br/>BFF client (azp), non-blank sub"]
  Gate2 --> Gate3["Gate 3<br/>scope/role<br/>cart:write, orders:read, catalog:write"]
  Gate3 --> Owner["Cart/order only<br/>owner_sub check in application service"]
  Gate3 --> CatalogWrite["Catalog write<br/>catalog:write is sufficient"]
  Owner --> Business["business logic"]
  CatalogWrite --> Business
```

Important boundaries:

- Gateway is not business authorization. It resolves sessions, strips headers, validates CSRF, and
  injects the bearer.
- Services validate JWTs independently. Gateway injection is not enough.
- The browser never receives token material.
- Payment accepts only `order-service` client-credentials tokens with `aud=payment-service`.
- Harness output uses stable IDs and masked evidence; it does not print tokens, cookies, secrets, or
  raw prompts.

## Repository Map

| Path | Purpose |
| --- | --- |
| `auth-service/` | BFF confidential OIDC client and server-side sessions. |
| `api-gateway/` | APISIX config and Lua session/CSRF plugin. |
| `frontend/` | React, TanStack Router/Query, shadcn/ui (Radix), Tailwind. |
| `commerce-security-common/` | User and service JWT validation, principals, scope/role authorization, the secret sentinel. |
| `commerce-web-starter/` | Shared RFC 9457 errors, trace ids, TSIDs, keyset pagination. |
| `cart-service/` | Cart domain, owner isolation, internal S2S cart snapshot/clear endpoints. |
| `catalog-service/` | Anonymous catalog read and merchant catalog management. |
| `order-service/` | Checkout, order history, idempotency, S2S orchestration. |
| `payment-service/` | S2S-only payment authorization and idempotent authorization records. |
| `tests/security/` | Stable live `SEC-*` catalogs and harnesses. |
| `docs/` | Architecture, authorization, verification, runbook, and hardening notes. |

## Reference vs Production

This is a local reference, not a production distribution. The authorization model, token boundary,
S2S path, persistence, and harnesses are real. The operational layer is deliberately local:

- Docker Compose instead of Kubernetes.
- Loopback-bound dev secrets guarded by a secret sentinel.
- Single local Keycloak realm.
- One local Postgres container with per-service databases.
- No mTLS/SPIFFE, mesh, event bus, multi-region, release signing, or SIEM pipeline by default.

Those production concerns are documented in
[docs/production-hardening.md](docs/production-hardening.md) so the teaching path stays focused.

## Docs

- [docs/idea-in-plain-english.md](docs/idea-in-plain-english.md): the whole design, bottom-up, in plain English. Start here.
- [docs/runbook.md](docs/runbook.md): local setup, verification, recovery, and disk guidance.
- [docs/architecture.md](docs/architecture.md): components, diagrams, request path, trust boundaries.
- [docs/authorization-model.md](docs/authorization-model.md): the three-gate ladder and IdP group roles.
- [docs/token-model.md](docs/token-model.md): user tokens, service tokens, and the browser boundary.
- [docs/domain-modeling.md](docs/domain-modeling.md): service layering and dependency rules.
- [docs/frontend-bff-oidc-practices.md](docs/frontend-bff-oidc-practices.md): frontend/BFF/OIDC implementation practices.
- [docs/business-flows.md](docs/business-flows.md): catalog, cart, checkout, orders, merchant admin.
- [docs/security-verification.md](docs/security-verification.md): verifier commands and `SEC-*` catalog.
- [docs/threat-model.md](docs/threat-model.md): threats and controls.
- [docs/production-hardening.md](docs/production-hardening.md): production additions intentionally not built.
- [SECURITY.md](SECURITY.md): local security posture and secret-sentinel behavior.
