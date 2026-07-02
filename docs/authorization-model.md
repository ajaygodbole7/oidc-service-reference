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
4. **Fine resource.** The application service authorizes the specific resource. For genuinely
   relational cases (cart ownership, store management) it asks SpiceDB a per-request `Check`, read
   `fully_consistent`. For orders, ownership is intrinsic to the resource, so access is an
   owner-identity check (`order.owner_sub == token subject`), not a SpiceDB relationship - see
   [Orders: intrinsic ownership](#orders-intrinsic-ownership-not-rebac). Either way, one authorizer
   decides and denies by default.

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
```

- **store** gates catalog writes: a merchant who is `store:main#manager` may `manage`.
- **cart** is owner-only: only the owner reads or writes a cart. Cart ownership is *dynamically
  provisioned* (written on first add), which is why it is a relationship rather than an attribute.
- **order** is intentionally absent. Order ownership is intrinsic (server-set `owner_sub`), not a
  grant, so it is not modeled in SpiceDB - see below.

## Scope and relationship by operation

| Operation | Scope (gate 3) | SpiceDB check (gate 4) |
| --- | --- | --- |
| Read cart | `cart:read` | `cart:{id}#read` |
| Modify cart | `cart:write` | `cart:{id}#write` |
| Browse catalog | none (anonymous) | none |
| Write catalog | `catalog:write` | `store:main#manage` |
| Read order | `orders:read` | owner-identity check (`order.owner_sub == subject`); non-owner is 404 |
| List orders | `orders:read` | identity-scoped: the caller's own orders (`owner_sub = subject`) |
| Checkout | `orders:write` | cart read gate (SpiceDB) before payment; order owner is set server-side |
| Cancel order | `orders:write` | owner-identity check (`order.owner_sub == subject`); non-owner is 404 |

## Dynamic ownership provisioning

A cart is created on first add. The service generates the cart id server-side (the client never
chooses it), writes `cart:{id}#owner@user:{subject}` through `ResourceAuthorizer`, then persists.
Later reads and writes use the normal gate-4 check. If the relationship write fails, the
operation fails closed and no cart is returned. These are
`SEC-OWNERSHIP-PROVISIONED-FOR-CALLER`, `SEC-NO-RESOURCE-HIJACK`, and
`SEC-PROVISIONING-FAILS-CLOSED`.

## Orders: intrinsic ownership (not ReBAC)

Orders are deliberately not in SpiceDB. Ownership of an order is *intrinsic* - it is a property of
the resource (the server-set `owner_sub`), not a grant someone was given. Materializing a
`order:{id}#owner` tuple for every order would duplicate the `owner_sub` column into SpiceDB and, at
millions of orders, mean millions of duplicated tuples plus a dual-write on every checkout. That is
the Zanzibar anti-pattern: model *grants*, not intrinsic attributes.

So order access is authorized as data, inside `OrderApplicationService`:

- **Read / cancel a specific order**: `orders:read` / `orders:write` scope, then an owner-identity
  check - `order.owner_sub == token subject`. A non-owner is reported as **404 Not Found** (never a
  distinct 403), so order ids cannot be enumerated by non-owners.
- **List order history**: `orders:read` scope, then identity-scoped retrieval of the caller's own
  orders (`WHERE owner_sub = :token_subject`, keyset-paged id-DESC). The subject comes from the
  validated token, never the request, so this is a scoped read of the caller's own data, not a
  `WHERE owner_id = ?` IDOR shortcut. The cursor only ever keys on the caller's own order ids.

This is where the reference teaches *when* ReBAC earns its cost. SpiceDB is reserved for the
genuinely relational, sparse cases - cart ownership (dynamically provisioned) and store management -
where "who may act on this" is a grant, not an attribute the resource already carries.

## Fail-closed

- SpiceDB unavailable denies. `ResourceAuthorizer` turns an `AuthorizationUnavailableException`
  into a denial, never an allow (`SEC-SPICEDB-UNAVAILABLE`). This gates cart and catalog; checkout
  also fails closed here because it runs the cart read gate before payment.
- Removing a relationship denies the next request immediately, because the SpiceDB gates read
  `fully_consistent` (`SEC-RELATIONSHIP-REMOVAL-IMMEDIATE`).
- Order ownership columns decide order access only *inside `OrderApplicationService`* (owner-identity
  and identity-scoped self-list); no owner predicate stands in for a SpiceDB gate on a cart or
  catalog resource.

## The adapter boundary

Application services call `ScopeAuthorizer` and `ResourceAuthorizer` (in
`commerce-security-common`). The real SpiceDB client sits behind the `AuthorizationClient`
interface, with a fake for tests. `scripts/verify-architecture.sh` enforces that the gate
authorizers are used only in the service layer, never in controllers or the domain.
