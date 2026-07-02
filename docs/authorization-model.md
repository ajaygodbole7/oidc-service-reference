# Authorization model

Every `/api/**` request clears four independent gates before business logic. Each denies by
default. No gate can be skipped, and no gate substitutes for another.

## The four gates

1. **Gateway session (APISIX).** The opaque `__Host` session cookie is resolved to a
   server-side session and the access token is injected. A request with no valid session gets no
   bearer.
2. **Service JWT (Nimbus).** The service validates the injected JWT: signature against the IdP
   JWKS, `iss`, `exp`, and `aud=commerce-api`. A focused validator is used, not a framework
   resource server, so the accepted token shape is explicit.
3. **Coarse scope.** The application service requires the operation's scope
   (`cart:read`/`cart:write`, `catalog:write`, `orders:read`/`orders:write`). Scopes come from
   the token and answer whether the caller may perform this kind of operation at all.
4. **Fine resource (SpiceDB).** The application service asks SpiceDB about the subject and the
   resource. Single-resource operations issue a per-request `Check` ("may this subject take this
   action on this exact object?"). List operations issue a `LookupResources` ("which objects of
   this type may this subject act on?") - see [List authorization](#list-authorization-lookupresources).
   Both read at a consistency chosen per call; see [Consistency strategy](#consistency-strategy).

Scope and relationship are orthogonal. A `cart:write` token without a `cart:{id}#owner`
relationship is denied at gate 4; an owner relationship without `cart:write` is denied at gate 3.
That pair is `SEC-SCOPE-WITHOUT-RELATIONSHIP` and `SEC-RELATIONSHIP-WITHOUT-SCOPE` in the live
suite.

## SpiceDB schema

Gate 4 uses a small Zanzibar-style schema (`authorization-service/schema.zed`):

```
definition user {}

definition store {
  relation manager: user
  permission view   = manager
  permission manage = manager
}

definition cart {
  relation owner: user
  permission read  = owner
  permission write = owner
}

definition order {
  relation owner: user
  relation support: user
  permission read   = owner + support
  permission cancel = owner
  permission owned  = owner
}
```

- **store** gates catalog writes: a merchant who is `store:main#manager` may `manage`.
- **cart** is owner-only: only the owner reads or writes a cart.
- **order** separates duties: `read = owner + support`, but `cancel = owner`. Assigned support
  staff can read a specific order without being able to cancel it.
- **`order#owned`** is deliberately owner-only and distinct from `read`. It is the permission the
  order-history *list* enumerates (via `LookupResources`), so a support agent's own history is
  their own orders - not every order they can support-read. Reading one such order still works
  through `order#read`; it just is not swept into their list.

## Scope and relationship by operation

| Operation | Scope (gate 3) | SpiceDB check (gate 4) |
| --- | --- | --- |
| Read cart | `cart:read` | `cart:{id}#read` |
| Modify cart | `cart:write` | `cart:{id}#write` |
| Browse catalog | none (anonymous) | none |
| Write catalog | `catalog:write` | `store:main#manage` |
| Read order | `orders:read` | `order:{id}#read` (per-request `Check`) |
| List orders | `orders:read` | `LookupResources(order, owned)` for the ids the caller owns |
| Checkout | `orders:write` | the new order is provisioned to the caller |
| Cancel order | `orders:write` | `order:{id}#cancel` (per-request `Check`) |

## Dynamic ownership provisioning

A cart is created on first add. The service generates the cart id server-side (the client never
chooses it), writes `cart:{id}#owner@user:{subject}` through `ResourceAuthorizer`, then persists.
Later reads and writes use the normal gate-4 check. If the relationship write fails, the
operation fails closed and no cart is returned. These are
`SEC-OWNERSHIP-PROVISIONED-FOR-CALLER`, `SEC-NO-RESOURCE-HIJACK`, and
`SEC-PROVISIONING-FAILS-CLOSED`.

## List authorization (LookupResources)

Order history is a list, and lists are where "filter a database page and check each row" quietly
goes wrong: the cursor can leak the ids of rows the caller may not see, and a page full of denied
rows can turn one request into an unbounded scan. This reference avoids that class of bug by asking
SpiceDB the list question directly.

`GET /api/orders` issues a single `LookupResources(order, owned)` for the caller, which returns
exactly the order ids they may see. The service then keyset-pages *those ids* in Postgres
(`WHERE id IN (:ids) ORDER BY id DESC`, `limit`+`cursor`). SpiceDB owns the allowed set; Postgres
owns only the recency order. Because every id in the page came from the allowed set, the cursor can
never encode an id the caller may not see, and there is no per-row scan to bound.

`ResourceAuthorizer.lookupAllowedResourceIds` is the seam; the `AuthorizationClient` adapter hides
the streaming `LookupResources` call. An unavailable SpiceDB denies here too - the list fails closed
rather than falling back to a database-only query.

## Consistency strategy

SpiceDB reads take a consistency requirement (`ReadConsistency`), which the adapter maps to a
SpiceDB `Consistency`:

- **Point and mutation gates read `fully_consistent`.** Reading or cancelling a specific order, and
  the cart gates, evaluate at the freshest revision - a stale *allow* on a security-critical gate is
  unacceptable. Removing a relationship therefore denies the next such request immediately, with no
  re-login (`SEC-RELATIONSHIP-REMOVAL-IMMEDIATE`).
- **List / read-your-writes paths use a Zookie.** The adapter keeps a high-water `ZedToken` from its
  most recent relationship write and asks order-history `LookupResources` to read
  `at_least_as_fresh` against it. This guarantees an order just written at checkout appears in the
  caller's history immediately, without paying full-consistency latency on every list call. Before
  the first write (a cold process) it falls back to `minimize_latency`.

This is a deliberate revision of the earlier "`fully_consistent` everywhere" rule: full consistency
is kept exactly where a stale allow would be a security problem, and a Zookie is used where the only
requirement is that a caller sees their own recent writes. The high-water token is in-memory per
service instance - correct for the single-node reference; a multi-instance deployment would persist
or share it (see `docs/production-hardening.md`).

## Fail-closed

- SpiceDB unavailable denies. `ResourceAuthorizer` turns an `AuthorizationUnavailableException`
  into a denial, never an allow - for both `Check` and `LookupResources` (`SEC-SPICEDB-UNAVAILABLE`).
- Removing a relationship denies the next single-resource request immediately, because those gates
  read `fully_consistent` (`SEC-RELATIONSHIP-REMOVAL-IMMEDIATE`).
- Ownership columns in Postgres are never consulted for access; gate 4 is the only resource
  authority. The order-history list pages ids returned by `LookupResources`, not a
  `WHERE owner_sub = ?` filter.

## The adapter boundary

Application services call `ScopeAuthorizer` and `ResourceAuthorizer` (in
`commerce-security-common`). The real SpiceDB client sits behind the `AuthorizationClient`
interface, with a fake for tests. `scripts/verify-architecture.sh` enforces that the gate
authorizers are used only in the service layer, never in controllers or the domain.
