# Business flows

The commerce flows a user drives, and the requests behind them. Every protected request runs the
platform gates ([authorization-model.md](authorization-model.md)); this is the functional view.

## Browse the catalog (anonymous)

Product listing and detail are public. The SPA calls `GET /api/catalog/products` and
`GET /api/catalog/products/{id}` with no session. APISIX routes these without the `bff-session`
plugin, so no bearer is attached and Catalog Service serves them as anonymous reads. Writing the
catalog needs `catalog:write` (gate 3) plus the SpiceDB `store:main#manage` relationship (gate 4),
so only a merchant who is `store:main#manager` can change products. Store management is the one
genuinely relational case in the reference, and the only place SpiceDB is consulted.

## Sign in

The user clicks sign in and the SPA navigates to `/auth/login`. Auth Service runs the OIDC
Authorization Code flow with Keycloak (returning to `/auth/callback/idp`), creates a server-side
session in Valkey, and sets the `__Host` session cookie and the `XSRF-TOKEN` cookie. No token
reaches the browser. See [token-model.md](token-model.md).

## Build a cart

Cart ownership is intrinsic: the cart carries a server-set `owner_sub` equal to the authenticated
subject, and access is authorized by scope plus an owner-identity check, not a SpiceDB
relationship. Adding the first item creates the cart:

1. `POST /api/cart/items`. Gate 3 requires `cart:write`.
2. The service resolves the caller's cart by subject. On first add it generates the cart id
   server-side, sets `owner_sub` to the caller, and persists. No SpiceDB relationship is written.
   The client never chooses the id.
3. Later `GET /api/cart`, `POST /api/cart/items`, and `DELETE /api/cart/items/{productId}` resolve
   the caller's cart and pass the owner-identity check (`cart.owner_sub == subject`) for the owner
   only.

A request for another user's cart (`GET /api/carts/{id}`) fails the owner-identity check and
returns 404, so cart ids cannot be enumerated (`SEC-CART-OWNER-ISOLATION`).

## Check out

`POST /api/orders/checkout`. Gate 3 requires `orders:write`. The flow:

1. Resolve the caller's cart by subject. The by-subject lookup is itself the cart authorization -
   the caller can only reach their own cart - so there is no SpiceDB call.
2. Claim the idempotency key (the `Idempotency-Key` header) before any payment, so a retry cannot
   double-charge.
3. Authorize payment server-to-server: Order Service calls Payment Service with a
   client-credentials token (`aud=payment-service`), never the user's token.
4. Persist the order with `owner_sub` set to the caller and link the idempotency record in one
   transaction. Order ownership is intrinsic, so no SpiceDB relationship is written.

Replaying the same key with the same body returns the same order without re-charging. The same
key with a different body is rejected with `409` before payment runs.

## List, read, and cancel an order

- `GET /api/orders`. The order-history list. Gate 3 requires `orders:read`; access is then
  identity-scoped to the caller's own orders (`WHERE owner_sub = :token_subject`, keyset-paged
  id-DESC with `limit`+`cursor`). Ownership is intrinsic, so no SpiceDB call is made; the cursor
  only ever contains the caller's own order ids.
- `GET /api/orders/{id}`. Gate 3 requires `orders:read`; access is an owner-identity check
  (`order.owner_sub == subject`). A non-owner gets 404, so order ids cannot be enumerated.
- `POST /api/orders/{id}/cancel`. Gate 3 requires `orders:write`; the same owner-identity check
  applies (non-owner gets 404).

Orders, like carts, are authorized by scope plus intrinsic ownership, not by a SpiceDB
relationship - ownership is a property of the resource, not a grant. SpiceDB is reserved for the
one relational case here: store management (catalog writes).
