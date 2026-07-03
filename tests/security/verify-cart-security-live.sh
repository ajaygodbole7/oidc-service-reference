#!/usr/bin/env sh
set -eu

script_dir="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
root="$(CDPATH= cd -- "$script_dir/../.." && pwd)"
. "$root/scripts/lib/common.sh"
cd "$root"

require_cmd docker "Start Docker Desktop or Colima."
require_cmd node "Install Node 26.3.0."

warn_low_disk 3

# Full default scope set, and the de-facto cross-harness baseline: verify-live-all runs cart
# first, and cart's restore_default_auth (EXIT trap) leaves auth-service configured with these
# scopes, which the catalog and order live gates then rely on.
#
# catalog:write is deliberately NOT here: after the group-based-RBAC model (option A) it is a
# REALM ROLE conferred by the /merchants group and merged from realm_access.roles by
# CommerceJwtValidator — it is NOT a client scope. Requesting it at login makes Keycloak's
# commerce-auth client reject the authorize with invalid_scope, which bounces the browser back to
# "/" and breaks every subsequent login (catalog/checkout/order). Keep this list in lockstep with
# the compose.yaml / auth-service application.yml OIDC_SCOPES default (also catalog:write-free).
DEFAULT_SCOPES="openid,profile,email,roles,api.audience,api.read,cart:read,cart:write,orders:read,orders:write"
NON_COMMERCE_AUD_SCOPES="openid,profile,email,roles,api.read,cart:read,cart:write"

requested="${*:-all}"
stack_ready=0
default_auth_ready=0

pass() { printf 'PASS %s - %s\n' "$1" "$2"; }
fail_check() { printf 'FAIL %s - %s\n' "$1" "$2" >&2; exit 1; }

should_run() {
  id="$1"
  case " $requested " in
    *" all "*) return 0 ;;
    *" $id "*) return 0 ;;
    *) return 1 ;;
  esac
}

# Cart no longer uses SpiceDB: ownership is intrinsic (server-set owner_sub) and a non-owner is
# reported as 404. The old relationship/SpiceDB cases (SEC-SCOPE-WITHOUT-RELATIONSHIP,
# SEC-RELATIONSHIP-WITHOUT-SCOPE, SEC-RELATIONSHIP-REMOVAL-IMMEDIATE,
# SEC-OWNERSHIP-PROVISIONED-FOR-CALLER, SEC-PROVISIONING-FAILS-CLOSED, SEC-SPICEDB-UNAVAILABLE,
# and the four-gate SEC-SECURITY-TRACE-EVIDENCE) were removed with SpiceDB. What remains here is
# intrinsic-ownership isolation (SEC-CART-OWNER-ISOLATION, SEC-NO-RESOURCE-HIJACK) plus the
# gateway/token-boundary cases (SEC-NON-COMMERCE-AUD, SEC-SPOOFED-IDENTITY-HEADERS,
# SEC-BROWSER-AUTHORIZATION-OVERWRITTEN).
known_case() {
  case "$1" in
    SEC-CART-OWNER-ISOLATION|\
    SEC-SPOOFED-IDENTITY-HEADERS|\
    SEC-BROWSER-AUTHORIZATION-OVERWRITTEN|\
    SEC-NO-RESOURCE-HIJACK|\
    SEC-NON-COMMERCE-AUD)
      return 0
      ;;
    *)
      return 1
      ;;
  esac
}

if [ "$requested" != "all" ]; then
  for id in "$@"; do
    known_case "$id" || fail_check HARNESS-CART-SECURITY-LIVE "unknown cart SEC case '$id'"
  done
fi

wait_service_healthy() {
  service="$1"
  tries=0
  while :; do
    tries=$((tries + 1))
    cid="$(docker compose ps -q "$service" 2>/dev/null || true)"
    if [ -n "$cid" ]; then
      status="$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$cid" 2>/dev/null || true)"
      [ "$status" = "healthy" ] && return 0
    fi
    if [ "$tries" -ge 90 ]; then
      fail_check HARNESS-CART-SECURITY-LIVE "$service unavailable or not healthy"
    fi
    sleep 2
  done
}

