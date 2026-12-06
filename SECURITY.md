# Security

oidc-service-reference is a reference implementation, not a production service. Do not deploy it
as-is. This file describes the local security posture; the model itself is documented under
`docs/`.

## Local secrets and explicit local profiles

The local stack uses placeholder secrets that end in `CHANGE_BEFORE_DEPLOY` (the gateway client
secret, the Postgres password, the CSRF signing key). They are safe only for explicit local-dev
profiles and because the reference stack binds browser-facing ports to loopback.

Auth Service runs `SecretSentinelValidator` at startup: outside an explicit local profile
(`local`, `dev`, or `test`), it refuses to boot with sentinel secrets, a weak CSRF/cookie-signing
key, or a missing `APP_BASE_URL`. Domain services use the same profile-based sentinel rule for
their datasource and service-client secrets. No active profile is treated as non-local, so a copied
artifact cannot accidentally run with dev secrets just because a deploy forgot to set a profile.

Config binding also demonstrates a stronger fail-closed rule for secrets that have no safe
default: the property is marked `@NotBlank` with no fallback value, so an unset value fails
validation and the context refuses to start, unconditionally, rather than silently shipping a dev
value. There is no profile or sentinel condition on that kind of check: the value must be supplied
or the service does not boot.

### D-1: unsafe by omission

The unsafe default is not "local unless told otherwise." A process is local only when it opts into
an explicit local profile. This is why the sentinel guards fail closed when no profile is active:
forgetting production configuration must stop the process, not silently run local dev defaults.

### S-5: bounded session resolution

The gateway resolves sessions through Auth Service `/internal/resolve` with a service token and a
5 s read timeout. Resolve can run a Keycloak refresh inline, so Auth Service's IdP connect + read
timeouts (1 s + 3 s by default) must sum below that 5 s. Then a slow IdP fails inside Auth Service
first, and the gateway sees a clean error instead of timing out mid-refresh.
`scripts/verify-contract-drift.sh` checks the budget. A second resolve that waits on the same
session's refresh lock can still exceed it; that request fails closed at the gateway.

## The security model

- [docs/authorization-model.md](docs/authorization-model.md): the three-gate ladder and roles via
  IdP group membership.
- [docs/token-model.md](docs/token-model.md): the browser token boundary.
- [docs/threat-model.md](docs/threat-model.md): threats and the controls that stop them.
- [docs/security-verification.md](docs/security-verification.md): the runnable security gates.
- [docs/production-hardening.md](docs/production-hardening.md): what a real deployment adds.

## Reporting

This is a reference for study, not a deployed system; there is no production instance to report
against. If you find an error in the security model or the verification, open an issue on the
repository.
