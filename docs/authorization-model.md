# Authorization model

Every `/api/**` request clears the platform gates before business logic. Each denies by
default. No gate can be skipped, and no gate substitutes for another.

The headline insight: there is **one authorization decision point** (the application service).
A fact about "who may do what" lives in one of two homes, and the reference uses each where it
fits:

- **Coarse capability (RBAC):** may the caller perform this class of operation at all. This
  lives in the **token** as scopes/roles and is checked by `ScopeAuthorizer` (gate 3). Roles
  come from **IdP group membership** (see [Roles via IdP group membership](#roles-via-idp-group-membership)).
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
   JWKS, `iss`, `exp`, and `aud=commerce-api`, and that the token was obtained by the BFF client
   (`azp`, else `client_id`, must be in `*.oidc.allowed-clients`, default `commerce-auth`). `aud`
   says the token is *for* this API; the authorized-party pin says *which client* obtained it, so a
   second realm client that can reach the API audience cannot act with user authority. A focused
   validator is used, not a framework resource server, so the accepted token shape is explicit.
3. **Coarse scope/role.** The application service requires the operation's grant: an OAuth
   **scope** (`cart:read`/`cart:write`, `orders:read`/`orders:write`) via
   `ScopeAuthorizer.requireScope`, or an IdP-conferred **role** (`catalog:write`, from the merchant
   group) via `ScopeAuthorizer.requireRole`. It answers whether the caller may perform this kind
   of operation at all. This is the last platform gate.

After gate 3, cart and order add one more check inside the application service - not a fourth
platform gate, but a business rule on the resource itself: **intrinsic ownership**. The resource
carries a server-set `owner_sub`, and the application service authorizes with an owner-identity
check (`resource.owner_sub == token subject`). A non-owner is reported as **404 Not Found**, so
ids cannot be enumerated. See [Intrinsic ownership](#intrinsic-ownership-cart-and-order).

Catalog writes need only the coarse capability: a caller with the `catalog:write` capability
(conferred by the merchant group) may write products. There is no per-resource relationship
check.

## Roles via IdP group membership

Roles are conferred by **IdP group membership**, not assigned per user in application code. A
user added to a group (for example `merchants`) receives that group's capability
(`catalog:write`) in the token. The application reads the capability from a **configurable claim
path**, so the same code maps across identity providers without branching on the provider brand.
This is the Entra/AD-groups model, and it maps cleanly onto the other major providers:

| Provider | Where group/role membership lands in the token | Configured claim path |
| --- | --- | --- |
| Microsoft Entra ID (Azure AD) | `roles` (app roles) or `groups` | `roles` / `groups` |
| Okta | `groups` | `groups` |
| Auth0 | permissions, or a namespaced roles claim | `permissions` / `https://ns/roles` |
| Amazon Cognito | `cognito:groups` | `cognito:groups` |
| Keycloak (local stand-in) | `realm_access.roles` | `realm_access.roles` |

**Roles and scopes are separate grants, checked separately.** `CommercePrincipal` keeps the
`scope` claim and the roles claim path in two sets, and gate 3 has two checks: `requireScope` and
`requireRole`. They are not interchangeable because they are granted differently. A scope is
requested by the client (and, on some IdPs, consented to by the user); a role is conferred only by
an IdP administrator through group membership. If the two were merged, any requestable scope that
happened to share a role's name (an admin adding a `catalog:write` client scope, or an Auth0/Okta
API permission a user can consent to) would silently satisfy the merchant check. Keeping them apart
makes each call site say which kind of grant it needs.

The repo is provider-agnostic: it branches on standard OIDC claims, never on the provider brand.
Keycloak is the local stand-in; the claim path is configuration, so a deployment on Entra, Okta,
Auth0, or Cognito is a config change, not a code change.

## Scope and resource by operation

| Operation | Coarse capability (gate 3) | Ownership check (in the application service) |
| --- | --- | --- |
| Read cart | `cart:read` | owner-identity check (`cart.owner_sub == subject`); non-owner is 404 |
| Modify cart | `cart:write` | owner-identity check (`cart.owner_sub == subject`); non-owner is 404 |
| Browse catalog | none (anonymous) | none |
| Write catalog | `catalog:write` (conferred by the merchant group) | none - the coarse capability is the whole check |
| Read order | `orders:read` | owner-identity check (`order.owner_sub == subject`); non-owner is 404 |
| List orders | `orders:read` | identity-scoped: the caller's own orders (`owner_sub = subject`) |
| Checkout | `orders:write` | cart resolved by subject (the by-subject lookup is the cart authorization); order owner set server-side |
| Cancel order | `orders:write` | owner-identity check (`order.owner_sub == subject`); non-owner is 404 |

Catalog writes are gated by capability alone: a token carrying `catalog:write` (from the merchant
group) may write; a token without it is denied at gate 3. That denial is proven live in the
catalog battery ([security-verification.md](security-verification.md)).

## Intrinsic ownership (cart and order)

Ownership of a cart or an order is *intrinsic* - it is a property of the resource (the server-set
`owner_sub`), not a grant someone was given. The owner is single-holder, immutable, and equal to
the authenticated token subject. So cart and order access is authorized as data, inside the
application service:

> **Where the subject comes from.** `owner_sub` is only as trustworthy as the token's `sub`. OIDC
> defines `sub` as locally unique and never reassigned, so it must be the IdP's immutable user id,
> never a mutable or non-unique user attribute (an attribute an admin can edit, or two users can
> share, would let one user inherit another's carts and orders). The local realm emits `sub` with
> Keycloak's `oidc-sub-mapper` (the user id) and pins seeded users' ids so fixtures can name their
> owner; `authorization-server/tests/smoke.sh` fails if any mapper writes a user attribute onto
> `sub`.

- **Create a cart (first add-to-cart)**: the service resolves the caller's cart by subject; if
  none exists it generates the cart id server-side, sets `owner_sub` to the caller
  (`principal.subject()`), and persists. No ownership is dynamically provisioned. The client never
  chooses the id.
- **Read / modify a specific cart, read / cancel a specific order**: the operation's scope, then
  an owner-identity check - `resource.owner_sub == token subject`. A non-owner is reported as
  **404 Not Found** (never a distinct 403), so cart and order ids cannot be enumerated by
  non-owners.
- **List order history**: `orders:read` scope, then identity-scoped retrieval of the caller's own
  orders (`WHERE owner_sub = :token_subject`, keyset-paged id-DESC). The subject comes from the
  validated token, never the request, so this is a scoped read of the caller's own data, not a
  `WHERE owner_id = ?` IDOR shortcut. The cursor only ever keys on the caller's own order ids.

Ownership as a data attribute is the right model here: the owner is a property the resource
already carries, checked in the application service against the authenticated subject. Coarse
capability (from group membership) plus intrinsic ownership covers every operation in the
reference.

## Fail-closed

- A missing or invalid token is denied at gate 2. A token without the required capability is
  denied at gate 3.
- Cart and order ownership columns decide cart/order access only *inside the application service*
  (owner-identity for a targeted resource, identity-scoped for the self-list); no owner predicate
  stands in for a targeted-resource authorization decision made elsewhere. A non-owner targeting a
  cart or order id gets 404.
- Catalog writes are denied at gate 3 when the token lacks `catalog:write`, so a non-merchant
  caller cannot write products.

## The authorizer boundary

Application services call `ScopeAuthorizer` (in `commerce-security-common`) for the coarse
capability gate, then apply their own owner-identity check for cart and order. Catalog writes need
only the scope gate. `scripts/verify-architecture.sh` enforces that the scope authorizer is used
only in the service layer, never in controllers or the domain.
