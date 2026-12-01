#!/usr/bin/env sh
# Live access matrix against an already-running stack (scripts/up.sh or verify-live-all.sh) with
# the Vite SPA origin up. Evidence is bounded: surface, caller, expected and actual status only.
#
# SEC-ACCESS-MATRIX
#   purpose:     every reachable surface (APISIX route, controller mapping, internal S2S endpoint)
#                against every caller (anonymous, forged session, owner, non-owner, merchant,
#                missing/bad CSRF, browser bearer, gateway bypass with no/garbage/unsigned token,
#                spoofed identity headers, right and wrong service clients) matches the policy.
#   command:     sh tests/security/verify-access-matrix-live.sh
#   expected:    every live cell in tests/security/access-matrix.tsv returns its expected status
#                with no token material in the body; every unit:/e2e: pointer exists.
#   remediation: fix the gate that let the cell through (red first), or correct the row only if
#                the documented policy says something different.
set -eu
script_dir="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
root="$(CDPATH= cd -- "$script_dir/../.." && pwd)"
. "$root/scripts/lib/common.sh"
cd "$root"

sh scripts/verify-access-matrix-coverage.sh
(
  cd frontend
  E2E_FULL_STACK=1 run_pnpm exec playwright test tests/e2e/access-matrix-live.spec.ts --workers=1 --reporter=line
)
printf 'PASS %s - %s\n' SEC-ACCESS-MATRIX "every access-matrix cell matched the documented policy"
