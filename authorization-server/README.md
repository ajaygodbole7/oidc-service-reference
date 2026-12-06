# Authorization Server

Local Keycloak authorization server for oidc-service-reference. It stands in for
any OIDC provider (Okta, Entra, Auth0, Cognito); the services branch on standard
claims, never on Keycloak.

This directory owns Keycloak startup, realm import, clients, users, roles,
scopes, audience mappers, local secrets, and authorization-server smoke
tests.

## Required Commands

```bash
# Keycloak-only (for auth-server iteration)
docker compose -f compose.yaml config
docker compose -f compose.yaml up -d

# Full local stack (Keycloak + Valkey + gateway + services) from repo root
cd ..
docker compose up -d

tests/smoke.sh
../scripts/verify-idp.sh
```

## Local Contract

- Issuer: `http://localhost:8080/realms/oidc-service-reference`
- Discovery:
  `http://localhost:8080/realms/oidc-service-reference/.well-known/openid-configuration`
- Auth Service client (confidential): `commerce-auth`
  (redirects `http://127.0.0.1:5173/auth/callback/idp` for Vite-dev and
  `http://127.0.0.1:9080/auth/callback/idp` for APISIX-fronted local
  harnesses)
- API Gateway client (confidential, Client Credentials only):
  `commerce-api-gateway` — authenticates to `/internal/resolve`.
- Service client (confidential, Client Credentials only): `order-service`.
  It gets `aud=cart-service` (scope `carts:read`/`carts:write`) for the cart
  calls and `aud=payment-service` (scope `payments:authorize`) for payment.
- Probe client (confidential, Client Credentials only): `payment-probe`. A
  wrong caller that the payment security cases use; payment must refuse it.
- API audience: `commerce-api` via the `api.audience` client scope
  protocol mapper.
- Users: `alice` (`user`), `admin` (`user`, `admin`), and `merchant` (`user`,
  member of `/merchants`).
- Groups: `/merchants` confers the `catalog:write` role; `/support` confers
  `support`.
- Realm roles: `user`, `admin`, `auditor`, `catalog:write`, `support`. Services
  read roles from `realm_access.roles`, a configurable claim path.

## Secrets

Realm JSON ships placeholder dev secrets that all carry the sentinel
marker `CHANGE_BEFORE_DEPLOY`:

- `LOCAL_DEV_AUTH_CLIENT_SECRET__CHANGE_BEFORE_DEPLOY`
- `LOCAL_DEV_GATEWAY_CLIENT_SECRET__CHANGE_BEFORE_DEPLOY`
- `LOCAL_DEV_SERVICE_CLIENT_SECRET__CHANGE_BEFORE_DEPLOY`
- `LOCAL_DEV_PAYMENT_PROBE_SECRET__CHANGE_BEFORE_DEPLOY`

These are local-only bootstrap values. Each service's sentinel guard refuses
to boot when a sentinel survives into any profile other than `local`, `dev`,
or `test`, including when no profile is set.

Rotate before any non-local use. Supply real values via env vars, and never
commit replacements.

## Harness Requirements

- `compose.yaml` starts Keycloak locally with embedded H2 (`KC_DB=dev-file`,
  rebuilt from the realm seed on each cold `compose up`).
- The root `../compose.yaml` brings up Keycloak plus Valkey, the API Gateway,
  and the application services.
- `realm/oidc-service-reference-realm.json` is source-controlled.
- `tests/smoke.sh` checks realm static shape, discovery, JWKS, real token
  issuance for the service client, and audience/scope claims on the issued
  token.
