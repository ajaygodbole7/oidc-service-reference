# The Idea in Plain English

This document follows the writing rules of ASD-STE100 Simplified Technical English: short
sentences, one topic in each sentence, active voice, and no contractions.

This repo is a small online shop. The shop has a catalog, a cart, a checkout, an order history,
and a screen where a merchant changes products. The shop shows one idea: **a shop developer must
not touch login secrets or write security checks again.** The platform under the shop does this
work for each request. Automated tests prove it.

This document explains the design one part at a time.

## 1. The basic problem: "Is this still you?"

The web does not keep a memory between requests. When you click "Add to cart", the server must
know who sent the request. Thus, each request must carry a proof of identity.

There are two usual types of proof:

- A **cookie** is a small value that the server tells your browser to keep. The browser sends the
  cookie back automatically with each request to that site.
- A **token** is a signed note. The note says "This is user X, and user X can do Y." Any person who
  has the token can use it. In the same way, any person with a concert ticket can go in.

The repo decides where each of these two types of proof stays.

## 2. A comparison: the coat check

A coat check at the entrance of a large store is a good comparison. You arrive with an item of
high value: your proof of identity. You give this item to the coat check. In return, you get a
**numbered ticket**. The ticket cannot open a locker. It only tells the coat check which locker is
yours.

Each part of the design agrees with this comparison.

## 3. Who confirms your identity: the identity provider

A system must first check your password. This system is the **identity provider (IdP)**. The IdP
is a separate service, and its only job is to know who each person is. In this repo, the IdP is
**Keycloak**. Keycloak operates locally in place of a real provider such as Okta, Entra, Auth0, or
Cognito.

The protocol is **OpenID Connect (OIDC)**. OIDC is the standard method that an app uses to ask an
IdP "Who is this person?" After you log in at Keycloak, Keycloak gives three items:

- An **access token**. The app shows this proof to its APIs. In this setup, an access token is
  valid for only 2 minutes.
- A **refresh token**. This token is valid for a longer time. The app uses it to get a new access
  token, so you do not log in again.
- An **ID token**. This token is a signed description of the person who logged in.

The **sub** (subject) identifies each user. In this repo, the sub is the permanent internal account
ID in Keycloak. The sub is never a value that a person can change, such as an email address. An
email address can belong to a different person later.

## 4. The coat check: the BFF keeps the tokens

Many web apps keep these tokens in browser JavaScript. This is dangerous. An attacker can put one
script on the page, for example through a cross-site scripting bug or a bad library. That script
can read the tokens and send them to a different location. The tokens then work from the
computer of the attacker.

This repo uses a **BFF (Backend-for-Frontend)**. A BFF is a small server that does the login for
the web app. In this repo, the BFF is **auth-service**, and it is the coat check:

1. When you click login, auth-service sends you to Keycloak with three one-time random values: a
   *state*, a *nonce*, and a *PKCE* secret. These values connect the reply to this login attempt
   in this browser. Thus, a copied or repeated reply has no use.
2. Keycloak sends you back with a one-time code. auth-service sends this code directly to
   Keycloak, server to server, with its own client secret. Keycloak then gives the tokens to
   auth-service.
3. auth-service keeps the tokens in **Valkey**, a fast server-side database. Each set of tokens has
   a new random **session ID**.
4. Your browser gets only the session ID. The session ID is in a cookie with the **HttpOnly** flag,
   so page scripts cannot read it.

This cookie is your coat-check ticket. Tokens never go to the browser. To show "Hello, Alice", the
web app calls `/auth/me`. This call gives a short, approved list of display fields. It never gives
a token.

At logout, a redirect sends the ID token to Keycloak. auth-service starts this redirect itself,
through a handle that operates one time only. Thus, the JavaScript on the page never sees the ID
token.

**What this prevents:** An injected script cannot steal a token, because the page has no token.

## 5. The doorman: the gateway changes the ticket for a pass

The backend services of the shop (cart, catalog, and order) need a real token, not a coat-check
number. A component must change the ticket for a token. This component is the **gateway**. The
gateway is a single front door, and each browser request goes through it. In this repo, the gateway
is **APISIX** with a small plugin in the Lua language.

