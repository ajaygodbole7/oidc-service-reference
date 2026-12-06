# api-gateway/tests

Tests for the APISIX `bff-session` plugin (`api-gateway/plugins/bff-session.lua`).

## Lua unit tests

```sh
sh api-gateway/tests/test-lua-unit.sh
```

This runs inside the same pinned APISIX image the stack uses, so it needs Docker but not the
stack. `scripts/verify-api-gateway.sh` runs it. It covers:

- `test-resolve-flow.lua`: the gateway's answer to each `/internal/resolve` outcome (404/409
  eviction, 401 service-token retry, transport failure to 503, a malformed 200 to 502). These
  failures cannot be produced on demand against the live stack.
- `test-pure-fns.lua`: the pure helpers, such as the constant-time comparison under the signed
  CSRF check and the cookie builders.
- `test-csrf-fixture.lua`: signed-CSRF parity. It runs under OpenResty's `resty`, so it uses the
  real `resty.hmac` and `ngx.encode_base64`, and checks the Lua result against
  `schema/csrf-fixture.json`, the same fixture auth-service's Java test uses.

## Live gateway behavior

The live gateway checks (header stripping, bearer overwrite, CSRF, payment route absence, audit IP)
are `SEC-*` cases under `tests/security/`, run by `scripts/verify-live-all.sh`. The access matrix
(`tests/security/access-matrix.tsv`) covers every route against every caller.

`mint-real-session.mjs` completes a real Authorization Code + PKCE login through APISIX and prints
only the opaque session id. The back-channel logout check
(`tests/security/verify-backchannel-logout-live.sh`) uses it, so it works with a real Keycloak
session rather than fake refresh-token state.
