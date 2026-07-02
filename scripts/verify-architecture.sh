#!/usr/bin/env sh
#
# Architecture boundary gate — source-import layering invariants for the backend services.
#
# Intentionally source-based (grep over imports), not bytecode-based (ArchUnit/ASM): this
# repo builds on a JDK whose class-file version outpaces ASM releases, and the strict Maven
# enforcer (dependencyConvergence) fights ArchUnit's transitive deps. A source-import gate
# is Java-version-proof, dependency-free, and catches the import-level layering violations
# that matter here.
#
# Invariants (the four-gate ladder's structural contract):
#  - domain is pure: no framework or other-layer imports (depends inward only)
#  - web (controllers) never import persistence: they go through the application service
#  - the gate authorizers live exactly at the service boundary: ScopeAuthorizer and
#    ResourceAuthorizer are used only in service (invocation) and config (wiring), never in
#    web or domain; and the user-facing services actually invoke both gates
#
# payment-service is server-to-server (ServiceJwtValidator, no SpiceDB user gate), so it is
# excluded from the positive gate-presence check.
set -eu

script_dir="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
. "$script_dir/lib/common.sh"
root="$(repo_root "$script_dir")"
cd "$root"

pass() { printf 'PASS %s - %s\n' "$1" "$2"; }
fail_check() { printf 'FAIL %s - %s\n' "$1" "$2" >&2; exit 1; }

# Fail if any source under $dir has an import matching $pattern.
assert_no_import() {
  dir="$1"; pattern="$2"; id="$3"; purpose="$4"
  [ -d "$dir" ] || return 0
  if grep -REn "$pattern" "$dir" >/tmp/oidc-service-reference-arch.out 2>/dev/null; then
    cat /tmp/oidc-service-reference-arch.out >&2
    fail_check "$id" "$purpose"
  fi
}

# Fail unless some source under $dir has an import matching $pattern.
assert_import_present() {
  dir="$1"; pattern="$2"; id="$3"; purpose="$4"
  [ -d "$dir" ] || fail_check "$id" "missing $dir; $purpose"
  grep -REq "$pattern" "$dir" 2>/dev/null || fail_check "$id" "$purpose"
}

# Frontend SPA app source = .ts/.tsx under frontend/src, excluding test files (which
# legitimately name tokens in assertions/regexes). find is used instead of grep
# --include/--exclude because BSD grep silently scans nothing with those flags here.
fe_app_files() {
  find frontend/src -type f \( -name '*.ts' -o -name '*.tsx' \) \
    ! -name '*.test.ts' ! -name '*.test.tsx' ! -name 'test-setup.ts' 2>/dev/null
}

# Fail if any SPA app file (in $fe_files, computed once by the caller) matches $pattern.
fe_assert_absent() {
  pattern="$1"; id="$2"; purpose="$3"
  if printf '%s\n' "$fe_files" | tr '\n' '\0' | xargs -0 grep -En "$pattern" \
      >/tmp/oidc-service-reference-arch.out 2>/dev/null; then
    cat /tmp/oidc-service-reference-arch.out >&2
    fail_check "$id" "$purpose"
  fi
}

info "architecture boundary gate (source-import layering invariants)"
info "evidence is bounded: stable check IDs and pass/fail only; no source bodies are printed unless a rule fails"

for svc in cart catalog order payment; do
  base="$svc-service/src/main/java/com/example/commerce/$svc"

  assert_no_import "$base/domain" \
    "^import (static )?(org\.springframework|jakarta\.|com\.example\.commerce\.$svc\.(persistence|web|service|config|integration|testfixture))" \
    "ARCH-DOMAIN-PURE-$svc" "domain must depend inward only (no framework or other-layer imports): $svc"

  assert_no_import "$base/web" \
    "^import (static )?com\.example\.commerce\.$svc\.persistence" \
    "ARCH-WEB-NO-PERSISTENCE-$svc" "web must not import persistence; route through the application service: $svc"

  assert_no_import "$base/web" \
    "^import (static )?com\.example\.commerce\.security\.(ScopeAuthorizer|ResourceAuthorizer)" \
    "ARCH-GATES-AT-SERVICE-$svc" "gate authorizers must not be invoked from web: $svc"

  assert_no_import "$base/domain" \
    "^import (static )?com\.example\.commerce\.security\.(ScopeAuthorizer|ResourceAuthorizer)" \
    "ARCH-GATES-AT-SERVICE-$svc" "gate authorizers must not be invoked from domain: $svc"

  pass "ARCH-LAYERING-$svc" "$svc: domain pure, web free of persistence, gates only at the service boundary"
