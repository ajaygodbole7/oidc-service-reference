# The Idea in Plain English

This repo is a small online shop: catalog, cart, checkout, order history, and a merchant screen for editing products. The shop exists to show one idea: **a shop developer should never have to touch login secrets or rebuild security checks.** The platform underneath does that work on every request, and automated tests prove it.

We'll build the design up one piece at a time.

## 1. The basic problem: "is this still you?"

The web forgets everything between requests. When you click "Add to cart", the server has to decide who sent it, so some proof has to travel with every request.

There are two common kinds of proof:

- A **cookie** is a small value the server asks your browser to store. The browser sends it back automatically on every request to that site.
- A **token** is a signed note that says "this is user X, and they may do Y". Whoever holds it can use it, the way anyone holding a concert ticket can get in.

The whole repo is about deciding which of these lives where.

## 2. The analogy: a coat check

Picture a department store with a coat check at the entrance. You arrive carrying something valuable: your proof of identity. You hand it to the coat check and get a **numbered ticket**. The ticket can't open anything. It only tells the coat check which locker is yours. Every piece below maps onto this picture.

## 3. Who vouches for you: the identity provider

Someone has to check your password in the first place. That's the **identity provider (IdP)**, a separate service whose only job is to know who people are. Here it's **Keycloak**, running locally as a stand-in for any real provider such as Okta, Entra, Auth0, or Cognito.

The protocol is **OpenID Connect (OIDC)**, the standard way an app asks an IdP "who is this person?" After you log in at Keycloak, it issues three things:

- an **access token**: proof the app can present to its APIs, valid for only 2 minutes in this setup
- a **refresh token**: a longer-lived token used to get a new access token without logging in again
- an **ID token**: a signed description of who logged in

Each user is identified by a **sub** (subject). Here it's Keycloak's permanent internal account ID, never something editable like an email, which could later belong to someone else.

## 4. The coat check: the BFF keeps the tokens

Many web apps keep these tokens in browser JavaScript. That's dangerous: if an attacker runs one script on the page (a cross-site scripting bug, a compromised library), it can read the tokens and send them anywhere, and they work from the attacker's machine.

This repo uses a **BFF (Backend-for-Frontend)**, a small server that handles login for the web app. Here it's **auth-service**, and it's the coat check:

