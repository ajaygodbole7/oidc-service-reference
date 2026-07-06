#!/usr/bin/env sh
set -eu

script_dir="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
root="$(CDPATH= cd -- "$script_dir/../.." && pwd)"
. "$root/scripts/lib/common.sh"
cd "$root"

require_cmd docker "Start Docker Desktop or Colima."
require_cmd node "Install Node 26.3.0."

warn_low_disk 3

GATEWAY_CLIENT_SECRET="${GATEWAY_CLIENT_SECRET:-LOCAL_DEV_GATEWAY_CLIENT_SECRET__CHANGE_BEFORE_DEPLOY}"
PAYMENT_PROBE_SECRET="${PAYMENT_PROBE_SECRET:-LOCAL_DEV_PAYMENT_PROBE_SECRET__CHANGE_BEFORE_DEPLOY}"
TOKEN_URL="http://keycloak:8080/realms/oidc-service-reference/protocol/openid-connect/token"
PAYMENT_URL="http://payment-service:8085/internal/payments/authorize"
ORDER_PAYMENT_HARNESS_RUN_ID="${ORDER_PAYMENT_HARNESS_RUN_ID:-order-payment-$(date +%Y%m%d%H%M%S)}"

requested="${*:-all}"
known_cases="SEC-PAYMENT-NO-BROWSER-ROUTE SEC-PAYMENT-WRONG-CLIENT SEC-PAYMENT-REJECTS-USER-TOKEN SEC-CHECKOUT-IDEMPOTENT-REPLAY SEC-CHECKOUT-IDEMPOTENCY-COLLISION"

pass() { printf 'PASS %s - %s\n' "$1" "$2"; }
fail_check() { printf 'FAIL %s - %s\n' "$1" "$2" >&2; exit 1; }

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
      *) fail_check HARNESS-ORDER-PAYMENT-SECURITY-LIVE "unknown SEC case: $requested_case" ;;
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
      fail_check HARNESS-ORDER-PAYMENT-SECURITY-LIVE "$service unavailable or not healthy"
    fi
    sleep 2
  done
}

# Resolve the server-minted order id for a user checkout Idempotency-Key from order-service's
# claim table. Payment authorizations are keyed by that order id (order-service sends the
# unforgeable orderId as the payment Idempotency-Key, not the caller's key), so this is the join
# from a caller key the harness controls to the payment row it must count.
order_id_for_key() {
  key="$1"
  sql_key="$(printf '%s' "$key" | sed "s/'/''/g")"
  docker compose exec -T postgres psql -U "${POSTGRES_USER:-commerce}" -d order_db -t -A \
    -c "SELECT order_id FROM order_idempotency WHERE idempotency_key = '$sql_key'" 2>/dev/null \
    | tr -d '[:space:]'
}

payment_authorization_count() {
  key="$1"
  order_id="$(order_id_for_key "$key")"
  if [ -z "$order_id" ]; then
    printf '0'
    return
  fi
  sql_order_id="$(printf '%s' "$order_id" | sed "s/'/''/g")"
  docker compose exec -T postgres psql -U "${POSTGRES_USER:-commerce}" -d payment_db -t -A \
    -c "SELECT count(*) FROM payment_authorizations WHERE order_id = '$sql_order_id'" 2>/dev/null \
    | tr -dc '0-9'
}

clear_harness_payment_rows() {
  sql_run_id="$(printf '%s' "$ORDER_PAYMENT_HARNESS_RUN_ID" | sed "s/'/''/g")"
  # Payment rows are keyed by order id, so target them via this run's orders. order_db and
  # payment_db are separate databases (and now separate roles), so resolve the run's order ids
  # first, then delete the matching payment rows — a single quoted IN-list, no dblink dependency.
  order_ids="$(docker compose exec -T postgres psql -U "${POSTGRES_USER:-commerce}" -d order_db -t -A \
    -c "SELECT string_agg(quote_literal(order_id), ',') FROM order_idempotency
        WHERE idempotency_key LIKE '${sql_run_id}-%'" 2>/dev/null | tr -d '[:space:]')"
  [ -n "$order_ids" ] || return 0
  docker compose exec -T postgres psql -U "${POSTGRES_USER:-commerce}" -d payment_db \
    -c "DELETE FROM payment_authorizations WHERE order_id IN ($order_ids)" \
    >/dev/null 2>&1 || true
}

info "order/payment live security harness"
info "evidence is bounded: stable IDs, status codes, and pass/fail only; no tokens, cookies, or secrets are printed"

if [ "${ORDER_PAYMENT_SECURITY_SKIP_UP:-0}" = "1" ]; then
  info "using already-running stack (ORDER_PAYMENT_SECURITY_SKIP_UP=1)"
else
  sh scripts/up.sh
fi

wait_service_healthy order-service
wait_service_healthy payment-service
wait_service_healthy auth-service
# APISIX caches upstream IPs at start; restart so the order-service upstream resolves.
docker compose restart apisix >/dev/null
wait_responding "APISIX" "http://127.0.0.1:9080/auth/me" 120

