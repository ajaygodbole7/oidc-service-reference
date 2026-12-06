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
# Invariants (the three-gate ladder's structural contract):
#  - domain is pure: no framework or other-layer imports (depends inward only)
#  - web (controllers) never import persistence: they go through the application service
#  - the gate authorizer lives exactly at the service boundary: ScopeAuthorizer is used only
#    in service (invocation) and config (wiring), never in web or domain; and the user-facing
#    services actually invoke the scope gate
#
# payment-service is server-to-server (ServiceJwtValidator, no user scope gate), so it is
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
    "^import (static )?com\.example\.commerce\.security\.ScopeAuthorizer" \
    "ARCH-GATES-AT-SERVICE-$svc" "gate authorizer must not be invoked from web: $svc"

  assert_no_import "$base/domain" \
    "^import (static )?com\.example\.commerce\.security\.ScopeAuthorizer" \
    "ARCH-GATES-AT-SERVICE-$svc" "gate authorizer must not be invoked from domain: $svc"

  pass "ARCH-LAYERING-$svc" "$svc: domain pure, web free of persistence, gates only at the service boundary"
done

# Every browser-facing service invokes the coarse scope gate (gate 3). Authorization in this
# reference is a three-gate ladder (gateway session -> service JWT -> scope/role from the IdP).
# Roles are conferred by IdP group membership and carried in the token, and intrinsic ownership
# (cart, order) is checked as a data attribute in the application service.
for svc in cart catalog order; do
  base="$svc-service/src/main/java/com/example/commerce/$svc"
  assert_import_present "$base/service" \
    "^import com\.example\.commerce\.security\.ScopeAuthorizer" \
    "ARCH-GATE-SCOPE-PRESENT-$svc" "service layer must invoke the scope gate: $svc"
  pass "ARCH-GATE-SCOPE-PRESENT-$svc" "$svc service invokes the scope gate"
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

# Java source lines that are code, not comments: drops //, /* and * lines and trailing // text.
code_lines() { # <pattern> <pathspec...>
  pattern="$1"; shift
  git grep -n -E "$pattern" -- "$@" 2>/dev/null \
    | grep -v -E '^[^:]+:[0-9]+:[[:space:]]*(//|\*|/\*)' \
    | sed -E 's#[[:space:]]//.*$##' \
    | grep -E "$pattern" || true
}

# No owner-predicate shortcut. A targeted cart or order is authorized by the application service's
# owner check (non-owner 404), never by a query that filters on owner_sub. The only owner-keyed
# lookups allowed are identity-scoped retrieval with the subject from the validated token: the
# caller's own cart (findByOwnerSub) and own order history (findPageByOwnerSub).
owner_hits="$(code_lines 'owner_sub|[A-Za-z]OwnerSub|OwnerSub[A-Z]' '*/src/main/java/**' \
  | grep -v -E 'findByOwnerSub\(|findPageByOwnerSub\(|WHERE owner_sub = :ownerSub$|@Column\("owner_sub"\)' || true)"
[ -z "$owner_hits" ] || { printf '%s\n' "$owner_hits" >&2; fail_check "ARCH-NO-OWNER-SHORTCUT" \
  "owner_sub may decide access only in the application service's owner check; add a self-list to the allowlist only if the subject comes from the validated token"; }
pass "ARCH-NO-OWNER-SHORTCUT" "owner_sub appears only in the column mapping and the two identity-scoped self-lookups"

# Gate 2 lives in commerce-security-common. Domain services hand the raw bearer to its validator;
# they never parse or decode a JWT themselves.
jwt_hits="$(code_lines 'com\.nimbusds|io\.jsonwebtoken|SignedJWT|JWTParser|JWSObject|getUrlDecoder' \
  'cart-service/src/main/java' 'catalog-service/src/main/java' 'order-service/src/main/java' 'payment-service/src/main/java')"
[ -z "$jwt_hits" ] || { printf '%s\n' "$jwt_hits" >&2; fail_check "ARCH-NO-JWT-PARSING-IN-SERVICES" \
  "domain services must validate tokens through commerce-security-common, not parse JWTs themselves"; }
pass "ARCH-NO-JWT-PARSING-IN-SERVICES" "no JWT parsing in cart, catalog, order, or payment"

# Token validation is explicit code (azp, typ, aud shapes), not Spring Resource Server defaults.
# Only auth-service (the BFF's own internal endpoints) may use the starter.
rs_hits="$(git grep -l 'spring-boot-starter-oauth2-resource-server' -- '*pom.xml' | grep -v '^auth-service/' || true)"
[ -z "$rs_hits" ] || { printf '%s\n' "$rs_hits" >&2; fail_check "ARCH-NO-RS-STARTER" \
  "only auth-service may depend on spring-boot-starter-oauth2-resource-server; services use commerce-security-common"; }
pass "ARCH-NO-RS-STARTER" "Resource Server starter only in auth-service"

# Provider-agnostic: code branches on standard OIDC claims, never on the IdP brand. Provider names
# may appear in comments, config, and default URLs (the local IdP's hostname). The one code default
# is the local Keycloak claim path, which every service overrides through configuration.
brand_re='[Kk]eycloak|[Oo]kta|\b[Ee]ntra\b|[Aa]uth0|[Cc]ognito|[Pp]ing[Ff]ed|realm_access'
brand_hits="$(code_lines "$brand_re" '*/src/main/java/**' \
  | sed -E 's#https?://[^"]*##g' | grep -E "$brand_re" \
  | grep -v -F 'DEFAULT_ROLES_CLAIM_PATH = "realm_access.roles"' || true)"
[ -z "$brand_hits" ] || { printf '%s\n' "$brand_hits" >&2; fail_check "ARCH-PROVIDER-AGNOSTIC" \
  "Java code must not name an IdP brand or its claim layout; put provider specifics in configuration"; }
pass "ARCH-PROVIDER-AGNOSTIC" "no IdP brand or provider claim layout in Java code outside the configurable default"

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