done

# Every browser-facing service invokes the coarse scope gate (gate 3).
for svc in cart catalog order; do
  base="$svc-service/src/main/java/com/example/commerce/$svc"
  assert_import_present "$base/service" \
    "^import com\.example\.commerce\.security\.ScopeAuthorizer" \
    "ARCH-GATE-SCOPE-PRESENT-$svc" "service layer must invoke the scope gate: $svc"
  pass "ARCH-GATE-SCOPE-PRESENT-$svc" "$svc service invokes the scope gate"
done

# The SpiceDB resource gate (gate 4, ReBAC) is used ONLY where access is genuinely relational:
# catalog store management. Cart and order authorize intrinsic ownership as data in the service
# (owner-identity check), so they must NOT import ResourceAuthorizer.
assert_import_present "catalog-service/src/main/java/com/example/commerce/catalog/service" \
  "^import com\.example\.commerce\.security\.ResourceAuthorizer" \
  "ARCH-GATE-RESOURCE-PRESENT-catalog" "catalog service layer must invoke the SpiceDB resource gate"
pass "ARCH-GATE-RESOURCE-PRESENT-catalog" "catalog service invokes the SpiceDB resource gate"

for svc in cart order; do
  base="$svc-service/src/main/java/com/example/commerce/$svc"
  assert_no_import "$base" \
    "^import (static )?com\.example\.commerce\.security\.ResourceAuthorizer" \
    "ARCH-NO-REBAC-FOR-INTRINSIC-$svc" "$svc must NOT use SpiceDB (ownership is intrinsic, checked as data)"
  pass "ARCH-NO-REBAC-FOR-INTRINSIC-$svc" "$svc authorizes intrinsic ownership as data, not via SpiceDB"
done

# commerce-web-starter is a generic shared web module: it may depend on commerce-security-common for
# the exception types its advice maps, but it must never depend on a concrete service. A service
# import here would make the shared starter no longer reusable across services.
# Scan the whole starter source root (not just the web package) so a service import in any package
# is caught, and fail closed if the source tree is missing — assert_no_import returns 0 for an absent
# dir, which would otherwise let this gate report a green pass while checking nothing.
starter_base="commerce-web-starter/src/main/java"
[ -d "$starter_base" ] \
  || fail_check "ARCH-STARTER-GENERIC" "commerce-web-starter source tree missing at $starter_base; cannot verify it stays service-agnostic"
assert_no_import "$starter_base" \
  "^import (static )?com\.example\.commerce\.(cart|catalog|order|payment)\." \
  "ARCH-STARTER-GENERIC" "commerce-web-starter must not import any service package; it stays a generic shared web module"
pass "ARCH-STARTER-GENERIC" "commerce-web-starter imports no service package (generic shared web module)"

# Frontend SPA: the browser token boundary, enforced structurally on app source.
# Complements frontend/src/architecture.test.ts (vitest, run by verify-frontend.sh): this is
# fast, static, dependency-free, and runs inside verify-all without pnpm or a live stack.
if [ -d frontend/src ]; then
  # Enumerate the SPA app files once, then run each rule over the cached list. Fail loudly if
  # zero files are scanned: a gate that greps nothing is a false-green.
  fe_files="$(fe_app_files)"
  [ -n "$fe_files" ] || fail_check "ARCH-FE-TOKEN-BOUNDARY" "no SPA source files found to scan; the SPA token boundary is unverifiable"
  fe_assert_absent "access_token|refresh_token|id_token" \
    "ARCH-FE-NO-TOKEN-NAMES" "SPA source must never name access/refresh/id tokens; tokens stay server-side"
  fe_assert_absent "[Aa]uthorization" \
    "ARCH-FE-NO-AUTHZ-HEADER" "SPA source must not set an Authorization header; the gateway injects the bearer"
  fe_assert_absent "openid-connect/token|client_secret|grant_type=" \
    "ARCH-FE-NO-DIRECT-IDP" "SPA source must not call the IdP/token endpoint directly; it uses /auth and /api only"
  fe_assert_absent "(localStorage|sessionStorage)\.(setItem|clear|removeItem)|document\.cookie[[:space:]]*=" \
    "ARCH-FE-NO-AUTH-STORAGE" "SPA source must not write auth state to web storage or document.cookie"
  pass "ARCH-FE-TOKEN-BOUNDARY" "SPA app source: no token names, no Authorization header, no direct IdP calls, no auth-state storage writes"
fi

success "architecture boundary gate passed"