For each `/api/...` request, the gateway does these steps:

1. It reads your session cookie. If there is no cookie, the gateway sends a page load to the login
   page. A background request gets the error "401 Unauthorized".
2. For a request that changes data (POST, PUT, or DELETE), it examines a **CSRF token**. The next
   paragraph explains this check.
3. It asks auth-service for the token of this session. auth-service finds the session. If the
   access token expires soon, auth-service gets a new one. Only auth-service reads the session
   store. The gateway must prove its own identity to make this call.
4. It removes risky data from the browser request. This data includes the cookie, all
   `Authorization` headers, and a long list of headers such as `X-User` or `X-Roles`. Some systems
   trust these headers as identity, and this is a mistake.
5. It attaches the real access token and sends the request to the service.

Cross-site request forgery (CSRF) is an attack from a different website. That website causes your
browser to send a request to this shop, and your cookie goes with the request automatically. The
protection is a second cookie that page scripts can read. The app copies the value of this cookie
into a request header. The value is signed and connected to your session ID. A different site
cannot read your cookies, so it cannot copy the value, and the gateway refuses its request.

The name of this design is **phantom token**. Outside the building, a person sees only a ticket
with no value. The real token stays inside the building. The gateway configuration lists each
route separately, so an unknown `/api/...` path fails. The payment service has no browser route.

**What this prevents:** A browser cannot act as a different person with false identity headers or
with its own token. The gateway removes these headers. The token from the gateway replaces all
tokens from the browser.

## 6. Each shop clerk checks the pass again

An important decision is that **the services do not trust the gateway.** Each service checks the
token itself. Thus, a false request on the internal network fails. A request that a badly
configured gateway lets through also fails.

The token is a **JWT** (JSON Web Token). A JWT is a small block of data with a digital signature.
Only Keycloak can make this signature. Any system can check the signature with the public keys that
Keycloak publishes. The shared module `commerce-security-common` checks these items:

- **Signature**: Keycloak made the token, and no person changed it.
- **Issuer**: The token came from our Keycloak.
- **Expiry**: The token is still valid.
- **Audience** (`aud`): This value tells which system the token is for. User tokens must show
  `commerce-api`. The service refuses a valid token that Keycloak made for a different app. Thus,
  an attacker cannot use the tokens of one app against a different app.
- **The client that got the token**: The BFF (`commerce-auth`) must be the client that asked for the
  token. A token that a different registered app got is not sufficient, also when that app can get
  the `commerce-api` audience.
- **A sub that is not blank**: All the checks after this one must know exactly who you are.

If a check fails, the service gives "401" before the business code starts. This behavior is
called **fail closed**.

## 7. What you can do: scopes and roles

A valid pass tells who you are. Next, the clerk asks a second question: does this type of pass
permit this type of action? The token has two types of permission. The code keeps them in separate
lists on purpose:

- **Scopes** are permissions that the app asked for at login. Examples are `cart:read`,
  `cart:write`, `orders:read`, and `orders:write`.
- **Roles** are capabilities that an administrator gave through **group membership** in the IdP.
  When an administrator puts a user in the Keycloak `/merchants` group, the user gets the
  `catalog:write` role.

Why are they separate? An app can ask for any scope. If a scope with the same name counted as the
role, an app could ask for `catalog:write` and become a merchant. Thus, a product change needs the
role, not the scope.

Different identity providers put roles in different locations in the token. Keycloak uses
`realm_access.roles`, Okta uses `groups`, and Cognito uses `cognito:groups`. The services read roles
from a **configurable path**, so a different provider needs a configuration change, not a code
change. The role name in the token must also be the same as the name that the app checks. Entra app
roles and Auth0 permissions agree with this directly. With Okta or Cognito groups, give the group
the same name, or add a small mapping in the IdP.

These three steps make the **three-gate ladder**: the gateway session, then the token check, then
the scope or role. For the catalog, this is the full check. All merchants can change all products.
A person does not have to log in to see the catalog.

## 8. Who owns the item: ownership

A scope says "Alice can read carts". It does not say which carts. Without one more check, Alice can
change a cart ID in the URL and read the cart of Bob. The name of this flaw is **IDOR** (insecure
direct object reference). It is one of the most frequent API flaws.

