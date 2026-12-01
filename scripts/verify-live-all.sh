#!/usr/bin/env sh
#
# Full local LIVE acceptance — the live counterpart to scripts/verify-all.sh (static).
#
# Brings the full Compose stack up ONCE, then runs every live SEC gate against it with
# each harness's SKIP_UP flag, so the stack is built/booted a single time instead of once
# per harness. Each gate recreates auth-service + restarts APISIX as it needs.
#
# It also boots ONE persistent Vite dev server up front: the security harnesses invoke
# `playwright test --grep` once PER SEC case, and with reuseExistingServer (E2E_FULL_STACK=1)
# each invocation would otherwise cold-boot its own Vite. On a loaded host one of those cold
# boots intermittently exceeds Playwright's 30s page-setup timeout, failing a random single
# case each run ("Test timeout ... while setting up page"). Serving :5173 once here lets every
# per-case run reuse it — matching scripts/e2e-auth.sh's single-server pattern.
#
# Heavy: scripts/up.sh rebuilds images and runs the whole stack (now including Postgres).
# The host commonly runs near-full — free disk to ~7 GiB before invoking. Run static gates
# (scripts/verify-all.sh) and this live battery together for a complete acceptance.
#
# Reuse an already-running stack with LIVE_ALL_SKIP_UP=1.
set -eu

script_dir="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
. "$script_dir/lib/common.sh"
root="$(repo_root "$script_dir")"
cd "$root"

require_cmd docker "Start Docker Desktop or Colima."
require_cmd node "Install Node 26.3.0."

warn_low_disk 7

info "full local live acceptance — one stack, all live SEC gates"
info "evidence is bounded: stable check IDs and pass/fail only; no tokens, cookies, or secrets are printed"

if [ "${LIVE_ALL_SKIP_UP:-0}" = "1" ]; then
  info "using already-running stack (LIVE_ALL_SKIP_UP=1)"
else
  sh scripts/up.sh
fi

# Boot ONE persistent Vite dev server for the whole battery so every per-case
# `playwright test --grep` reuses :5173 instead of cold-booting its own (see header). Tear it
# down on exit — success, failure, or interrupt — via a trap.
vite_started=0
cleanup_vite() {
  [ "$vite_started" = "1" ] || return 0
  info "stopping the battery's persistent Vite dev server"
  pkill -f "vite --host 127.0.0.1" 2>/dev/null || true
}
trap cleanup_vite EXIT INT TERM

if curl -sf -o /dev/null http://127.0.0.1:5173/ 2>/dev/null; then
  info "reusing an already-running Vite dev server (:5173)"
else
  info "starting one persistent Vite dev server for the battery (:5173)"
  ( cd frontend && exec corepack pnpm run dev ) >/tmp/verify-live-all-vite.log 2>&1 &
  vite_started=1
  i=0
  while [ "$i" -lt 60 ]; do
    curl -sf -o /dev/null http://127.0.0.1:5173/ 2>/dev/null && break
    i=$((i + 1)); sleep 1
  done
  curl -sf -o /dev/null http://127.0.0.1:5173/ 2>/dev/null \
    || { echo "Vite dev server did not come up on :5173 within 60s (see /tmp/verify-live-all-vite.log)" >&2; exit 1; }
  info "Vite dev server is serving on :5173"
fi

# Each harness with SKIP_UP=1 reuses this stack (and the Vite server above) and handles its own
# auth-service recreate + APISIX restart. Run sequentially so they never contend on the stack.
E2E_AUTH_SKIP_UP=1 sh scripts/e2e-auth.sh
sh tests/security/verify-gateway-security-live.sh
sh tests/security/verify-backchannel-logout-live.sh
CART_SECURITY_SKIP_UP=1 sh tests/security/verify-cart-security-live.sh
CATALOG_SECURITY_SKIP_UP=1 sh tests/security/verify-catalog-security-live.sh
ORDER_PAYMENT_SECURITY_SKIP_UP=1 sh tests/security/verify-order-payment-security-live.sh
sh tests/security/verify-access-matrix-live.sh

success "full local live acceptance completed — browser token boundary, gateway audit IP, back-channel logout, cart, catalog, order/payment, and access-matrix live SEC gates green"
