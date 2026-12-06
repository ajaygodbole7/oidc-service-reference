# API Gateway (APISIX)

APISIX in standalone mode plus the custom `bff-session` Lua plugin.
The gateway is the single browser-facing ingress in the full Compose
stack. It forwards `/auth/*` to the Auth Service and routes the allowlisted
domain `/api/**` business routes. Every route attaches `bff-session` except
anonymous catalog reads, which instead drop the cookie and any
`Authorization` or identity headers. The gateway
is gate 1 of the three-gate ladder (session resolution, bearer injection,
header stripping, CSRF) — it does not make business authorization decisions.

## Files

- `config.yaml` — APISIX node config (standalone data-plane, port 9080,
  admin API disabled, `extra_lua_path` for the custom plugin, shared
  dicts for the Client-Credentials token cache and worker-local lock).
- `apisix.yaml.template` — declarative routes + upstreams, rendered to the
  gitignored `apisix.yaml.local` by `scripts/render-apisix-config.sh`.
- `plugins/bff-session.lua` — the plugin. Implements steps 1–7 of the
  pipeline in the `access` phase; `Cache-Control: no-store` is enforced
  in `header_filter`.
- `tests/` — Lua unit and parity tests for the plugin (see `tests/README.md`).
- `config.yaml.example` — a template of the node config.

## Run locally

Compose mounts `config.yaml` and the rendered `apisix.yaml.local` into
`/usr/local/apisix/conf/`, and `plugins/bff-session.lua` into the APISIX
plugin directory `/usr/local/apisix/apisix/plugins/` (see `compose.yaml`
for the exact mount targets):

```
docker compose up apisix
```

## Secrets you must populate

`apisix.yaml.template` uses `${VAR}` env interpolation, filled by
`scripts/render-apisix-config.sh` at render time, for:

- `gateway_client_secret` — Keycloak client secret for
  `commerce-api-gateway`. Realm-import procedure regenerates this.
- `cookie_signing_key` — base64-encoded 256-bit HMAC key shared with the
  Auth Service.

Both are env-supplied in production and gitignored locally.

## Extending the allowlist

To add a route, copy one of the `/api/*` blocks in `apisix.yaml.template`
and adjust `uri` + `methods`. Off-allowlist `/api/*` paths return `404`
before the plugin runs. The set of declared routes is the allowlist. Then add
rows for the new route to `tests/security/access-matrix.tsv`;
`scripts/verify-access-matrix-coverage.sh` fails until you do.