Each cart and each order has an `owner_sub` field. This field contains the sub of the owner. Three
rules keep this field correct:

- The **server** sets the field from the checked token. It does this when it makes the cart or
  records the order. The client cannot give this value. The client also cannot select a cart ID,
  because the server makes all IDs.
- The **application service** is the layer that does each business action. For each read, change,
  or cancellation of a specific cart or order, it compares `owner_sub` with the sub in the token.
  It does not use only a database filter.
- If the two values are different, the result is **404 Not Found**, not "403 Forbidden". A 403
  tells an attacker that the order exists but belongs to a different person. With this data, an
  attacker can find the orders of other people. A 404 gives no data.

The "my orders" list uses the sub from the token to get only your orders. This is not a security
hole. The identity comes from a checked token, not from a value that the user typed.

## 9. Calls between services

At checkout, the order service calls the payment service. No user is part of that call. Thus, the
order service logs in as itself with **client credentials** (its own ID and secret). It gets a
token that identifies the order service as the caller.

The payment service has the strictest checks in the building:

- Its token audience is `payment-service`, not `commerce-api`. The payment service refuses all user
  tokens, also a user token with all the shop scopes.
- The caller must be exactly the `order-service` client. The caller must also have the
  `payments:authorize` scope.
- Each request has an **idempotency key**. This key is a unique label for one checkout. If the order
  service sends the same key and the same contents again, the payment service gives the first
  result again. It does not charge the customer two times. If the key is the same but the contents
  are different, the payment service refuses the request.

The order service reads your cart in the same way, with a service token for the cart service.

## 10. How a session stops

A session can stop in three ways:

- **You log out.** auth-service deletes the session and clears your cookies. The ticket now points
  to an empty locker.
- **The time limit occurs.** A session stops after 30 minutes with no activity, or after 8 hours in
  total. auth-service also replaces the session ID each time it gets a new token. Thus, a copied
  ticket soon has no use.
- **The identity provider stops it.** An administrator stops your Keycloak session, or you log out
  of Keycloak from a different app. Keycloak then calls auth-service directly, server to server.
  The name of this call is **back-channel logout**. auth-service checks the signed logout message
  and deletes the related sessions. Thus, a forgotten or stolen browser session stops, and that
  browser does nothing.

## 11. How we know that it works

The repo attacks itself. The script `scripts/verify-live-all.sh` starts the full stack. Then it
runs named checks from `tests/security/`:

- A browser test looks for tokens in storage, in cookies, and in responses.
- Alice tries to read the cart of Bob and gets a 404.
- The services ignore false identity headers and a token from the browser.
- A service refuses a token with the wrong audience.
- The payment service refuses a user token.
- A repeated checkout charges the customer one time only.
- A logout that starts in Keycloak stops the shop session.
- The access matrix tests each endpoint against each type of caller, in 132 combinations. Each
  combination must get the result that the security rules give.

If a developer adds an endpoint and the access matrix has no row for it, the build fails.

## 12. Limits of this design

This design does not prevent all attacks:

- **A script on the page can still act as you while the page is open.** The script cannot steal a
  token. But it can send requests through your browser. The BFF prevents token theft, not all
  misuse.
- **Logout does not cancel tokens.** Services check tokens locally. If an attacker copies a token
  inside the backend, the token stays valid until it expires (2 minutes in this setup).
- **The payment service trusts the user ID that it gets.** It makes sure that the caller is the
  order service. But it accepts the user ID as data. Cryptographic proof of the user (RFC 8693 token
  exchange) is a possible future upgrade.
- **The repo trusts the internal network.** The services use plain HTTP between them. Mutual TLS, a
  service mesh, and Kubernetes are not part of the repo. The file `docs/production-hardening.md`
  describes them.
- **Local shortcuts.** On local HTTP, the session cookie is a plain `sid`. Production must use the
  stricter `__Host-` cookie. Only the login routes have a rate limit. There is one Keycloak and one
  Postgres.

## The key idea

The browser holds only a coat-check ticket with no value. The gateway changes the ticket for a real
pass at the door. Each service still checks the pass, the permissions in it, and the owner of the
item. Thus, a shop developer gets all of this protection and writes none of it.
