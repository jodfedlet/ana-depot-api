#!/usr/bin/env bash
# Re-imports the Haiti administrative divisions from Open Admin Data at a pinned commit, reproducibly.
#   dev/geo/update-haiti-divisions.sh <commit-sha>
# Writes src/main/resources/geo/haiti/hierarchy.json (verbatim) and source.properties (revision, date, SHA-256, counts).
# Then run `mvn test -Dtest=HaitiDivisionsDatasetTest` and review the diff: IDs already used by orders must not disappear.
set -euo pipefail
rev="${1:?usage: $0 <commit-sha of open-admin-data/haiti-administrative-divisions>}"
here="$(cd "$(dirname "$0")/../.." && pwd)"
dir="$here/src/main/resources/geo/haiti"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
curl -fsSL "https://raw.githubusercontent.com/open-admin-data/haiti-administrative-divisions/$rev/data/hierarchy.json" -o "$tmp/hierarchy.json"
counts="$(python3 -I -c '
import json,sys
d=json.load(open(sys.argv[1]))["data"]
c=[x for dep in d for x in dep["commune"]]
s=[x for k in c for x in (k.get("section") or [])]
print(len(d),len(c),len(s))' "$tmp/hierarchy.json")"
read -r deps communes sections <<<"$counts"
sha="$(shasum -a 256 "$tmp/hierarchy.json" | cut -d' ' -f1)"
cp "$tmp/hierarchy.json" "$dir/hierarchy.json"
sed -i.bak -e "s/^revision=.*/revision=$rev/" -e "s/^retrieved=.*/retrieved=$(date +%F)/" -e "s/^sha256=.*/sha256=$sha/" \
  -e "s/^departments=.*/departments=$deps/" -e "s/^communes=.*/communes=$communes/" -e "s/^sections=.*/sections=$sections/" "$dir/source.properties"
rm -f "$dir/source.properties.bak"
echo "hierarchy.json @ $rev: $deps departments, $communes communes, $sections sections, sha256 $sha"
