# AGENTS.md — oidc-service-reference

## What this is
- **teaching reference**: `oidc-service-reference` takes the BFF/OIDC foundation proven
in `oidc-reference` and hardens it inside a real-world business app — Postgres
persistence, a real frontend stack, real domain services, and coarse RBAC plus
intrinsic-ownership resource authorization.
- A developer building catalog/cart/checkout features never handles tokens or
re-solves security; the copied BFF front-door and three-gate ladder carry it invisibly.
- The build spec is **`PLAN.md` — read it first.** Nothing is built yet; `PLAN.md` is the
contract, this file is how to work.
- Sibling repo to **`../oidc-reference`**, which proves the browser-token boundary through
login. This repo builds on that: **copy/adapt its BFF front-door** (auth-service, gateway,
frontend shell, test harness), then add domain services + resource authorization.

## Framing — do not drift (these were deliberate, hard-won calls)
- **The repo is the teaching.** It is NOT a "developer-experience" product, and NOT an
  "attack lab." Adversarial tests are **security verification** — proof the platform holds,
  not the headline.
- **The thesis:** secure identity and authorization are platform behavior that survives
  contact with real frontend, real persistence, and real domain workflows.
- **Lead with the business app** (catalog / cart / checkout / order history / merchant
  catalog management). Security is the *invisible platform* underneath, not the UI.
- **Security as platform = the three-gate ladder:** gateway session → service JWT
  (`aud=commerce-api`) → coarse scope/role. The teaching insight is **one authorization decision
  point, two homes for a fact:** RBAC/coarse capability lives in the token as scopes/roles,
  conferred by **IdP group membership** and read from a configurable claim path (provider-agnostic:
  Entra/Okta/Auth0/Cognito/Keycloak); intrinsic ownership (cart, order) is a server-set `owner_sub`
  data attribute checked in the application service (non-owner 404). Catalog writes need only the
  `catalog:write` capability (conferred by the merchant group) at gate 3 - no per-resource check.

## Locked decisions — don't re-litigate (detail in `PLAN.md`)
- **Token:** minted once at login (Keycloak), single `commerce-api` audience, BFF holds it
  server-side, gateway injects it (phantom token). **No per-hop token exchange, no
  resolve-time `resource` param** — reuse `oidc-reference`'s token model.
- **Least privilege = scopes/roles in the token (coarse RBAC) + intrinsic owner-identity (fine).**
- **Roles via IdP group membership.** Roles/capabilities are conferred by **IdP group membership**
  (a user in the `merchants` group gets the `catalog:write` capability in the token), carried in
  the token, and read from a **configurable claim path** so the same code maps across providers
  (Entra `roles`/`groups`, Okta `groups`, Auth0 permissions/namespaced, Cognito `cognito:groups`,
  Keycloak `realm_access.roles`). Branch on standard OIDC claims, never the brand; Keycloak is the
  local stand-in.
- **Catalog writes are gated by capability alone** at gate 3: `catalog:write` (from the merchant
  group). No per-resource check. Both **cart AND order are intrinsic-ownership data**: each carries
  a server-set `owner_sub` (single-holder, immutable, equal to the authenticated token subject),
  and access is authorized by the coarse `cart:*`/`orders:*` scope plus an owner-identity check
  (`resource.owner_sub == token subject`) in the application service. A non-owner
  reading/modifying/cancelling a specific cart or order gets **404** (no enumeration). Cart is
  created on first add with `owner_sub` set to the caller - no dynamic provisioning. Rationale:
  ownership is intrinsic to the resource, checked as a data attribute, so no separate relationship
  store is needed. The "no `WHERE owner_id` shortcut" rule: no owner predicate may decide access
  to a *targeted* resource outside the application service's owner-identity check; an
  identity-scoped self-list (`owner_sub = authenticated subject`, subject from the validated token)
  is scoped retrieval, not authorization.