1. When you click login, auth-service sends you to Keycloak with one-time random values (*state*, *nonce*, and a *PKCE* secret) that tie the reply to this exact login attempt in this browser, so an intercepted or replayed reply is useless.
2. Keycloak sends you back with a one-time code. auth-service trades it for the tokens directly with Keycloak, server to server, using its own client secret.
3. auth-service stores the tokens in **Valkey**, a fast server-side database, under a new random **session ID**.
4. Your browser receives only that session ID, as a cookie marked **HttpOnly** (page scripts can't read it).

That cookie is your coat-check ticket. Tokens never reach the browser. When the web app wants to show "Hello, Alice", it calls `/auth/me`, which returns a short allow-listed set of display fields and never a token.

Even at logout, the redirect that carries the ID token to Keycloak is sent by auth-service itself, behind a single-use handle, so the page's JavaScript never sees it.

**What this defends against:** an injected script can no longer steal a token, because there's no token in the page to steal.

## 5. The doorman: the gateway swaps the ticket for a pass

The shop's backend services (cart, catalog, order) need a real token, not a coat-check number. Something has to make the swap. That's the **gateway**, a single front door that every browser request passes through. Here it's **APISIX**, running a small plugin written in Lua.

On every `/api/...` request, the gateway:

1. Reads your session cookie. If there's none, a page load gets redirected to login and a background request gets a plain "401 Unauthorized".
2. For anything that changes data (POST, PUT, DELETE), it checks a **CSRF token**. CSRF (cross-site request forgery) is a trick where another website makes your browser send a request to this shop, and your cookie rides along automatically. The defence: the app also gets a second cookie that page scripts *can* read, and the app copies its value into a request header. The value is signed and tied to your session ID. A foreign site can't read your cookies, so it can't copy the value, and the gateway rejects the request.
3. It asks auth-service, "what token goes with this session?" auth-service looks up the session, refreshes the access token if it's about to expire, and returns it. Only auth-service ever reads the session store. The gateway has to prove its own identity to make this call.
4. It deletes anything risky the browser sent: the cookie itself, any `Authorization` header, and a long list of headers such as `X-User` or `X-Roles` that some systems naively trust as identity.
5. It attaches the real access token and forwards the request.

This is called a **phantom token**: outside sees only a meaningless ticket, and the real token exists only inside the building. Routes are listed one by one, so an unknown `/api/...` path fails, and the payment service has no browser route at all.

**What this defends against:** a browser can't pretend to be someone else by sending fake identity headers or its own token. Those headers are removed, and the gateway's token replaces anything the browser sent.

## 6. Every shop clerk checks the pass anyway

A key choice: **the services don't trust the gateway.** Every service checks the token itself, so a request forged on the internal network, or let through by a misconfigured gateway, still fails.

The token is a **JWT** (JSON Web Token): a small block of data plus a digital signature that only Keycloak can produce. Anyone can verify the signature using Keycloak's published public keys. The shared module `commerce-security-common` checks:

- **Signature**: Keycloak really made it, and nobody has edited it.
- **Issuer**: it came from *our* Keycloak.
- **Expiry**: it's still in date.
- **Audience** (`aud`): who the token is *for*. User tokens must say `commerce-api`. A perfectly valid token minted for some other app is rejected here, which stops one app's tokens from being replayed against another.
- **Which client obtained it**: the token must have been requested by the BFF (`commerce-auth`) and not by some other registered app that also happens to reach the `commerce-api` audience.
- **A non-blank sub**, because everything below depends on knowing exactly who you are.

Any failure is a "401" before business code runs: **failing closed**.

## 7. What you're allowed to do: scopes and roles

A valid pass says who you are. Next, the clerk asks whether this kind of pass allows this kind of action. The token carries two kinds of permission, and the code deliberately keeps them in separate lists:

- **Scopes** are permissions the *app* asked for at login, such as `cart:read`, `cart:write`, `orders:read`, `orders:write`.
- **Roles** are capabilities an *administrator* granted through **group membership** in the IdP. Putting a user in Keycloak's `/merchants` group gives them the `catalog:write` role.

Why keep them apart? An app can ask for any scope. If a same-named scope counted as the role, an app could request `catalog:write` and become a merchant. So editing products requires the *role*.

Different identity providers put roles in different places in the token (Keycloak uses `realm_access.roles`, Okta uses `groups`, Cognito uses `cognito:groups`). The services read roles from a **configurable path**, so switching providers is a settings change, not a code change.

Together these make up the **three-gate ladder**: gateway session, then token validation, then scope or role. For the catalog, that's the whole check. Any merchant can edit any product, and browsing the catalog needs no login at all.

## 8. Whose stuff is it: ownership

Scopes say "Alice may read carts", not *which* carts. Without one more check, Alice could change a cart ID in the URL and read Bob's. This is **IDOR** (insecure direct object reference), one of the most common real-world API flaws.

Carts and orders carry an `owner_sub` field: the sub of the person they belong to. Three rules keep it honest:

- The **server** sets it, from the validated token, when the cart is first created or the order is placed. The client can't supply it, and can't choose a cart ID either. IDs are generated by the server.
- The **application service**, the layer that runs each business action, compares `owner_sub` to the token's sub on every read, change, or cancel of a specific cart or order. It doesn't rely on a database filter alone.
- A mismatch returns **404 Not Found**, not "403 Forbidden". A 403 would confirm "that order exists, it just isn't yours", which lets an attacker map out other people's orders. A 404 reveals nothing.

Listing "my orders" uses the sub from the token to fetch only your own orders. That's not a loophole: the identity comes from a validated token, not from anything the user typed.

## 9. Services talking to services

At checkout, the order service calls the payment service. No user is involved in that call, so the order service logs in as *itself* with **client credentials** (its own ID and secret) and gets a token naming it as the caller.

The payment service is the strictest clerk in the building:

- Its token audience is `payment-service`, not `commerce-api`. A user's token, even one with every shop scope, is rejected.
- The caller must be exactly the `order-service` client and must hold the `payments:authorize` scope.
- Every request carries an **idempotency key**, a unique label for "this one checkout". A retry with the same key and contents returns the original result instead of charging twice. The same key with different contents is rejected.

The order service reads your cart the same way, with a service token for the cart service.

## 10. Ending sessions properly

A session can end three ways:

- **You log out.** auth-service deletes the session and clears your cookies. The ticket now points at an empty locker.
- **Time runs out.** A session dies after 30 minutes idle or 8 hours total. The session ID is also replaced whenever the token is refreshed, so a copied ticket soon stops working.
- **The identity provider ends it.** An administrator ends your Keycloak session, or you log out of Keycloak from another app. Keycloak then calls auth-service directly, server to server: **back-channel logout**. auth-service verifies the signed logout message and deletes the matching sessions, so a forgotten or stolen browser session dies without that browser doing anything.

## 11. How we know it works

The repo attacks itself. `scripts/verify-live-all.sh` starts the whole stack and runs named checks from `tests/security/`: a browser test that hunts for any token in storage, cookies, or responses; Alice reading Bob's cart and getting a 404; forged identity headers and a browser-supplied token being ignored; a wrong-audience token rejected; a user token rejected by the payment service; a repeated checkout charging once; and a Keycloak-initiated logout ending the shop session.

## 12. What this does not protect against

Being honest about the limits:

- **A script on the page can still act as you while the page is open.** It can't steal a token, but it can send requests through your browser. The BFF stops theft, not every misuse.
- **Logout doesn't recall tokens.** Services check tokens locally. A token already copied *inside* the backend stays valid until it expires (2 minutes here).
- **Payment trusts the user ID it's given.** It verifies the caller is the order service, but takes "which user" as data. Cryptographic user proof (RFC 8693 token exchange) is a documented future upgrade.
- **The internal network is trusted.** Services talk plain HTTP. Mutual TLS, a service mesh, and Kubernetes are described in `docs/production-hardening.md`, not built.
- **Local shortcuts.** Over local HTTP the session cookie is a plain `sid`, not the stricter `__Host-` cookie production requires. Only the login routes are rate-limited. There's one Keycloak and one Postgres.

## The key idea in one sentence

The browser holds only a worthless coat-check ticket, the gateway swaps it for a real pass at the door, and every service still checks that pass, what it allows, and whose item it is, so a developer building the shop gets all of this without writing any of it.
