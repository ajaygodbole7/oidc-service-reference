#!/usr/bin/env sh
set -eu

script_dir="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
. "$script_dir/lib/common.sh"
root="$(repo_root "$script_dir")"
cd "$root"

pass() { printf 'PASS %s - %s\n' "$1" "$2"; }
pending() { printf 'PENDING %s - %s\n' "$1" "$2"; }
fail_check() { printf 'FAIL %s - %s\n' "$1" "$2" >&2; exit 1; }

check_file() {
  id="$1"; path="$2"; purpose="$3"
  [ -e "$path" ] || fail_check "$id" "missing $path; $purpose"
  pass "$id" "$purpose"
}

check_absent_in() {
  id="$1"; pattern="$2"; purpose="$3"; shift 3
  for path in "$@"; do
    [ -e "$path" ] || fail_check "$id" "missing $path; $purpose"
  done
  grep_status=0
  grep -Hn "$pattern" "$@" >/tmp/oidc-service-reference-verify.out 2>/tmp/oidc-service-reference-verify.err \
    || grep_status=$?
  if [ "$grep_status" -eq 0 ]; then
    cat /tmp/oidc-service-reference-verify.out >&2
    fail_check "$id" "$purpose"
  fi
  [ "$grep_status" -eq 1 ] || { cat /tmp/oidc-service-reference-verify.err >&2; fail_check "$id" "$purpose"; }
  pass "$id" "$purpose"
}

info "oidc-service-reference local harness verifier"
info "evidence is bounded: file names, service health, stable check IDs, and explicit PENDING states; no tokens or secrets are printed"

check_file HARNESS-SCAFFOLD-AUTH auth-service/pom.xml "Auth Service scaffold exists"
check_file HARNESS-SCAFFOLD-GATEWAY api-gateway/apisix.yaml.template "APISIX gateway scaffold exists"
check_file HARNESS-SCAFFOLD-IDP authorization-server/realm/oidc-service-reference-realm.json "Keycloak realm scaffold exists"
check_file HARNESS-SCAFFOLD-FRONTEND frontend/package.json "frontend shell scaffold exists"
check_file HARNESS-COMMERCE-SECURITY-COMMON-PRESENT commerce-security-common/pom.xml \
  "commerce-security-common scaffold exists"
check_file HARNESS-CART-SERVICE-PRESENT cart-service/pom.xml "cart-service scaffold exists"

grep -q 'quay.io/keycloak/keycloak:26.8.2' compose.yaml \
  || fail_check HARNESS-PIN-KEYCLOAK "Keycloak image must be pinned to 26.8.2"
grep -q 'quay.io/keycloak/keycloak:26.8.2' authorization-server/compose.yaml \
  || fail_check HARNESS-PIN-KEYCLOAK "standalone authorization-server Keycloak image must be pinned to 26.8.2"
grep -q 'apache/apisix:3.16.0-debian' compose.yaml \
  || fail_check HARNESS-PIN-APISIX "APISIX image must be pinned to 3.16.0-debian"
grep -q 'valkey/valkey:9.2.1' compose.yaml \
  || fail_check HARNESS-PIN-VALKEY "Valkey image must be pinned to 9.2.1"
grep -q 'postgres:18.7' compose.yaml \
  || fail_check HARNESS-PIN-POSTGRES "Postgres image must be pinned to 18.7"
for dockerfile in auth-service/Dockerfile cart-service/Dockerfile catalog-service/Dockerfile \
  order-service/Dockerfile payment-service/Dockerfile; do
  grep -q '^FROM eclipse-temurin:26.0.2.1_1-jdk-jammy AS build$' "$dockerfile" \
    || fail_check HARNESS-PIN-TEMURIN "$dockerfile build stage must pin eclipse-temurin:26.0.2.1_1-jdk-jammy"
  grep -q '^FROM eclipse-temurin:26.0.2.1_1-jre-jammy$' "$dockerfile" \
    || fail_check HARNESS-PIN-TEMURIN "$dockerfile runtime stage must pin eclipse-temurin:26.0.2.1_1-jre-jammy"
done
grep -q '"packageManager": "pnpm@11.7.0"' frontend/package.json \
  || fail_check HARNESS-PIN-PNPM "frontend package manager must be pinned to pnpm 11.7.0"
pass HARNESS-PINNED-VERSIONS "initial manifests use exact scaffold pins"

