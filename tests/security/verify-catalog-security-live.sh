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

# SpiceDB HTTP endpoint + preshared key for the relocated ReBAC proofs. SpiceDB governs ONLY
# catalog store management now, so the relationship manipulation that used to live in the cart
# battery (stop/restart + relationship delete/restore) lives here. These calls hit SpiceDB's
# HTTP API directly from the harness (the browser cannot reach 127.0.0.1:8443), then a scenario
# flag drives the matching case in catalog-live.spec.ts.
SPICEDB_HTTP="${SPICEDB_HTTP:-http://127.0.0.1:8443}"
DEV_SPICEDB_KEY="${SPICEDB_PRESHARED_KEY:-LOCAL_DEV_SPICEDB_PRESHARED_KEY__CHANGE_BEFORE_DEPLOY}"
STORE_MANAGER_FILTER='{"resourceType":"store","optionalResourceId":"main","optionalRelation":"manager"}'
STORE_MANAGER_REL='{"resource":{"objectType":"store","objectId":"main"},"relation":"manager","subject":{"object":{"objectType":"user","objectId":"merchant"}}}'

spicedb_stopped=0
relationship_removed=0

pass() { printf 'PASS %s - %s\n' "$1" "$2"; }
fail_check() { printf 'FAIL %s - %s\n' "$1" "$2" >&2; exit 1; }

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

spicedb_http() {
  # spicedb_http <path> <json-body>
  curl -fsS -X POST "$SPICEDB_HTTP$1" \
    -H "Authorization: Bearer $DEV_SPICEDB_KEY" \
    -H "Content-Type: application/json" \
    -d "$2" >/dev/null
}

delete_store_manager() {
  info "deleting store:main#manager@user:merchant via SpiceDB HTTP API"
  spicedb_http /v1/relationships/delete "{\"relationshipFilter\":$STORE_MANAGER_FILTER}"
  relationship_removed=1
}

restore_store_manager() {
  if [ "$relationship_removed" = "1" ]; then
    info "restoring store:main#manager@user:merchant (OPERATION_TOUCH)"
    spicedb_http /v1/relationships/write \
      "{\"updates\":[{\"operation\":\"OPERATION_TOUCH\",\"relationship\":$STORE_MANAGER_REL}]}"
    relationship_removed=0
  fi
}

restart_spicedb() {
  if [ "$spicedb_stopped" = "1" ]; then
    info "restarting SpiceDB and re-seeding local schema/relationships"
    docker compose start spicedb >/dev/null
    wait_service_healthy spicedb
    # Reseed the schema + store:main#manager@user:merchant so subsequent cases pass gate 4.
    sh scripts/verify-cart-spicedb-live.sh >/dev/null
    # APISIX caches the SpiceDB/upstream resolution; restart so catalog-service reaches it.
    docker compose restart apisix >/dev/null
    wait_responding "APISIX" "http://127.0.0.1:9080/auth/me" 120
    spicedb_stopped=0
  fi
}

run_case() {
  id="$1"
  scenario="${2:-}"
  (
    cd "$root/frontend"
    export E2E_FULL_STACK=1
    export CATALOG_SECURITY_SCENARIO="$scenario"
    run_pnpm exec playwright test tests/e2e/catalog-live.spec.ts --grep "$id"
  )
  pass "$id" "live local verifier passed"
}

cleanup() {
  restart_spicedb
  restore_store_manager
}
trap cleanup EXIT INT TERM

info "catalog live security harness"
info "evidence is bounded: stable IDs, service health, and pass/fail only; no tokens, cookies, or secrets are printed"

# Catalog needs no scope juggling (merchant gets catalog:write from the default scope
# set) and no test-fixture profile (anonymous reads need no session). When the realm or
# the catalog image changed, bring the stack up fresh so Keycloak re-imports the realm
# (the merchant user + catalog:write scope) and catalog-service is rebuilt.
if [ "${CATALOG_SECURITY_SKIP_UP:-0}" = "1" ]; then
  info "using already-running stack (CATALOG_SECURITY_SKIP_UP=1)"
else
  sh scripts/up.sh
fi

wait_service_healthy catalog-service
wait_service_healthy auth-service
# Seed the SpiceDB schema + relationships (incl store:main#manager@user:merchant) so the
# merchant write passes gate 4. Idempotent (OPERATION_TOUCH), so it is safe on a warm stack.
sh scripts/verify-cart-spicedb-live.sh
# APISIX caches upstream IPs at start; restart so the catalog-service upstream resolves.
docker compose restart apisix >/dev/null
wait_responding "APISIX" "http://127.0.0.1:9080/auth/me" 120

# 1) Baseline: anonymous read-only, non-merchant (scope-present/relationship-missing) denial,
#    and merchant write allowed (scope + store:main#manage). One grep covers all three cases.
clear_test_products
run_case SEC-CATALOG-ANONYMOUS-READ-ONLY

# 2) Fail-closed: with SpiceDB down, the merchant write must deny by default (403,
#    "authorization unavailable"), never proceed on a missing decision.
info "stopping SpiceDB to prove a catalog write fails closed"
docker compose stop spicedb >/dev/null
spicedb_stopped=1
clear_test_products
run_case SEC-SPICEDB-UNAVAILABLE spicedb-unavailable
restart_spicedb

# 3) Revocation immediacy: deleting store:main#manager denies the very next merchant write
#    (fully_consistent); re-writing it lets the merchant write again.
clear_test_products
delete_store_manager
run_case SEC-RELATIONSHIP-REMOVAL-IMMEDIATE relationship-removed
clear_test_products
restore_store_manager
run_case SEC-RELATIONSHIP-REMOVAL-IMMEDIATE relationship-restored

success "catalog live security harness completed"
