#!/usr/bin/env sh
set -eu

script_dir="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
. "$script_dir/lib/common.sh"
root="$(repo_root "$script_dir")"
cd "$root"

pass() { printf 'PASS %s - %s\n' "$1" "$2"; }
fail_check() { printf 'FAIL %s - %s\n' "$1" "$2" >&2; exit 1; }

info "SpiceDB static substrate verifier"
info "evidence is bounded: file names and stable check IDs; no tokens or secrets are printed"

[ -f authorization-service/schema.zed ] \
  || fail_check HARNESS-SPICEDB-SCHEMA "authorization-service/schema.zed missing"
[ -f authorization-service/seed.relationships ] \
  || fail_check HARNESS-SPICEDB-SEED "authorization-service/seed.relationships missing"
[ -f authorization-service/AGENTS.md ] \
  || fail_check HARNESS-SPICEDB-AGENTS "authorization-service/AGENTS.md missing"
[ -f authorization-service/CLAUDE.md ] \
  || fail_check HARNESS-SPICEDB-AGENTS "authorization-service/CLAUDE.md missing"

grep -q 'ghcr.io/authzed/spicedb:v1.53.0' compose.yaml \
  || fail_check HARNESS-PIN-SPICEDB "SpiceDB image must be pinned to ghcr.io/authzed/spicedb:v1.53.0"
grep -q -- '--datastore-engine=postgres' compose.yaml \
  || fail_check HARNESS-SPICEDB-DATASTORE "local SpiceDB must use the persistent Postgres datastore"
grep -q 'spicedb-migrate' compose.yaml \
  || fail_check HARNESS-SPICEDB-DATASTORE "spicedb-migrate one-shot must migrate the Postgres datastore before serve"
grep -q 'definition user' authorization-service/schema.zed \
  || fail_check HARNESS-SPICEDB-SCHEMA "schema must define user"
grep -q 'definition store' authorization-service/schema.zed \
  || fail_check HARNESS-SPICEDB-SCHEMA "schema must define store"
grep -q 'definition cart' authorization-service/schema.zed \
  || fail_check HARNESS-SPICEDB-SCHEMA "schema must define cart"
# Orders are intentionally NOT in the SpiceDB schema: order ownership is intrinsic (checked as
# data in OrderApplicationService), so there is no `definition order`.
if grep -q 'definition order' authorization-service/schema.zed; then
  fail_check HARNESS-SPICEDB-SCHEMA "schema must NOT define order (order ownership is intrinsic, not ReBAC)"
fi
grep -q 'permission manage = manager' authorization-service/schema.zed \
  || fail_check HARNESS-SPICEDB-MANAGE-PERMISSION "store#manage must derive from store#manager"
grep -q '^store:main#manager@user:merchant$' authorization-service/seed.relationships \
  || fail_check HARNESS-SPICEDB-SEED "merchant manager relationship missing"
grep -q '^cart:alice-cart#owner@user:alice$' authorization-service/seed.relationships \
  || fail_check HARNESS-SPICEDB-SEED "Alice cart owner relationship missing"
grep -q '^cart:bob-cart#owner@user:bob$' authorization-service/seed.relationships \
  || fail_check HARNESS-SPICEDB-SEED "Bob cart owner relationship missing"

pass HARNESS-SPICEDB-STATIC "SpiceDB image pin, schema, seed, and module agent files are present"