# The postgres init script creates each service's login role from *_DATASOURCE_{USERNAME,PASSWORD}.
# Those variables must reach the postgres container with the SAME defaults the service uses;
# otherwise a rotated password in .env reaches the service but not the role (boot fails), or the
# role silently keeps the committed sentinel while the operator believes it was rotated.
for svc in CART CATALOG ORDER PAYMENT; do
  for key in USERNAME PASSWORD; do
    var="${svc}_DATASOURCE_${key}"
    # Exactly two occurrences (service + postgres) of one identical line: `uniq -c` prints "2 <line>".
    counts=$(grep -E "^      ${var}: " compose.yaml | sort | uniq -c | awk '{print $1}' | tr '\n' ' ')
    [ "$counts" = "2 " ] \
      || fail_check HARNESS-POSTGRES-ROLE-CREDS-LOCKSTEP \
        "$var must be set identically on its service and on the postgres container in compose.yaml"
  done
done
pass HARNESS-POSTGRES-ROLE-CREDS-LOCKSTEP "postgres init receives the same service role credentials the services use"

check_absent_in HARNESS-NO-RESOURCE-SERVER 'backend-resource-server\|resource-server:8082' \
  "copied backend-resource-server demo routes must not be active in this repo" \
  compose.yaml api-gateway/apisix.yaml.template scripts/up.sh
check_absent_in HARNESS-NO-FLOATING-DOCKER ':latest' \
  "Docker manifests must not use floating latest tags" \
  compose.yaml auth-service/Dockerfile
check_absent_in HARNESS-NO-NPM-RANGES '"[~^*]' \
  "frontend package versions must be exact, not ranges" \
  frontend/package.json

sh scripts/verify-architecture.sh
sh scripts/verify-frontend.sh static
sh scripts/verify-secret-scan.sh
sh scripts/verify-api-gateway.sh
sh scripts/verify-auth-service.sh
sh scripts/verify-commerce-security-common.sh
sh scripts/verify-commerce-web-starter.sh
sh scripts/verify-contract-drift.sh
SMOKE_SKIP_DISCOVERY=1 sh authorization-server/tests/smoke.sh
sh scripts/verify-cart-service.sh
sh scripts/verify-catalog-service.sh
sh scripts/verify-order-service.sh
sh scripts/verify-payment-service.sh

