#!/usr/bin/env sh
# Live gateway security checks against an already-running stack (scripts/up.sh or
# verify-live-all.sh). Evidence is bounded: stable check IDs and pass/fail only.
#
# SEC-AUDIT-IP-FROM-GATEWAY
#   purpose:     the client address in auth-service's security audit log comes from the gateway,
#                not from a browser-supplied X-Forwarded-For.
#   command:     sh tests/security/verify-gateway-security-live.sh
#   expected:    a request to /auth/me carrying a forged X-Forwarded-For is audited, and the forged
#                address never appears in auth-service's log.
#   remediation: the APISIX scrub-identity-headers block must `set` X-Forwarded-For to $remote_addr.
#                auth-service itself trusts the leftmost entry (a direct call with a forged header is
#                audited with that address), so this guards the gateway, which today discards client
#                X-Forwarded-* by default (APISIX 3.16, no trusted_addresses) and also pins it.
set -eu
script_dir="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
root="$(CDPATH= cd -- "$script_dir/../.." && pwd)"
. "$root/scripts/lib/common.sh"
cd "$root"

GATEWAY_URL="${GATEWAY_URL:-http://127.0.0.1:9080}"
# RFC 5737 documentation address: never a real peer on this stack.
FORGED_IP="203.0.113.66"

pass() { printf 'PASS %s - %s\n' "$1" "$2"; }
fail_check() { printf 'FAIL %s - %s\n' "$1" "$2" >&2; exit 1; }

# docker logs --since has one-second resolution: step past the boundary so earlier lines are excluded.
since="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
sleep 1
status="$(curl -s -o /dev/null -w '%{http_code}' \
  -H "X-Forwarded-For: $FORGED_IP" \
  "$GATEWAY_URL/auth/me")"
[ "$status" = "401" ] \
  || fail_check SEC-AUDIT-IP-FROM-GATEWAY "expected anonymous /auth/me to be 401 through the gateway, got $status"

# Poll (bounded) until the probe's audit line reaches the container log.
audited=0
attempt=0
while [ "$attempt" -lt 20 ]; do
  logs="$(docker compose logs --no-color --since "$since" auth-service 2>/dev/null || true)"
  if printf '%s\n' "$logs" | grep -F 'security_audit' | grep -F 'path=/auth/me' | grep -q 'reason=no_session'; then
    audited=1
    break
  fi
  attempt=$((attempt + 1))
  sleep 0.5
done
[ "$audited" -eq 1 ] \
  || fail_check SEC-AUDIT-IP-FROM-GATEWAY "no audit line was recorded for the probe request"
if printf '%s\n' "$logs" | grep -F -q "$FORGED_IP"; then
  fail_check SEC-AUDIT-IP-FROM-GATEWAY "auth-service logged the browser-supplied X-Forwarded-For address"
fi
pass SEC-AUDIT-IP-FROM-GATEWAY "audit client address comes from the gateway, not a forged X-Forwarded-For"
success "gateway live security checks completed"
