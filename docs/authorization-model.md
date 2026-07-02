# Authorization model

Every `/api/**` request clears the platform gates before business logic. Each denies by
default. No gate can be skipped, and no gate substitutes for another.

The headline insight: there is **one authorization decision point** (the application service),
but a fact about "who may do what" can live in **three homes**, and the reference uses each
where it fits:

- **Coarse capability (RBAC):** may the caller perform this class of operation at all. This
  lives in the **JWT scopes** and is checked by `ScopeAuthorizer` (gate 3).
- **Relationship (ReBAC):** may the caller act on this specific resource because someone
  granted them a relationship to it. This lives in **SpiceDB** and is checked by
  `ResourceAuthorizer` (gate 4). It is used only where access is genuinely relational.
- **Intrinsic ownership:** the resource already carries the identity of its single owner as a
  server-set attribute. This lives in a **data column** (`owner_sub`) and is checked as an
  owner-identity comparison inside the application service.

"Single authority" means one decision point, not one datastore. The application service is
that point; it chooses the right home for each fact.

## The gates

1. **Gateway session (APISIX).** The opaque `__Host` session cookie is resolved to a
   server-side session and the access token is injected. A request with no valid session gets no
   bearer.
2. **Service JWT (Nimbus).** The service validates the injected JWT: signature against the IdP
   JWKS, `iss`, `exp`, and `aud=commerce-api`. A focused validator is used, not a framework
   resource server, so the accepted token shape is explicit.
3. **Coarse scope.** The application service requires the operation's scope
   (`cart:read`/`cart:write`, `catalog:write`, `orders:read`/`orders:write`). Scopes come from
   the token and answer whether the caller may perform this kind of operation at all.
4. **Fine resource.** The application service authorizes the specific resource. How it does so
   depends on whether access is relational or intrinsic:
   - **Store management (catalog writes) is relational**, so gate 4 asks SpiceDB a per-request
     `Check`, read `fully_consistent`: `store:main#manage@user:{sub}`. Being a store manager is
     a grant, so it is modeled as a relationship.
   - **Cart and order ownership are intrinsic**, so there is no SpiceDB call. The resource
     carries a server-set `owner_sub`, and the application service authorizes with an
     owner-identity check (`resource.owner_sub == token subject`). A non-owner is reported as
     **404 Not Found**, so ids cannot be enumerated. See
     [Intrinsic ownership](#intrinsic-ownership-cart-and-order).

SpiceDB is reserved for the one place access is genuinely relational: store management. That is
where "who may act on this" is a grant rather than a property the resource already carries.

## SpiceDB schema

Gate 4 uses a small Zanzibar-style schema (`authorization-service/schema.zed`). It models only
what is genuinely relational:

```
definition user {}

definition store {
  relation manager: user
  permission view   = manager
  permission manage = manager
}
```

- **store** gates catalog writes: a merchant who is `store:main#manager` may `manage`.
- **cart** and **order** are intentionally absent. Their ownership is intrinsic (server-set
  `owner_sub`), not a grant, so it is authorized as data in the application service rather than
  modeled as a relationship - see [Intrinsic ownership](#intrinsic-ownership-cart-and-order).

## Scope and resource by operation

| Operation | Scope (gate 3) | Resource authorization (gate 4) |
| --- | --- | --- |
| Read cart | `cart:read` | owner-identity check (`cart.owner_sub == subject`); non-owner is 404 |
| Modify cart | `cart:write` | owner-identity check (`cart.owner_sub == subject`); non-owner is 404 |
| Browse catalog | none (anonymous) | none |
| Write catalog | `catalog:write` | SpiceDB `store:main#manage@user:{sub}` |
| Read order | `orders:read` | owner-identity check (`order.owner_sub == subject`); non-owner is 404 |
| List orders | `orders:read` | identity-scoped: the caller's own orders (`owner_sub = subject`) |
| Checkout | `orders:write` | cart resolved by subject (the by-subject lookup is the cart authorization); order owner set server-side |
| Cancel order | `orders:write` | owner-identity check (`order.owner_sub == subject`); non-owner is 404 |

Scope and resource are orthogonal. A `catalog:write` token without the `store:main#manager`
relationship is denied at gate 4; a store-manager relationship without `catalog:write` is denied
at gate 3. That independence is proven live in the catalog battery
([security-verification.md](security-verification.md)).

## Intrinsic ownership (cart and order)

Cart and order are deliberately not in SpiceDB. Ownership of a cart or an order is *intrinsic* -
it is a property of the resource (the server-set `owner_sub`), not a grant someone was given.
The owner is single-holder, immutable, and equal to the authenticated token subject. Materializing
a `cart:{id}#owner` or `order:{id}#owner` tuple for every resource would duplicate the `owner_sub`
column into SpiceDB and, at millions of carts and orders, mean millions of duplicated tuples plus a
dual-write on every create. That is the Zanzibar anti-pattern: model *grants*, not intrinsic
attributes.

So cart and order access is authorized as data, inside the application service:

- **Create a cart (first add-to-cart)**: the service resolves the caller's cart by subject; if
  none exists it generates the cart id server-side, sets `owner_sub` to the caller
  (`principal.subject()`), and persists. No SpiceDB relationship is written and no ownership is
  dynamically provisioned. The client never chooses the id.
- **Read / modify a specific cart, read / cancel a specific order**: the operation's scope, then
  an owner-identity check - `resource.owner_sub == token subject`. A non-owner is reported as
  **404 Not Found** (never a distinct 403), so cart and order ids cannot be enumerated by
  non-owners.
- **List order history**: `orders:read` scope, then identity-scoped retrieval of the caller's own
  orders (`WHERE owner_sub = :token_subject`, keyset-paged id-DESC). The subject comes from the
  validated token, never the request, so this is a scoped read of the caller's own data, not a
  `WHERE owner_id = ?` IDOR shortcut. The cursor only ever keys on the caller's own order ids.

This is where the reference teaches *when* ReBAC earns its cost. SpiceDB is reserved for the one
genuinely relational case - store management - where "who may act on this" is a grant, not an
attribute the resource already carries.

## Fail-closed

- SpiceDB unavailable denies. `ResourceAuthorizer` turns an `AuthorizationUnavailableException`
  into a denial, never an allow (`SEC-SPICEDB-UNAVAILABLE`). This gates catalog writes, the one
  operation that consults SpiceDB.
- Removing the `store:main#manager` relationship denies the next catalog write immediately,
  because the SpiceDB gate reads `fully_consistent` (`SEC-RELATIONSHIP-REMOVAL-IMMEDIATE`).
- Cart and order ownership columns decide cart/order access only *inside the application service*
  (owner-identity for a targeted resource, identity-scoped for the self-list); no owner predicate
  stands in for a SpiceDB gate on a catalog resource. A non-owner targeting a cart or order id
  gets 404.

## The adapter boundary

Application services call `ScopeAuthorizer` and `ResourceAuthorizer` (in
`commerce-security-common`). The real SpiceDB client sits behind the `AuthorizationClient`
interface, with a fake for tests. Catalog is the service that exercises `ResourceAuthorizer`
against SpiceDB; cart and order call the scope gate and then their own owner-identity check.
`scripts/verify-architecture.sh` enforces that the gate authorizers are used only in the service
layer, never in controllers or the domain.