# Security case catalogs: every row is id|purpose|command|expected|remediation, and ids are unique.
catalog_rows=$(grep -h -v '^#' tests/security/*-cases.tsv | grep -v '^$')
printf '%s\n' "$catalog_rows" | awk -F'|' 'NF != 5 { bad = 1 } END { exit bad }' \
  || fail_check HARNESS-SEC-CATALOG "every tests/security/*-cases.tsv row must have exactly 5 '|' fields"
duplicate_ids=$(printf '%s\n' "$catalog_rows" | cut -d'|' -f1 | sort | uniq -d)
[ -z "$duplicate_ids" ] || fail_check HARNESS-SEC-CATALOG "duplicate SEC ids in the case catalogs: $duplicate_ids"
pass HARNESS-SEC-CATALOG "security case catalogs are well-formed with unique ids"
sh scripts/verify-access-matrix-coverage.sh
sh scripts/verify-doc-drift.sh

if command -v docker >/dev/null 2>&1; then
  if docker compose ps >/tmp/oidc-service-reference-compose-ps.out 2>/dev/null; then
    info "service health summary from docker compose ps"
    sed -n '1,18p' /tmp/oidc-service-reference-compose-ps.out
    for service in keycloak valkey postgres auth-service cart-service catalog-service payment-service order-service apisix; do
      grep -E "oidc-service-reference-${service}-1[[:space:]].*healthy" \
        /tmp/oidc-service-reference-compose-ps.out >/dev/null 2>&1 \
        || { pending HARNESS-SERVICE-HEALTH "$service unavailable or not healthy"; service_health_pending=1; }
    done
    if [ "${service_health_pending:-0}" = "0" ]; then
      pass HARNESS-SERVICE-HEALTH "Keycloak, Valkey, Postgres, Auth Service, domain services, and APISIX are healthy"
      missing_db=""
      for db in catalog_db cart_db order_db payment_db; do
        if ! docker compose exec -T postgres psql \
            -U "${POSTGRES_USER:-commerce}" -d commerce -tAc "SELECT 1 FROM pg_database WHERE datname = '$db'" \
            | grep -q 1; then
          missing_db="$missing_db $db"
        fi
      done
      if [ -n "$missing_db" ]; then
        fail_check HARNESS-POSTGRES-INIT "missing database(s):$missing_db; recreate the local postgres-data volume or run a migration-safe init repair"
      fi
      catalog_db_user="${CATALOG_DATASOURCE_USERNAME:-catalog_app}"
      cart_db_user="${CART_DATASOURCE_USERNAME:-cart_app}"
      order_db_user="${ORDER_DATASOURCE_USERNAME:-order_app}"
      payment_db_user="${PAYMENT_DATASOURCE_USERNAME:-payment_app}"
      missing_role=""
      for role in "$catalog_db_user" "$cart_db_user" "$order_db_user" "$payment_db_user"; do
        if ! docker compose exec -T postgres psql \
            -U "${POSTGRES_USER:-commerce}" -d commerce -tAc "SELECT 1 FROM pg_roles WHERE rolname = '$role'" \
            | grep -q 1; then
          missing_role="$missing_role $role"
        fi
      done
      if [ -n "$missing_role" ]; then
        fail_check HARNESS-POSTGRES-INIT "missing service database role(s):$missing_role; recreate the local postgres-data volume or run a migration-safe init repair"
      fi
      wrong_owner=""
      for entry in "catalog_db:$catalog_db_user" "cart_db:$cart_db_user" "order_db:$order_db_user" "payment_db:$payment_db_user"; do
        db="${entry%%:*}"
        owner="${entry#*:}"
        if ! docker compose exec -T postgres psql \
            -U "${POSTGRES_USER:-commerce}" -d commerce -tAc "SELECT 1 FROM pg_database WHERE datname = '$db' AND pg_get_userbyid(datdba) = '$owner'" \
            | grep -q 1; then
          wrong_owner="$wrong_owner $db->$owner"
        fi
      done
      if [ -n "$wrong_owner" ]; then
        fail_check HARNESS-POSTGRES-INIT "database owner mismatch:$wrong_owner; services must not connect as the bootstrap role"
      fi
      unmigrated_db=""
      for db in catalog_db cart_db order_db payment_db; do
        if ! docker compose exec -T postgres psql \
            -U "${POSTGRES_USER:-commerce}" -d "$db" -tAc "SELECT 1 FROM flyway_schema_history WHERE success LIMIT 1" 2>/dev/null \
            | grep -q 1; then
          unmigrated_db="$unmigrated_db $db"
        fi
      done
      if [ -n "$unmigrated_db" ]; then
        fail_check HARNESS-POSTGRES-INIT "database(s) exist but have no applied Flyway migration:$unmigrated_db"
      fi
      pass HARNESS-POSTGRES-INIT "service databases exist, are service-role owned, and are Flyway-migrated"
    fi
  else
    pending HARNESS-SERVICE-HEALTH "compose stack is not running; run scripts/up.sh when ready"
  fi
else
  pending HARNESS-SERVICE-HEALTH "docker not available on PATH"
fi

pending SEC-NO-BROWSER-TOKENS "run sh scripts/e2e-auth.sh for the live APISIX/frontend token-boundary proof"
pending SEC-NON-COMMERCE-AUD "run sh tests/security/verify-cart-security-live.sh SEC-NON-COMMERCE-AUD for the local auth-service audience fixture"
pending SEC-CATALOG-ANONYMOUS-READ-ONLY "run sh tests/security/verify-catalog-security-live.sh SEC-CATALOG-ANONYMOUS-READ-ONLY; anonymous GET list/detail must pass, anonymous POST/PUT must deny, and a merchant write must succeed via the catalog:write capability (conferred by the /merchants group, read from realm_access.roles)"
pending SEC-CART-OWNER-ISOLATION "run sh tests/security/verify-cart-security-live.sh SEC-CART-OWNER-ISOLATION for the cross-user cart request (non-owner gets 404 via the intrinsic owner_sub check)"
pending SEC-NO-RESOURCE-HIJACK "run sh tests/security/verify-cart-security-live.sh SEC-NO-RESOURCE-HIJACK for server-generated cart id proof"
pending SEC-SPOOFED-IDENTITY-HEADERS "run sh tests/security/verify-cart-security-live.sh SEC-SPOOFED-IDENTITY-HEADERS for the APISIX stripped-header proof"
pending SEC-BROWSER-AUTHORIZATION-OVERWRITTEN "run sh tests/security/verify-cart-security-live.sh SEC-BROWSER-AUTHORIZATION-OVERWRITTEN for the gateway bearer overwrite proof"
pending SEC-PAYMENT-NO-BROWSER-ROUTE "run sh tests/security/verify-order-payment-security-live.sh SEC-PAYMENT-NO-BROWSER-ROUTE for the browser gateway proof"
pending SEC-PAYMENT-WRONG-CLIENT "run sh tests/security/verify-order-payment-security-live.sh SEC-PAYMENT-WRONG-CLIENT for the payment S2S caller proof"
pending SEC-PAYMENT-REJECTS-USER-TOKEN "run sh tests/security/verify-order-payment-security-live.sh SEC-PAYMENT-REJECTS-USER-TOKEN for the payment audience proof"
pending SEC-CHECKOUT-IDEMPOTENT-REPLAY "run sh tests/security/verify-order-payment-security-live.sh SEC-CHECKOUT-IDEMPOTENT-REPLAY for checkout replay"
pending SEC-CHECKOUT-IDEMPOTENCY-COLLISION "run sh tests/security/verify-order-payment-security-live.sh SEC-CHECKOUT-IDEMPOTENCY-COLLISION for checkout collision"

success "local harness verifier completed with explicit pending checks"
