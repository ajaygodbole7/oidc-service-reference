#!/usr/bin/env sh
set -eu

script_dir="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
root="$(CDPATH= cd -- "$script_dir/../.." && pwd)"
. "$root/scripts/lib/common.sh"
cd "$root"

require_cmd docker "Start Docker Desktop or Colima."
require_cmd node "Install Node 26.3.0."
require_cmd curl "Install curl."

warn_low_disk 3

pass() { printf 'PASS %s - %s\n' "$1" "$2"; }
fail_check() { printf 'FAIL %s - %s\n' "$1" "$2" >&2; exit 1; }
requested="${*:-all}"
known_cases="SEC-CATALOG-ANONYMOUS-READ-ONLY"

should_run() {
  case " $requested " in
    *" all "*) return 0 ;;
    *" $1 "*) return 0 ;;
    *) return 1 ;;
  esac
}

if [ "$requested" != "all" ]; then
  for requested_case in "$@"; do
    case " $known_cases " in
      *" $requested_case "*) ;;
      *) fail_check HARNESS-CATALOG-SECURITY-LIVE "unknown SEC case: $requested_case" ;;
    esac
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
      fail_check HARNESS-CATALOG-SECURITY-LIVE "$service unavailable or not healthy"
    fi
    sleep 2
  done
}

# Remove test-created products (sku SKU-<label>) so each merchant write returns 201, not a 409
# duplicate-sku conflict. The Flyway seed uses TYPE-NNN skus, so "SKU-%" matches only test rows.
clear_test_products() {
  docker compose exec -T postgres psql -U "${POSTGRES_USER:-commerce}" -d catalog_db \
    -c "DELETE FROM products WHERE sku LIKE 'SKU-%'" >/dev/null 2>&1 || true
}

run_case() {
  id="$1"
  (
    cd "$root/frontend"
    export E2E_FULL_STACK=1
    run_pnpm exec playwright test tests/e2e/catalog-live.spec.ts --grep "$id"
  )
  pass "$id" "live local verifier passed"
}

info "catalog live security harness"
info "evidence is bounded: stable IDs, service health, and pass/fail only; no tokens, cookies, or secrets are printed"

# Catalog needs no scope juggling (the merchant user gets catalog:write from IdP group
# membership) and no test-fixture profile (anonymous reads need no session). When the realm
# or the catalog image changed, bring the stack up fresh so Keycloak re-imports the realm
# (the merchant user + the group-conferred catalog:write role) and catalog-service is rebuilt.
if [ "${CATALOG_SECURITY_SKIP_UP:-0}" = "1" ]; then
  info "using already-running stack (CATALOG_SECURITY_SKIP_UP=1)"
else
  sh scripts/up.sh
fi

wait_service_healthy catalog-service
wait_service_healthy auth-service
# APISIX caches upstream IPs at start; restart so the catalog-service upstream resolves.
docker compose restart apisix >/dev/null
wait_responding "APISIX" "http://127.0.0.1:9080/auth/me" 120

# Baseline: anonymous read-only, non-merchant write denial (denied at the scope gate,
# missing the catalog:write role), and merchant write allowed (catalog:write role). One grep covers
# all three cases.
clear_test_products
if should_run SEC-CATALOG-ANONYMOUS-READ-ONLY; then
  run_case SEC-CATALOG-ANONYMOUS-READ-ONLY
fi

success "catalog live security harness completed"
