#!/usr/bin/env sh
set -eu

cd "$(dirname "$0")/.."

fail() {
  echo "api-gateway verification failed: $1" >&2
  exit 1
}

apisix_yaml="api-gateway/apisix.yaml.template"
plugin_lua="api-gateway/plugins/bff-session.lua"

[ -f "$apisix_yaml" ] || fail "$apisix_yaml not present"
[ -s "$plugin_lua" ] || fail "$plugin_lua missing or empty"

grep -F -q "/auth" "$apisix_yaml" \
  || fail "$apisix_yaml missing /auth passthrough route"
if grep -E -q 'resource-server|/api/me|/api/user-data|/api/admin' "$apisix_yaml"; then
  fail "$apisix_yaml still contains copied demo resource-server routes"
fi

if grep -E -q 'require.*resty\.redis|valkey_host|valkey_port|valkey_password|idle_ttl_seconds' "$plugin_lua"; then
  fail "$plugin_lua speaks to a session store; gateway must resolve via /internal/resolve"
fi
grep -F -q "/internal/resolve" "$plugin_lua" \
  || fail "$plugin_lua missing the /internal/resolve back-channel call"

if grep -F -q "/api/_test/cart/*" "$apisix_yaml"; then
  fail "$apisix_yaml must not pin a dead cart test route"
fi
grep -A4 -F "id: api-catalog-update" "$apisix_yaml" | grep -F -q "methods: [PUT]" \
  || fail "$apisix_yaml catalog update route must use PUT"
grep -A8 -F "id: api-order-cancel" "$apisix_yaml" | grep -F -q '["uri", "~~", "^/api/orders/[^/]+/cancel$"]' \
  || fail "$apisix_yaml order cancel route must use a vars regex instead of a mid-path wildcard"

# Anonymous catalog GET routes skip bff-session, so its inbound identity-header
# scrub never runs — they must instead carry a proxy-rewrite that removes the
# client-supplied Authorization header (plus the identity-header set).
for route in api-catalog-list api-catalog-detail; do
  grep -A6 -F "id: $route" "$apisix_yaml" | grep -F -q "proxy-rewrite" \
    || fail "$apisix_yaml $route must scrub client headers via proxy-rewrite"
done
grep -A30 -F "id: api-catalog-list" "$apisix_yaml" | grep -F -q "remove:" \
  || fail "$apisix_yaml catalog proxy-rewrite must declare a headers.remove list"
grep -A30 -F "id: api-catalog-list" "$apisix_yaml" | grep -F -q "Authorization" \
  || fail "$apisix_yaml catalog proxy-rewrite must remove the Authorization header"

# route_block <id>: the lines of one route, from its "- id:" to the next route.
route_block() {
  awk -v id="$1" '
    $0 ~ "^  - id: " id "$" { inside = 1; print; next }
    inside && /^  - id: / { exit }
    inside { print }
  ' "$apisix_yaml"
}

# Anonymous catalog reads need no session, so the session cookie (and XSRF cookie) must not be
# forwarded to catalog-service: least exposure of the BFF's session handle.
for route in api-catalog-list api-catalog-detail; do
  route_block "$route" | grep -E -q '[&*]scrub-anonymous-read' \
    || fail "$apisix_yaml $route must use the scrub-anonymous-read header scrub"
done
route_block api-catalog-list | grep -E -q '^ +- Cookie$' \
  || fail "$apisix_yaml scrub-anonymous-read must remove the Cookie header"

# Audit IP integrity: auth-service's forwarded-header handling trusts the LEFTMOST X-Forwarded-For
# entry. APISIX 3.16 already discards client X-Forwarded-* by default (no trusted_addresses); every
# auth-service route also overwrites X-Forwarded-For explicitly so the property does not depend on
# that default surviving a gateway upgrade.
for route in auth-login auth-callback auth-step-up auth-passthrough; do
  route_block "$route" | grep -E -q '[&*]scrub-identity-headers' \
    || fail "$apisix_yaml $route must use the scrub-identity-headers header scrub"