- **No relationship/authorization store.** Coarse RBAC (scopes/roles conferred by IdP group
  membership) plus intrinsic ownership (a server-set `owner_sub` checked in the application
  service) is the whole authorization model. Do not introduce an external relationship or
  authorization engine — ownership is intrinsic data, not a relationship to store and query.
- **S2S = client-credentials + structured command** (order→payment), separate
  `payment-service` audience. Payment authorizes the *caller* and trusts `userSub` as data;
  RFC 8693 token exchange is the documented future upgrade for cryptographic user provenance.
- **Stack = Java 26 / Spring Boot 4.1.0**, all services. Two small shared modules, each
  **just enough, NOT a framework**: `commerce-security-common` (four primitives:
  `CommercePrincipal`, JWT validator, `ScopeAuthorizer`, `DecisionTrace`) and
  `commerce-web-starter` (auto-configured web cross-cutting:
  one RFC 9457 `GlobalExceptionHandler` over a sealed `ApiException` hierarchy,
  `TsidGenerator`, keyset `CursorPaginator` + `Page`, `TraceIdFilter`). All four services
  depend on the web starter; per-service `RestExceptionHandler` is gone and domain
  exceptions extend the shared bases.
- **Versions = latest stable, then exact pins.** Use `PLAN.md`'s version table as the
  starting contract. No floating Docker `latest` tags, npm ranges, or unrecorded tool
  bumps. If upstream has moved before scaffold starts, refresh the table first; after
  scaffold exists, upgrades are their own verified slice.
- **Persistence = phased.** Prove the first cart ladder with in-memory repos, then add
  Postgres for domain persistence after the service flows are shaped. Valkey stays for BFF
  sessions + the Security Trace; order/payment idempotency moves to Postgres when those
  services become persistent.
- **Substrate = Docker Compose.** Prod-only infra (mTLS/SPIFFE, mesh, event bus, k8s,
  multi-region) is **documented hardening, not built.**
- Keycloak local = PingFederate stand-in; Cognito/Entra/Okta/Auth0 = documented scope-profile
  adapter (roles via group membership -> configurable claim path).
- **Conventions (all from `commerce-web-starter`, do not re-implement per service):**
  errors are RFC 9457 `application/problem+json` from one `GlobalExceptionHandler` over
  the sealed `ApiException` hierarchy (404/409/422/400/503); storage ids are 13-char
  Crockford base32 TSIDs minted server-side by `TsidGenerator`, with `*Id` value types over
  `VARCHAR` columns; list endpoints are keyset cursor-paginated (`limit` + opaque `cursor`,
  returning items + `nextCursor`).
- **Optimistic locking.** Cart/order/payment aggregates carry `@Version`; concurrent writes
  surface as 409.
- **Config = typed validated `@ConfigurationProperties` per service.** Secrets with no safe
  default fail closed at boot rather than shipping a placeholder (the same pattern the
  `SecretSentinelValidator` enforces for sentinel secrets on a non-loopback bind).

## How to build (`PLAN.md` → "Build sequence")
Vertical slice first: scaffold the BFF front-door + `commerce-security-common`,
then the **cart business flow end-to-end through all three gates** + the Security Trace +
its verification cases, then catalog, then checkout/order/payment, then the full
security-verification suite. Prove the ladder once on one feature before replicating.

## Build harness — the agentic loop
Use an agent loop as the build method: **gather context → take action → verify work →
repeat**. The loop is tool-neutral: Codex, Claude, another agent, or a human should be
able to follow the same slice contract.

### Bootstrap/read order
Every session starts by reading, in order:
1. `AGENTS.md` for operating rules and non-negotiable invariants.
2. `PLAN.md` for the product/build contract and per-slice acceptance matrix.
3. `PROGRESS.md` for current slice, exact next action, verifier status, and blockers.
4. Recent git history when available.

If any of those disagree, stop and reconcile the conflict before changing code. Prefer the
newest explicit human instruction, but do not silently override `PLAN.md` locked decisions
or the hard rules below.

### Roles
- **Human:** owns scope changes, approvals for pushes and destructive actions, and any
  decision that changes the teaching goal. (Commits at slice acceptance are standard, not
  per-commit approvals — see Commit convention.)
