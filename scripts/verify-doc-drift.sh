#!/usr/bin/env sh
#
# HARNESS-DOC-DRIFT — docs may only name things that exist.
#
# Every repo path a markdown file puts in backticks must exist, and every SEC-* id it names must be
# a case in tests/security/*.tsv. Docs drift silently when code moves; this turns a stale path or a
# deleted check id into a build failure instead of a wrong lesson.
#
# A backticked token counts as a path when it has a known file extension or starts with a top-level
# repo directory. URL paths (/api/...), globs, placeholders ({id}, <x>, $VAR) and media types are not
# paths. A path resolves against the repo root or the markdown file's own directory; a bare file
# name (no slash) passes when some tracked file has that name.
set -eu

script_dir="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
. "$script_dir/lib/common.sh"
root="$(repo_root "$script_dir")"
cd "$root"

tmp="${TMPDIR:-/tmp}/oidc-service-reference-doc-drift.$$"
trap 'rm -f "$tmp".*' EXIT

git ls-files > "$tmp.files"
# SEC ids: the first column of every case catalog, plus the access-matrix runner's own id.
{ cat tests/security/*-cases.tsv | cut -d'|' -f1; echo SEC-ACCESS-MATRIX; } > "$tmp.ids"

git ls-files '*.md' | xargs awk -v files="$tmp.files" -v ids="$tmp.ids" '
  BEGIN {
    while ((getline f < files) > 0) {
      exists[f] = 1; top[substr(f, 1, index(f, "/") - 1)] = 1
      b = f; sub(/.*\//, "", b); base[b] = 1
      while (match(f, /\/[^\/]*$/)) { f = substr(f, 1, RSTART - 1); exists[f] = 1 }
    }
    while ((getline i < ids) > 0) known[i] = 1
    ext = "\\.(sh|md|ts|tsx|java|ya?ml|json|lua|sql|tsv|mjs|xml|template|example)$"
  }
  FNR == 1 { dir = FILENAME; sub(/\/?[^\/]*$/, "", dir) }
  {
    line = $0
    while (match(line, /`[^` ]+`/)) {
      tok = substr(line, RSTART + 1, RLENGTH - 2); line = substr(line, RSTART + RLENGTH)
      if (tok ~ /^(\/|http)|[*{}<>$=:@]|\.\.\.|…|^application\//) continue
      sub(/\/$/, "", tok); sub(/^\.\//, "", tok)
      first = substr(tok, 1, index(tok, "/") - 1)
      if (tok !~ ext && !(index(tok, "/") && (first in top))) continue
      rel = (dir == "" ? tok : dir "/" tok)
      while (match(rel, /[^\/]+\/\.\.\//)) rel = substr(rel, 1, RSTART - 1) substr(rel, RSTART + RLENGTH)
      if (index(tok, "/") == 0 && (tok in base)) continue
      if (!(tok in exists) && !(rel in exists) && !seen[FILENAME SUBSEP tok]++)
        printf "%s: missing path `%s`\n", FILENAME, tok
    }
    line = $0
    while (match(line, /SEC-[A-Z0-9][A-Z0-9-]*[A-Z0-9]/)) {
      id = substr(line, RSTART, RLENGTH); before = substr(line, RSTART - 8, 8); line = substr(line, RSTART + RLENGTH)
      if (before ~ /HARNESS-$/) continue
      if (!(id in known) && !seen[FILENAME SUBSEP id]++) printf "%s: unknown check id %s\n", FILENAME, id
    }
  }' > "$tmp.out"

if [ -s "$tmp.out" ]; then
  cat "$tmp.out" >&2
  printf 'FAIL HARNESS-DOC-DRIFT - docs name paths or SEC ids that do not exist; fix the doc or the reference\n' >&2
  exit 1
fi
printf 'PASS HARNESS-DOC-DRIFT - every backticked path and SEC id in the docs exists\n'
