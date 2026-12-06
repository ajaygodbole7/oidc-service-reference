#!/bin/sh
# verify-contract-drift.sh — static guard against security-contract drift.
#
# The three-gate ladder only holds if a handful of constants stay identical across three
# independently-edited files: each service validates an `aud` (its application.yml default), the
# Keycloak realm MINTS that same `aud` (an audience protocol-mapper value), and the S2S caller the
# service trusts (its `expected-client-id`) is a real client in that realm. A rename in one place
# but not the others silently disarms a gate — the service starts rejecting a token the realm still
# mints, or worse, accepts one it should not. No live stack catches a *default* that drifted, because
# compose env vars mask it. This check compares the checked-in defaults directly, fail-closed.
#
# It is a lightweight consistency guard, not a full realm validator: it asserts presence and
# cross-file agreement of the audience/caller constants, not the entire OIDC semantics.
set -eu

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
REALM="$ROOT/authorization-server/realm/oidc-service-reference-realm.json"

fail=0
pass() { printf 'PASS CONTRACT-DRIFT %s\n' "$1"; }
bad()  { printf 'FAIL CONTRACT-DRIFT %s\n' "$1"; fail=1; }

[ -f "$REALM" ] || { printf 'FAIL CONTRACT-DRIFT main realm not found at %s\n' "$REALM"; exit 1; }

# Pull the DEFAULT out of a `${ENV_VAR:default}` placeholder — keyed on the UNIQUE env-var name,
# since yaml keys (e.g. `audience`) repeat across the browser and internal blocks of one file.
env_default() { # <file> <ENV_VAR>
  sed -n "s/.*\${$2:\([^}]*\)}.*/\1/p" "$ROOT/$1" | head -1
}

# The realm mints an audience via an oidc-audience-mapper "included.custom.audience": "<aud>".
realm_mints_aud() { grep -q "\"included.custom.audience\": \"$1\"" "$REALM"; }
# A confidential client exists in the realm.
realm_has_client() { grep -q "\"clientId\": \"$1\"" "$REALM"; }

# 1. Every browser/API + S2S audience a service VALIDATES must be MINTED by the realm.
for spec in \
  "cart-service/src/main/resources/application.yml|CART_OIDC_AUDIENCE|browser-api-cart" \
  "catalog-service/src/main/resources/application.yml|CATALOG_OIDC_AUDIENCE|browser-api-catalog" \
  "order-service/src/main/resources/application.yml|ORDER_OIDC_AUDIENCE|browser-api-order" \
  "payment-service/src/main/resources/application.yml|PAYMENT_OIDC_AUDIENCE|s2s-payment" \
  "cart-service/src/main/resources/application.yml|CART_INTERNAL_AUDIENCE|s2s-cart" \
  "auth-service/src/main/resources/application.yml|INTERNAL_REFRESH_AUDIENCE|s2s-auth-refresh" ; do
  file=$(echo "$spec" | cut -d'|' -f1); var=$(echo "$spec" | cut -d'|' -f2); tag=$(echo "$spec" | cut -d'|' -f3)
  aud=$(env_default "$file" "$var")
  if [ -z "$aud" ]; then
    bad "$tag: could not read \${$var:...} default from $file"
  elif realm_mints_aud "$aud"; then
    pass "$tag: service validates aud='$aud' and the realm mints it"
  else
    bad "$tag: $file validates aud='$aud' but the realm mints no such audience (drift)"
  fi
done

# 2. cart + catalog + order must share ONE browser API audience (a split would half-break the gate).
c=$(env_default "cart-service/src/main/resources/application.yml" "CART_OIDC_AUDIENCE")
k=$(env_default "catalog-service/src/main/resources/application.yml" "CATALOG_OIDC_AUDIENCE")
o=$(env_default "order-service/src/main/resources/application.yml" "ORDER_OIDC_AUDIENCE")
if [ "$c" = "$k" ] && [ "$k" = "$o" ] && [ -n "$c" ]; then
  pass "browser-api-shared: cart/catalog/order agree on aud='$c'"
else
  bad "browser-api-shared: cart='$c' catalog='$k' order='$o' disagree on the browser API audience"
fi

# 3. Every S2S caller a service TRUSTS (expected-client-id) must be a real realm client.
for spec in \
  "cart-service/src/main/resources/application.yml|CART_INTERNAL_EXPECTED_CLIENT_ID|cart-consume-caller" \
  "payment-service/src/main/resources/application.yml|PAYMENT_OIDC_EXPECTED_CLIENT_ID|payment-caller" ; do
  file=$(echo "$spec" | cut -d'|' -f1); var=$(echo "$spec" | cut -d'|' -f2); tag=$(echo "$spec" | cut -d'|' -f3)
  caller=$(env_default "$file" "$var")
  if [ -z "$caller" ]; then
    bad "$tag: could not read \${$var:...} default from $file"
  elif realm_has_client "$caller"; then
    pass "$tag: service trusts caller '$caller' and the realm declares that client"
  else
    bad "$tag: $file trusts caller '$caller' but the realm declares no such client (drift)"
  fi
done

# 4. The roles claim path the services read must match how the realm emits roles (Keycloak: realm_access.roles).
rp=$(env_default "cart-service/src/main/resources/application.yml" "CART_OIDC_ROLES_CLAIM_PATH")
if [ "$rp" = "realm_access.roles" ] && grep -q "realm_access" "$REALM"; then
  pass "roles-claim-path: services read '$rp' and the realm emits realm roles there"
else
  bad "roles-claim-path: services read '$rp' but the realm shape does not match"
fi

# 5. Resolve timeout budget (SECURITY.md S-5). /internal/resolve may run a Keycloak refresh inline,
# so Auth Service's IdP connect + read timeouts must finish inside the gateway's resolve read
# timeout. Otherwise the gateway gives up first and the refresh (and any sid rotation) completes
# for a caller that is no longer listening.
to_ms() { # 3s / 500ms -> milliseconds
  case "$1" in *ms) echo "${1%ms}" ;; *s) echo $(( ${1%s} * 1000 )) ;; *) echo "" ;; esac
}
auth_yml="auth-service/src/main/resources/application.yml"
idp_connect=$(to_ms "$(env_default "$auth_yml" "IDP_CONNECT_TIMEOUT")")
idp_read=$(to_ms "$(env_default "$auth_yml" "IDP_READ_TIMEOUT")")
gw_read=$(sed -n '/call_internal_resolve/,/request_uri/s/.*set_timeouts([^,]*, *[^,]*, *\([0-9]*\)).*/\1/p' \
  "$ROOT/api-gateway/plugins/bff-session.lua" | head -1)
if [ -z "$idp_connect" ] || [ -z "$idp_read" ] || [ -z "$gw_read" ]; then
  bad "resolve-timeout-budget: could not read IDP_CONNECT_TIMEOUT/IDP_READ_TIMEOUT defaults or the gateway resolve read timeout"
elif [ $(( idp_connect + idp_read )) -lt "$gw_read" ]; then
  pass "resolve-timeout-budget: IdP connect+read ${idp_connect}+${idp_read}ms < gateway resolve read ${gw_read}ms"
else
  bad "resolve-timeout-budget: IdP connect+read ${idp_connect}+${idp_read}ms is not below the gateway resolve read ${gw_read}ms (SECURITY.md S-5)"
fi

if [ "$fail" -eq 0 ]; then
  printf '\n[ok] contract-drift guard: audiences, S2S callers, roles claim path, and the resolve timeout budget agree\n'
  exit 0
fi
printf '\n[FAIL] contract-drift guard found a mismatch — a gate constant drifted between a service and the realm\n'
exit 1