- **Orchestrator agent:** owns the loop, chooses the next slice from `PROGRESS.md` and
  `PLAN.md`, delegates only when useful, and runs the final consolidated verifier.
- **Subagents:** work on isolated, slice-scoped tasks and return summaries, changed files,
  verifier output, risks, and blockers. They do not mark slices done.
- **Verifier:** the live gate is the authority. Agent claims are not authority.

Every session ends by updating `PROGRESS.md` with:
- current slice
- exact next action
- done work
- verifier status
- blockers
- changed files
- handoff notes for the next agent or human

Per-slice loop:
1. Pick the next slice from `PLAN.md` and `PROGRESS.md`.
2. Gather local context before changing files.
3. Write the failing test, contract check, or security-verification case first.
4. Run it red and confirm it fails for the expected reason.
5. Implement the smallest change that should make it pass.
6. Run the live gate for the slice.
7. Mark the slice done in `PROGRESS.md` only when the live gate is green.
8. Commit the accepted slice locally (code + `PROGRESS.md`), then tear down the stack
   (`scripts/down.sh`) to reclaim disk. Do not push.

False-green guard: a slice is not done until its relevant live verifier passes in a run
you watched. No marking-by-inspection, no "unit tests passed so it works", and no
skipping the cross-component proof when the slice touches the platform boundary.

### Parallel service fan-out
Avoid sequential token-burning once the shared platform contract exists. The orchestrator
must prove the reusable pattern once, then fan out service work by default.

Sequential foundation:
1. Scaffold the BFF front-door and baseline harness.
2. Add `commerce-security-common` (JWT validation + `ScopeAuthorizer`).
3. Build the cart vertical slice as the template for JWT validation, scope checks, the
   owner-identity resource check (cart ownership is intrinsic), trace evidence, architecture
   checks, and no-browser-token proof. The catalog slice is the template for a capability-only
   write gate (`catalog:write` conferred by the merchant group, checked at gate 3).

After the cart slice is green, parallel fan-out is the default:
- **Catalog agent:** owns `services/catalog-service` and catalog UI/API integration.
- **Order agent:** owns `services/order-service` and order/checkout orchestration.
- **Payment agent:** owns `services/payment-service` and S2S payment authorization.
- **Frontend workflow agent:** owns ecommerce screens and TanStack Query/Router wiring that
  is not service-internal.
- **Harness/security agent:** owns `tests/security`, `verify-all.sh`, stable check catalog,
  service-health summaries, and architecture gates.
- **Persistence agent:** owns the later Postgres/Flyway/Spring Data JDBC slice after service
  APIs and domain boundaries are stable.

Parallel-agent rules:
- Each subagent gets an explicit write scope and must not edit shared contracts unless the
  orchestrator approves the change.
- Shared contracts include `commerce-security-common`, the Keycloak realm (groups/roles and the
  claim path), gateway routes, API endpoint shapes, `SEC-*` IDs, and harness output format.
- Subagents return summaries with changed files, verifier output, risks, and blockers.
- Subagents do not mark slices done and do not update `PROGRESS.md` independently.
- The orchestrator owns integration, conflict resolution, final `verify-all.sh`, and the
  single authoritative `PROGRESS.md` update.

### Non-negotiable invariants
Every slice must preserve these:
- **No browser tokens:** access and refresh tokens never reach the browser; the `id_token`
  never reaches browser JS, storage, SPA-readable JSON, SPA-visible cookies, or app logs.
  Only the server's logout→IdP redirect may carry `id_token_hint`.
- **Gateway is not business authz:** APISIX resolves sessions, strips unsafe headers,
  injects bearer, validates CSRF, and routes. It does not decide cart/order/catalog
  ownership.
- **Service gates stay explicit:** service JWT validation and scope/role checks remain separate
  gates. Catalog writes are gated by the `catalog:write` capability at gate 3; cart and order add
  an in-service owner-identity check.
- **Resource authorization stays near the domain:** application services orchestrate the scope
  check and the owner-identity check; domain objects own business invariants; controllers stay
  thin.
