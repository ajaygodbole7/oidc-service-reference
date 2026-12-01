#!/usr/bin/env sh
# HARNESS-ACCESS-MATRIX-COVERAGE: every controller mapping and every APISIX route must have at
# least one row in tests/security/access-matrix.tsv, so a new endpoint cannot ship without a
# decided, live-checked answer for who may call it.
set -eu

root="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
cd "$root"
matrix="${ACCESS_MATRIX:-tests/security/access-matrix.tsv}"
routes=api-gateway/apisix.yaml.template
missing=0

rows=$(grep -v '^#' "$matrix" | grep -v '^$')
printf '%s\n' "$rows" | awk -F'|' 'NF != 6 { print "  bad row (need 6 fields): " $0; bad = 1 } END { exit bad }' \
  || { echo "FAIL HARNESS-ACCESS-MATRIX-COVERAGE - malformed rows in $matrix" >&2; exit 1; }

# METHOD + full path template for every Spring controller mapping (class prefix included).
surfaces=$(find . -path '*/src/main/java/*' -name '*Controller.java' -not -path './node_modules/*' | sort | while read -r f; do
  awk '
    /@RequestMapping\(/ && !in_class { if (match($0, /"[^"]*"/)) prefix = substr($0, RSTART + 1, RLENGTH - 2) }
    /^[[:space:]]*(public |final |abstract )*class / { in_class = 1 }
    /@(Get|Post|Put|Delete|Patch)Mapping/ { m = $0; sub(/.*@/, "", m); sub(/Mapping.*/, "", m); method = toupper(m); pending = 3 }
    pending > 0 { if (match($0, /"[^"]*"/)) { print method " " prefix substr($0, RSTART + 1, RLENGTH - 2); pending = 0 } else pending-- }
  ' "$f"
done)

for surface in $(printf '%s\n' "$surfaces" | tr ' ' '#'); do
  s=$(printf '%s' "$surface" | tr '#' ' ')
  printf '%s\n' "$rows" | awk -F'|' -v s="$s" '$1 == s { found = 1 } END { exit !found }' \
    || { echo "  no matrix row for controller mapping: $s" >&2; missing=1; }
done

# Every APISIX route: some gw row must hit its uri glob with one of its methods.
route_specs=$(awk '
  /^  - id:/ { if (id != "") print id "|" uri "|" methods; id = $3; uri = ""; methods = "ANY" }
  /^    uri:/ { uri = $2 }
  /^    methods:/ { m = $0; sub(/.*\[/, "", m); sub(/\].*/, "", m); gsub(/ /, "", m); methods = m }
  /^upstreams:|^#END/ { if (id != "") print id "|" uri "|" methods; id = "" }
  END { if (id != "") print id "|" uri "|" methods }
' "$routes" | grep -v '^|')

for spec in $route_specs; do
  id=${spec%%|*}; rest=${spec#*|}; uri=${rest%%|*}; methods=${rest#*|}
  [ -n "$uri" ] || continue
  printf '%s\n' "$rows" | awk -F'|' -v uri="$uri" -v methods=",$methods," '
    BEGIN { re = uri; gsub(/\*/, ".*", re); re = "^" re "$" }
    $2 == "gw" {
      split($1, sm, " "); path = $3; sub(/\?.*/, "", path)
      if (path ~ re && (methods == ",ANY," || index(methods, "," sm[1] ",") > 0)) found = 1
    }
    END { exit !found }
  ' || { echo "  no gateway matrix row for APISIX route $id ($methods $uri)" >&2; missing=1; }
done

[ "$missing" = 0 ] || { echo "FAIL HARNESS-ACCESS-MATRIX-COVERAGE - add rows to $matrix" >&2; exit 1; }
count=$(printf '%s\n' "$surfaces" | grep -c .)
echo "PASS HARNESS-ACCESS-MATRIX-COVERAGE - $count controller mappings and every APISIX route have matrix rows"
