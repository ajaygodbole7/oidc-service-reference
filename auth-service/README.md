# Auth Service

Spring Boot service that owns the OAuth/OIDC client role for the browser
flow. Built on Nimbus `oauth2-oidc-sdk` directly for the browser OIDC
client flow, instead of using the Spring Security OAuth2 Client starter.

This directory owns:

- the Authorization Code Flow with PKCE
- the session cookie
- the Valkey-backed `tx:{state}` and `sess:{sid}` stores, plus the indexes that
  back-channel logout uses
- ID-token validation
- refresh-token rotation, serialized per session so two concurrent refreshes do
  not trip the IdP's refresh-token reuse detection
- step-up re-authentication (RFC 9470)
- RP-initiated logout
- OIDC Back-Channel Logout
- the `/internal/resolve` RPC

## Endpoints

- `/auth/login`, `/auth/step-up`, `/auth/callback/idp`, `/auth/logout`,
  `/auth/logout/continue`, `/auth/me` — browser-facing, cookie-authenticated.
- `/internal/resolve` — back-channel RPC, served as an OAuth Resource Server.
  Called by the API Gateway as the `commerce-api-gateway` Client Credentials
  client, audience-bound to `commerce-auth-internal`.
- `/backchannel-logout` — OIDC Back-Channel Logout 1.0, IdP-to-service (root
  path, no `/auth` prefix). Form-encoded `logout_token`; validates the token
  and revokes the mapped session(s).

## Trust boundary

The Auth Service is the only reader and writer of `tx:{state}` and
`sess:{sid}`. The API Gateway has no Valkey client: it sends the session id to
`/internal/resolve` and gets back the access token. That call is the whole
contract between the two.