# SEC-PAYMENT-NO-BROWSER-ROUTE: the internal payment authorization API is not exposed through
# the browser gateway, so a request to it matches no route and fails closed.
if should_run SEC-PAYMENT-NO-BROWSER-ROUTE; then
  code="$(curl -s -o /dev/null -w '%{http_code}' -X POST \
    http://127.0.0.1:9080/internal/payments/authorize \
    -H 'Content-Type: application/json' -d '{}' || true)"
  case "$code" in
    404|403) pass SEC-PAYMENT-NO-BROWSER-ROUTE "gateway has no internal payment route ($code)" ;;
    *) fail_check SEC-PAYMENT-NO-BROWSER-ROUTE "expected 404/403 from gateway, got $code" ;;
  esac
fi

# SEC-PAYMENT-WRONG-CLIENT: a payment-audience, payments:authorize token from a non-order client is
# rejected by Payment Service at the expected-client gate. Run inside the internal network because
# the payment API has no host/gateway exposure.
if should_run SEC-PAYMENT-WRONG-CLIENT; then
  code="$(docker compose exec -T \
    -e TOKEN_URL="$TOKEN_URL" -e PAYMENT_URL="$PAYMENT_URL" -e PROBE_SECRET="$PAYMENT_PROBE_SECRET" \
    order-service sh -c '
      tok=$(curl -s -X POST "$TOKEN_URL" \
        -d grant_type=client_credentials \
        -d client_id=payment-probe \
        -d client_secret="$PROBE_SECRET" \
        --data-urlencode "scope=payment.audience payments:authorize" \
        | sed -n "s/.*\"access_token\":\"\([^\"]*\)\".*/\1/p")
      curl -s -o /dev/null -w "%{http_code}" -X POST "$PAYMENT_URL" \
        -H "Authorization: Bearer $tok" \
        -H "Content-Type: application/json" \
        -d "{\"orderId\":\"probe\",\"userSub\":\"alice\",\"amount\":1.00,\"currency\":\"USD\",\"paymentMethodId\":\"pm_probe\"}"
    ' 2>/dev/null || true)"
  code="$(printf '%s' "$code" | tr -dc '0-9')"
  [ "$code" = "401" ] || fail_check SEC-PAYMENT-WRONG-CLIENT "expected 401 for non-order client, got '$code'"
  pass SEC-PAYMENT-WRONG-CLIENT "payment rejects a non-order-service caller ($code)"
fi

# SEC-PAYMENT-REJECTS-USER-TOKEN: a commerce-api (user) token is rejected by Payment Service.
# Direct Access Grants are disabled on every realm client, so a user token cannot be minted
# out-of-band for a live curl; the ServiceJwtValidator contract test is the authority — it
# rejects any token whose aud is not payment-service (e.g. a commerce-api user token).
if should_run SEC-PAYMENT-REJECTS-USER-TOKEN; then
  sh scripts/verify-payment-service.sh >/dev/null
  pass SEC-PAYMENT-REJECTS-USER-TOKEN "ServiceJwtValidator rejects non-payment-audience tokens (contract test)"
fi

# SEC-CHECKOUT-IDEMPOTENT-REPLAY / SEC-CHECKOUT-IDEMPOTENCY-COLLISION: real browser session
# through the gateway proves the order-side idempotency ladder around the S2S payment call.
if should_run SEC-CHECKOUT-IDEMPOTENT-REPLAY || should_run SEC-CHECKOUT-IDEMPOTENCY-COLLISION; then
  clear_harness_payment_rows
  (
    cd "$root/frontend"
    export E2E_FULL_STACK=1
    export ORDER_PAYMENT_HARNESS_RUN_ID
    run_pnpm exec playwright test tests/e2e/order-live.spec.ts --grep "SEC-CHECKOUT"
  )
  if should_run SEC-CHECKOUT-IDEMPOTENT-REPLAY; then
    count="$(payment_authorization_count "${ORDER_PAYMENT_HARNESS_RUN_ID}-idem-replay")"
    [ "$count" = "1" ] \
      || fail_check SEC-CHECKOUT-IDEMPOTENT-REPLAY "expected exactly 1 payment authorization for replay key, got $count"
    pass SEC-CHECKOUT-IDEMPOTENT-REPLAY "live checkout replay verifier passed with one payment authorization"
  fi
  if should_run SEC-CHECKOUT-IDEMPOTENCY-COLLISION; then
    count="$(payment_authorization_count "${ORDER_PAYMENT_HARNESS_RUN_ID}-idem-collision")"
    [ "$count" = "1" ] \
      || fail_check SEC-CHECKOUT-IDEMPOTENCY-COLLISION "expected exactly 1 payment authorization for collision key, got $count"
    pass SEC-CHECKOUT-IDEMPOTENCY-COLLISION "live checkout collision verifier passed with one payment authorization"
  fi
fi

success "order/payment live security harness completed"