- **Fail closed:** missing/invalid tokens, unknown routes, missing capabilities, and validation
  failures deny by default.
- **Provider agnostic:** branch on standard OIDC concepts (`iss`, `aud`, scopes, roles/groups
  claims, discovery), never provider brand. Roles come from IdP group membership via a
  configurable claim path.
- **The application service is the authz authority:** for catalog the `catalog:write` capability
  is the whole check; for cart and order it makes an owner-identity check against the intrinsic
  `owner_sub`, and no Postgres column replaces that check. No `WHERE owner_id = ?` shortcut decides
  access to a *targeted* resource; an identity-scoped self-list (subject from the validated token)
  is scoped retrieval, not authorization.
- **Harness evidence stays in the harness:** use stable check IDs with purpose/command/
  expected-result/remediation, bounded/masked evidence, local/test-only fixtures,
  read-only defaults for mutating harness actions, actionable failure output, architecture
  gates, and service-health summaries in scripts/tests/`PROGRESS.md`.
- **No speculative infra:** production-only concerns stay documented hardening unless
  `PLAN.md` explicitly moves them into the local reference.

Future harness scripts are deferred until scaffold, compose, and `verify-all.sh` exist:
- `scripts/agent-init.sh`: idempotent stack startup, service-health summaries for
  Keycloak, APISIX, Valkey, and Postgres.
- `scripts/agent-loop.sh`: bounded loop around `${AGENT_CMD}`, verifier execution,
  red/green progress updates, and iteration cap.

The future driver defaults to a tool-neutral `AGENT_CMD`. It must not auto-commit or
auto-push. Passing work is recorded in `PROGRESS.md`; commits remain human-controlled.

## Per-module agent config
Each module ships its own `AGENTS.md` plus a sibling `CLAUDE.md` containing only `@AGENTS.md`
(the same dual pattern as root), so Codex and Claude both read it. Stack knowledge lives here,
not in Claude-only `.claude/skills`, because Codex must see it.

The split is additive, not duplicative:
- **Root `AGENTS.md`** owns everything shared: the invariants, the build method, the hard rules,
  commit convention, version pins, host-wide gotchas, and the Spring/Java conventions common to all
  backend services. A per-module file never restates these.
- **A module's `AGENTS.md`** adds only what is specific to that module: what it is and the gate(s)
  it owns, how to build/test it, its boundary rules, the `SEC-*` cases it proves, and its own gotchas.

Creating a module's `AGENTS.md` + `CLAUDE.md` stub is part of that module's scaffold
definition-of-done. Do not create them ahead of the module's directory. Modules that will get one:
`commerce-security-common`, `services/catalog-service`, `services/cart-service`,
`services/order-service`, `services/payment-service`, `auth-service`, `frontend`. (`api-gateway` is
APISIX/Lua config — add one only if it grows non-trivial; otherwise root covers it.)

Template:
```text
# AGENTS.md — <module> (<stack>)

Root AGENTS.md owns the shared invariants, build method, and hard rules. This file adds
only what is specific to <module>; it does not restate them.

## What this is
<one line> — gate(s) in the three-gate ladder it owns or exercises: <...>.

## Build & test (this module)
<commands — e.g. `cd <module> && ./mvnw clean test` + ArchUnit gate; or vitest + eslint
+ type-check for the frontend>

## Boundary rules
<module-specific only — e.g. validators live here not in services; controllers thin,
application services orchestrate the ladder; ScopeAuthorizer and the owner-identity check
called at the boundary>

## Security contract / SEC-* cases proven here
<the SEC-* IDs this module proves live>

## Gotchas
<module-unique only>
```
Plus a sibling `CLAUDE.md` containing only `@AGENTS.md`.

## Hard rules (carried from `oidc-reference`)
- **TDD, red→green, proven live.** Write the failing test, watch it fail for the *right
  reason*, implement, watch it pass. A live cross-component run is the proof; a unit pass
  in isolation is not. Never claim it works without a green run you watched.