restore_default_auth() {
  if [ "$stack_ready" = "1" ] && [ "$default_auth_ready" = "0" ]; then
    info "restoring default local auth-service cart scopes"
    OIDC_SCOPES="$DEFAULT_SCOPES" docker compose up -d --no-build --force-recreate auth-service apisix >/dev/null
    wait_service_healthy auth-service
    docker compose restart apisix >/dev/null
    wait_responding "APISIX" "http://127.0.0.1:9080/auth/me" 120
    default_auth_ready=1
  fi
}

reset_cart_service_for_dynamic_ownership() {
  info "clearing dynamically-provisioned carts so the server-generated-id case starts without an admin cart"
  # Postgres persists carts across runs, so recreating the container is not enough — remove any
  # cart that is not a seeded fixture (alice/bob) so the first add mints a fresh server-side id.
  docker compose exec -T postgres psql -U "${POSTGRES_USER:-commerce}" -d cart_db \
    -c "DELETE FROM carts WHERE owner_sub NOT IN ('alice', 'bob')" >/dev/null 2>&1 || true
  docker compose up -d --no-build --force-recreate cart-service apisix >/dev/null
  wait_service_healthy cart-service
  docker compose restart apisix >/dev/null
  wait_responding "APISIX" "http://127.0.0.1:9080/auth/me" 120
}

cleanup() {
  restore_default_auth
}
trap cleanup EXIT INT TERM

prepare_stack() {
  if [ "$stack_ready" = "1" ]; then
    return 0
  fi

  info "cart live security harness"
  info "evidence is bounded: stable IDs, service health, and pass/fail only; no tokens, cookies, or secrets are printed"

  if [ "${CART_SECURITY_SKIP_UP:-0}" = "1" ]; then
    info "using already-running stack (CART_SECURITY_SKIP_UP=1)"
  else
    sh scripts/up.sh
  fi

  wait_service_healthy cart-service
  wait_service_healthy auth-service
  stack_ready=1
  default_auth_ready=1
}

set_auth_scopes() {
  scopes="$1"
  info "recreating auth-service with local test scopes for requested SEC case"
  OIDC_SCOPES="$scopes" docker compose up -d --no-build --force-recreate auth-service apisix >/dev/null
  wait_service_healthy auth-service
  docker compose restart apisix >/dev/null
  wait_responding "APISIX" "http://127.0.0.1:9080/auth/me" 120
  if [ "$scopes" = "$DEFAULT_SCOPES" ]; then
    default_auth_ready=1
  else
    default_auth_ready=0
  fi
}

run_case() {
  id="$1"
  scenario="${2:-}"
  (
    cd "$root/frontend"
    export E2E_FULL_STACK=1
    export CART_SECURITY_SCENARIO="$scenario"
    run_pnpm exec playwright test tests/e2e/cart-live.spec.ts --grep "$id"
  )
  pass "$id" "live local verifier passed"
}

prepare_stack

if should_run SEC-CART-OWNER-ISOLATION; then
  restore_default_auth
  run_case SEC-CART-OWNER-ISOLATION
fi

if should_run SEC-SPOOFED-IDENTITY-HEADERS; then
  restore_default_auth
  run_case SEC-SPOOFED-IDENTITY-HEADERS
fi

if should_run SEC-BROWSER-AUTHORIZATION-OVERWRITTEN; then
  restore_default_auth
  run_case SEC-BROWSER-AUTHORIZATION-OVERWRITTEN
fi

if should_run SEC-NO-RESOURCE-HIJACK; then
  restore_default_auth
  reset_cart_service_for_dynamic_ownership
  run_case SEC-NO-RESOURCE-HIJACK dynamic-ownership
fi

if should_run SEC-NON-COMMERCE-AUD; then
  set_auth_scopes "$NON_COMMERCE_AUD_SCOPES"
  run_case SEC-NON-COMMERCE-AUD non-commerce-aud
fi

restore_default_auth
success "cart live security harness completed"
