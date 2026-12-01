# oidc-service-reference progress

This is the cross-session handoff artifact for agents and humans. `PLAN.md` is the
product/build contract; `AGENTS.md` is the operating method. Update this file at the end
of every work session.

## Required handoff schema

Every session must leave these sections populated:
- `Current slice`: the active slice from `PLAN.md`.
- `Exact next action`: the next concrete action another agent should take.
- `Acceptance gate`: the verifier target from `PLAN.md`'s per-slice acceptance matrix.
- `Build checklist`: slice checklist, with only verified slices checked.
- `Verifier status`: last command(s), result, and whether the slice can advance.
- `Blockers`: missing dependencies, failing gates, unresolved decisions, or environment issues.
- `Session handoff`: short continuity note for Claude, Codex, subagents, or humans.
- `Parallel agents`: active subagents, ownership scopes, returned verifier output, and
  integration blockers once fan-out begins.
- `Session log`: append-only, timestamped chronology of what each session did — commits and
  non-commit events alike (boots, prunes, discoveries, gate results). Newest at the bottom;
  use local time from `date`.

## Current slice

Java review follow-up — ACCEPTED 2026-11-30 (local commit, not pushed). A whole-repo review with the
java-code-review rule pack (4 parallel reviewers) found 0 blocking issues. Fixed only the
security-relevant findings, per the human's scope ("this is a security reference"):
- `SessionIndexes` drain failure logged the raw index key (`sub_sessions:{sub}` / `idp_sid:{sid}`)
  and put it in the exception message. It now logs the index type plus `SecurityAudit.hashSid(key)`.
  Red first: `SessionIndexesTest.drainFailsClosedWhenConcurrentAddsNeverQuiesce` failed on the raw
  key in the exception message, then passed.
- 9 secret-sentinel/config tests that passed only by not throwing now assert
  `doesNotThrowAnyException()`; `warnsButPasses_underExplicitLocalProfile` also asserts the WARN line.
Dropped as out of scope: cart transaction around the catalog HTTP call, starter properties
validation, cart-clear logging, naming/style rules (TS05/TS08/JN02/SP08/LG01 default-config noise).
Verified, watched: `verify-all.sh` EXIT 0; live `SEC-BACKCHANNEL-LOGOUT` PASS (exercises
SessionIndexes).

Previous slice (historical):

Access matrix — ACCEPTED 2026-11-30 (local commit, not pushed). The 14 sample `SEC-*` checks proved
one example per attack; `SEC-ACCESS-MATRIX` now proves every reachable surface against every caller.
- `tests/security/access-matrix.tsv`: 132 cells (surface x caller), expected status written from the
  policy, not the code. 118 run live; 14 point at the unit/e2e test that covers them (allowed paths
  that would mutate seed data, and JWT claim checks that need an IdP-signed bad token).
- Runner `frontend/tests/e2e/access-matrix-live.spec.ts` (wrapper `tests/security/verify-access-matrix-live.sh`,
  wired into verify-live-all): real logins for alice/admin/merchant through the gateway, plus
  gateway-bypass calls via `docker compose exec order-service` (no/garbage/alg=none token, spoofed
  identity headers, right/wrong/probe client-credentials). Every body is checked for token material;
  a failed S2S mint fails the cell instead of silently becoming a no-token call.
- `HARNESS-ACCESS-MATRIX-COVERAGE` (`scripts/verify-access-matrix-coverage.sh`, in verify-all) fails
  when a controller mapping or APISIX route has no row. Red-proved by deleting rows.
- First live run: 10 mismatches, all wrong expectations, no security holes: forged sid on unsafe
  methods is 403 (CSRF, HMAC-bound to the real sid, runs before resolve); `/auth/login` and
  `/auth/step-up` need `return_to` (replaced with open-redirect cells: absolute and `//` URLs refused
  with 400); forged OAuth callback is 400; back-channel logout lives at `/backchannel-logout`
  (in-network only, no browser route).
Verified, watched: `verify-all.sh` EXIT 0; `verify-live-all.sh` EXIT 0 with
`SEC-ACCESS-MATRIX cells=132 live-pass=118 covered-elsewhere=14 fail=0`. An earlier full run hit
the known SEC-NON-COMMERCE-AUD flake; another failed only because the shell lacked
`TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE` (environment, not code).

Previous close-out (historical):

Session close-out 2026-11-29 — OIDC security review complete and PUSHED (origin/master = `db46a4a`).
The independent cold read's OIDC/OAuth findings are all fixed (Batches A–C + back-channel logout
check) or shown not to reproduce (audit IP: already mitigated by an APISIX default, now pinned).
Live battery is 15 `SEC-*` checks, all green in watched runs. A plain-English explainer written by a
fresh-context security reviewer is at `docs/idea-in-plain-english.md` (linked from README, "Start
here"). Human decisions this session: OIDC security only (eCommerce fixes parked in `git stash`);
infra/library version upgrades out of scope.

Previous slice detail (historical):

OIDC security fixes, Batch C — ACCEPTED 2026-11-29.
- User tokens must be obtained by the BFF client: `CommerceJwtValidator` pins the authorized party
  (`azp`, else `client_id`) to `*.oidc.allowed-clients` (default `commerce-auth`) in cart/catalog/order.
- RFC 6750 semantics on S2S: a valid token missing the service scope is 403 `insufficient_scope`
  (validator raises `AuthorizationDeniedException`; cart + payment filters map it); payment's
  in-service caller guard is 403, not 422 (`PaymentAuthorizationException` removed).
- Order 404/409 details bound the echoed id (CR/LF stripped, 32-char cap), matching cart.
- Gateway: anonymous catalog GETs strip `Cookie` (new `scrub-anonymous-read` block); Lua cookie
  parsing is first-wins (matches Java/SPA); `/auth/*` routes set `X-Forwarded-For: $remote_addr`.
- compose passes the per-service `*_DATASOURCE_{USERNAME,PASSWORD}` to postgres
  (`HARNESS-POSTGRES-ROLE-CREDS-LOCKSTEP` in verify-all).
- New live check `SEC-AUDIT-IP-FROM-GATEWAY` (`tests/security/verify-gateway-security-live.sh`,
  `gateway-security-cases.tsv`), wired into verify-live-all.
Finding correction (audit IP): the reviewer's "audit IP is spoofable" did NOT reproduce through the
gateway. auth-service alone does trust the leftmost XFF (direct in-container probe audited the forged
address), but APISIX 3.16 already clears client `X-Forwarded-*` when no `trusted_addresses` are set
(`handle_x_forwarded_headers`). The explicit override + live check pin that property for the APISIX
3.21 upgrade; the check could not be shown red against the previous config because the default
already protects it.
Verified, watched: red-first for every code change; `verify-all.sh` EXIT 0; `verify-live-all.sh` EXIT
0 (second run — first run hit a one-off `SEC-NON-COMMERCE-AUD` Playwright "execution context
destroyed" right after the harness restarted APISIX; the case then passed 3/3 standalone and in the
full rerun); browser E2E 16 passed / 2 skipped / 0 failed.
Follow-ups: harden `cart-live.spec.ts` SEC-NON-COMMERCE-AUD to wait for the SPA to settle before
`apiFetch` (navigation race after APISIX restart). Version upgrades (APISIX 3.21, Postgres 19) are
deliberately NOT pursued (human decision 2026-11-29: they do not strengthen the OIDC teaching proof).
Out of scope (human-directed): eCommerce correctness findings (parked in `git stash`).

Earlier slice (historical):

OIDC security fixes, Batch B — ACCEPTED 2026-11-29.
- Token `sub` is Keycloak's immutable user id: realm `profile` scope uses `oidc-sub-mapper` (the
  `commerce_sub` attribute mapper and attributes are gone); seeded user ids are pinned
  (alice `a11ce000-0000-4000-8000-000000000001`, admin `ad314000-...-0002`, merchant
  `3e5c4a47-...-0003`). Cart V2 / order V4 migrations re-own the alice seed rows (V1 untouched for
  checksum stability). Realm smoke test fails if any mapper writes onto `sub`.
- Roles and scopes are separate grants: `CommercePrincipal.roles()` + `ScopeAuthorizer.requireRole`;
  catalog writes use `requireRole("catalog:write")`; a same-named scope is denied.
Verified, watched: red-first; `verify-all.sh` EXIT 0; `verify-live-all.sh` EXIT 0; browser E2E 16
passed / 2 skipped / 0 failed; DB shows V2/V4 applied and seed rows owned by alice's user id.
Next: Batch C — azp pinned to the BFF client, audit-IP XFF overwrite at the gateway, catalog anonymous
routes strip Cookie, Lua cookie first-wins, Postgres role credentials lockstep, bounded order 404
echo, S2S missing scope -> 403.

Earlier slice (historical):

OIDC security fixes, Batch A — ACCEPTED 2026-11-28. From an independent four-reviewer cold read
(human-directed scope: OIDC/OAuth security only; eCommerce correctness findings such as the cart
version-guarded clear are parked in `git stash` and out of scope).
- Logout with a just-rotated sid now follows `rotated:{old}` to the live successor and runs the full
  CSRF-checked logout (previously the rotated session survived "Sign out").
- A new login/step-up deletes the session behind the sid the browser presented (session fixation /
  stale `auth_time`).
- `logout_hint` (server-side id_token copy, read only for an already-dead session) is capped at the
  idle window instead of the 8 h absolute lifetime; `idp_sid`/`sub_sessions` keep the absolute TTL.
  Deliberately kept: a logout just after idle expiry still sends `id_token_hint`.
- `SecretSentinel.requireHttps`: outside local profiles every credential-bearing or trusted outbound
  URI must be https (order token/snapshot/clear/authorize URIs, cart catalog price source).
- New JWT edge-case tests (alg=none, HS256 keyed with the RSA public key, missing typ, future nbf,
  missing sub); they exposed that a blank `sub` was accepted — `CommerceJwtValidator` now rejects it.
Verified, watched: red-first for every behavior change; `verify-all.sh` EXIT 0; `verify-live-all.sh`
EXIT 0 (all SEC gates); full browser E2E 16 passed / 2 skipped / 0 failed.
Next: Batch B — `sub` from Keycloak's immutable user id (replace the `commerce_sub` attribute mapper)
and separate roles from scopes (`requireRole("catalog:write")`).

Earlier slice (historical):

Infra-image upgrade slice (low-risk batch) — ACCEPTED 2026-11-28. Human-directed after a registry
check (Docker Hub + quay.io, 2026-11-28) found every infra pin behind. Bumped: Keycloak `26.6.3` ->
`26.8.2` (both compose files), Valkey `9.1.0` -> `9.2.1`, Postgres `18.4` -> `18.7` (same major, so
existing volumes stay readable), and the five service Dockerfiles moved from floating
`eclipse-temurin:26-{jdk,jre}-jammy` to exact `26.0.2.1_1-{jdk,jre}-jammy`. Testcontainers image
strings, the `PLAN.md` version table (new Temurin row + upgrade note), and the
`docs/production-hardening.md` base-image section were updated in lockstep. `verify-all.sh` pin
checks were written red first (`FAIL HARNESS-PIN-KEYCLOAK`) and gained `HARNESS-PIN-TEMURIN` plus a
check on `authorization-server/compose.yaml`.

Deliberately deferred to their own slices: APISIX `3.16.0` -> `3.21.0-debian` (5 minors; the custom
`bff-session.lua` plugin is the risk) and Postgres 19 (major; needs volume recreate and a
Flyway/JDBC compatibility check).

Verified, watched 2026-11-28: `sh scripts/verify-all.sh` EXIT 0 (all reactor + auth-service tests,
0 failures/0 skipped, Testcontainers on postgres:18.7/valkey:9.2.1); cold
`sh scripts/verify-live-all.sh` EXIT 0 (`SEC-NO-BROWSER-TOKENS`, all 5 cart cases,
`SEC-CATALOG-ANONYMOUS-READ-ONLY` incl. merchant write via the group-conferred `catalog:write`, all
order/payment cases incl. checkout replay/collision). Running containers confirmed on the new images
(Keycloak 26.8.2, postgres 18.7, valkey 9.2.1, services on Java 26.0.2.1). This live run also covers
the three 2026-07-06 commits that had no watched live run.

Prior slice (historical):

Option A — remove SpiceDB; roles via IdP group membership -> claim (Entra/Okta/Auth0/Cognito analog)
— COMMITTED 2026-07-02/03 (commits `8df5d27` removal, `95e8a4c` group-roles core). Human-directed,
after the "why is SpiceDB here at all?" review: for this app's actual needs, coarse roles belong in
the IdP as group-conferred token claims, not in a Zanzibar engine. SpiceDB is **removed entirely**;
the ladder is now **three gates** (gateway session -> service JWT -> scope/role).

- **SpiceDB gone**: 10 gate-4 classes deleted from `commerce-security-common` (ResourceAuthorizer,
  AuthorizationClient, SpiceDb/InMemory clients, ResourceRef/SubjectRef/Permission/Relationship,
  AuthorizationDecision/Unavailable); `DecisionTrace` keeps `scope()` + a new string-only `owner()`
  factory. compose loses the spicedb + spicedb-migrate services, all `*_SPICEDB_*` env, and the
  spicedb depends_on; postgres-init drops `spicedb_db`; the `authorization-service/` dir and the
  `verify-spicedb-*`/`verify-cart-spicedb-live` scripts are deleted; verify-architecture/verify-all/
  up.sh scrubbed. authzed + grpc deps removed.
- **Roles via group membership**: Keycloak `/merchants` group -> `catalog:write` realm role; the
  merchant is in the group with NO direct `catalog:write` (capability flows ONLY through membership);
  `catalog:write` removed from requestable scopes so it never appears in the `scope` claim.
  `CommerceJwtValidator` reads roles from a configurable claim path (default `realm_access.roles`) and
  merges them with `scope` into one authority set, so `hasScope("catalog:write")` treats a
  group-conferred role identically. The path is the only per-IdP seam (Keycloak `realm_access.roles`,
  Entra `roles`/`groups`, Okta `groups`, Cognito `cognito:groups`, Auth0 namespaced) - documented.
- **SEC/docs**: catalog keeps `SEC-CATALOG-ANONYMOUS-READ-ONLY` (non-merchant write now denied at the
  scope gate); SpiceDB SEC cases removed. Docs/AGENTS/PLAN reframed to three gates + group-based
  roles (stranger re-read, em-dash clean). Prior full SpiceDB/ReBAC reference preserved at git tag
  `spicedb-rebac-reference`.

Verification: **offline authoritative-green** (full reactor clean test all 7 modules,
`verify-architecture`, static checks) AND **full live-green, watched, 2026-07-03**:
`LIVE_ALL_SKIP_UP=1 sh scripts/verify-live-all.sh` EXIT 0 — cart 5/5, catalog 3/3 (merchant 201 via
the group-conferred scope, alice 403 at the scope gate, anonymous read-only), payment 3, checkout
idempotent-replay + collision — plus the full browser battery (auth/cart-live/catalog-live/
checkout-live/order-live) 11 passed / 2 scenario-skipped / 0 failed. Keycloak token evidence holds
(merchant `catalog:write` in `realm_access.roles`, NOT in `scope`; alice has neither).

The prior "login flake" was **root-caused (via a Playwright failure trace) to TWO deterministic
harness bugs, not the environment** — both fixed this session:
1. **Per-case Vite cold-boot.** The SEC harnesses invoke `playwright test --grep` once PER case;
   with `reuseExistingServer` (E2E_FULL_STACK=1) and no standing dev server, each invocation
   cold-booted its own Vite. On a loaded host one boot randomly exceeded Playwright's 30s page-setup
   timeout ("Test timeout … while setting up page"), failing a different case each run. Fix:
   `scripts/verify-live-all.sh` now boots ONE persistent Vite for the whole battery (every per-case
   run reuses :5173 — matching `e2e-auth.sh`). Cart cases went 15-25s → ~2s.
2. **Stale `catalog:write` in the cart harness scope baseline.** `verify-cart-security-live.sh`
   `DEFAULT_SCOPES` (used by its EXIT-trap auth-service restore) still listed `catalog:write` —
   a pre-option-A leftover. After option A `catalog:write` is a realm role via the `/merchants`
   group (merged from `realm_access.roles`), NOT a client scope, so requesting it at login made
   Keycloak reject the authorize with `invalid_scope`, bouncing the browser back to "/" and breaking
   every `loginAs` (catalog/checkout/order) after the cart harness ran. The trace showed the
   authorize URL carrying `catalog:write`. Fix: removed it from `DEFAULT_SCOPES` (now lockstep with
   the compose / application.yml `OIDC_SCOPES` defaults). If login 400s with "Invalid scopes …
   catalog:write" again, some `OIDC_SCOPES` override re-added it — that list must stay
   catalog:write-free.

Note: the catalog merchant-write case is not self-cleaning (leaves SKU `merchant-live-product`), so
running catalog twice without clearing collides (409). Clear it between full runs:
`docker compose exec -T postgres psql -U commerce -d catalog_db -c "DELETE FROM products WHERE sku
LIKE '%merchant-live-product%'"`.

Authz doctrine coherence pass: "ReBAC only where genuinely relational (store management)" —
ACCEPTED + COMMITTED 2026-07-02 (commits `92ab9f7` code, `ceb3bf7` docs, `23c0d3e` SEC harness).
Human-directed. The repo's framing moved OFF "SpiceDB four-gate ReBAC is the centerpiece" to the
honest end of the doctrine developed with the human: **one decision point, three homes for a fact** —
RBAC = JWT scopes (gate 3); ReBAC = SpiceDB, used in exactly ONE place (catalog `store#manage`, the
one genuinely relational access); intrinsic ownership (cart AND order) = an `owner_sub` data
attribute checked in the application service, non-owner = 404. See the memory note
`authz-doctrine-rebac-only-when-relational`.

- Cart joined order as intrinsic-ownership: cart-service dropped `ResourceAuthorizer`/SpiceDB,
  dynamic provisioning, the cart SpiceDB client/config/preshared-key guard, and the cart test
  fixtures; getCart/removeItem are owner-identity (non-owner 404), addItem sets `owner_sub` on first
  add. order-service checkout dropped its last SpiceDB use (the cart#read gate — the by-subject cart
  lookup is the authorization), so order-service now has no SpiceDB dependency at all.
- Schema/seed: only `user` + `store` remain (no cart, no order). `InMemoryAuthorizationClient` lost
  its cart branch. `verify-spicedb-static` now asserts cart/order are NOT in the schema and no
  cart/order tuples are seeded; `verify-architecture` asserts only catalog imports `ResourceAuthorizer`
  and cart/order do NOT.
- SEC harness relocated: cart keeps the gateway/token-boundary cases + `SEC-CART-OWNER-ISOLATION`
  (non-owner GET → 404); catalog now hosts the ReBAC proofs `SEC-SPICEDB-UNAVAILABLE` and
  `SEC-RELATIONSHIP-REMOVAL-IMMEDIATE` (plus the existing anonymous-read-only/merchant-write). Note:
  SpiceDB-down on catalog write is 403 ("authorization unavailable"), not 503 (ResourceAuthorizer
  maps unavailable → denial).
- Docs/AGENTS/PLAN reframed end-to-end (stranger re-read), em-dash-clean.

Verified: full reactor clean test (all 7 modules), `verify-spicedb-static`, `verify-architecture`,
then my own `verify-live-all` EXIT 0 (all SEC gates green) and browser E2E 12 passed / 5 skipped
(scenario-gated) / 0 failed. Sibling context: the earlier "world-class publish?" review concluded the
OIDC/BFF token boundary is the strongest, most-proven part; this pass removed the cart-vs-order
SpiceDB inconsistency that was the one visible seam a senior reviewer would catch.

SpiceDB LookupResources + persistent datastore + Zookie consistency — ACCEPTED + COMMITTED + PUSHED
2026-07-01 (commits `83f3bb5` + `a405414`, pushed to origin/master; stack torn down after acceptance).
Human-directed platform hardening (from the "Head of Eng" review punch-list). Two slices:

**Slice 1 — persistent Postgres datastore** (commit `83f3bb5`). SpiceDB moved off
`--datastore-engine=memory` (wiped on every restart, forcing a reseed) onto the Postgres we already
run: new `spicedb_db`, a one-shot `spicedb-migrate` service (`datastore migrate head`) that `spicedb`
waits on via `service_completed_successfully`. Proven: wrote a relationship, restarted the container,
the check still returned HAS_PERMISSION with the row in `spicedb_db.relation_tuple`. The
reseed-after-restart harness pain is gone.

**Slice 2 — LookupResources for list authz + Zookie read-your-writes.** Replaces the fetch-then-
filter-per-row scan in `listOrders` (the source of every cursor/scan/cap/resume bug in the prior
reviews) with SpiceDB `LookupResources`:
- `commerce-security-common`: new `ReadConsistency` enum (FULLY_CONSISTENT / READ_YOUR_WRITES /
  MINIMIZE_LATENCY); `AuthorizationClient.lookupResources` + consistency-aware `check` (both defaulted
  so cart/catalog/payment are untouched); `SpiceDbAuthorizationClient` maps the requirement to a
  SpiceDB `Consistency`, keeps an in-memory high-water ZedToken (advanced on every write) for
  `at_least_as_fresh`, and streams `LookupResources`; `InMemoryAuthorizationClient.lookupResources`
  over its grant set; `ResourceAuthorizer.lookupAllowedResourceIds` (fail-closed, one bounded trace).