done
route_block auth-login | grep -F -q 'X-Forwarded-For: $remote_addr' \
  || fail "$apisix_yaml scrub-identity-headers must overwrite X-Forwarded-For with \$remote_addr"
route_block api-catalog-list | grep -F -q 'X-Forwarded-For: $remote_addr' \
  || fail "$apisix_yaml scrub-anonymous-read must overwrite X-Forwarded-For with \$remote_addr"

sh api-gateway/tests/test-lua-unit.sh || fail "Lua unit/parity tests failed"

DEV_GW='LOCAL_DEV_GATEWAY_CLIENT_SECRET__CHANGE_BEFORE_DEPLOY'
DEV_CSRF='AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA='
REAL_GW='render-test-nondev-gateway-placeholder'
REAL_CSRF='MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY='

assert_render_rc() {
  label="$1"; cmp="$2"; expected="$3"; shift 3
  got=0
  env "$@" sh scripts/render-apisix-config.sh >/dev/null 2>&1 || got=$?
  case "$cmp" in
    eq) [ "$got" -eq "$expected" ] || fail "render guard $label: want rc=$expected got $got" ;;
    ne) [ "$got" -ne "$expected" ] || fail "render guard $label: want rc!=$expected got $got" ;;
    *) fail "bad assert_render_rc comparator $cmp" ;;
  esac
}

render_local="api-gateway/apisix.yaml.local"
backup=
[ -f "$render_local" ] && { backup="$(mktemp)"; cp "$render_local" "$backup"; }
cleanup() {
  if [ -n "$backup" ] && [ -f "$backup" ]; then
    mv "$backup" "$render_local"
  else
    rm -f "$render_local"
  fi
}
trap cleanup EXIT INT TERM

# Fail-closed is the DEFAULT: a render with no posture flag rejects dev sentinels.
assert_render_rc "refuses dev gateway secret by default" eq 3 \
  GATEWAY_CLIENT_SECRET="$DEV_GW" CSRF_SIGNING_KEY="$REAL_CSRF"
assert_render_rc "refuses dev csrf key by default" eq 3 \
  GATEWAY_CLIENT_SECRET="$REAL_GW" CSRF_SIGNING_KEY="$DEV_CSRF"
# Legacy REQUIRE_NONDEV_SECRETS=1 still forces production-intent (backward compatible).
assert_render_rc "refuses dev gateway secret under legacy prod flag" eq 3 \
  REQUIRE_NONDEV_SECRETS=1 GATEWAY_CLIENT_SECRET="$DEV_GW" CSRF_SIGNING_KEY="$REAL_CSRF"
assert_render_rc "allows real secrets under prod flag" ne 3 \
  REQUIRE_NONDEV_SECRETS=1 GATEWAY_CLIENT_SECRET="$REAL_GW" CSRF_SIGNING_KEY="$REAL_CSRF"
# A local/dev render must opt OUT explicitly with ALLOW_DEV_SECRETS=1.
assert_render_rc "dev sentinels allowed only under explicit dev opt-out" ne 3 \
  ALLOW_DEV_SECRETS=1 GATEWAY_CLIENT_SECRET="$DEV_GW" CSRF_SIGNING_KEY="$DEV_CSRF"

env ALLOW_DEV_SECRETS=1 GATEWAY_CLIENT_SECRET="$DEV_GW" CSRF_SIGNING_KEY="$DEV_CSRF" \
  sh scripts/render-apisix-config.sh >/dev/null 2>&1 \
  || fail "local render failed"
if grep -F -q "/api/_test/cart/*" "$render_local"; then
  fail "local render kept dead cart harness route"
fi

env REQUIRE_NONDEV_SECRETS=1 GATEWAY_CLIENT_SECRET="$REAL_GW" CSRF_SIGNING_KEY="$REAL_CSRF" \
  sh scripts/render-apisix-config.sh >/dev/null 2>&1 \
  || fail "production-intent render failed"
if grep -F -q "/api/_test/cart/*" "$render_local"; then
  fail "production-intent render kept dead cart harness route"
fi
if grep -F -q "allow_insecure_sid: true" "$render_local"; then
  fail "production-intent render kept allow_insecure_sid"
fi

echo "api-gateway verification passed"
