#!/usr/bin/env sh
# Live OIDC Back-Channel Logout check against an already-running stack (scripts/up.sh or
# verify-live-all.sh) with the Vite SPA origin up (mint-real-session logs in through it).
# Evidence is bounded: stable check ID and pass/fail only; the sid and tokens are never printed.
#
# SEC-BACKCHANNEL-LOGOUT
#   purpose:     an IdP-initiated logout ends the BFF session (OIDC Back-Channel Logout 1.0).
#   command:     sh tests/security/verify-backchannel-logout-live.sh
#   expected:    a real BFF session answers /auth/me 200; after Keycloak logs alice out, Keycloak
#                POSTs a logout_token to auth-service /backchannel-logout and the same cookie gets 401.
#   remediation: the realm's commerce-auth client must set backchannel.logout.url (session required),
#                the id_token must carry sid, and auth-service must index sessions by sid/sub.
set -eu
script_dir="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
root="$(CDPATH= cd -- "$script_dir/../.." && pwd)"
. "$root/scripts/lib/common.sh"
cd "$root"

GATEWAY_URL="${GATEWAY_URL:-http://127.0.0.1:9080}"
KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8080}"
REALM="oidc-service-reference"
# alice's pinned Keycloak user id (= her token sub), see the realm file.
ALICE_ID="a11ce000-0000-4000-8000-000000000001"
# Local-only bootstrap admin (loopback-bound Keycloak); overridable like compose.yaml.
KC_ADMIN_USER="${KC_BOOTSTRAP_ADMIN_USERNAME:-admin}"
KC_ADMIN_PASSWORD="${KC_BOOTSTRAP_ADMIN_PASSWORD:-admin}"

pass() { printf 'PASS %s - %s\n' "$1" "$2"; }
fail_check() { printf 'FAIL %s - %s\n' "$1" "$2" >&2; exit 1; }

me_status() {
  curl -s -o /dev/null -w '%{http_code}' -H "Cookie: sid=$1" "$GATEWAY_URL/auth/me"
}

sid="$(node api-gateway/tests/mint-real-session.mjs)" \
  || fail_check SEC-BACKCHANNEL-LOGOUT "could not mint a real BFF session (is the Vite SPA origin up?)"
[ "$(me_status "$sid")" = "200" ] \
  || fail_check SEC-BACKCHANNEL-LOGOUT "freshly minted BFF session is not live"

admin_token="$(curl -s \
  -d grant_type=password -d client_id=admin-cli \
  --data-urlencode "username=$KC_ADMIN_USER" --data-urlencode "password=$KC_ADMIN_PASSWORD" \
  "$KEYCLOAK_URL/realms/master/protocol/openid-connect/token" \
  | node -e 'let b="";process.stdin.on("data",d=>b+=d).on("end",()=>process.stdout.write(JSON.parse(b).access_token||""))')"
[ -n "$admin_token" ] || fail_check SEC-BACKCHANNEL-LOGOUT "could not obtain a Keycloak admin token"

# IdP-initiated logout: Keycloak ends alice's sessions and sends a back-channel logout_token to
# every client with a backchannel.logout.url (here: auth-service).
status="$(curl -s -o /dev/null -w '%{http_code}' -X POST \
  -H "Authorization: Bearer $admin_token" \
  "$KEYCLOAK_URL/admin/realms/$REALM/users/$ALICE_ID/logout")"
[ "$status" = "204" ] || fail_check SEC-BACKCHANNEL-LOGOUT "Keycloak admin logout returned $status"

attempt=0
while [ "$(me_status "$sid")" != "401" ]; do
  attempt=$((attempt + 1))
  [ "$attempt" -lt 20 ] \
    || fail_check SEC-BACKCHANNEL-LOGOUT "BFF session survived the IdP-initiated logout"
  sleep 0.5
done
pass SEC-BACKCHANNEL-LOGOUT "IdP-initiated logout ended the BFF session via the back-channel logout_token"