- **Token boundary, precise wording:** access and refresh tokens never reach the browser;
  the `id_token` never reaches browser JS, storage, SPA-readable JSON, SPA-visible cookies,
  or app logs — only the server's logout→IdP redirect may carry `id_token_hint`. The live
  e2e (`assertNoBrowserTokens`) asserts it; preserve it.
- **Fail closed.** New error/validation paths deny by default (missing capability → deny;
  unknown route → deny; missing/invalid token → deny). Mirror `SecurityAudit` for new outcomes.
- **Resource authz lives near the domain.** Services are not anemic controllers — the
  domain owns invariants. Controllers are adapters; application services orchestrate the
  ladder; infrastructure hides persistence/authz clients. Keep it proportionate, not ceremony.
- **Provider-agnostic code; provider specifics in config.** Branch on standard OIDC
  (`iss`/`aud`/scopes/roles-or-groups claim path/discovery), never on the provider brand. Roles
  come from IdP group membership via a configurable claim path.
- **Don't fight the infra.** APISIX, Compose, Keycloak, Valkey, Postgres are swappable
  deployment details. Connection pooling, HA, mesh, observability, supply-chain pinning are
  **production-hardening** — disclose them in `docs/production-hardening.md`, don't bake
  them into the reference default.

## Commit convention
Plain, descriptive commit messages. **Do NOT add a `Co-Authored-By: Claude` trailer** (or
any AI attribution). **Standard at slice acceptance:** when a slice's live gate is green,
commit the slice locally (code + the accepted `PROGRESS.md`) and tear down the stack
(`scripts/down.sh`) to reclaim disk — no need to ask each time. **Never push** without the
human asking.

## Local-environment gotchas (same stack as `oidc-reference`)
Entries tagged `[→ <module>]` relocate to that module's `AGENTS.md` when the module is scaffolded;
untagged entries are host-wide and stay here.

- This Mac runs near-full disk; a full disk bricks Docker AND the Bash tool (ENOSPC).
  Check `df -h /System/Volumes/Data` before any stack build.
- APISIX cold-start is flaky on a loaded/old Docker (sometimes >240s to bind, ~10s warm).
  Prefer Compose health-gating (`--wait`/healthchecks); bring the stack up warm, then run
  against it; avoid rapid `down→up` churn.
- `[→ Java modules]` Run `mvnw clean test` before trusting a tally — surefire reports are NOT cleaned between
  runs, so a glob tally sweeps stale reports and invents phantom results (this bit
  `oidc-reference`). Cross-check counts against the surefire XML if a number looks off.
- `rg` (ripgrep) is a Claude shell shim invisible to `sh`. Don't `require_cmd rg` in POSIX
  verify scripts; expose a real `rg` via a `/tmp/rgbin` symlink for sh-based gates.
- Keycloak emits `aud` as a JSON **string** for one audience, an **array** for several —
  any audience validator must accept both shapes.
- `[→ commerce-security-common]` On any Spring Boot / Nimbus / spring-security bump: re-run the suites and specifically
  re-check multi-aud `azp` and JWS `typ` acceptance (`JWT` + `at+JWT`) — those live in
  library defaults that moved silently on the 4.1.0 GA bump in `oidc-reference`. Keep them
  enforced explicitly in code, not delegated to a default chain.
- `[→ commerce-security-common + catalog-service]` Roles/capabilities come from IdP group
  membership, carried in the token, and read from a configurable claim path (Keycloak
  `realm_access.roles` locally; Entra/Okta/Auth0/Cognito map the same way). Catalog writes are
  gated by the `catalog:write` capability at gate 3 (conferred by the merchant group) - there is
  no per-resource check. Cart and order check their intrinsic `owner_sub` in the application
  service (non-owner 404).

## Pointers
- `PLAN.md` — the build spec (architecture, three-gate ladder, roles via group membership,
  services, security-verification, build sequence).
- `../oidc-reference` — copy/adapt the BFF front-door + test harness from here; it's the
  proven base this repo extends.