- Schema: added `order#owned = owner` — an owner-only list permission so a support agent's history
  (LookupResources on `owned`) does NOT enumerate orders they merely support-read; `read` stays
  `owner + support` for `getOrder`.
- `order-service`: `listOrders` now does one `LookupResources(order, owned, READ_YOUR_WRITES)` then
  keyset-pages the allowed ids in Postgres (`findPageByIdsDesc`, `id IN (:ids) ... ORDER BY id DESC`).
  The scan loop, `MAX_SCAN_BATCHES`, and resume cursor are deleted. READ_YOUR_WRITES makes a
  just-placed order appear immediately (the checkout owner-write advances the high-water ZedToken).
  Point read/cancel keep per-request `Check` (fully_consistent). owner_sub is no longer used for
  authorization (SpiceDB owns the set).

Verified: commerce-security-common 15 offline + 4 live (incl. live `lookupResources` +
read-your-writes); order-service 64 (rewritten list tests: lookup-not-per-row, owner-only history,
keyset pagination, orphan-row omitted, empty, fail-closed); `verify-live-all.sh` 19 SEC gates green
against the new path; full browser E2E (auth/cart/catalog/checkout/order) green — checkout→/orders
exercises LookupResources + read-your-writes live. AGENTS.md locked ReBAC decision revised
(supersedes "`fully_consistent` everywhere"). Not done (documented hardening): the high-water ZedToken
is in-memory per instance (a multi-instance deploy would persist/share it).

Code-review fixes (Vercel React pass + pagination-scan hardening) — ACCEPTED + COMMITTED + PUSHED
2026-07-01. Two review passes on top of the second-pass work below:

