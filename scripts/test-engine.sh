#!/usr/bin/env bash
# يشغّل اختبارات المحرك على دفعات متوازية، مع كاشف التسابق.
cd "$(dirname "$0")/../engine" || exit 1
d=$(mktemp -d); trap 'rm -rf "$d"' EXIT
go vet ./... && go test -c -race -o "$d/t" . || exit 1
"$d/t" -test.list . | grep ^Test > "$d/list"
xargs -P 6 -I{} sh -c 'timeout 90 "$0/t" -test.v -test.run "^{}\$" > "$0/{}.log" 2>&1 || echo {} >> "$0/failed"' "$d" < "$d/list"
while read -r t; do grep -E "^---|_test.go:|DATA RACE|^panic" "$d/$t.log"; done < "$d/list"
[ ! -s "$d/failed" ] && echo "all $(wc -l < "$d/list") passed"