**A. Vercel React best-practices pass** (commit `cdc33fd`). Ran `/code-review` against the
`react-best-practices` skill (vercel-labs/agent-skills). 24 raw candidates → 7 fixed after verify
(waterfall/Suspense candidates REFUTED because both `/orders` and `/orders/$orderId` loaders already
`Promise.all` order+catalog; `useTransition`-for-load-more REFUTED because `queryClient.fetchQuery`
is imperative, outside React's scheduler; `@/auth` bundle-bloat REFUTED by tree-shaking):
1. `OrderHistoryRoute` — `isLoadingMoreRef` guards `handleLoadMore` against a double-click race
   (synchronous ref read/write is not subject to React batching, so the stale-closure guard bypass
   is closed).
2. `CartView` — `nameByProductId` Map wrapped in `useMemo([catalogProducts])`.
3. `AppShell` — `itemCount` reduce wrapped in `useMemo([cart.data])` (also drops the `?? []`
   per-render allocation on background refetches).
4. `MerchantCatalogRoute` — two sequential `invalidateQueries` awaits replaced with `Promise.all`.
5. `commerce.ts` — `CURRENCY_CODE_RE` hoisted to module scope (rule 7.10).
6. `QuickAddToCart` — `.some()` + `.map()` double-scan replaced with `findIndex` + single `.map()`.
   (Frontend 72/72 green.)

**B. Pagination scan-cap DoS + resume-cursor** (commits `8a3ac5f`, `a38ac57`). Reviewing Codex's
`c7d5b73` (scan-past-denied loop) surfaced an unbounded-scan vector: a bulk SpiceDB revocation
(all rows denied) turned one `GET /api/orders` into O(N/pageSize) DB queries. Fixed in two steps:
1. `8a3ac5f` — cap the scan at `MAX_SCAN_BATCHES=10` (for-loop bound). At the cap the service
   returns what it collected. Added `list_orders_scan_cap_limits_db_queries_when_many_rows_are_denied`.
2. `a38ac57` — a `/code-review` of `8a3ac5f` caught that the cap made `nextCursor=null` on a
   cap-hit, indistinguishable from true exhaustion, so a user's own allowed orders beyond a denied
   block larger than the scan window became **unreachable**. Fix: `nextCursor==null` now means ONLY
   true exhaustion; a cap-hit with rows still unscanned emits a resume cursor from the last SCANNED
   row (`scanAfterId`, owner_sub-narrowed so no cross-subject id leaks). Added
   `list_orders_resume_cursor_reaches_allowed_order_beyond_a_denied_block` (allowed order behind 20
   denied rows is reached via the resume cursor on the second call) and tightened the cap test to
   exactly 20 SpiceDB checks + a non-null resume cursor.

Not actioned (non-critical, noted): per-request cost still scales with page size (~1010 checks at
maxPageSize=100 — bounded, acceptable); `MAX_SCAN_BATCHES` could be promoted to `OrderProperties`
typed config (altitude/convention). Verified: order-service 68/68; full browser E2E 10 passed / 8
skipped (harness-controlled); `verify-live-all.sh` EXIT 0 (19 SEC gates green).

Code-review security fixes (second pass) — ACCEPTED + COMMITTED 2026-06-30. A `/code-review` run
on `git diff 2e7b690...HEAD` (order-history + merchant catalog + catalog-card quick-add, commits
51d39e3 through ad2e750) surfaced 10 findings; all 10 fixed and live E2E verified. A follow-up
pull on 2026-06-30 added commits `251de17` and `cdc33fd`; Codex found and fixed one remaining
order-history cursor edge: same-owner SpiceDB-denied rows no longer leak into cursors, do not
truncate older allowed orders, and do not suppress a cursor when another allowed order remains.

**Backend (order-service)**
1. **Cursor encodes last *allowed* id, not last fetched row** — `listOrders` now builds `nextCursor`
   after `filterAllowed` using the last SpiceDB-granted item's id. Prevents leaking denied resource
   ids through the cursor.
2. **No cursor when items empty** — `nextCursor` is only emitted when `!items.isEmpty()`. Prevents
   an infinite empty-page loop when all candidates in a page are SpiceDB-denied.
3. **Jackson `non_null` serialization** — `spring.jackson.default-property-inclusion: non_null` added
   to `application.yml` so `nextCursor` is omitted (not `null`) on the last page.
4. **YAML duplicate `spring:` key merged** — three separate `spring:` blocks collapsed into one to
   prevent SnakeYAML `DuplicateKeyException` that caused container exit(1).
5. **Invariant proof tests restored** — two new `OrderApplicationServiceTest` cases:
   `list_orders_cursor_encodes_last_allowed_item_not_last_fetched_row` and
   `list_orders_does_not_emit_cursor_when_all_candidates_spicedb_denied`.

**Frontend**
6. **`isOrderList` null branch removed** — validator now rejects `nextCursor: null`; backend must
   omit the field. Test updated to assert null is rejected.
7. **`handleLoadMore` silent failure fixed** — `try/finally` with no catch replaced with
   `try/catch/finally`; `loadMoreError` state surfaces network errors via `role="alert"`.
8. **`hasMorePages` inconsistency removed** — `hasMorePages` const (used `!nextCursor`, truthy)
   removed; all checks use `nextCursor !== undefined` (strict).
9. **Memoized derived data** — `allPages`, `orders`, `nameByProductId` wrapped in `useMemo`;
   aligns with Vercel React skills (costly logic memoized, not re-computed on every render).
10. **Module-level `Intl.DateTimeFormat` cache** — `orderDateFormatter` hoisted to module scope
    (same pattern as `Intl.NumberFormat` in `commerce.ts`); prevents allocating a new formatter
    per render.

Previously committed code-review pass (2026-06-29/30, commit 2e7b690 + ESLint fix) on
`origin/master~8...HEAD` surfaced 10 findings including:
- SpiceDB-before-Postgres fail-closed ordering
- Order-history `owner_sub` cursor-window narrowing
- Cursor/hasMore N+1 fix and `listOrders` owner predicate
- Wire rename, batch parallelization, load-more UX, catalog prefetch, React key uniqueness

1. **SpiceDB-before-Postgres (fail-closed ordering)** — `completeClaimedCheckout` now writes the
   SpiceDB `order#owner` relationship BEFORE the `@Transactional` Postgres commit, so a SpiceDB
   outage throws before the order is persisted (no orphaned unreachable orders).
2. **Order-history cursor leak closed** — `GET /api/orders` is current-user order history, not a
   global support search. `owner_sub` narrows the candidate cursor window so `nextCursor` cannot
   encode another user's denied order id; SpiceDB `filterAllowed` still gates every candidate row,
   so the database predicate is not authorization.
3. **Cursor encodes last fetched candidate row** — `listOrders` cursor encodes the last fetched
   current-subject candidate id (`window.get(window.size()-1)`), not the last SpiceDB-allowed id,
   so pagination advances correctly past a page of fully-denied same-owner rows without exposing
   unrelated resource ids.
4. **Cursor non-null when `hasMore`** — cursor emitted whenever `hasMore=true` and `lastFetchedId`
   is non-null, regardless of how many rows passed SpiceDB, so clients can always advance.
5. **`OrderListResponse` wire rename** — `List<OrderResponse> orders` → `List<OrderResponse> items`
   to match the locked AGENTS.md convention (list endpoints return `items` + `nextCursor`).
6. **N+1 parallelized** — `ResourceAuthorizer` gained a batch `filterAllowed(principal,
   List<ResourceRef>, permission)` using virtual threads (`Executors.newVirtualThreadPerTaskExecutor`)
   to issue all N SpiceDB checks concurrently. `listOrders` calls the batch method once.
7. **`OrderPage.orders` → `.items` in frontend** — `commerce.ts` `OrderPage` type, `fetchOrders`,
   `isOrderList`, and all callers updated.
8. **Paginated load-more UX** — `OrderHistoryRoute` rewired to `useSuspenseQuery` (+ loader prefetch)
   for both orders and catalog; `useState` accumulates extra pages; "Load more orders" button
   replaces the static "More orders are available." paragraph.
9. **Catalog prefetched for order routes** — both `/orders` and `/orders/$orderId` loaders now
   `Promise.all([primary, catalogQueryOptions()])` so `useSuspenseQuery(catalogQueryOptions())`
   in the component finds a warm cache.
10. **React key uniqueness** — order line key changed from `key={line.productId}` to
    `key={\`${order.id}-${line.productId}\`}` / `key={\`${line.productId}-${idx}\`}`.
11. **ESLint: unused `KEYCLOAK_AUTH_RE` imports** — removed from `auth.spec.ts`,
    `cart-live.spec.ts`, `catalog-live.spec.ts`, `order-live.spec.ts` (4 files, pre-existing lint
    errors surfaced by `verify-frontend.sh`).
12. **Order-history null cursor accepted** — frontend `fetchOrders` accepts backend
    `nextCursor: null` on the last page and normalizes it away.

New tests added (order-service):
- `list_orders_uses_owner_candidate_filter_then_spicedb_gate`
- `list_orders_is_current_user_history_not_global_support_search`
- `checkout_spicedb_failure_before_postgres_persist_does_not_commit_order`
- `list_orders_cursor_does_not_expose_other_subject_order_ids`

Cart-line productId + catalog name resolution (end-to-end) — ACCEPTED + PUSHED 2026-06-28 (commit
9e82829). Codex extended the cart-name follow-up across the boundary: cart-service CartResponse.Item now
exposes a first-class `productId` field (was only the id echo; CartWebErrorHandlingTest asserts it), and
the FE consumes it robustly — CartItem gains `productId`, a WireCart/normalizeCart layer derives
`productId ?? id` (accepts both old and new wire shapes), and BOTH the cart (CartView) and the
order-confirmation (OrderRoute) screens resolve each line's display name by joining `productId` against
the catalog the SPA already fetches, falling back to name/id. Supersedes the FE-only join (b86ddbd).
Validated by a full rerun after a Docker brick recovery (see 2026-06-28 session log): pnpm verify 63,
root reactor module tests (all 6 modules, Testcontainers), verify-all offline gate, and the live battery
(verify-live-all 17 SEC + checkout-live resolved-name + SEC-NO-BROWSER-TOKENS) — all green.

Cart line name resolution — ACCEPTED 2026-06-23. Closes the cart-name follow-up from the checkout
slice: CartView's CartItemList now resolves each line's display name by joining the cart item's product
id against the catalog the SPA already fetches (useQuery(catalogQueryOptions)), falling back to the id
echo — so the cart shows "Starter Mug", not the productId TSID. FE-only (no cart->catalog backend
dependency; the cart-service id-echo TODO stands but is masked at the FE). Proven: a CartView component
test (red->green) + pnpm verify 63; live checkout-live now asserts the resolved name and verify-live-all
stays 17/17 SEC (no regression from CartView fetching the catalog on /cart).

Checkout + cart-mutation React 19 Actions — ACCEPTED + PUSHED 2026-06-22. A human-directed FE slice
built TDD (failing e2e first). Add-to-cart on the product detail page (useActionState Action + a
min-1 quantity stepper + an optimistic header cart badge via queryClient.setQueryData), a /cart
checkout form (postal code + payment select; a "Place order" Action minting a crypto.randomUUID()
Idempotency-Key) -> POST /api/orders/checkout -> a new lazy /orders/$orderId confirmation route, plus a
per-line Remove Action. All mutations + the order read go through callApi (CSRF + 401->login
inherited); two genuine useOptimistic uses; React Compiler (no manual memo). New commerce.ts Order
types/validators + addCartItem/removeCartItem/placeOrder/fetchOrder and orderQueryOptions. Proven by a
mocked e2e (tests/e2e/checkout.spec.ts) red->green and a self-cleaning live four-gate e2e
(tests/e2e/checkout-live.spec.ts): login -> add (gates 2/3/4) -> checkout (order->payment S2S +
idempotency) -> confirmation, ending by emptying alice's cart (checkout reads but does NOT clear it, and
cart-live needs alice's cart empty). Full acceptance green: verify-live-all 17 SEC + checkout-live +
pnpm verify 62 + ARCH-FE-TOKEN-BOUNDARY. The live run surfaced a PRE-EXISTING gap (not a regression):
the cart line echoes the productId as its display name (CartResponse.Item has a TODO to resolve the
catalog name now that catalog is wired; the cart domain stores only productId/qty/price). Resolving the
cart line name (FE catalog-join or backend) is the recommended next follow-up.

Frontend modernization + live-battery hardening — ACCEPTED + PUSHED 2026-06-22 (commits d9fe023,
6e31f0e, 1e66e7a, 858f932). A human-directed slice beyond the PLAN build order. The React SPA was
re-architected to TanStack Router (code-based, loaders + ensureQueryData, lazy routes, defaultPreload
"intent") + TanStack Query (queryOptions factories, useSuspenseQuery, single QueryClient), shadcn/Radix
+ Tailwind v4 screens (catalog grid, product detail, cart), the React Compiler (via
@rolldown/plugin-babel + reactCompilerPreset target 19 — manual memo removed), and React 19 Actions
(useActionState sign-out); plus docs/frontend-bff-oidc-practices.md cataloguing the BFF/OIDC practices
the SPA proves, and the Playwright e2e rewritten to the new routes (all 15 SEC-* titles +
assertNoBrowserTokens preserved). The token boundary held (architecture.test.ts +
eslint-boundary.test.ts + ARCH-FE-TOKEN-BOUNDARY green). The live battery then caught TWO real
regressions the unit/static gates could not, both fixed + re-verified live: (1) the SecretSentinel boot
guard (from 6b9905d) aborted cart-service under the cart live harness's `test-fixture` profile, which
was missing from the local-profile allow-list (fixed 6e31f0e); (2) the FE catalog model (carried from
the old App.tsx) required `description` and lowercase inventoryStatus, but the catalog API has no
`description` and serializes the UPPERCASE enum, so every live product failed validation ("Catalog
response had an unexpected shape", fixed 1e66e7a). Plus two backend follow-ups the battery surfaced:
catalog-service now maps a duplicate SKU to 409 (was 500) and the catalog live harness cleans up its
test products (fixed 858f932). Full live battery green end-to-end: `sh scripts/verify-live-all.sh` EXIT
0, all 17 SEC-* + every Playwright spec, on a pristine DB after freeing host disk (prune --volumes ->
TRIM 4.2 -> 8.1 GiB).

Boot4-inspired hardening + RFC 9457 filter unification — ACCEPTED + PUSHED 2026-06-21 (commits
40f2170, 60ce1e5). After the PLAN build order completed, a quality pass mined `../boot4-reference`: a
shared `commerce-web-starter` (auto-configured RFC 9457 GlobalExceptionHandler, TsidGenerator, keyset
CursorPaginator, TraceIdFilter, sealed ApiException hierarchy, ProblemDetailWriter) adopted by all four
services; TSID storage ids; `@Version` optimistic locking (cart threads the version through the domain;
order reload-converge for recover-forward; payment insert-only); catalog cursor pagination (default 20,
capped); typed validated `@ConfigurationProperties` + fail-closed SpiceDB preshared-key; order S2S
connect/read timeouts + transient-only retry + datasource-proxy N+1 guard; payment status enum; catalog
PATCH->PUT; full repository Testcontainers coverage + full endpoint RFC 9457 test coverage; filter-401s
emit the full RFC 9457 shape. Full acceptance green (verify-all + verify-live-all 17 SEC + verify-frontend).

Complete platform verification — COMPLETE. The one-command live orchestrator exists and
is green. `SEC-SPICEDB-UNAVAILABLE` is accepted as a live cart gate, and
`SEC-SECURITY-TRACE-EVIDENCE` is now accepted as harness-only Security Trace evidence:
watched runs proved APISIX propagates a bounded `X-Trace-Id`, the local cart fixture
evidence stays behind the `test-fixture` profile, and the evidence shows gateway
session/JWT proof plus separate scope and SpiceDB resource traces without token material.

Postgres persistence — ACCEPTED 2026-06-20 13:50 PDT. Catalog, cart, order, and payment
now use local Postgres with Flyway migrations and Spring Data JDBC repositories. Order
idempotency is Postgres-backed with an insert-only claim, nullable `order_id`, and
transactional persist+link before the post-commit SpiceDB order-owner write. The watched
live re-gates are green for cart, catalog, and order/payment, so Postgres did not replace
the four-gate ladder.

Order/payment vertical slice — ACCEPTED 2026-06-20 09:05 PDT (live SEC gate green: all
five `SEC-PAYMENT-*` / `SEC-CHECKOUT-*` cases passed in a watched run).

Scaffold from `../oidc-reference` is DONE and accepted (2026-06-17 18:15): stack boots
healthy and `SEC-NO-BROWSER-TOKENS` passed live. Authorization substrate is DONE and
accepted (2026-06-17 22:10): SpiceDB starts, schema loads, seed relationships apply,
fake-vs-real adapter contract passes, and unavailable SpiceDB denies through
`ResourceAuthorizer`. Cart is now accepted: the cart UI and cart-service run through APISIX,
the JWT/scope/SpiceDB gates are explicit, all cart `SEC-*` cases passed live, and the
no-browser-token guard remains green. Dynamic ownership is accepted: first add resolves the
cart by current subject, generates the cart id server-side, writes `cart:{id}#owner@user:{sub}`
through `ResourceAuthorizer`, then persists; later reads/writes use the normal fully
consistent SpiceDB gate-4 check.

Catalog is accepted (2026-06-20 07:35 PDT): anonymous reads work through APISIX without a
bearer token, anonymous writes deny, authenticated non-merchant writes deny, and merchant
writes succeed only through `catalog:write` plus SpiceDB `store:main#manage`.

## Exact next action

2026-11-30: access matrix accepted and committed locally; push only when the human asks. Nothing
else in flight; the 2026-11-29 options below still stand.

2026-11-29 close-out: nothing is in flight. If work resumes, pick ONE of (human to choose):
1. Harden `frontend/tests/e2e/cart-live.spec.ts` SEC-NON-COMMERCE-AUD to wait for the SPA to settle
   before `apiFetch` (one-off flake right after the harness restarts APISIX).
2. Unify the 403 problem slug (`insufficient-scope` from S2S filters vs `authorization-denied` from
   the global handler) — a small behavior change, not done.
3. `AGENTS.md` "four primitives" wording for `commerce-security-common` is stale (module also holds
   `ServiceJwtValidator`/`ServicePrincipal`/`SecretSentinel`); locked-rules file, human's call.
Known, documented trade-off left as-is: sid rotation on every refresh (lost Set-Cookie -> silent
logout after the 10 s grace). Do NOT start version upgrades or the parked cart fix unless asked.

Older next-action notes (historical):

2026-11-28: next is the APISIX `3.21.0-debian` upgrade slice on its own (update the pin + PLAN
table + `verify-all.sh` HARNESS-PIN-APISIX, re-run `verify-api-gateway.sh` Lua parity and the full
live gate), then decide on Postgres 19 separately. Host toolchain on this machine (user
`ajay.godbole`): `JAVA_HOME=$HOME/.sdkman/candidates/java/26.0.2.1+1-tem`, Node 26.3.0 via fnm
(`eval "$(fnm env)"`), pnpm 11.7.0 via Corepack (installed with npm; Node 26 no longer bundles it),
Docker via Colima (6 CPU / 12 GiB) with the Homebrew compose plugin linked into
`~/.docker/cli-plugins`. The older `/Users/ajaygodbole/.../26-amzn` paths below are from a different
machine. Disk is not a constraint on this host (~330 GiB free).

Earlier next-action notes (historical):

Current active work is the Fable 5 completion/review pass. The known code findings are patched, the
Docker-backed static aggregate now passes, and the transactional proxy context tests boot against
real Postgres. The heavy live run was rerun from a cold Docker state on 2026-07-05 and passed end to
end after resetting the stale Postgres dev volume.

Do not reintroduce SpiceDB/ReBAC/four-gate language; the current platform model is gateway session
-> service JWT -> scope/role, with cart/order owner identity checked in the application service.

The live SEC harnesses are collapsed into one orchestrated command,
`scripts/verify-live-all.sh` (the live counterpart to the static `verify-all.sh`): it brings
the stack up once and runs `SEC-NO-BROWSER-TOKENS`, cart, catalog, and order/payment live gates
with each harness's SKIP_UP flag. It should be the watched live acceptance gate when Docker is
available.

Fresh agents should start with:

```sh
docker compose config --quiet
JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn sh scripts/verify-all.sh
JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn sh scripts/verify-live-all.sh
```

Next concrete implementation steps:
1. Review the accepted diff and commit the Fable 5/local Postgres isolation slice when ready.
2. Free disk before any future cold full-stack build. The accepted 2026-07-05 cold run required a
   full Docker prune first and was pruned again afterward.
3. Keep verifier runs sequential when they invoke Maven `clean`; parallel Maven gates can
   delete each other's reactor outputs.
4. Prefer `ORDER_PAYMENT_SECURITY_SKIP_UP=1`, `CATALOG_SECURITY_SKIP_UP=1`, and
   `CART_SECURITY_SKIP_UP=1` against an already-running stack when disk is tight.
5. Consider adding a no-build mode to `scripts/up.sh` before the next heavy live cycle.
6. Do not let Postgres ownership columns become hidden authorization shortcuts; cart/order owner
   identity checks belong in application services, after the scope gate.

Do not create runnable `scripts/agent-init.sh` or `scripts/agent-loop.sh` yet. Do not
add CI/CD; this repo remains local-first.

## Acceptance gate

The active Fable 5 fix pass is accepted when the touched static/unit gates pass and, for full slice
acceptance, the live acceptance run passes:
- `sh scripts/verify-all.sh`
- `sh scripts/verify-frontend.sh`
- `sh scripts/verify-live-all.sh`
- full browser E2E when a frontend or route/harness change touches user workflows

Harness output remains bounded: stable IDs and pass/fail only, no tokens, cookies, or secrets.

## Build checklist

- [x] Scaffold from `oidc-reference`: Auth Service, APISIX gateway, frontend shell,
      Keycloak realm, compose, scripts, and test harness. (Accepted 2026-06-17 18:15 —
      stack boots healthy, `SEC-NO-BROWSER-TOKENS` green live.)
- [x] Bring up Keycloak, Valkey, APISIX, Auth Service, and frontend shell.
- [x] Add `commerce-security-common`: focused JOSE JWT validator, principal model,
      scope authorizer, decision trace, and secret sentinel primitives.
- [x] Build the cart vertical slice: JWT gate, scope gate, owner identity check,
      cart UI, architecture checks, and core security-verification cases.
      (Accepted 2026-06-18 22:46 PDT — cart-service + frontend tests green,
      `SEC-NO-BROWSER-TOKENS` green, and all cart live
      `SEC-*` cases green.)
- [x] Add dynamic cart ownership provisioning: create-on-first-add uses a server-generated cart id
      and server-set `owner_sub` for the authenticated subject. (Accepted 2026-06-19 17:07 PDT.)
- [x] Start parallel fan-out after cart: catalog-service agent, frontend workflow agent,
      and harness/security agent worked under explicit ownership scopes for the catalog
      slice. (Started 2026-06-19; catalog accepted 2026-06-20.)
- [x] Build catalog: anonymous reads, `SEC-CATALOG-ANONYMOUS-READ-ONLY`, and merchant writes
      through the `catalog:write` capability. (Accepted 2026-06-20 07:35 PDT — catalog service local
      gates green, frontend typecheck/Vitest green, `verify-all.sh` local gates green, and
      live catalog browser/gateway harness passed all three cases.)
- [x] Build order and payment: checkout, S2S client credentials, idempotency, support
      read, owner cancel, and payment rejection scenarios. (Accepted 2026-06-20 09:05 PDT —
      order/payment live security harness passed all five pinned cases.)
- [x] Add Postgres persistence: local Postgres, per-service database/schema,
      Flyway migrations, Spring Data JDBC repository implementations, and
      Postgres-backed order/payment idempotency. (Accepted 2026-06-20 13:50 PDT — service
      verifiers, live cart/catalog/order-payment re-gates, `HARNESS-SERVICE-HEALTH`, and
      `HARNESS-POSTGRES-INIT` green.)
- [x] Complete platform verification: no-browser-token proof, cart/catalog/order/payment live
      security cases, stable harness check catalog, architecture checks, bounded/masked evidence,
      service-health summaries, and final docs.

## Verifier status

Fable 5 review/fix pass — CODE PATCHED / STATIC GREEN / COLD LIVE GREEN 2026-07-05:

Patched:
- S2S token requests now explicitly ask for the narrow cart/payment audiences and scopes; the
  `order-service` client no longer gets those by default, and a `payment-probe` client exists for
  wrong-client live proof.
- APISIX catalog update now matches `PUT`; order cancel uses a regex-constrained route; the dead
  `/api/_test/cart/*` route is removed and verified absent.
- `verify-live-all.sh` now includes the browser token-boundary proof; `verify-all.sh` no longer
  passes absence checks on missing files and now runs secret-scan/gateway/auth-service gates.
- Cart/catalog domain validation tightened: quantity cap/overflow, refreshed authoritative price on
  merge, non-negative money, and SKU/name length caps.
- Checkout request fingerprints are fixed-length SHA-256 hex; the frontend reuses one idempotency
  key per logical checkout retry and invalidates cart + orders after success.
- Payment commands now carry `paymentMethodId`; payment idempotency includes it; payment expected
  client/scope come from config instead of hardcoded service constants.
- Secret sentinel coverage, no-browser-token docs/runbook wording, stale module paths, and stale
  SEC IDs were cleaned up for the current three-gate design.
- Transactional app-service proxying is fixed: `CartApplicationService` and `OrderApplicationService`
  are no longer final, and Spring context tests assert the transactional beans are actually AOP
  proxies so this startup-only failure cannot hide behind direct-constructor unit tests.
- Checkout now consumes the cart after a confirmed order is persisted and linked: cart-service exposes
  a service-token internal clear endpoint guarded by `carts:write`, order-service requests
  `carts:read carts:write`, and idempotent replay of a linked order returns without needing the live
  cart snapshot to still exist.
- Idempotency recovery no longer depends on the live cart after a claim exists: the claim stores a
  cart snapshot, replay/collision checks use that snapshot, and recover-forward uses the reserved
  order id. The lost-claim replay path now also clears the cart when it finds the already-linked order.
- Payment failures now map deliberately: declined/non-AUTHORIZED or malformed payment responses map
  through `PaymentClientException` to 422, while transient 5xx/timeout/connect failures map through
  `TransientPaymentException` to 503.
- Shared RFC 9457 handling now enriches framework errors instead of returning framework-default
  bodies; missing required `commercePrincipal` is 401, missing request params are 400, and
  `commerce.error.base-url` fails fast if missing or `about:blank`.
- Auth-service token-exchange/refresh transient failures log a bounded root cause server-side while
  returning scrubbed client problem details. `InternalResolveControllerTest` no longer requires
  Mockito inline self-attach for refresh-lock behavior.
- Final Fable completion review removed the accidental `.github/workflows/ci.yml` proposal to
  preserve local-first/no-CI doctrine; kept the local `scripts/verify-contract-drift.sh` harness.
- Postgres isolation is now database-per-service **and login-per-service**: `catalog_app`,
  `cart_app`, `order_app`, and `payment_app` own their respective local databases, services use
  those credentials by default, and `verify-all.sh` checks role/owner drift when the stack is up.
- Order's Spring context test now also proves `OrderCheckoutPersistence` is AOP-proxied, guarding
  the transactional persist-and-link boundary in addition to `OrderApplicationService`.

Watched during the final completion review:
- `git diff --check` — PASS.
- `docker compose config --quiet` — PASS.
- `sh scripts/verify-contract-drift.sh` — PASS.
- `sh scripts/verify-architecture.sh` — PASS.
- `JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn mvn -q -pl cart-service,order-service,catalog-service,payment-service,commerce-web-starter -am test-compile` — PASS.
- `JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn mvn -q -f auth-service/pom.xml test-compile` — PASS.
- `cd frontend && pnpm exec tsc --noEmit` — PASS.
- Focused backend/auth/frontend Fable tests — PASS.
- Escalated Testcontainers context tests: `CartServiceContextTest` 1/1 PASS; `OrderServiceContextTest`
  2/2 PASS.
- Escalated `JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn sh scripts/verify-all.sh`
  — PASS, with expected explicit live SEC `PENDING` rows because the full stack was not running.
- Live evidence gaps have harness coverage in code: catalog live E2E covers merchant `PUT`, and the
  order/payment live harness counts payment authorization rows for replay and collision cases.

Heavy live reruns on 2026-07-05:
- `docker compose config --quiet` — PASS.
- First `JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn sh scripts/verify-live-all.sh` —
  FAIL before browser/security probes. All service images built, Keycloak/Postgres/Valkey became
  healthy, then `catalog-service` and `payment-service` exited during startup. Catalog logs show
  Flyway failing to obtain a connection with `FATAL: password authentication failed for user
  "catalog_app"`.
- The failed partial stack was stopped with `docker compose down` without deleting volumes.
- Disk evidence: `/System/Volumes/Data` started at about 5.0 GiB free and was about 3.4 GiB free
  after the failed cold build.
- Human then directed Docker cleanup and a cold restart. Ran `docker compose down -v`, then
  `docker system prune -af --volumes`; Docker was empty and host disk rose to about 7.7 GiB free.
- Second `JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn sh scripts/verify-live-all.sh`
  — PASS from cold. It pulled base images, rebuilt all service images, created a fresh
  `postgres-data` volume, booted the stack healthy, and completed the live battery:
  `SEC-NO-BROWSER-TOKENS`; cart owner isolation, spoofed identity headers, overwritten browser
  bearer, no resource hijack, and non-commerce audience; catalog anonymous-read-only/non-merchant
  deny/merchant write; payment no-browser-route, wrong-client, rejects-user-token; checkout
  idempotent replay and idempotency collision. Final harness line:
  `full local live acceptance completed — browser token boundary, cart, catalog, and order/payment
  live SEC gates green`.
- After acceptance, ran `sh scripts/down.sh` and `docker system prune -af --volumes`. Final state:
  Compose stack down. Removed the remaining named `oidc-service-reference_postgres-data` volume, so
  Docker images/containers/volumes/build cache were all at 0B; `/System/Volumes/Data` was about
  7.5 GiB free.

Watched verifiers in this pass:

```sh
SMOKE_SKIP_DISCOVERY=1 sh authorization-server/tests/smoke.sh
sh scripts/verify-commerce-security-common.sh
git diff --check
cd frontend && pnpm exec vitest run src/lib/commerce.test.ts
cd frontend && pnpm run typecheck
sh scripts/verify-architecture.sh
cd frontend && pnpm exec vitest run
cd frontend && pnpm run lint
JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn \
PATH=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn/bin:$PATH \
  mvn -q -pl commerce-security-common,commerce-web-starter,cart-service,catalog-service,order-service,payment-service test-compile
JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn \
PATH=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn/bin:$PATH \
  mvn -q -pl cart-service,catalog-service,order-service,payment-service -am \
  -Dtest=CartApplicationServiceTest,CartDomainTest,CatalogApplicationServiceTest,CatalogValueObjectTest,HttpCartLookupTest,HttpPaymentClientTest,SecretSentinelGuardTest,PaymentApplicationServiceTest,PaymentWebTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn \
PATH=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn/bin:$PATH \
  mvn -q -pl cart-service,order-service -am \
  -Dtest=CartServiceContextTest,OrderServiceContextTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn \
PATH=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn/bin:$PATH \
  mvn -q -pl cart-service,order-service -am \
  -Dtest=CartApplicationServiceTest,OrderApplicationServiceTest,HttpCartLookupTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn \
  mvn -q -f auth-service/pom.xml \
  -Dtest=AuthControllerTest,InternalResolveControllerTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn \
  mvn -q -pl commerce-web-starter -am \
  -Dtest=GlobalExceptionHandlerTest,ProblemDetailWriterTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn \
  mvn -q -pl order-service -am \
  -Dtest=OrderApplicationServiceTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn \
  mvn -q -pl cart-service,order-service,commerce-web-starter -am \
  -Dtest=CartApplicationServiceTest,CartDomainTest,CartWebErrorHandlingTest,CartNotFoundProblemTest,CartEndpointErrorProblemTest,OrderDomainTest,OrderApplicationServiceTest,OrderWebErrorHandlingTest,GlobalExceptionHandlerTest,ProblemDetailWriterTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn \
  mvn -q -pl cart-service,order-service,catalog-service,payment-service,commerce-web-starter -am test-compile
JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn mvn -q -f auth-service/pom.xml test-compile
cd frontend && pnpm exec tsc --noEmit
cd frontend && pnpm exec vitest run src/lib/commerce.test.ts src/lib/query-client.test.ts src/components/CartView.test.tsx src/components/ProductDetail.test.tsx src/components/CatalogGrid.test.tsx
sh scripts/verify-architecture.sh
```

Results:
- Static/unit/frontend gates above passed.
- `pnpm run typecheck` emitted only the known local Node engine warning (local Node 24.x vs pinned
  Node 26.3.0).
- `pnpm run lint` passed with the existing shadcn fast-refresh warnings in `badge.tsx` and
  `button.tsx`.
- The transactional proxy context tests passed with escalated Docker access against real Postgres.
- The checkout-cart consumption focused tests passed, and full Java `test-compile` across the six
  backend modules passed after the clear endpoint/port/config changes.
- `sh scripts/verify-all.sh` passed its static checks and architecture gate, then failed only when it
  reached Docker-backed gateway Lua parity tests because the sandbox could not connect to the Docker
  socket.
- Escalated `sh scripts/verify-all.sh` was requested and rejected by the Codex usage-limit gate
  ("try again at 6:53 PM"). Per policy, no workaround was attempted.
- Docker-backed live gates (`verify-live-all.sh`, Testcontainers re-runs, and full browser E2E) remain
  pending for environmental reasons, not a known code failure.

Publishability documentation pass — ACCEPTED 2026-07-04:

```sh
git diff --check
rg -n "SpiceDB|ReBAC|Zanzibar|four-gate|gate-4|resource decision|ResourceAuthorizer|Authzed|zedtoken" \
  README.md docs SECURITY.md PLAN.md AGENTS.md
```

Results:
- `README.md` now reads as a cold-start landing page: thesis, proof points, Mermaid diagrams,
  quick start, verification matrix, repository map, and reference-vs-production boundary.
- `docs/architecture.md` now includes system and checkout sequence diagrams.
- `docs/runbook.md` documents setup, start/stop, static/live/browser verification, targeted loops,
  common local failures, Flyway dev-volume reset, disk recovery, and handoff checklist.
- Reader-facing stale-design grep returned no matches for the old SpiceDB/ReBAC/four-gate wording.
- `git diff --check` passed. No runtime tests were run because this pass changed docs only.

Cart/order integration and live E2E hardening — ACCEPTED 2026-07-04:

```sh
git diff --check
sh scripts/verify-commerce-security-common.sh
sh scripts/verify-architecture.sh
SMOKE_SKIP_DISCOVERY=1 sh authorization-server/tests/smoke.sh
sh scripts/verify-all.sh
sh scripts/verify-frontend.sh
sh scripts/verify-live-all.sh
E2E_FULL_STACK=1 pnpm exec playwright test tests/e2e --workers=1
pnpm run typecheck
LIVE_ALL_SKIP_UP=1 sh scripts/verify-live-all.sh
```

Results:
- `verify-all.sh` EXIT 0: commerce-security-common 30, commerce-web-starter 23,
  cart-service 37, catalog-service 39, order-service 62, payment-service 20, plus
  architecture/static harness gates.
- `verify-frontend.sh` EXIT 0: ESLint 0 errors (2 existing shadcn fast-refresh warnings),
  TypeScript clean, Vitest 72/72, production bundle, auth Playwright 1 passed / 1 stack-gated skip.
- `verify-live-all.sh` EXIT 0 after resetting a stale local Postgres dev volume whose Flyway
  checksum predated recent migration comments; clean-volume live acceptance passed cart, catalog,
  payment, and checkout idempotency/collision gates.
- Full browser E2E EXIT 0: 16 passed / 2 scenario-gated skipped. The first full run exposed two
  order-dependent harness assumptions; cart-live now empties the cart before isolation assertions and
  catalog-live uses per-run unique merchant SKUs. The final live rerun after those fixes also passed.
- Environment notes: Docker Desktop was running; Docker access required sandbox escalation.
  Local shell Node is v24.x while frontend `package.json` requests Node 26.3.0, so pnpm emits an
  engine warning. Disk remained tight at about 4.2 GiB free after the run.

Code-review N+1 / security fixes — ACCEPTED + PUSHED 2026-06-30 (commits 2e7b690 + ESLint fix):

```sh
# Offline suite — EXIT 0
JAVA_HOME=$HOME/.sdkman/candidates/java/26.0.1-amzn \
  DOCKER_HOST=unix://$HOME/.orbstack/run/docker.sock \
  sh scripts/verify-all.sh

# Live suite — EXIT 0 (all 17 SEC gates green)
JAVA_HOME=$HOME/.sdkman/candidates/java/26.0.1-amzn \
  DOCKER_HOST=unix://$HOME/.orbstack/run/docker.sock \
  PATH="$HOME/.nvm/versions/node/v22.22.3/bin:$PATH" \
  LIVE_ALL_SKIP_UP=1 sh scripts/verify-live-all.sh

# Frontend suite — EXIT 0
PATH="$HOME/.nvm/versions/node/v22.22.3/bin:$PATH" \
  sh scripts/verify-frontend.sh
```

Results:
- `verify-all.sh` EXIT 0: architecture gate, commerce-security-common, commerce-web-starter,
  cart-service, catalog-service, order-service, payment-service — all passed.
- `verify-live-all.sh` EXIT 0: 17 SEC gates green — cart (11), catalog (1), order/payment (5).
- `verify-frontend.sh` EXIT 0: ESLint 0 errors, TypeScript clean, Vitest 68/68, bundle within
  budget, SEC-NO-BROWSER-TOKENS Playwright passed.
- Environment notes: JDK 26 is at `~/.sdkman/candidates/java/26.0.1-amzn` (the `verify-*`
  scripts look for `26-amzn` — must set `JAVA_HOME` explicitly); `DOCKER_HOST` must point to
  the OrbStack socket for Testcontainers (payment-service); pnpm shim activated via
  `corepack enable pnpm` on node v22.22.3.

listOrders pagination correctness follow-up — ACCEPTED 2026-06-30:

After pulling remote commits `251de17` and `cdc33fd`, Codex reviewed the order-history cursor
logic and found a remaining edge: the fix avoided leaking denied same-owner ids, but could either
truncate older allowed orders after a denied candidate or omit the cursor when the only remaining
row was allowed. Fix: `listOrders` now scans current-subject candidates until it either finds one
additional SpiceDB-allowed order beyond the requested page or exhausts the candidate set. The
returned cursor still encodes only the last returned allowed order id; denied ids remain internal.

Verifier commands watched:

```sh
JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn \
  PATH=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn/bin:$PATH \
  mvn -pl commerce-security-common,order-service \
  -Dtest=OrderApplicationServiceTest,OrderWebErrorHandlingTest,OrderIdTsidGenerationTest \
  -Dsurefire.failIfNoSpecifiedTests=false test

cd frontend && pnpm exec vitest run src/lib/commerce.test.ts src/routes/OrderHistoryRoute.test.tsx
cd frontend && pnpm exec tsc --noEmit
sh scripts/verify-architecture.sh
git diff --check
```

Results: targeted Java order checks 33/33 passed; frontend targeted Vitest 6/6 passed;
frontend TypeScript clean; architecture gate passed; diff whitespace clean. Docker/live
E2E was not re-run for this tiny service-level cursor follow-up.

Merchant catalog UI + order history ACCEPTED 2026-06-29 (OrbStack host, 132 GiB free):

```sh
# fix: order-service CommercePrincipalFilter.shouldNotFilter trailing-slash bug
docker compose build order-service
docker compose up -d order-service
# checkout-live step 5b (login -> checkout -> Orders link -> /orders shows order)
PATH="$HOME/.nvm/versions/node/v22.22.3/bin:$PATH" \
  E2E_FULL_STACK=1 corepack pnpm exec playwright test tests/e2e/checkout-live.spec.ts
# full live battery (stack already up, SKIP_UP=1)
JAVA_HOME=$HOME/.sdkman/candidates/java/26.0.1-amzn \
  DOCKER_HOST=unix://$HOME/.orbstack/run/docker.sock \
  TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=$HOME/.orbstack/run/docker.sock \
  PATH="$HOME/.nvm/versions/node/v22.22.3/bin:$PATH" \
  LIVE_ALL_SKIP_UP=1 sh scripts/verify-live-all.sh
```

Results: `checkout-live` 1/1 passed (9.9 s). `verify-live-all` EXIT 0 — all 17 SEC gates green
(cart 11, SEC-CATALOG-ANONYMOUS-READ-ONLY, order/payment 5). Slice ACCEPTED.

Merchant catalog UI + catalog-card quick-add + order history local verification, 2026-06-28:

```sh
git diff --check
cd frontend && corepack pnpm run typecheck
cd frontend && corepack pnpm exec vitest run \
  src/components/CatalogGrid.test.tsx \
  src/routes/MerchantCatalogRoute.test.tsx \
  src/routes/OrderHistoryRoute.test.tsx \
  src/routes/OrderRoute.test.tsx
cd frontend && corepack pnpm run test
cd frontend && corepack pnpm run lint
cd frontend && corepack pnpm run build
JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn \
  PATH=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn/bin:$PATH \
  auth-service/mvnw -B -f pom.xml -pl order-service -am -DskipTests test-compile
JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn \
  PATH=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn/bin:$PATH \
  auth-service/mvnw -B -f pom.xml -pl order-service -am \
  -Dtest=OrderApplicationServiceTest,OrderWebErrorHandlingTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

Results: all commands passed. Notes: frontend commands warn that this shell is on Node 24.x while the
repo pins Node 26.3.0; lint still reports the two pre-existing shadcn Fast Refresh warnings in
`frontend/src/components/ui/badge.tsx` and `frontend/src/components/ui/button.tsx`; the first Maven run
with default Java failed before code on JDK 25, then passed with `JAVA_HOME` set to Java 26.

SpiceDB LookupResources + persistent datastore + Zookie consistency accepted 2026-07-01:

```sh
# Slice 1 — persistent datastore (compose + init SQL). spicedb_db created on the existing volume:
docker compose exec -T postgres createdb -U commerce spicedb_db
docker compose up spicedb-migrate     # datastore migrate head -> exit 0
docker compose up -d spicedb          # serve --datastore-engine=postgres
# persistence proof: write relationship -> restart spicedb -> check still HAS_PERMISSION (relation_tuple row survived)

# Slice 2 — shared module + order-service
JAVA_HOME=$HOME/.sdkman/candidates/java/26.0.1-amzn \
  auth-service/mvnw -B -f pom.xml -pl commerce-security-common -Dtest=AuthorizerPrimitivesTest test   # 15/15
JAVA_HOME=$HOME/.sdkman/candidates/java/26.0.1-amzn SPICEDB_LIVE_TEST=true \
  SPICEDB_TARGET=127.0.0.1:50051 SPICEDB_PRESHARED_KEY=...__CHANGE_BEFORE_DEPLOY \
  auth-service/mvnw -B -f pom.xml -pl commerce-security-common -Dtest=SpiceDbAuthorizationClientLiveTest test  # 4/4 live
JAVA_HOME=$HOME/.sdkman/candidates/java/26.0.1-amzn DOCKER_HOST=unix://$HOME/.orbstack/run/docker.sock \
  TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=$HOME/.orbstack/run/docker.sock \
  auth-service/mvnw -B -f pom.xml -pl order-service -am clean test   # 64/64

# Live: rebuild order-service, reseed schema (now has order#owned) + relationships, run battery + E2E
docker compose build order-service && docker compose up -d order-service
JAVA_HOME=... SPICEDB_LIVE_TEST=true ... sh scripts/verify-commerce-security-common.sh   # reseed
LIVE_ALL_SKIP_UP=1 sh scripts/verify-live-all.sh
E2E_FULL_STACK=1 corepack pnpm exec playwright test tests/e2e/*.spec.ts --reporter=line
```

Results: shared 15 offline + 4 live; order-service 64/64; `verify-live-all` 19 SEC gates green
(cart 11, catalog 1, order/payment 5, payment contract 3 — reported across the sub-harnesses);
browser E2E 10 passed / 8 skipped on the first pass with the known catalog-live merchant-write 409
(stale `SKU-merchant-live-product` left by verify-live-all's own catalog run), then catalog-live 3/3
after `DELETE FROM products WHERE sku LIKE '%merchant-live-product%'` — not a regression. Live
`lookupResources` + read-your-writes proven directly (write owner -> at_least_as_fresh lookup sees it)
and end-to-end (checkout -> /orders shows the just-placed order). Both slices committed (`83f3bb5` +
`a405414`) and pushed to origin/master (`8e600a4..a405414`); stack torn down (`scripts/down.sh`) to
reclaim disk. Note: the `postgres-data` volume persists `spicedb_db`, so relationships survive the
next `up`; if that volume is ever pruned, `spicedb-migrate` recreates the schema and the harness
reseed repopulates relationships.

Code-review fixes (Vercel React pass + pagination-scan hardening) accepted + pushed 2026-07-01:

```sh
# A. Vercel React best-practices pass (commit cdc33fd) — frontend only
cd frontend && corepack pnpm run typecheck && corepack pnpm run test   # 72/72 green

# B. scan-cap DoS (8a3ac5f) + resume-cursor (a38ac57) — order-service
JAVA_HOME=$HOME/.sdkman/candidates/java/26.0.1-amzn \
  DOCKER_HOST=unix://$HOME/.orbstack/run/docker.sock \
  TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=$HOME/.orbstack/run/docker.sock \
  auth-service/mvnw -B -f pom.xml -pl order-service -am clean test    # 68/68 green

# rebuild the changed service, then full live battery + browser E2E
DOCKER_HOST=unix://$HOME/.orbstack/run/docker.sock docker compose build order-service
DOCKER_HOST=unix://$HOME/.orbstack/run/docker.sock docker compose up -d order-service
JAVA_HOME=$HOME/.sdkman/candidates/java/26.0.1-amzn \
  DOCKER_HOST=unix://$HOME/.orbstack/run/docker.sock \
  LIVE_ALL_SKIP_UP=1 sh scripts/verify-live-all.sh
PATH="$HOME/.nvm/versions/node/v22.22.3/bin:$PATH" \
  E2E_FULL_STACK=1 corepack pnpm exec playwright test \
    tests/e2e/auth.spec.ts tests/e2e/cart-live.spec.ts tests/e2e/catalog-live.spec.ts \
    tests/e2e/checkout-live.spec.ts tests/e2e/order-live.spec.ts --reporter=line
```

Results: frontend 72/72; order-service 68/68 (incl. the new scan-cap and resume-cursor tests);
`verify-live-all.sh` EXIT 0 — 19 SEC gates green (cart 11, SEC-CATALOG-ANONYMOUS-READ-ONLY,
order/payment 5, plus SEC-PAYMENT-NO-BROWSER-ROUTE / SEC-PAYMENT-WRONG-CLIENT /
SEC-PAYMENT-REJECTS-USER-TOKEN); full browser E2E 10 passed / 8 skipped (harness-controlled). Note:
the catalog-live merchant-write 409 recurs whenever a prior run's `SKU-merchant-live-product` is left
in `catalog_db`; `DELETE FROM products WHERE sku LIKE '%merchant-live-product%'` before the run clears
it (it is not a regression). Both review passes pushed to origin/master (`c7d5b73..a38ac57`).

Code-review second pass (cursor/null-cursor/FE) fixes accepted 2026-06-30:

```sh
# Java (order-service)
JAVA_HOME=$HOME/.sdkman/candidates/java/26.0.1-amzn \
  DOCKER_HOST=unix://$HOME/.orbstack/run/docker.sock \
  TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=$HOME/.orbstack/run/docker.sock \
  auth-service/mvnw -B -f pom.xml -pl commerce-security-common,commerce-web-starter install -DskipTests
JAVA_HOME=$HOME/.sdkman/candidates/java/26.0.1-amzn \
  DOCKER_HOST=unix://$HOME/.orbstack/run/docker.sock \
  TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=$HOME/.orbstack/run/docker.sock \
  auth-service/mvnw -B -f pom.xml -pl order-service -am clean test

# Frontend
cd frontend && corepack pnpm run test  # 72/72 green

# Live
JAVA_HOME=$HOME/.sdkman/candidates/java/26.0.1-amzn \
  DOCKER_HOST=unix://$HOME/.orbstack/run/docker.sock \
  LIVE_ALL_SKIP_UP=1 sh scripts/verify-live-all.sh

# Browser E2E
PATH="$HOME/.nvm/versions/node/v22.22.3/bin:$PATH" \
  E2E_FULL_STACK=1 corepack pnpm exec playwright test \
    tests/e2e/auth.spec.ts tests/e2e/cart-live.spec.ts \
    tests/e2e/checkout-live.spec.ts tests/e2e/order-live.spec.ts --reporter=line
```

Results: Java 65/65. Frontend 72/72. verify-live-all EXIT 0 (all 17 SEC gates green). Playwright
8/8 passed (auth 2, cart 3, checkout 1, order 2); 1 pre-existing catalog-live failure unrelated to
these changes (merchant-write 409 from prior run's product not cleaned up). 10 findings fixed.

Follow-up code-review fixes local verification, 2026-06-28:

```sh
git diff --check
cd frontend && corepack pnpm run typecheck
cd frontend && corepack pnpm exec vitest run \
  src/components/CatalogGrid.test.tsx \
  src/routes/OrderHistoryRoute.test.tsx
JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn \
  PATH=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn/bin:$PATH \
  auth-service/mvnw -B -f pom.xml -pl order-service -am -DskipTests test-compile
JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn \
  PATH=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn/bin:$PATH \
  auth-service/mvnw -B -f pom.xml -pl order-service -am \
  -Dtest=OrderApplicationServiceTest,OrderWebErrorHandlingTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
sh scripts/verify-architecture.sh
```

Results: all passed. Docker/live verification was not run in this follow-up; disk dropped to 20 MiB
free during editing, Docker reported build-cache I/O errors, and an aggressive Docker prune partially
recovered the host to about 1 GiB before hanging and being interrupted.

Frontend modernization + live-battery hardening accepted 2026-06-22:

```sh
# frontend (no Docker)
cd frontend && corepack pnpm run verify          # eslint + tsc + vitest 57/57 + build + bundle
corepack pnpm exec playwright test --list        # 20 specs across 5 files parse
# backend regression / follow-up unit gates
auth-service/mvnw -pl commerce-security-common,order-service -am \
  -Dtest=SecretSentinelTest,SecretSentinelGuardTest clean test   # 6/6 + 5/5
auth-service/mvnw -pl catalog-service -am -Dtest=PostgresProductRepositoryTest clean test  # 7/7
# full live battery (cold, pristine DB, ~8.1 GiB free at launch)
sh scripts/verify-live-all.sh
```

Result: PASS. `verify-live-all.sh` EXIT 0 — all 17 SEC-* gates green (cart 11, catalog
SEC-CATALOG-ANONYMOUS-READ-ONLY incl. merchant-write 201 on the clean DB, order/payment 5) and every
Playwright spec passed; no brick (ended ~2.0 GiB). The run validated the FE catalog-model fix live (no
more "unexpected shape") and the SecretSentinel test-fixture fix (cart-service booted under
`test-fixture`). The catalog 409 fix is proven by a Testcontainers test
(PostgresProductRepositoryTest.insertWithDuplicateSkuThrowsConflict); the harness cleanup passes
`sh -n`. `SEC-NO-BROWSER-TOKENS` was validated separately green earlier the same day. pnpm verify ran
57 frontend tests; bundle within budget; the SPA token-boundary gates stayed green.

Platform verification sub-slice accepted 2026-06-20 20:01 PDT:

```sh
sh -n tests/security/verify-cart-security-live.sh && sh -n scripts/verify-all.sh
cd frontend && corepack pnpm exec playwright test tests/e2e/cart-live.spec.ts --grep SEC-SECURITY-TRACE-EVIDENCE --list
sh scripts/verify-cart-service.sh
cd frontend && corepack pnpm run typecheck
sh api-gateway/tests/test-lua-unit.sh
sh tests/security/verify-cart-security-live.sh SEC-SECURITY-TRACE-EVIDENCE
LIVE_ALL_SKIP_UP=1 sh scripts/verify-live-all.sh
```

Result: PASS. The live cart gate proved bounded `X-Trace-Id` propagation through APISIX,
read-only fixture evidence under `test-fixture`, gateway-injected bearer fingerprint
evidence, stripped unsafe identity headers, and separate `scope` plus `resource`
`DecisionTrace` entries for `cart:read` on `cart:alice-cart`. JSON evidence was asserted
to contain no token material. The full live orchestrator also passed afterward: all cart
live cases, catalog anonymous-read/merchant-write cases, and order/payment S2S/idempotency
cases were green with the new trace case included.

Platform verification sub-slice accepted 2026-06-20 19:44 PDT:

```sh
sh -n tests/security/verify-cart-security-live.sh
sh -n scripts/verify-live-all.sh
sh -n scripts/verify-all.sh
cd frontend && corepack pnpm exec playwright test tests/e2e/cart-live.spec.ts --grep SEC-SPICEDB-UNAVAILABLE --list
sh tests/security/verify-cart-security-live.sh SEC-SPICEDB-UNAVAILABLE
LIVE_ALL_SKIP_UP=1 sh scripts/verify-live-all.sh
```

Result: PASS. The narrow cart live gate stopped SpiceDB and proved `/api/cart` reads plus
`/api/cart/items` writes deny with `resource authorization unavailable` while token material
stays hidden. The harness then restarted SpiceDB and restored schema/seed relationships.
The full live orchestrator passed with the new cart gate included, then catalog and
order/payment live gates passed afterward.

Postgres persistence accepted 2026-06-20 13:50 PDT:

```sh
docker compose config --quiet
sh scripts/verify-order-service.sh
sh scripts/verify-cart-service.sh
sh scripts/verify-catalog-service.sh
sh scripts/verify-payment-service.sh
ORDER_PAYMENT_SECURITY_SKIP_UP=1 sh tests/security/verify-order-payment-security-live.sh
CATALOG_SECURITY_SKIP_UP=1 sh tests/security/verify-catalog-security-live.sh
CART_SECURITY_SKIP_UP=1 sh tests/security/verify-cart-security-live.sh
sh scripts/verify-all.sh
```

Result: PASS. `verify-all.sh` passed static harness checks, service-health summary,
`HARNESS-POSTGRES-INIT`, and service module verifiers with Postgres-backed repository tests:
cart 27 tests, catalog 17 tests, order 26 tests, payment 12 tests, plus
`commerce-security-common` 32-test runs. The live SEC harnesses were run separately against
the already-running stack to avoid rebuild churn on a low-disk host: order/payment passed all
five `SEC-PAYMENT-*` / `SEC-CHECKOUT-*` cases, catalog passed
`SEC-CATALOG-ANONYMOUS-READ-ONLY`, and cart passed all live cart `SEC-*` cases including
dynamic ownership, no-resource-hijack, provisioning fail-closed, non-commerce audience, and
relationship removal. `verify-all.sh` still reports live SEC rows as explicit `PENDING`
because it does not orchestrate those live scripts itself yet.

`commerce-security-common` JWT primitive — `clean test` green on host JDK 26
(2026-06-17 19:19): enforcer rules pass (Java 26, dependencyConvergence, banned deps);
`CommerceJwtValidatorTest` 10/10 (valid, at+JWT, single-aud string, bad sig, wrong iss,
wrong aud, expired, bad typ, multi-aud-without-azp, multi-aud-with-azp). Teeth proven:
neutering the azp guard turns `rejects_multi_audience_without_azp` red.

Current local primitive additions verified 2026-06-17 21:20 PDT:

```sh
sh scripts/verify-commerce-security-common.sh
sh scripts/verify-all.sh
```

Result: PASS. `commerce-security-common` ran 16 tests (10 JWT real-crypto/adversarial
tests + 6 scope/resource authorizer tests), enforcer-clean on JDK 26. `verify-all.sh`
now includes `HARNESS-COMMERCE-SECURITY-COMMON-PRESENT` plus the common-module verifier.
It reports expected PENDING states for the stopped Compose stack, later `SEC-*` checks,
and SpiceDB-dependent checks.

SpiceDB static substrate verified 2026-06-17 21:24 PDT:

```sh
sh scripts/verify-spicedb-static.sh
docker compose config --quiet
sh scripts/verify-all.sh
```

Result: PASS. Compose includes `ghcr.io/authzed/spicedb:v1.53.0` (verified as the current
GitHub latest release before adding it), `authorization-service/schema.zed` matches the
planned `user`/`store`/`cart`/`order` schema, and `authorization-service/seed.relationships`
contains the planned local fixture relationships.

Authorization substrate ACCEPTED 2026-06-17 22:10 PDT:

```sh
sh scripts/verify-spicedb-live.sh
sh scripts/verify-all.sh
```

Result: PASS. `scripts/verify-spicedb-live.sh` started
`ghcr.io/authzed/spicedb:v1.53.0`, loaded `authorization-service/schema.zed`, applied seed
relationships through the official Authzed Java SDK (`com.authzed.api:authzed:1.6.0`),
proved fake-vs-real authorization parity, and proved unavailable SpiceDB denies through
`ResourceAuthorizer`. `verify-all.sh` passed implemented local checks and reported expected
PENDING states for the stopped BFF stack/domain-service `SEC-*` gates.

Cart scaffold local gates verified 2026-06-17 22:31 PDT:

```sh
sh scripts/verify-cart-service.sh
sh tests/security/verify-cart-security-draft.sh
HARNESS_PROFILE=local sh tests/security/verify-cart-security-draft.sh
sh scripts/verify-all.sh
cd frontend && corepack pnpm run typecheck
cd frontend && corepack pnpm exec vitest run src/App.test.tsx
```

Result: PASS. `verify-cart-service.sh` builds `commerce-security-common` and `cart-service`
in a root Maven reactor; cart-service tests ran 6/6 green and keep scope/resource gates
visible. Frontend cart component tests ran 6/6 green. Draft security harness reports stable
`SEC-*` IDs with actionable PENDING states. Playwright cart e2e could not be re-run in this
main thread because the sandbox blocked binding `127.0.0.1:5173`, and escalation is blocked
by the current Codex usage limit.

Cart local integration gates verified 2026-06-18 16:40 PDT:

```sh
sh scripts/verify-cart-service.sh
sh tests/security/verify-cart-security-draft.sh
SMOKE_SKIP_DISCOVERY=1 sh authorization-server/tests/smoke.sh
GATEWAY_CLIENT_SECRET=LOCAL_DEV_GATEWAY_CLIENT_SECRET__CHANGE_BEFORE_DEPLOY \
  CSRF_SIGNING_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA= \
  sh scripts/render-apisix-config.sh
docker compose config --quiet
cd frontend && corepack pnpm run typecheck
cd frontend && corepack pnpm exec vitest run src/App.test.tsx src/auth.test.ts src/architecture.test.ts
sh scripts/verify-cart-spicedb-live.sh
docker compose stop spicedb
sh scripts/verify-all.sh
```

Result: PASS for local/static gates. `verify-cart-service.sh` ran 19 common tests
(1 live SpiceDB test skipped in the normal local run) and 15 cart tests. The frontend
typecheck passed with the known local Node 24 vs pinned Node 26 warning; focused Vitest ran
33 tests green. The narrow cart SpiceDB live gate passed with no skipped live SpiceDB test:
real SpiceDB matched the in-memory fake for seeded cart relationships and unavailable
SpiceDB denied. `verify-all.sh` passed implemented gates and kept full-stack/browser cart
`SEC-*` checks explicitly PENDING until live fixtures and the APISIX cart flow are run.

Cart live browser/gateway proof verified 2026-06-18 17:37 PDT:

```sh
docker builder prune -af
docker compose rm -sf keycloak
docker compose up -d keycloak
docker compose up -d --no-build auth-service cart-service apisix
docker compose restart apisix
sh scripts/verify-cart-spicedb-live.sh
cd frontend && E2E_FULL_STACK=1 corepack pnpm exec playwright test tests/e2e/cart-live.spec.ts
cd frontend && E2E_FULL_STACK=1 corepack pnpm exec playwright test tests/e2e/auth.spec.ts --grep SEC-NO-BROWSER-TOKENS
E2E_CART_SKIP_UP=1 sh scripts/e2e-cart.sh
sh scripts/verify-all.sh
```

Result: PASS after fixes. Live stack health is green for Keycloak, Valkey, SpiceDB,
Auth Service, cart-service, and APISIX. Key fixes: APISIX is restarted after auth/cart
service convergence to avoid stale upstream IPs; protected cart routes attach the
`bff-session` plugin directly so bearer injection runs; Keycloak local users now emit a
stable `sub` from `commerce_sub` so cart-service can authorize `user:alice` against
SpiceDB; `scripts/e2e-cart.sh` supports `E2E_CART_SKIP_UP=1` for already-running stacks.
Live proofs green: `SEC-NO-BROWSER-TOKENS`, `SEC-CART-CURRENT-USER-SPICEDB`, and
`SEC-SCOPE-WITHOUT-RELATIONSHIP`. `verify-all.sh` is green and still reports expected
PENDING states for the remaining not-yet-live cart/security fixtures.

Additional fixes from the 2026-06-18 review pass:
- Cart web error handling now maps validation to 400, missing principal binding to 401,
  and unexpected failures to sanitized `application/problem+json` 500.
- Cart response cent values use `long`; invalid money scale is rejected as a bad request.
- In-memory cart repository returns/stores aggregate copies so tests cannot accidentally
  prove behavior through shared mutable instances.
- `ResourceAuthorizer` preserves unavailable causes and no longer relabels programming
  bugs as authorization outages.
- SpiceDB has a Compose healthcheck, and the missing Guava/Error Prone pins are recorded
  in `PLAN.md` and asserted by `verify-all.sh`.
- Frontend `callApi` rejects off-origin and non-`/api` calls before fetching; mocked cart
  e2e remains only a UI/token-boundary smoke, not a cross-component gate proof.

Cart vertical slice ACCEPTED 2026-06-18 22:46 PDT:

```sh
sh scripts/verify-cart-service.sh
corepack pnpm run typecheck
corepack pnpm exec vitest run src/App.test.tsx src/auth.test.ts src/architecture.test.ts
sh scripts/verify-api-gateway.sh
SMOKE_SKIP_DISCOVERY=1 sh authorization-server/tests/smoke.sh
docker compose config --quiet
sh tests/security/verify-cart-security-live.sh SEC-SPOOFED-IDENTITY-HEADERS
sh tests/security/verify-cart-security-live.sh SEC-SCOPE-WITHOUT-RELATIONSHIP SEC-BROWSER-AUTHORIZATION-OVERWRITTEN SEC-RELATIONSHIP-REMOVAL-IMMEDIATE SEC-RELATIONSHIP-WITHOUT-SCOPE SEC-NON-COMMERCE-AUD
E2E_CART_SKIP_UP=1 sh scripts/e2e-cart.sh
cd frontend && E2E_FULL_STACK=1 corepack pnpm exec playwright test tests/e2e/auth.spec.ts --grep SEC-NO-BROWSER-TOKENS
sh scripts/verify-all.sh
```

Result: PASS. Live proofs green: `SEC-NO-BROWSER-TOKENS`,
`SEC-CART-CURRENT-USER-SPICEDB`, `SEC-SCOPE-WITHOUT-RELATIONSHIP`,
`SEC-RELATIONSHIP-WITHOUT-SCOPE`, `SEC-NON-COMMERCE-AUD`,
`SEC-SPOOFED-IDENTITY-HEADERS`, `SEC-BROWSER-AUTHORIZATION-OVERWRITTEN`, and
`SEC-RELATIONSHIP-REMOVAL-IMMEDIATE`. The missing-scope case initially failed because
Keycloak default client scopes always granted `cart:read`/`cart:write`; the realm now keeps
`api.audience` and cart scopes optional, while Auth Service explicitly requests them in the
normal local profile. The aggregate `verify-all.sh` remains a lightweight local gate and
prints PENDING pointers for live-only cart checks and future services.

Dynamic ownership provisioning accepted 2026-06-19 17:07 PDT:

```sh
sh scripts/verify-cart-service.sh
sh scripts/verify-api-gateway.sh
CART_SECURITY_SKIP_UP=1 sh tests/security/verify-cart-security-live.sh SEC-OWNERSHIP-PROVISIONED-FOR-CALLER SEC-NO-RESOURCE-HIJACK SEC-PROVISIONING-FAILS-CLOSED
```

Result: PASS. The service contract proves first add for a subject with no existing cart
provisions `cart:{serverGeneratedId}#owner@user:{sub}` through the authorization port before
persistence, proves relationship-write failures fail closed without saving the cart, and
proves the fake and real SpiceDB adapters agree that a write is immediately visible to a
subsequent fully consistent check. The live browser/gateway harness proves an authenticated
`admin` first add succeeds without a pre-seeded cart and that attacker-chosen resource ids in
the payload are ignored (`SEC-NO-RESOURCE-HIJACK`). The live loop also found and fixed an
APISIX forwarding bug: `bff-session` was clearing `Content-Length`, causing proxied POSTs to
arrive at cart-service with a missing body.

Catalog local gates verified 2026-06-20 07:18 PDT:

```sh
sh scripts/verify-catalog-service.sh
sh tests/security/verify-catalog-security-draft.sh
./node_modules/.bin/tsc --noEmit
./node_modules/.bin/vitest run src/App.test.tsx src/auth.test.ts src/architecture.test.ts
PATH=/Users/ajaygodbole/.sdkman/candidates/maven/current/bin:/Users/ajaygodbole/.sdkman/candidates/java/current/bin:/usr/bin:/bin:/usr/sbin:/sbin sh scripts/verify-all.sh
```

Result: PASS for local/static/JVM/frontend gates. `verify-catalog-service.sh` ran
`commerce-security-common` 23 tests (2 expected skipped live SpiceDB tests) and
`catalog-service` 15 tests. Frontend typecheck passed and focused Vitest ran 35 tests.
`verify-all.sh` was run with Docker hidden from `PATH` because Docker was not responding
quickly; it passed implemented checks and reported service/live checks as explicit PENDING.
Fixed during this continuation: `compose.yaml` now includes `catalog:write` in the default
`OIDC_SCOPES`, matching `auth-service` config and the live merchant-write requirement.

Catalog slice ACCEPTED 2026-06-20 07:35 PDT:

```sh
sh tests/security/verify-catalog-security-live.sh SEC-CATALOG-ANONYMOUS-READ-ONLY
```

Result: PASS in a watched run. The verifier rebuilt and started the local stack, seeded real
SpiceDB, restarted APISIX, proved the cart/SpiceDB live contract, and ran
`frontend/tests/e2e/catalog-live.spec.ts`. All three browser/gateway cases passed:
anonymous catalog read with write denied, authenticated non-merchant write denied by the
resource gate, and merchant write allowed only with `catalog:write` plus
`store:main#manage`. The stack was torn down immediately after the run; Docker builder cache
and unused images were pruned. Host disk recovered from about 1.0 GiB free to about 4.1 GiB
free, and `docker system df` reported 0B images, containers, volumes, and build cache.

Order/payment acceptance map pinned 2026-06-20 07:42 PDT:

```sh
sh tests/security/verify-order-payment-security-draft.sh
sh scripts/verify-all.sh
```

Result: PASS for the new read-only draft harness and aggregate local verifier. Added
`tests/security/order-payment-security-cases.tsv` and
`tests/security/verify-order-payment-security-draft.sh`, wired the draft into
`verify-all.sh`, and tightened the `PLAN.md` order/payment acceptance row. The harness now
keeps `SEC-PAYMENT-NO-BROWSER-ROUTE`, `SEC-PAYMENT-WRONG-CLIENT`,
`SEC-PAYMENT-REJECTS-USER-TOKEN`, `SEC-CHECKOUT-IDEMPOTENT-REPLAY`, and
`SEC-CHECKOUT-IDEMPOTENCY-COLLISION` explicit with purpose, future command, expected result,
and remediation. All five remain PENDING/non-live until order/payment services exist.

Scaffold slice ACCEPTED 2026-06-17 18:15 — all gates green live, in a watched run:
- `sh scripts/up.sh` — stack boots healthy (APISIX 3.16.0-debian, Keycloak 26.6.3, Valkey
  9.1.0, JDK-26 auth-service).
- `sh scripts/verify-all.sh` — all `HARNESS-*` PASS incl. `HARNESS-SERVICE-HEALTH` (live).
- `sh scripts/e2e-auth.sh` — `SEC-NO-BROWSER-TOKENS` PASS (Playwright chromium, 10.4s).
  Required a fix: `frontend/playwright.config.ts` webServer command `pnpm run dev` →
  `corepack pnpm run dev` (no global pnpm shim on this host).

Frontend `typecheck` PASS (2026-06-17 17:40; machine Node 24, engine warning vs pinned Node
26.3.0). No type errors.

Static scaffold verifier passed:

```sh
sh scripts/verify-all.sh
```

Result: PASS for scaffold file presence, exact version pins, no active copied
`backend-resource-server` routes, no floating Docker `latest` tags, and no npm version
ranges in `frontend/package.json`. The verifier reports expected pending states for
service health, `SEC-NO-BROWSER-TOKENS`, and later service/security checks.

Cheap config gates:

```sh
docker compose config --quiet
GATEWAY_CLIENT_SECRET=LOCAL_DEV_GATEWAY_CLIENT_SECRET__CHANGE_BEFORE_DEPLOY \
  CSRF_SIGNING_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA= \
  sh scripts/render-apisix-config.sh
```

Result: both passed.

Live stack gate:

```sh
sh scripts/up.sh
```

Result: passed after correcting the APISIX image pin to
`apache/apisix:3.16.0-debian`. Keycloak, Valkey, Auth Service, and APISIX reached
healthy status. The stack was later stopped and Docker images/cache were pruned to
recover disk space.

Live harness checks observed green before pruning:

```sh
sh scripts/verify-idp.sh
sh scripts/verify-api-gateway.sh
```

Result: IDP static/discovery/JWKS/service-token checks passed against the already-running
root Keycloak; APISIX Lua decision-table and CSRF fixture parity checks passed.

Harness changes staged for the next run:
- `scripts/verify-idp.sh` now uses the root Keycloak when it is already running instead
  of starting a second Keycloak on the same port.
- `scripts/verify-all.sh` now reports `HARNESS-SERVICE-HEALTH` as PASS only when the
  required Compose services are healthy.
- `scripts/e2e-auth.sh` now runs the focused `SEC-NO-BROWSER-TOKENS` Playwright proof.
- frontend scripts support `pnpm` through Corepack when no global pnpm shim exists.

Current expected proof for future slices:
- failing test/security case is observed red for the expected reason
- slice implementation is observed green through the relevant live gate
- no-browser-token e2e guard remains green once frontend/auth flow exists

## Parallel agents

Completed 2026-06-18 cart review/fix fan-out:
- Cart-service worker owned cart-service correctness fixes and returned green
  `verify-cart-service.sh`.
- Shared substrate worker owned `commerce-security-common`, SpiceDB health, and pin-table
  fixes; returned green common verifier, static SpiceDB verifier, and Compose config.
- Frontend worker owned `frontend/**`; returned green typecheck, focused Vitest, and
  architecture tests.
- Harness worker owned `tests/security/**` and `scripts/verify-all.sh`; returned green draft
  cart security harness.
- Explorers mapped A1-A4 live wiring and checked for missed HIGH/MED risks.

Completed 2026-06-20 Postgres continuation:
- Exploratory subagents reviewed the Compose/gateway/script and order-idempotency seams.
- The orchestrator integrated the order redesign, Postgres repositories, Compose/gateway
  wiring, harness updates, and final watched verification.
- No active subagents remain. Future fan-out should be scoped by service only after the next
  shared contract is explicit.

Cart, catalog, order/payment, and Postgres persistence are accepted. The orchestrator owns
integration, root POM/Compose/gateway/realm wiring, live harnesses, `PROGRESS.md`, and final
verification.

## Blockers

- (2026-11-29) None blocking. Host toolchain on this machine: Temurin 26.0.2.1 via SDKMAN
  (`JAVA_HOME=$HOME/.sdkman/candidates/java/26.0.2.1+1-tem`), Node 26.3.0 via fnm, pnpm 11.7.0 via
  Corepack, Docker via Colima (6 CPU / 12 GiB), compose plugin linked in `~/.docker/cli-plugins`.
  Enterprise managed settings force an approval prompt for every `docker` command (a local allow rule
  cannot override it), so live gates need a human to approve prompts. Git remote is SSH.
- Docker is available with escalation from this shell. Non-escalated Docker socket access is still
  sandbox-blocked, so use the approved/escalated path for Testcontainers, APISIX Lua parity, and
  compose inspection.
- Cold full live stack acceptance (`scripts/verify-live-all.sh`) passed on 2026-07-05 after resetting
  the stale local Postgres dev volume and pruning Docker.
- Existing local `postgres-data` volumes from before the per-service DB-role patch can fail the new
  login/password/owner expectations until recreated (`docker compose down -v && sh scripts/up.sh`) or
  repaired. The 2026-07-05 accepted run proved a fresh volume is healthy.
- Host disk is still the practical constraint: after the 2026-07-04 full offline, live, and browser
  E2E run, `/System/Volumes/Data` had about 4.2 GiB free. Do not start another cold full-stack build
  without checking disk first. Prefer warm-stack `LIVE_ALL_SKIP_UP=1` loops when iterating.
- Host disk remains the dominant constraint (Mac ~99% full). The 2026-06-22 session BRICKED once at
  ENOSPC (~265 MiB free) mid-battery and recovered via `docker system prune -af` + VM TRIM. Reliable
  recipe before a full live run: `docker system prune -af --volumes` (also yields a pristine DB), then
  WAIT for the host to TRIM back up (it climbed 4.2 -> 8.1 GiB over ~5 min) BEFORE launching — a cold
  full battery needs ~6-7 GiB and ends ~2 GiB. After the run: `sh scripts/down.sh` + prune. Prefer the
  per-service SKIP_UP harnesses against an already-running stack when iterating. A transient Docker Hub
  404 on `eclipse-temurin:26-*` also occurred this session; re-pulling cleared it. After the accepted
  run the stack is down; disk was ~3.2 GiB and still TRIM-recovering.
- Local shell has Node 24.12.0; `frontend/package.json` pins Node 26.3.0, so pnpm emits
  an engine warning until Node is switched.
- Harness evidence belongs in verifier output, tests, scripts, and `PROGRESS.md`.
- Future `scripts/agent-init.sh` and `scripts/agent-loop.sh` are intentionally deferred
  until the stack and verifier exist.
- Do not run Maven-cleaning gates in parallel. `verify-all.sh` and `e2e-cart.sh` both call
  Maven clean paths; running them concurrently caused a transient missing-class compile
  failure that disappeared when rerun sequentially.

## Session handoff

2026-11-29 close-out: tree clean, master == origin/master (`db46a4a`). Read
`docs/idea-in-plain-english.md` first for the design. All gates were green in watched runs
(`verify-all.sh`, `verify-live-all.sh` with 15 SEC checks, browser E2E 16/2 skipped/0 failed). The
stack is torn down. See "Exact next action" for the three optional follow-ups.

2026-07-05 heavy live acceptance is green from a cold Docker state. The first rerun exposed the stale
Postgres dev-volume credential problem (`catalog_app` auth failure); the human directed Docker cleanup
and cold restart, so Codex ran `docker compose down -v`, `docker system prune -af --volumes`, then
`JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn sh scripts/verify-live-all.sh`. The
second cold run passed all live SEC gates. The accepted stack was torn down and Docker was pruned
again; final disk was about 6.9 GiB free. Next action is review/commit of the accepted Fable 5/local
Postgres isolation slice, not another live rerun unless code changes.

2026-07-04 Fable 5 review/fix pass is patched and locally verified at the static/unit/context level.
The final completion review removed accidental CI, added per-service Postgres logins, strengthened
the transactional checkout proxy guard, and re-ran `verify-all.sh` with Docker escalation under Java
26. The 2026-07-05 cold live rerun closes the remaining live acceptance gap.

2026-07-04 publishability pass is accepted and ready to commit locally. It changed only docs:
README, architecture diagrams, production-hardening wording, a new local runbook, and this progress
handoff. No runtime code changed. The next useful non-code step is a fresh-clone proof on a machine
with enough disk; the next code step is human-directed.

2026-07-04 Codex session accepted the cart/order integration hardening and full E2E rerun. Code fixes
are ready for the accepted-slice local commit: Auth0-style URL namespaced role claims are supported, cart fails closed on
invalid catalog prices, catalog update checks merchant authority before existence, order checkout reads
the real cart service through a client-credentials internal endpoint, and E2E specs no longer depend on
suite ordering or static merchant SKUs. All requested tests passed, including `verify-all.sh`,
`verify-frontend.sh`, `verify-live-all.sh`, and the full Playwright E2E directory. Stack should be torn
down after this session to protect disk. No outstanding correctness findings from this pass; next work is
on human direction.

## Session log

Append-only, timestamped chronology (newest at the bottom); captures non-commit events too.

- 2026-06-17 16:42 PDT — Codex — committed docs/agent-loop baseline (`58f9c73`).
- 2026-06-17 16:55 PDT — Codex — committed BFF front-door scaffold (`d8dc180`): auth-service,
  APISIX auth-only routes, renamed Keycloak realm, frontend shell, honest `verify-all.sh`;
  pruned portability/conformance/distributed-lock harnesses.
- 2026-06-17 (16:55–17:34) PDT — Codex — first live boot. Found `apache/apisix:3.17.0` does
  not exist; corrected the pin to `3.16.0-debian` across PLAN.md, compose.yaml, the Lua test,
  and verify-all. Stack then booted green: JDK 26 auth-service built; Keycloak 26.6.3, Valkey
  9.1.0, APISIX 3.16.0 healthy. `verify-idp.sh` + `verify-api-gateway.sh` passed live. Patched
  `verify-idp.sh` (use the running root Keycloak, no second instance) and `verify-all.sh` (real
  service health). Fixed the Vite `/auth` proxy to APISIX `:9080`. Authored the
  `SEC-NO-BROWSER-TOKENS` Playwright proof + `e2e-auth.sh` wiring; added a Corepack `run_pnpm`
  helper and committed `pnpm-lock.yaml`. Stopped the stack and pruned Docker to 0B for disk.
- 2026-06-17 17:34 PDT — Codex — committed live-harness fixes (`ce32fa2`); then ran out of tokens.
- 2026-06-17 17:40 PDT — Claude — progress check: tree clean at `ce32fa2`, stack down, disk
  7.3 GiB / 97%. Frontend `typecheck` PASS (machine Node 24). Did not run the full `up.sh`
  rebuild — disk below safe headroom (ENOSPC/brick risk). Live `SEC-NO-BROWSER-TOKENS` still
  unrun → scaffold slice NOT accepted.
- 2026-06-17 18:15 PDT — Claude — user authorized building at 7.3 GiB. Ran `up.sh` (full
  rebuild, no brick; disk 7.3→6.4 GiB), `verify-all.sh` (all `HARNESS-*` PASS live), and
  `e2e-auth.sh`. First e2e run failed: Playwright webServer used bare `pnpm` (not on PATH);
  fixed `frontend/playwright.config.ts` to `corepack pnpm run dev`. Re-run:
  `SEC-NO-BROWSER-TOKENS` PASS (chromium, 10.4s). **Scaffold slice ACCEPTED.** Uncommitted:
  the playwright.config fix + these PROGRESS updates.
- 2026-06-17 19:19 PDT — Claude — started the authorization-substrate slice. Created
  `commerce-security-common` (Maven module, parent Spring Boot 4.1.0, Java 26) with the gate-2
  JWT primitive: `CommerceJwtValidator` (focused Nimbus JOSE — RS256/JWKS, iss,
  `aud=commerce-api` string-or-array, exp, typ in {JWT, at+JWT}, explicit azp-on-multi-aud),
  `CommercePrincipal`, `InvalidTokenException`. `mvnw clean test` green on host JDK 26 —
  enforcer clean, 10/10 adversarial real-crypto tests; teeth proven by mutating the azp guard.
  (Noted the stale-`.class` trap: a `mv`-revert regressed mtime, so a non-clean run reused the
  mutated class — always `clean`.) Committed pom + src. Rest of the module + the SpiceDB live
  half are next.
- 2026-06-17 21:17 PDT — Codex — fixed stale handoff state and continued the
  authorization-substrate slice locally: added `ScopeAuthorizer`, `ResourceAuthorizer`,
  `DecisionTrace`, `AuthorizationClient` value objects/port, an in-memory fake, module-local
  `AGENTS.md` + `CLAUDE.md` stubs for `auth-service`, `frontend`, and
  `commerce-security-common`, plus `scripts/verify-commerce-security-common.sh` wired into
  `scripts/verify-all.sh`. `sh scripts/verify-commerce-security-common.sh` and
  `sh scripts/verify-all.sh` passed; root harness now honestly gates the common module while
  keeping SpiceDB and later service checks PENDING until implemented.
- 2026-06-17 21:24 PDT — Codex — added the static SpiceDB substrate: pinned
  `ghcr.io/authzed/spicedb:v1.53.0` Compose service, `authorization-service/schema.zed`,
  `authorization-service/seed.relationships`, module-local `AGENTS.md` + `CLAUDE.md`, and
  `scripts/verify-spicedb-static.sh` wired into `verify-all.sh`. Verified
  `docker compose config --quiet`, `sh scripts/verify-spicedb-static.sh`, and
  `sh scripts/verify-all.sh` green for implemented local checks. Did not run live Compose
  image pull/start because disk remains a recorded blocker; schema load, seed apply, real
  SpiceDB adapter, and unavailable-SpiceDB denial proof remain.
- 2026-06-17 22:10 PDT — Codex — completed and accepted the authorization-substrate slice.
  Added official Authzed Java SDK `1.6.0` + gRPC Java `1.72.0`, real
  `SpiceDbAuthorizationClient`, live fake-vs-real contract test, unavailable-SpiceDB
  fail-closed proof, and `scripts/verify-spicedb-live.sh`. First live run exposed invalid
  `--grpc-no-tls` flag for SpiceDB v1.53.0; removed it because plaintext is default unless
  TLS cert/key flags are provided. Re-run passed: schema loaded, seed relationships applied,
  fake-vs-real parity green, unavailable path denies. `verify-all.sh` passed implemented
  checks; full BFF stack/domain-service `SEC-*` checks remain PENDING until cart exists.
  Stopped the SpiceDB container after verification; the image remains cached.
- 2026-06-17 22:31 PDT — Codex — attempted to push commit `f6b62be` after adding `origin`
  as `https://github.com/ajaygodbole7/oidc-service-reference.git`; push failed with
  `Repository not found`. Then ran three parallel workers for the cart slice: cart-service
  module, frontend cart UI, and draft security harness. Integrated their outputs, patched
  cart runtime authz to use real SpiceDB instead of an in-memory fake, aligned cart response
  shape with frontend, removed browser-visible trace details from error responses, added a
  root Maven reactor + `scripts/verify-cart-service.sh`, and wired the draft cart security
  harness into `verify-all.sh`. Sequential verification passed: cart reactor tests,
  frontend typecheck, frontend App Vitest, draft security harness, and `verify-all.sh`.
  Playwright cart e2e remains blocked in this main thread by localhost bind sandboxing and
  the current escalation usage limit.
- 2026-06-18 16:40 PDT — Codex — reviewed Claude's cart-slice findings and ran parallel
  subagents for cart-service fixes, shared substrate fixes, frontend cleanup, harness cleanup,
  A1-A4 mapping, and missed-risk review. Fixed findings B/C/D as needed: cart money/error
  handling, long cent fields, argument-sensitive authz tests, write-denial tests, cart
  `@NullMarked`, copy-on-store in-memory repository, cause-preserving resource authz,
  narrower unavailable handling, graceful SpiceDB shutdown, SpiceDB healthcheck, and missing
  Guava/Error Prone pin docs/assertions. Then implemented A1-A4 local wiring: cart-service
  `CommercePrincipalFilter` using `CommerceJwtValidator`, cart OIDC config, actuator health,
  Dockerfile, Keycloak `cart:read`/`cart:write` scopes, auth-service requested scopes,
  APISIX protected cart routes, Compose cart-service, `scripts/up.sh` cart inclusion, and
  `scripts/verify-cart-spicedb-live.sh`. Verified green: `verify-cart-service.sh`, draft cart
  security harness, static realm smoke, APISIX render, Compose config, frontend typecheck,
  focused frontend Vitest, `verify-cart-spicedb-live.sh` (live SpiceDB, no skipped live test),
  and `verify-all.sh`. Stopped the temporary SpiceDB container. Cart slice remains WIP until
  the full stack/browser/live cart `SEC-*` proofs pass; disk is only 4.7 GiB free.
- 2026-06-18 17:37 PDT — Codex — continued with Docker Desktop up and low disk. Pruned
  Docker builder cache, started the full local stack, and fixed the live cart path. Found
  APISIX retained stale upstream IPs after auth/cart recreate; patched `scripts/up.sh` to
  restart APISIX after service convergence. Added `frontend/tests/e2e/cart-live.spec.ts`
  and `scripts/e2e-cart.sh` for live cart browser checks. First run exposed `/api/cart`
  401s: APISIX was reaching cart-service without a valid service subject. Fixed protected
  cart routes to attach `bff-session` directly, then found Keycloak access tokens lacked
  `sub`; patched the realm to emit stable local `sub` from user `commerce_sub` and added
  static smoke checks. Recreated Keycloak to re-import the realm. Verified green:
  `SEC-NO-BROWSER-TOKENS`, `SEC-CART-CURRENT-USER-SPICEDB`,
  `SEC-SCOPE-WITHOUT-RELATIONSHIP`, `verify-cart-service.sh`,
  `verify-cart-spicedb-live.sh`, `E2E_CART_SKIP_UP=1 sh scripts/e2e-cart.sh`, and
  sequential `verify-all.sh`. A transient parallel `verify-all.sh`/`e2e-cart.sh` Maven
  collision failed once; rerun sequentially passed.
- 2026-06-18 22:48 PDT — Codex — integrated the live cart security fixture work and accepted
  the cart vertical slice locally. Removed unadopted design-note files, added root
  `.dockerignore` to keep repo-root Docker contexts small, and kept Docker build cache pruned
  while disk stayed near-full. Added local/test-only cart relationship/evidence fixtures,
  live cart security verifier, APISIX protected `/api/_test/cart/*` route stripped from
  production-intent renders, SpiceDB relationship touch/delete adapter support, and Playwright
  cases for spoofed headers, browser bearer overwrite, immediate relationship removal,
  missing scope, and non-commerce audience. Found the missing-scope fixture initially failed
  because Keycloak default client scopes always granted cart/audience scopes; moved
  `api.audience`, `cart:read`, and `cart:write` to optional client scopes and kept Auth
  Service requesting them in the normal local profile. Verified green: cart-service Maven
  reactor, frontend typecheck, focused Vitest (33 tests), API gateway verifier, Keycloak
  smoke, `docker compose config --quiet`, `SEC-NO-BROWSER-TOKENS`,
  `SEC-CART-CURRENT-USER-SPICEDB`, `SEC-SCOPE-WITHOUT-RELATIONSHIP`,
  `SEC-RELATIONSHIP-WITHOUT-SCOPE`, `SEC-NON-COMMERCE-AUD`,
  `SEC-SPOOFED-IDENTITY-HEADERS`, `SEC-BROWSER-AUTHORIZATION-OVERWRITTEN`,
  `SEC-RELATIONSHIP-REMOVAL-IMMEDIATE`, `E2E_CART_SKIP_UP=1 sh scripts/e2e-cart.sh`, and
  `sh scripts/verify-all.sh`. Docker build cache is 0B; stack is still running until the
  acceptance commit/teardown step.
- 2026-06-19 17:07 PDT — Codex — implemented and accepted dynamic cart ownership
  provisioning. Added `AuthorizationClient.writeRelationship/deleteRelationship` and
  `ResourceAuthorizer.writeRelationship`, with fake and real SpiceDB adapters using TOUCH
  semantics and a live write→check→delete contract. Cart first-add now resolves by current
  subject only, generates the cart id server-side, writes `cart:{id}#owner@user:{sub}` before
  persistence, and never accepts a client cart id on create; subsequent access uses the normal
  fully consistent gate-4 check. Added service tests for server-generated ids, no save on
  provisioning failure, and bounded provisioning trace evidence. Added `SEC-OWNERSHIP-
  PROVISIONED-FOR-CALLER`, `SEC-NO-RESOURCE-HIJACK`, and
  `SEC-PROVISIONING-FAILS-CLOSED` to the harness. The first live run exposed that APISIX
  `bff-session` cleared `Content-Length`, making proxied POST bodies arrive missing; fixed
  the gateway plugin and verified `sh scripts/verify-api-gateway.sh`. Final watched gates
  green: `sh scripts/verify-cart-service.sh`, `sh scripts/verify-api-gateway.sh`, and
  `CART_SECURITY_SKIP_UP=1 sh tests/security/verify-cart-security-live.sh
  SEC-OWNERSHIP-PROVISIONED-FOR-CALLER SEC-NO-RESOURCE-HIJACK
  SEC-PROVISIONING-FAILS-CLOSED`. Pruned Docker builder cache after rebuild; disk remains
  critically low at about 1.7 GiB free.
- 2026-06-19 21:05 PDT — Claude — catalog vertical slice WIRED + live 2/3; NOT yet accepted
  (blocked by host disk). The catalog-service module (domain/service/web on the four-gate
  ladder) came from Codex workers and is green: 15 module tests + 23 commerce-security-common
  tests. Wired the orchestrator-owned shared contracts: APISIX catalog routes (GET list/detail
  auth-optional with NO `bff-session` for anonymous browsing; POST/PATCH through the full
  `bff-session` ladder), catalog-service in compose + APISIX `depends_on`, `catalog:write`
  realm client scope (optional, Auth Service requests it), a `merchant` Keycloak user
  (`commerce_sub=merchant`) backing the seeded `store:main#manager@user:merchant`, the
  catalog Dockerfile, and the live SEC harness (`tests/security/verify-catalog-security-live.sh`
  + `frontend/tests/e2e/catalog-live.spec.ts`). Found and fixed two real bugs live: (1) adding
  catalog-service to the root reactor broke BOTH cart-service and catalog-service Dockerfiles —
  each copied only its own module POM, so Maven could not parse the reactor; both now copy all
  module POMs. (2) The catalog runner never seeded SpiceDB, so the merchant write failed gate 4;
  the runner now seeds SpiceDB before the tests. Live `SEC-CATALOG-ANONYMOUS-READ-ONLY`: anon
  read 200, anon write deny, and non-merchant (alice) write 403 PASS live through the gateway;
  merchant write (gate-4 `store:main#manage`) is unit-validated (`CatalogApplicationServiceTest`)
  and the seed fix is in place, but the live re-validation is BLOCKED by host disk — the running
  7-container stack consumes GiB while up; free space fell to ~0.5 GiB and a re-run would
  ENOSPC-brick. Committed as a WIP checkpoint, NOT accepted. Next: free host disk to ~6-7 GiB
  (or compact the Docker Desktop disk image), then `sh tests/security/verify-catalog-security-live.sh`
  to confirm the merchant case green and convert to an acceptance commit.
- 2026-06-20 07:18 PDT — Codex — continued from Claude's catalog WIP checkpoint. Found one
  remaining shared-config bug before attempting another live run: `auth-service` default scopes
  included `catalog:write`, but `compose.yaml` overrode `OIDC_SCOPES` without it, so a normal
  local merchant login could fail gate 3 on catalog writes. Patched the Compose default to
  request `catalog:write`. Verified local gates green: `sh scripts/verify-catalog-service.sh`,
  `sh tests/security/verify-catalog-security-draft.sh`, frontend `./node_modules/.bin/tsc
  --noEmit`, frontend focused Vitest (`35` tests), and `verify-all.sh` with Docker hidden from
  `PATH` so it did not hang while Docker was unhealthy. Docker `system df` did not respond
  quickly and was interrupted; host disk was about `3.2 GiB` free, still below the safe live
  stack threshold. Catalog remains WIP, not accepted; next watched gate is the live catalog
  verifier after disk/Docker recovery.
- 2026-06-20 07:35 PDT — Codex — accepted the catalog vertical slice. Pruned Docker builder
  cache and unused images to recover enough space, then ran
  `sh tests/security/verify-catalog-security-live.sh SEC-CATALOG-ANONYMOUS-READ-ONLY` in a
  watched live run. The gate passed all three browser/gateway cases: anonymous read with
  anonymous write denied, authenticated non-merchant write denied, and merchant write allowed
  through `catalog:write` plus SpiceDB `store:main#manage`. The run also re-verified the real
  SpiceDB contract. The full-stack build drove free disk down to about `1.0 GiB`; immediately
  ran `sh scripts/down.sh`, `docker builder prune -af`, and `docker image prune -af`. Final
  disk was about `4.1 GiB` free and `docker system df` reported 0B Docker images, containers,
  volumes, and build cache. Updated handoff to order/payment acceptance mapping as the next
  slice and kept Postgres deferred.
- 2026-06-20 07:42 PDT — Codex — pinned the order/payment acceptance map before service
  scaffold. Added a read-only order/payment draft harness with stable IDs, future commands,
  expected results, and remediation for the five first-slice gates:
  `SEC-PAYMENT-NO-BROWSER-ROUTE`, `SEC-PAYMENT-WRONG-CLIENT`,
  `SEC-PAYMENT-REJECTS-USER-TOKEN`, `SEC-CHECKOUT-IDEMPOTENT-REPLAY`, and
  `SEC-CHECKOUT-IDEMPOTENCY-COLLISION`. Tightened the `PLAN.md` order/payment acceptance row
  around internal-only payment, client-credentials caller validation, user-token rejection,
  and idempotency-before-payment. Verified green with
  `sh tests/security/verify-order-payment-security-draft.sh` and `sh scripts/verify-all.sh`.
  Started parallel workers for `order-service/**` and `payment-service/**` +
  `commerce-security-common/**`; orchestrator retains root/shared wiring.
- 2026-06-20 09:05 PDT — Claude — accepted the order/payment vertical slice from Codex's
  mid-integration handoff. Integrated order-service + payment-service into the root reactor
  (added `verify-order-service.sh` / `verify-payment-service.sh`, wired into `verify-all.sh`);
  implemented the real order→payment S2S client (`HttpPaymentClient`: client-credentials grant
  for the `order-service` client, calls `/internal/payments/authorize`, fails closed; replaced
  the fake bean); fixed all five Dockerfiles to copy every module POM (root reactor parse);
  wired Compose (order-service + payment-service; payment internal-only, no gateway route) and
  APISIX (`/api/orders` routes; no `/internal/payments`); completed two config seams —
  `payments:authorize`/`payment.audience` (S2S) and the missing `orders:read`/`orders:write`
  user scopes (realm + auth-service + Compose). Real bugs found and fixed: payment port is 8085
  (not 8080) in the S2S URL; an APISIX comment tripped the no-payment-route invariant check; and
  a context-startup failure — `OrderConfig.paymentClient` injected a `RestClient.Builder` that
  order-service does not auto-configure, so the container exited 1 on boot (the focused unit
  tests never loaded the context). Fixed with `RestClient.create()` and added
  `OrderServiceContextTest` (`@SpringBootTest`) to guard the context-startup seam. Watched live
  run green via `sh tests/security/verify-order-payment-security-live.sh`: SEC-PAYMENT-NO-BROWSER-ROUTE
  (gateway 404), SEC-PAYMENT-WRONG-CLIENT (non-order client-credentials token → 401),
  SEC-PAYMENT-REJECTS-USER-TOKEN (ServiceJwtValidator contract — Direct Access Grants are
  disabled on every client, so a live user token cannot be minted out-of-band),
  SEC-CHECKOUT-IDEMPOTENT-REPLAY and SEC-CHECKOUT-IDEMPOTENCY-COLLISION (Playwright). Disk
  needed a Docker Desktop clean restart mid-effort (the 9-container stack exhausted host disk to
  ~0.27 GiB); the accepting run completed at ~7.8→5.8 GiB. Tearing down + pruning after the
  acceptance commit. Next: no further slice without human direction; Postgres stays deferred.
- 2026-06-20 13:50 PDT — Codex — continued from Claude's Postgres handoff and accepted the
  Postgres persistence slice. Catalog, cart, order, and payment now use local
  `postgres:18.4` with per-service DBs, Flyway migrations, Spring Data JDBC repositories,
  application datasource config, and Testcontainers repository coverage. Order was the
  careful redesign: idempotency records now claim `(subject, idempotency_key)` before
  payment, keep `order_id` nullable while in-flight, link the persisted order
  transactionally, replay exact duplicate bodies without another payment call, and reject
  same-key/different-body collisions before payment. Found and fixed a real Postgres 18
  Compose issue: the named volume cannot mount at `/var/lib/postgresql/data`; changed it to
  `/var/lib/postgresql` and recreated the disposable local dev volume. Verified green:
  `docker compose config --quiet`, `sh scripts/verify-order-service.sh`,
  `sh scripts/verify-cart-service.sh`, `sh scripts/verify-catalog-service.sh`,
  `sh scripts/verify-payment-service.sh`, `ORDER_PAYMENT_SECURITY_SKIP_UP=1 sh
  tests/security/verify-order-payment-security-live.sh`, `CATALOG_SECURITY_SKIP_UP=1 sh
  tests/security/verify-catalog-security-live.sh`, `CART_SECURITY_SKIP_UP=1 sh
  tests/security/verify-cart-security-live.sh`, and `sh scripts/verify-all.sh` while the
  stack was healthy. `verify-all.sh` passed `HARNESS-SERVICE-HEALTH` and
  `HARNESS-POSTGRES-INIT`; it still lists live SEC rows as explicit PENDING because it does
  not yet orchestrate those live scripts itself. Docker disk stayed tight at about 3.5 GiB
  free after the run, so teardown/prune should follow if no immediate live follow-up is
  needed.
- 2026-06-20 15:30 PDT — Claude — added `scripts/verify-live-all.sh`, the one-command live
  acceptance orchestrator (stack up once, then cart/catalog/order-payment live SEC gates via
  each harness's SKIP_UP flag) — the live counterpart to `verify-all.sh`. The consolidated run
  exposed two cross-gate defects the per-service gates had missed: (1) cart dynamic-ownership
  was not idempotent against persistent Postgres (admin's cart survives runs while SpiceDB
  resets on a fresh `up` → gate-4 403) — the reset now clears non-seeded carts from `cart_db`;
  (2) the cart harness `DEFAULT_SCOPES` was stale (cart-only), so `restore_default_auth`
  narrowed auth-service's `OIDC_SCOPES` and broke the catalog/order gates run after it (catalog
  merchant write → gate-3 403) — now the full set incl `catalog:write`, `orders:read`,
  `orders:write`. Watched green: `LIVE_ALL_SKIP_UP=1 sh scripts/verify-live-all.sh` — all three
  live SEC gates passed (15 SEC PASS, 10 Playwright) against the 10-container Postgres-backed
  stack. Committed 0663ab4. Tore the stack down + pruned afterward.
- 2026-06-20 19:44 PDT — Codex — checked Claude's latest commit and moved the next loop into
  platform verification. Added live `SEC-SPICEDB-UNAVAILABLE` to the cart harness and case
  catalog: the harness stops SpiceDB, verifies cart reads and writes fail closed with bounded
  `resource authorization unavailable` evidence and no token material, then restarts SpiceDB
  and restores schema/seed relationships. Also added a known-case guard so the cart live
  harness cannot silently pass an unknown requested `SEC-*` ID. Fixed the stale Claude commit
  id in this handoff from `915bcbb` to the actual `0663ab4`. Verified green:
  shell syntax checks, Playwright case listing, `sh tests/security/verify-cart-security-live.sh
  SEC-SPICEDB-UNAVAILABLE`, and `LIVE_ALL_SKIP_UP=1 sh scripts/verify-live-all.sh` after the
  stack was up. The full live run passed cart, catalog, and order/payment gates with the new
  outage proof included.
- 2026-06-20 20:01 PDT — Codex — moved the next platform-verification loop into harness-only
  Security Trace evidence. Added APISIX `X-Trace-Id` propagation with bounded trace-id
  validation, extended the cart `test-fixture` evidence endpoint to run the real current-cart
  application-service read path and return bounded `DecisionTrace` evidence, and added
  `SEC-SECURITY-TRACE-EVIDENCE` to the Playwright cart live suite, cart harness known-case
  list, stable case catalog, `verify-all.sh` pending catalog, and PLAN acceptance text.
  Verified green: shell syntax, one-test Playwright listing, `sh scripts/verify-cart-service.sh`,
  frontend typecheck, `sh api-gateway/tests/test-lua-unit.sh`, and
  `sh tests/security/verify-cart-security-live.sh SEC-SECURITY-TRACE-EVIDENCE`. The live gate
  proved bounded trace ID, gateway session/JWT proof, stripped unsafe headers, masked token
  fingerprint, and separate scope/resource traces with no token material.
- 2026-06-20 20:11 PDT — Codex — reran the full live acceptance orchestrator against the
  already-running Postgres-backed stack after adding `SEC-SECURITY-TRACE-EVIDENCE`. Watched
  `LIVE_ALL_SKIP_UP=1 sh scripts/verify-live-all.sh` green: cart passed all live SEC cases
  including trace evidence and SpiceDB outage, catalog passed anonymous-read/merchant-write
  gates, and order/payment passed payment route/client/audience plus checkout idempotency
  gates. Disk warned at ~4 GiB free during the run; then the stack was torn down and Docker
  images/build cache were pruned back to 0B, leaving host disk at about 9.0 GiB free.
- 2026-06-20 16:10 PDT — Claude — reviewed Codex's `62bd8b3` (SpiceDB outage) and `ec9664f`
  (trace evidence) as sound (test-fixture-only evidence endpoint, no token leak, bounded
  `X-Trace-Id`, gate-message wording matches `ResourceAuthorizer`) and pushed both to origin.
  Then added `scripts/verify-architecture.sh`, a source-import architecture boundary gate wired
  into `verify-all.sh`. It enforces, per backend service: domain purity (no framework/other-layer
  imports), web never importing persistence, and the gate authorizers used only at the service
  boundary (service + config), with a positive check that cart/catalog/order invoke both
  ScopeAuthorizer and ResourceAuthorizer (payment is S2S, excluded). Chose source-import over
  ArchUnit deliberately: the build JDK is Java 25 and ASM/ArchUnit lag new class-file versions,
  and the strict enforcer fights ArchUnit's transitive deps — grep-over-imports is
  Java-version-proof and dependency-free. Verified: passes clean; teeth proven both ways (a
  domain `org.springframework` import fails `ARCH-DOMAIN-PURE-cart`; removing a service's
  `ScopeAuthorizer` import fails `ARCH-GATE-SCOPE-PRESENT-cart`), both reverted. Static-only,
  no Docker.
- 2026-06-20 16:40 PDT — Claude — extended `scripts/verify-architecture.sh` with a frontend
  section enforcing the SPA browser token boundary on app source (App.tsx/main.tsx/auth.ts;
  test files excluded): no token names (access/refresh/id), no Authorization header, no direct
  IdP/token-endpoint/client_secret calls, and no auth-state storage or document.cookie writes.
  Complements `frontend/src/architecture.test.ts` (vitest, run by the heavier verify-frontend.sh)
  by giving verify-all fast, pnpm-free, stack-free static coverage. Used `find` to enumerate app
  files after a positive control caught that BSD `grep --include/--exclude` silently scans nothing
  here (a false-green); the gate now fails loudly if it ever scans zero files. Verified green;
  teeth proven (an `access_token` reference fails ARCH-FE-NO-TOKEN-NAMES; a `localStorage.setItem`
  fails ARCH-FE-NO-AUTH-STORAGE), both reverted.
- 2026-06-20 17:20 PDT — Claude — started the final documentation slice. Wrote `README.md` (the
  missing entry point: four-gate ladder, architecture/request path, run, verify, token boundary;
  committed aae9c86) and the core security trio under `docs/`: `architecture.md`,
  `authorization-model.md`, and `token-model.md`. All clean (no marketing/slop, no em-dashes) and
  doc/code-synced: the schema block matches `authorization-service/schema.zed`, ports match
  `scripts/up.sh`, scopes/audiences/clients match the realm, and SEC-* IDs match the live suite.
  Remaining docs: domain-modeling, security-behind-the-scenes, business-flows,
  security-verification, threat-model, production-hardening. Noted that `up.sh` references a
  non-existent `SECURITY.md`.
- 2026-06-21 — Claude — wrote the builder-audience docs `docs/domain-modeling.md` and
  `docs/security-behind-the-scenes.md`. Snippets grounded in real source: the `CartController`
  add-item handler, the `CartApplicationService` gate sequence (requireScope CART_WRITE → resolve
  cart → requireAllowed WRITE → save), and the `auth.ts` fetch shape (credentials:include +
  X-XSRF-TOKEN). Caught and fixed a fabricated `request.toCommand()` before commit. Remaining
  docs: business-flows, security-verification, threat-model, production-hardening.
- 2026-06-21 — Claude — wrote the operator-audience docs `docs/business-flows.md` (browse → sign
  in → cart with dynamic provisioning → checkout with idempotency and S2S payment → order
  read/cancel, grounded in the real APISIX routes and the order schema's read/cancel split) and
  `docs/security-verification.md` (the four verify gates, the checked-in SEC-* catalogs, the
  ARCH-* checks, and evidence discipline). Doc/code-synced. Remaining docs: threat-model,
  production-hardening.
- 2026-06-21 — Claude — completed the documentation slice using two parallel sub-agents (one per
  remaining doc) with orchestrator review. The sub-agents wrote `docs/threat-model.md` (a threat,
  control, proof table) and `docs/production-hardening.md` (all ten PLAN documents-not-builds
  items). Orchestrator review caught and fixed: `---` separators in threat-model (the other docs
  use none); a `frontend` listed as a Compose service in production-hardening (it runs via the Vite
  dev server, not Compose); and 19 em-dashes I had introduced as list separators in
  README/SECURITY/token-model (replaced with colons to match the existing doc convention). Verified
  the `id_token_hint` logout claim and the `typ` (`JWT`/`at+JWT`) validator claim against source
  before keeping them. Also wrote `SECURITY.md` (resolving the up.sh dangling reference) and added
  the README documentation map. Consolidated grep gate over the docs: zero em-dashes, zero stray
  separators, no slop words, all intra-doc links resolve. Documentation slice and PLAN build order
  complete.
- 2026-06-21 — Claude — mined `../boot4-reference` (7 parallel analysis agents) for cross-cutting
  Spring quality, then shipped a hardening slice via a foundation agent + 4 parallel per-service
  agents. Built a shared `commerce-web-starter` (auto-config RFC 9457 GlobalExceptionHandler,
  TsidGenerator, keyset CursorPaginator, TraceIdFilter, sealed ApiException hierarchy) adopted by all
  4 services (their copied `RestExceptionHandler`s deleted). TSID storage ids; `@Version` (cart
  threads the version through the domain so the lock bites; order reload-converge for recover-forward;
  payment insert-only; `existsById` TOCTOU removed); catalog cursor pagination (default 20, capped);
  typed validated `@ConfigurationProperties` + fail-closed preshared-key; order S2S connect/read
  timeouts + transient-only retry + datasource-proxy N+1 guard; payment status enum; catalog
  PATCH->PUT. Completeness pass: every repository operation has a real-Postgres Testcontainers test
  and every API endpoint has RFC 9457 error tests — the latter caught a real bug (cancelling an
  already-cancelled order returned 500 -> now 409 via `OrderAlreadyCancelledException`). Three
  live-only defects the host gates missed and the live e2e caught: `@Transactional(REQUIRES_NEW)` on a
  `final` class broke the order context (Boot CGLIB cannot subclass final -> dropped `final`); the new
  `commerce-web-starter` module was missing from each service Dockerfile's in-container `-am` reactor
  build context (added the COPY lines); and the RFC 9457 authz handler over-scrubbed (blanket-replaced
  the safe gate-3 scope reason -> fixed to return the safe `getMessage()` and log only the sensitive
  `DecisionTrace`). Full acceptance green (verify-all + verify-live-all 17 SEC + verify-frontend).
  Committed + pushed `40f2170`.
- 2026-06-21 — Claude — unified the per-service auth-filter 401s to the full RFC 9457 shape via a
  shared `ProblemDetailWriter` (filters run pre-DispatcherServlet so they write the body directly;
  `TraceIdFilter` is now `@Order(HIGHEST_PRECEDENCE)` so the filter-401 carries the trace id). The
  live run caught a token-material-guard false positive (the `INVALID_TOKEN` errorCode matched the
  substring `id_token`); tightened the e2e guard to word-boundary the claim names (the JWT-string
  pattern still catches a real leak). Full acceptance green. Committed + pushed `60ce1e5`. Then tore
  the stack down (`docker compose down -v`) and pruned the build cache (3.57 GB freed inside the VM).
- 2026-06-21 — Claude — ran a staff-engineer review + a 3-agent doc-vs-code sync audit; both confirm
  the docs lag the two hardening commits. Updated this PROGRESS.md (Current slice + Exact next action +
  Session handoff + this entry). Open findings for the next loop: the broader doc-sync
  (README/PLAN/AGENTS + `docs/`, and correcting `docs/production-hardening.md`'s now-FALSE
  TSID/@Version "not built" claims), the catalog-service dev preshared-key default (a real fail-closed
  gap vs cart/order), and the verification-parity gaps. Declined ArchUnit/NullAway/PIT/CVE-scanners
  (user call) as overkill for a teaching reference.
- 2026-06-21 — Claude — fixed all four staff-review findings (commit 6b9905d, pushed). (1) catalog
  fail-closed: dropped the `CatalogProperties` compact-constructor preshared-key default-fill and the
  `application.yml` fallback, added a test-resource key so the `@SpringBootTest` context still boots;
  an unset `CATALOG_SPICEDB_PRESHARED_KEY` now fails `@NotBlank` at boot like cart/order. (2) added
  `scripts/verify-commerce-web-starter.sh` (reactor `-pl ... -am` since the starter depends on
  commerce-security-common), wired into `verify-all.sh`. (3) `verify-architecture.sh` gained
  `ARCH-STARTER-GENERIC` (the starter imports no service package). (4) cart + order
  `CommercePrincipalFilter` got the `CartTokenValidator`/`OrderTokenValidator` SAM seam (production
  adapts the final `CommerceJwtValidator` via a method ref) plus an invalid-token reject-branch test
  each. Diagnosed a spurious red first: Docker Desktop had quit, so every `@SpringBootTest` +
  Testcontainers test errored with "Could not find a valid Docker environment" (not a code fault).
  Restarted Docker, re-ran green: `verify-architecture` + `verify-commerce-web-starter` +
  `verify-catalog/cart/order` all pass. Proved both new guards bite: a starter service-import fails
  `ARCH-STARTER-GENERIC`; an unset catalog preshared-key fails the fail-closed boot (`@NotBlank`
  rejected value [null]). Teeth-proofs reverted clean.
- 2026-06-22 — Claude — shipped a human-directed frontend-modernization slice (beyond the PLAN build
  order). Re-architected the SPA to TanStack Router (code-based, createRootRouteWithContext, loaders +
  ensureQueryData, lazy routes, defaultPreload "intent"/staleTime 0) + TanStack Query (queryOptions
  factories, useSuspenseQuery, single QueryClient, AbortSignal threading), shadcn/Radix + Tailwind v4
  screens (catalog grid, product detail, cart), the React Compiler (via @rolldown/plugin-babel +
  reactCompilerPreset target 19 — manual memo removed, since plugin-react v6 transforms with oxc and
  has no `babel` key), and React 19 Actions (useActionState sign-out). Added
  docs/frontend-bff-oidc-practices.md and rewrote the Playwright e2e to the new routes (all 15 SEC-*
  titles + assertNoBrowserTokens preserved). Token boundary held: architecture.test.ts +
  eslint-boundary.test.ts + ARCH-FE-TOKEN-BOUNDARY green; pnpm verify 57/57 + build + bundle in budget;
  playwright --list 20 specs. Committed + pushed d9fe023.
- 2026-06-22 — Claude — ran the full live battery to validate the e2e rewrite; it BRICKED once at
  ENOSPC (~265 MiB) on a 99%-full Mac, recovered via `docker system prune -af` + VM TRIM, and a
  transient Docker Hub 404 on `eclipse-temurin:26-*` was cleared by re-pulling. The battery then caught
  TWO real regressions the unit/static gates could not. (1) The SecretSentinel boot guard (from
  6b9905d) aborted cart-service under the cart live harness's `test-fixture` profile — `test-fixture`
  was missing from SecretSentinel.LOCAL_PROFILES {local,dev,test}; added it (warn, not fail) + locked
  with SecretSentinelTest (6/6) and the order SecretSentinelGuardTest (5/5). Committed + pushed 6e31f0e.
  (2) The FE catalog model (carried unchanged from the old App.tsx) required `description` and lowercase
  inventoryStatus, but the catalog ProductResponse has no `description`/`imageUrl` and serializes the
  UPPERCASE enum (IN_STOCK/...), so every live product failed isCatalogProduct ("Catalog response had
  an unexpected shape"). Aligned the model (uppercase status, optional description, added sku), guarded
  the screens, updated fixtures + the cart.spec mock; pnpm verify 57/57. Committed + pushed 1e66e7a.
- 2026-06-22 — Claude — fixed the two backend follow-ups the battery surfaced. (1) catalog-service
  returned 500 on a duplicate SKU; PostgresProductRepository.save now catches Postgres's
  DuplicateKeyException for products_sku_key and throws the shared ConflictException (slug
  "duplicate-sku") -> 409, mirroring order's PostgresIdempotencyRepository; proven by
  PostgresProductRepositoryTest.insertWithDuplicateSkuThrowsConflict (Testcontainers, 7/7). (2) the
  catalog live harness left its merchant product in the persistent volume (a re-run hit the duplicate
  conflict); it now deletes test products (sku LIKE 'SKU-%'; the seed uses TYPE-NNN) before the
  Playwright run, mirroring the cart harness's DELETE-non-alice/bob-carts. Committed + pushed 858f932.
  Then freed host disk (`docker system prune -af --volumes` -> pristine DB; waited for the VM to TRIM
  4.2 -> 8.1 GiB) and ran the FULL live battery cold: `sh scripts/verify-live-all.sh` EXIT 0 — all 17
  SEC-* gates green (cart 11, catalog incl. merchant-write 201, order/payment 5) and every Playwright
  spec passed, no brick (ended ~2.0 GiB). Tore the stack down; disk recovering via TRIM (~3.2 GiB).
  Reference is feature-complete + FE-modernized with zero outstanding findings; next slice is
  human-directed.
- 2026-06-22 — Claude — built the checkout + cart-mutation React 19 Actions slice, TDD (failing e2e
  first). Wrote tests/e2e/checkout.spec.ts (mocked) red, watched it fail for the right reason (no
  add-to-cart button), then implemented via a focused agent: add-to-cart Action + qty stepper +
  optimistic header badge (ProductDetail/AppShell), a /cart checkout form + Place-order Action minting a
  crypto.randomUUID() Idempotency-Key, a lazy /orders/$orderId confirmation route (OrderRoute), a
  per-line Remove Action, and commerce.ts Order types/validators + addCartItem/removeCartItem/placeOrder/
  fetchOrder + orderQueryOptions. Self-verified the inner loop (not just the agent's claim): pnpm verify
  62 tests + bundle 125.2 KB, full mocked playwright suite 5 passed/16 skipped (no cart.spec/auth.spec
  regression), all new mutations route via callApi (token boundary held). Authored a self-cleaning live
  four-gate e2e (tests/e2e/checkout-live.spec.ts). The warm live run (images cached, no disk dance) was
  clean on regression — verify-live-all 17/17 SEC green — and the live e2e caught two things in my own
  test: (1) it asserted the product NAME in the cart, but the live cart echoes the productId (cart-service
  TODO; fixed the assertion to the id and logged the follow-up); (2) emptyTheCart raced the cart loading
  skeleton with a bare count() (fixed to wait for the cart to settle). Re-ran checkout-live green
  (1 passed). Slice live-accepted; committed + pushed + stack torn down.
- 2026-06-23 — Claude — closed the cart-name follow-up (FE-only). CartView's CartItemList now resolves
  each line's display name from the catalog (useQuery(catalogQueryOptions()) + a productId->name map),
  falling back to the cart-service id echo. TDD: added a CartView component test (seed catalog -> assert
  the resolved name) red, watched it fail (the line showed the productId echo), implemented the join,
  green. Updated the mocked checkout.spec (cart item id = productId, so it exercises the join) and
  switched checkout-live's cart assertion from the productId to the resolved name. pnpm verify 63 (bundle
  125.3 KB); live: verify-live-all 17/17 SEC (no regression from CartView fetching the catalog on /cart)
  + checkout-live green (cart shows "Starter Mug"). Committed; stack torn down.
- 2026-06-28 — Claude — recovered a Docker brick, then validated Codex's uncommitted productId refactor
  with a full test rerun and committed+pushed it. Brick: host disk hit 1.6 GiB (100%) and the Docker
  daemon was down (Docker Desktop backend alive but the linuxkit VM had stopped; Docker.raw held ~6 GiB
  sparse). Recovery: graceful-quit + restart Docker Desktop (daemon back in ~9s), then
  `docker system prune -af --volumes` (3.2 GB) → host TRIM-recovered 1.6 → 9.3 GiB. Pre-pulled all
  infra + eclipse-temurin base images (no 404 this time). Reviewed Codex's change (uncommitted, 10
  files): cart-service CartResponse.Item gains a first-class `productId`; FE WireCart/normalizeCart
  derives `productId ?? id`; CartView + OrderRoute resolve catalog names by productId — a coherent
  end-to-end extension of the FE-only join. Full rerun, all green: pnpm verify 63; root reactor
  `mvnw clean test` BUILD SUCCESS (commerce-security-common, commerce-web-starter, cart/catalog/order/
  payment, Testcontainers); verify-all offline gate exit 0; live battery (one cold up, infra cached) —
  verify-live-all 17/17 SEC + checkout-live + SEC-NO-BROWSER-TOKENS all EXIT 0. Committed Codex's 10
  files as 9e82829, pushed (b86ddbd..9e82829). The cold run drove disk to ~1 GiB; pruned the build cache
  (kept the 4 GB service+infra images) and let TRIM recover. NOTE: the host is chronically ~99% full —
  always free + TRIM disk before a full live run; it bricked once mid-session and the fix is restart
  Docker Desktop → prune → wait for TRIM.
- 2026-06-28 10:54 PDT — Codex — implemented the remaining business UI/code fixes in sequence without
  running the Docker live harness. Added merchant catalog management (`/merchant/catalog`) backed by
  existing catalog POST/PUT APIs and React 19 Actions; added catalog-card quick-add via a new
  QuickAddToCart Action; added order history (`GET /api/orders` through APISIX + order-service +
  `/orders` SPA route). Order list preserves the authorization thesis: scope first, owner-sub discovery
  second, per-order SpiceDB `read` check third; Postgres owner columns do not become gate 4. Local gates
  green: `git diff --check`; frontend typecheck; affected Vitest files 10/10; full frontend Vitest
  68/68; frontend lint (2 pre-existing shadcn Fast Refresh warnings only); frontend production build;
  order-service Java 26 `test-compile`; targeted `OrderApplicationServiceTest` +
  `OrderWebErrorHandlingTest` 23/23. Live acceptance remains pending because disk was only about 9 GiB
  free and Docker live runs recently bricked the machine.
- 2026-06-28 17:01 PDT — Codex — patched the code-review findings from the merchant/catalog-card/order
  history slice. `GET /api/orders` now uses the shared keyset pagination contract (`limit`, opaque
  `cursor`, `nextCursor`) via `CursorPaginator`, while still doing scope first, owner-sub discovery
  second, and per-order SpiceDB read checks third. Catalog-card quick-add now actually updates the
  cached cart line and totals optimistically before invalidating/refetching. `ProductCard.detailsLink`
  is now typed as a single `ReactElement` so Radix `Button asChild` cannot receive arbitrary nodes.
  Verifiers green: frontend typecheck; targeted Vitest 6/6; order-service Java 26 test-compile;
  targeted order service/controller tests 23/23; architecture gate; `git diff --check`. Disk incident:
  free space collapsed to 20 MiB and file edits failed; `docker system prune -af --volumes` partially
  recovered about 1 GiB but hung and was interrupted. Live/Docker gates remain pending until disk and
  Docker are safe.
- 2026-06-28 (later) — Claude — recovered the disk, independently re-verified Codex's ce4e890, and
  established that the order-history BROWSER e2e is environment-blocked on this host. Recovery: the daemon
  had gone down with the host at 1.0 GiB (Codex's prune hung mid-state); a fresh Docker Desktop restart
  brought the daemon back clean, `docker system prune -af --volumes` reclaimed ~2.9 GB, and TRIM lifted the
  host 1.0 -> 8.5 GiB. Confirmed ce4e890 is committed AND pushed (HEAD == origin), nothing lost.
  Independent offline re-verify GREEN: pnpm verify 68/68 and full reactor `mvnw clean test` BUILD SUCCESS
  (all 6 modules) incl. OrderApplicationServiceTest (paginated listOrders), OrderWebErrorHandlingTest, and
  PostgresOrderRepositoryTest (keyset findByOwnerSub over-fetch vs real Postgres). Then attempted the live
  order-history battery (verify-live-all + extended checkout-live) THREE times — all disk-failed: (1) a
  stage-2 hard brick at 0 GiB from a 5.8 GiB start (Bash tool ENOSPC; the /orders load bounced to
  /auth/login under no-disk), (2) a Docker daemon-down (non-disk), (3) from a HEALTHY 7.9 GiB start the
  cold build + stack drained to ~1.5 GiB with only 1/17 SEC done — stopped via TaskStop before a hard
  brick, torn down, pruned (host back to 6.3 GiB). Conclusion: this Mac cannot sustain a cold full-stack
  live run; the order-history endpoint is accepted on integration + the live 17-SEC regression (which DID
  complete green earlier), and the committed checkout-live order assertion is left to run in CI / on a
  roomier host. A manual `rm` of Docker.raw was attempted as brick recovery but correctly denied by the
  permission classifier (out-of-project destructive delete); the sanctioned restart+prune path was used
  instead. Finished by pruning Docker to 0B and shutting down Docker Desktop (daemon DOWN, disk 6.3 GiB).
  No code changed this pass — docs only.
- 2026-06-29 — Claude — migrated runtime from Docker Desktop to OrbStack (DOCKER_HOST adjusted; 132 GiB
  free); diagnosed and fixed the order-history 401 bug; ran the full browser acceptance and live battery.
  Bug: `CommercePrincipalFilter.shouldNotFilter` in order-service used `path.startsWith("/api/orders/")`
  (trailing slash), so `GET /api/orders` (no slash) bypassed the filter, left no `commercePrincipal`
  attribute, and `GlobalExceptionHandler` mapped the resulting `ServletRequestBindingException` to 401.
  Fix: guard changed to `!(path.equals("/api/orders") || path.startsWith("/api/orders/"))`.
  `checkout-live.spec.ts` 1/1 passed (step 5b: login → checkout → Orders link → `/orders` shows order);
  `LIVE_ALL_SKIP_UP=1 verify-live-all` EXIT 0, all 17 SEC gates green. Slice ACCEPTED and committed (86e6d06).
- 2026-06-29 — Claude — fixed a second live-run defect and deduplicated e2e test helpers (commit 8a42407).
  Defect: after `SEC-SPICEDB-UNAVAILABLE` stops and restarts SpiceDB (in-memory datastore), orders created
  before the restart lose their SpiceDB owner relationships. `listOrders` was calling `requireAllowed`
  (throws on any deny), so a second `checkout-live` run after `verify-live-all` got a 403 on `GET /api/orders`.
  Fix: added `ResourceAuthorizer.filterAllowed` — returns `Optional.empty()` when SpiceDB says
  `relationship_missing` (silent filter for collection endpoints), still throws on `authorization_unavailable`
  (fail-closed invariant preserved). Updated `OrderApplicationService.listOrders` to use `filterAllowed`
  with `flatMap`/`Stream.empty()` filtering. Proven by 3 new unit tests in `AuthorizerPrimitivesTest`
  (13 total) and 1 new integration test in `OrderApplicationServiceTest` (13 total).
  Also extracted the copy-pasted `APP_ORIGIN`, `REALM_NAME`, `KEYCLOAK_AUTH_RE`, `TOKEN_MATERIAL_RE`,
  `SEEDED_MUG_ID`, and `loginAs` from all five live e2e specs into `frontend/tests/e2e/helpers.ts`.
  Full acceptance: `checkout-live.spec.ts` 1/1 passed; `LIVE_ALL_SKIP_UP=1 verify-live-all` EXIT 0,
  all 17 SEC gates green. Stack still up; tear down when done.
- 2026-06-29/30 — Claude — full `/code-review` pass on `origin/master~8...HEAD`; 10 findings confirmed
  across 8 finder angles + 10 verifier agents (all CONFIRMED). Fixed all 10 in commit 2e7b690 (16 files,
  240 ins, 69 del):
  (1) SpiceDB write reordered before Postgres commit in `completeClaimedCheckout` (fail-closed ordering);
  (2) `WHERE owner_sub` removed from `OrderRowRepository.findPage` — SpiceDB is now the sole list-authority;
  (3–4) cursor always encodes last fetched row's id; cursor emitted when `hasMore=true` regardless of
  SpiceDB denials;
  (5) `OrderListResponse.orders` → `.items` (wire convention);
  (6) `ResourceAuthorizer.filterAllowed(List<ResourceRef>)` batch method with virtual threads — `listOrders`
  calls it once, N SpiceDB checks run concurrently;
  (7) `OrderPage.orders` → `.items` in frontend `commerce.ts`;
  (8) `OrderHistoryRoute` rewritten: both queries `useSuspenseQuery`, load-more button with `useState` pages,
  cursor advances via `queryClient.fetchQuery(ordersQueryOptions(cursor))`;
  (9) catalog prefetched in both order route loaders so `useSuspenseQuery(catalogQueryOptions())` finds
  warm cache on first render;
  (10) order line React keys made unique (`${order.id}-${line.productId}`).
  4 new unit tests in `OrderApplicationServiceTest`; `OrderListResponse`, `OrderWebErrorHandlingTest`,
  `OrderIdTsidGenerationTest`, `OrderHistoryRoute.test.tsx` updated throughout.
  Also fixed 4 pre-existing ESLint errors: unused `KEYCLOAK_AUTH_RE` imports removed from
  `auth.spec.ts`, `cart-live.spec.ts`, `catalog-live.spec.ts`, `order-live.spec.ts`.
  Full acceptance: `verify-all.sh` EXIT 0 (offline), `verify-live-all.sh` EXIT 0 (all 17 SEC gates),
  `verify-frontend.sh` EXIT 0 (68/68 Vitest, bundle, SEC-NO-BROWSER-TOKENS).
  Environment notes recorded in Verifier status: JAVA_HOME=~/.sdkman/candidates/java/26.0.1-amzn,
  DOCKER_HOST=unix://$HOME/.orbstack/run/docker.sock, PATH includes ~/.nvm/versions/node/v22.22.3/bin.
  Stack torn down after acceptance. Pushed to origin/master.
- 2026-06-30 19:26 PDT — Codex — pulled remote fixes `251de17` and `cdc33fd`, reviewed the
  order-history cursor changes, and fixed the remaining SpiceDB-filtered pagination edge.
  `listOrders` now scans current-subject candidates until it finds one additional allowed order or
  exhausts the candidate set, so denied same-owner rows neither leak through cursors nor truncate
  older allowed orders. Added/updated unit coverage for scanning past denied candidates, omitting
  cursors when only denied candidates remain, and emitting a cursor when a second allowed order
  remains. Watched verifiers: targeted order-service Java tests 33/33, targeted frontend Vitest 6/6,
  frontend `tsc --noEmit`, architecture gate, and `git diff --check` all passed. No Docker/live run
  for this small service-level follow-up.
- 2026-07-03 08:33 PDT — Claude — root-caused the option-A "login flake" via a Playwright failure
  trace and fixed TWO deterministic harness bugs (NOT environment, as previously suspected):
  (1) `verify-live-all.sh` boots one persistent Vite for the whole battery so the per-case
  `playwright test --grep` invocations reuse :5173 instead of cold-booting (was tripping Playwright's
  30s page-setup timeout on a loaded host — a random case failed each run); (2) removed the stale
  `catalog:write` from `verify-cart-security-live.sh` `DEFAULT_SCOPES` — after option A it's a realm
  role via the `/merchants` group, not a client scope, so its presence in the login authorize made
  Keycloak reject with `invalid_scope` and broke every `loginAs` (catalog/checkout/order) after the
  cart harness ran. The trace showed the authorize URL carrying `catalog:write`. Watched verifiers on
  a warm OrbStack stack: `LIVE_ALL_SKIP_UP=1 verify-live-all.sh` EXIT 0 (cart 5/5, catalog 3/3,
  payment 3, checkout replay+collision); full browser battery 11 passed / 2 scenario-skipped / 0
  failed (the one 409 was a stale `merchant-live-product` SKU from the prior run, re-confirmed clean
  3/3 after clearing it). Env: JAVA_HOME=~/.sdkman/candidates/java/26.0.1-amzn,
  DOCKER_HOST=unix://$HOME/.orbstack/run/docker.sock, node v22.22.3. Committed; stack torn down.
- 2026-07-03 later — Claude — cold-read sweep (commit `1bed879`, after docs-polish `ae7dc61`): made
  every committed file read as if the current design always existed — all SpiceDB/ReBAC/Zanzibar/
  authzed/four-gate/gate-4/git-tag/removal-changelog references now live ONLY in PROGRESS.md
  (verified: zero matches elsewhere). Rewrote comments/docstrings across cart/order/payment,
  commerce-security-common, frontend checkout specs, smoke.sh, verify-architecture.sh, up.sh, and
  module AGENTS.md; rewrote the AGENTS.md/PLAN.md locked-decision archaeology as positive
  current-state. Fixed two stale gates that had been silently failing `verify-all.sh`: the
  HARNESS-PIN-AUTHZED-JAVA pin (removed, plus the grpc/guava/error_prone convergence pins that
  existed only for that client — enforcer stays green), and smoke.sh asserting catalog:write is a
  client scope (it is a /merchants-group realm role — swapped to realm-role+group assertions and
  dropped the orphan catalog:write clientScope from the realm). GlobalExceptionHandlerTest's
  masked-trace case reframed off the SpiceDB/zedtoken DecisionTrace. GOTCHA: editing a comment in
  `V1__create_orders.sql` changed its Flyway checksum, so order-service failed to boot against the
  persisted `order_db` (checksum mismatch) — resolved with `docker compose down -v` + fresh up
  (fresh volumes re-apply V1). Full battery watched-green: `verify-all.sh` EXIT 0 (reactor all
  modules + enforcer + static + smoke + architecture); `verify-live-all.sh` EXIT 0 (cart 5/5,
  catalog 3/3, payment 3, checkout 2); browser E2E 12 passed / 0 failed (2 scenario-gated skips
  covered by the SEC harness). Stack torn down.
- 2026-07-04 07:50 PDT — Codex — fixed the remaining integration issues and ran the full requested
  verifier set. Changes: CommerceJwtValidator treats URL namespaced claim paths as one claim; cart's
  product catalog client fails closed on null/invalid price data; catalog update runs the authority gate
  before product existence; cart exposes a service-token-only internal current-cart snapshot endpoint;
  order checkout uses `order-service` client credentials to fetch the real cart snapshot instead of an
  in-memory fixture; Keycloak realm/smoke/compose config grant `order-service` the `cart-service`
  audience and `carts:read`; browser E2E specs seed checkout carts explicitly, empty carts where needed,
  and use unique merchant SKUs. Watched gates: `git diff --check`; security common; architecture; realm
  smoke; `verify-all.sh` EXIT 0; `verify-frontend.sh` EXIT 0; clean-volume `verify-live-all.sh` EXIT 0;
  full Playwright E2E directory 16 passed / 2 skipped; final `LIVE_ALL_SKIP_UP=1 verify-live-all.sh`
  EXIT 0. A stale local Postgres dev volume caused the first live boot to hit a Flyway checksum mismatch;
  resetting the local dev volume fixed it. Disk remained tight at about 4.2 GiB free.
- 2026-07-04 12:23 PDT — Codex — completed the publishability documentation pass requested by the
  human. Reworked `README.md` into a cold-start landing page with proof points, Mermaid system/request/
  gate diagrams, quick start, verifier matrix, repository map, and explicit reference-vs-production
  boundary. Added Mermaid system and checkout sequence diagrams to `docs/architecture.md`. Added
  `docs/runbook.md` for local setup, verification, targeted loops, common failures, disk recovery,
  Flyway dev-volume reset, and session handoff. Cleaned one stale reader-facing "resource decision"
  phrase in `docs/production-hardening.md`. Verified `git diff --check` and a stale-design grep across
  README/docs/SECURITY/PLAN/AGENTS; no runtime tests run because this was docs-only.
- 2026-07-04 13:51 PDT — Codex — reviewed the attached Fable 5 findings and applied a first
  high-confidence fix wave without committing. Fixed S2S token narrowing, payment wrong-client probe,
  gateway PUT/cancel routes, dead cart test route removal, verifier false-green gaps, no-browser-token
  live orchestration, cart/catalog value-object validation, checkout fingerprint/idempotency-key reuse,
  payment `paymentMethodId` propagation, secret sentinel coverage, and stale current-design docs. Watched
  static/unit/frontend gates are recorded under Verifier status; Docker-backed gateway/Testcontainers/live
  gates were blocked because Docker was unreachable from this shell. Remaining confirmed work: cart
  consume/lock/clear after checkout, idempotency recovery before live-cart fetch, payment failure mapping,
  shared framework-error enrichment, catalog update live coverage, and payment call-count evidence.
- 2026-07-04 13:56 PDT — Codex — fixed Fable 5 transaction atomicity finding #5. The earlier
  `@Transactional` additions were correct but landed on final app-service classes, which can break
  Spring CGLIB proxy creation only at real context startup. Removed `final` from
  `CartApplicationService` and `OrderApplicationService`, added `CartServiceContextTest`, and extended
  `OrderServiceContextTest` to assert the transactional app-service beans are AOP proxies. Verified
  `git diff --check`, `mvn -q -pl cart-service,order-service -am test-compile`, and the targeted
  Testcontainers Spring context tests with escalated Docker access; both cart/order contexts booted
  against Postgres and the proxy assertions passed.
- 2026-07-04 14:18 PDT — Codex — fixed the successful-checkout cart lifecycle finding. Added
  cart-service internal clear semantics (`DELETE /internal/carts/by-subject/{subject}/items?cartId=...`)
  through `CartApplicationService.clearAfterCheckout`, gated by the service token carrying
  `carts:write`; order-service now requests `cart.audience carts:read carts:write`, persists/links the
  order, then clears that exact source cart id. Linked-order idempotent replay now reconstructs the
  original fingerprint from the saved order lines, rejects different-command collisions, retries cart
  clear, and returns without fetching the live cart snapshot (so a consumed cart does not break replay).
  Verified `SMOKE_SKIP_DISCOVERY=1 sh authorization-server/tests/smoke.sh`, `git diff --check`,
  backend `test-compile`, and targeted `CartApplicationServiceTest`, `OrderApplicationServiceTest`,
  and `HttpCartLookupTest`.
- 2026-07-04 15:17 PDT — Codex — continued the Fable 5 pass to close the remaining known code items.
  Completed the auth-service bounded-error logging patch (`AuthController` callback exchange and
  `InternalResolveController` refresh failures), removed Mockito self-attach from
  `InternalResolveControllerTest`, made `commerce.error.base-url` fail fast instead of defaulting to
  `about:blank`, and added a starter test for that guard. Found and fixed one more checkout replay
  asymmetry: when the idempotency insert loses a race and the existing order is already linked,
  order-service now clears the source cart before returning the replay. Watched green: auth focused
  tests, commerce-web-starter focused tests, order focused tests, backend focused suite, backend
  `test-compile`, frontend `tsc --noEmit`, focused frontend Vitest, `git diff --check`, and
  `sh scripts/verify-architecture.sh`. `sh scripts/verify-all.sh` reached Docker-backed gateway Lua
  parity and failed on Docker socket permission; an escalated rerun was rejected by the Codex
  usage-limit gate ("try again at 6:53 PM"), so Docker/live acceptance remains pending without
  workaround.
- 2026-07-04 21:03 PDT — Codex — reviewed Claude's final Fable changes against the attached Fable 5
  artifact and closed the remaining local-reference gaps found in this pass. Removed the accidental
  GitHub Actions CI workflow proposal entirely (local-first/no CI/CD remains the contract). Added a
  proxy assertion for `OrderCheckoutPersistence` so the transactional persist-and-link boundary is
  proven by a real Spring context, not direct-constructor unit tests. Tightened local Postgres
  isolation from database-per-service only to database-plus-login-per-service: `catalog_app`,
  `cart_app`, `order_app`, and `payment_app` own their respective DBs; services default to those
  credentials; `.env.example`, application defaults, Compose, runbook, production-hardening, and
  `verify-all.sh` were updated. Watched green: `git diff --check`; `docker compose config --quiet`;
  `verify-contract-drift.sh`; `verify-architecture.sh`; backend/auth `test-compile`; frontend
  `tsc --noEmit`; focused backend/auth/frontend Fable tests; escalated Testcontainers context tests
  (`CartServiceContextTest` 1/1, `OrderServiceContextTest` 2/2); escalated Java-26
  `scripts/verify-all.sh` EXIT 0. Full live stack acceptance (`scripts/verify-live-all.sh`) was not
  rerun in this pass; `verify-all.sh` correctly left live SEC rows as explicit PENDING because the
  stack was not running.
- 2026-07-05 07:35 PDT — Codex — reran the heavy full live stack acceptance at the human's request:
  `JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn sh scripts/verify-live-all.sh`.
  The cold build completed service image builds and brought Keycloak/Postgres/Valkey healthy, but
  Compose failed before the browser/security probes because `catalog-service` exited during Flyway
  initialization with `FATAL: password authentication failed for user "catalog_app"`; `payment-service`
  exited in the same startup window. `docker compose ps -a` captured catalog/payment exited, auth
  healthy, cart/order/apisix not started. The failed stack was stopped with `docker compose down`
  without deleting volumes. Disk was tight: `/System/Volumes/Data` started around 5.0 GiB free and was
  around 3.4 GiB free after the failed cold build. Next action is a human-approved Postgres dev-volume
  reset or targeted role/password repair, plus disk cleanup, then rerun `scripts/verify-live-all.sh`.
- 2026-07-05 07:51 PDT — Codex — human directed Docker cleanup and cold restart. Ran
  `docker compose down -v` to remove the stale Postgres volume, then `docker system prune -af --volumes`
  to clear images, build cache, and unused volumes; Docker reported 0B images/containers/cache and host
  disk rose to about 7.7 GiB free. Reran
  `JAVA_HOME=/Users/ajaygodbole/.sdkman/candidates/java/26-amzn sh scripts/verify-live-all.sh` from
  cold. It pulled base images, rebuilt auth/cart/catalog/order/payment images, created a fresh
  `postgres-data` volume, booted Keycloak/Postgres/Valkey/domain services/APISIX healthy, and passed
  the full live battery: `SEC-NO-BROWSER-TOKENS`, all cart live cases, all catalog live cases, and
  order/payment live checks including checkout replay/collision with payment call-count evidence. Final
  harness line: `full local live acceptance completed — browser token boundary, cart, catalog, and
  order/payment live SEC gates green`. After acceptance, ran `sh scripts/down.sh` and
  `docker system prune -af --volumes`; then removed the remaining named
  `oidc-service-reference_postgres-data` volume. Final state was stack down, Docker images/containers/
  volumes/build cache all at 0B, and `/System/Volumes/Data` about 7.5 GiB free.
- 2026-11-28 18:21 PST — Claude — set up a fresh host toolchain (Temurin 26.0.2.1 via SDKMAN, Node
  26.3.0 via fnm, pnpm 11.7.0 via Corepack, Playwright Chromium, Compose plugin for Colima, Colima
  resized to 6 CPU / 12 GiB by the human), then ran the infra-image upgrade slice (low-risk batch):
  Keycloak 26.8.2, Valkey 9.2.1, Postgres 18.7, exact Temurin `26.0.2.1_1` base tags. Pin checks red
  first, then `verify-all.sh` EXIT 0 and cold `verify-live-all.sh` EXIT 0, both watched. Committed
  locally, stack torn down with `scripts/down.sh`. APISIX 3.21 and Postgres 19 deferred.
- 2026-11-28 — Claude — ran four independent cold-read reviews (OAuth/BFF, JWT/authz, domain,
  Java/Spring). Human narrowed scope to OIDC/OAuth security. Implemented Batch A (session lifecycle,
  logout_hint cap, https guards, JWT edge tests + blank-sub fix). verify-all EXIT 0, verify-live-all
  EXIT 0, browser E2E 16/2 skipped/0 failed, all watched. Committed locally; stack torn down.
- 2026-11-29 — Claude — Batch B (sub = immutable IdP user id; roles separate from scopes). Gates
  watched green (static, live, browser E2E). Committed locally; stack torn down.
- 2026-11-29 — Claude — Batch C (azp pin, S2S 403 insufficient_scope, bounded order echo, catalog
  Cookie strip, Lua cookie first-wins, XFF pin + live check, postgres role-cred lockstep). Audit-IP
  finding shown to be already mitigated by an APISIX 3.16 default; documented. Gates watched green;
  committed locally; stack torn down.
- 2026-11-29 — Claude — /simplify pass over the four unpushed commits (reuse/simplification/
  efficiency/altitude reviewers). Shared BoundedText (starter), ProblemDetailWriter.writeInsufficientScope,
  DecisionTrace.serviceScope, requireHttps adopted in catalog/payment, DEFAULT_ALLOWED_CLIENT and removal
  of the unpinned public fromJwksUri overloads, logout Optional.or, script cleanups (single-pass
  lockstep, route_block everywhere, polled live check). verify-all EXIT 0, verify-live-all EXIT 0,
  browser E2E 16 passed / 2 skipped / 0 failed, all watched. Committed locally; stack torn down.
- 2026-11-29 — Claude — added live SEC-BACKCHANNEL-LOGOUT (tests/security/verify-backchannel-logout-live.sh,
  auth-security-cases.tsv, wired into verify-live-all): real BFF login, Keycloak admin logout of alice,
  same cookie must get 401. Audit evidence `backchannel_logout_succeeded reason=session_deleted`; red
  proof by pointing commerce-auth's backchannel.logout.url elsewhere (check FAILs), then restored (PASS).
  verify-live-all EXIT 0 (15 SEC checks), verify-all EXIT 0. No application code changed.
- 2026-11-29 — Claude — added `docs/idea-in-plain-english.md` (fresh-context security-expert cold
  read, checked against code) and fixed the doc drift it found (catalog case catalog, README cookie +
  gate-2 lines). Pushed `7d3cd7b` and `db46a4a`; switched `origin` to SSH. Session closed with the
  stack down and nothing in flight.
- 2026-11-30 16:25 — Claude — added the access matrix (`SEC-ACCESS-MATRIX`, 132 cells: 118 live,
  14 covered by named unit/e2e tests) and `HARNESS-ACCESS-MATRIX-COVERAGE` in verify-all. First run's
  10 mismatches were wrong expectations, corrected from the docs; no code changes to services or
  gateway. Also removed the stale "Nothing is built yet" phrase from AGENTS.md (human approved via
  /doctor). verify-all EXIT 0, verify-live-all EXIT 0, watched. Committed locally; stack torn down.
- 2026-11-30 19:45 — Claude — whole-repo Java review (java-code-review skill, 4 parallel reviewers):
  0 blocking. Fixed the security-relevant items only: raw subject/IdP sid in the SessionIndexes
  drain-failure log and exception (now hashed, red-first test), and real assertions in 9
  secret-sentinel tests. verify-all EXIT 0 (after restarting Colima, which had stopped),
  SEC-BACKCHANNEL-LOGOUT live PASS. Committed locally; stack torn down.
