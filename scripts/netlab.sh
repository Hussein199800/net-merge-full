#!/usr/bin/env bash
# مختبر Linux حقيقي (root): نواة وTUN وخطان. ينزّل عبرهما، ويقطع خطاً، ويتحقق من قواعد المواقع وQUIC.
set -eu
cd "$(dirname "$0")/../engine"; d=$(mktemp -d); go build -o "$d/netlab" ./cmd/netlab
ip netns add P; ip netns add I
trap 'kill $(jobs -p) 2>/dev/null || true; ip netns del P; ip netns del I; rm -rf "$d"' EXIT
for n in 1 2; do ip link add w$n netns P type veth peer name i$n netns I; ip -n P addr add 10.$n.0.2/24 dev w$n; ip -n I addr add 10.$n.0.1/24 dev i$n; ip -n P link set w$n up; ip -n I link set i$n up; done
ip -n P link set lo up; ip -n I link set lo up
for a in 1.1.1.1 8.8.8.8 9.9.9.9 93.184.216.34; do ip -n I addr add $a/32 dev lo; done
NETLAB_CONFIG='{"mode":"speed","sites":{"pinned.test":"w2"}}' ip netns exec P "$d/netlab" rf0 w1,w2 > "$d/log" &
sleep .5; ip -n P addr add 10.111.222.1/24 dev rf0; ip -n P link set rf0 up; ip -n P route add default dev rf0
for n in 1 2; do ip -n P route add default via 10.$n.0.1 dev w$n metric 10$n; done
mkdir "$d/www"; head -c 20000000 /dev/urandom > "$d/www/f"
ip netns exec I python3 -m http.server 80 -d "$d/www" >/dev/null 2>&1 &
sleep 3
g() { ip netns exec P curl --noproxy '*' -s -m 20 -w '%{http_code} %{time_total}s\n' -o "$1" "http://${2:-93.184.216.34}/f" ${3:-}; }
for i in 1 2 3 4 5 6; do g "$d/x$i" & W="${W:-} $!"; done; wait $W
for i in 1 2 3 4 5 6; do cmp "$d/x$i" "$d/www/f"; done; echo "PASS integrity x6"
tx() { ip netns exec I cat /sys/class/net/i$1/statistics/tx_bytes; }
a=$(tx 1); b=$(tx 2)
for i in 1 2 3; do ip netns exec P curl --noproxy '*' -s -m 20 -o /dev/null --resolve pinned.test:80:93.184.216.34 http://pinned.test/f; done
a=$(( $(tx 1) - a )); b=$(( $(tx 2) - b )); [ $a -lt 200000 ] && [ $b -gt 60000000 ] && echo "PASS site rule without DNS (w1=$a w2=$b)" || { echo "FAIL site rule w1=$a w2=$b"; exit 1; }
ip netns exec P python3 - <<'P'
import socket,time
s=socket.socket(socket.AF_INET,socket.SOCK_DGRAM); s.settimeout(3); s.connect(("93.184.216.34",443)); t=time.time(); s.send(b"quic")
try: s.recv(10); raise SystemExit("FAIL answered")
except ConnectionRefusedError: print("PASS QUIC refused in %.0f ms"%((time.time()-t)*1000))
P
ip -n I link set i1 down; t0=$(date +%s%N); echo "w1 cut"
for i in 1 2 3; do g "$d/x"; done; sleep 6; for i in 1 2; do g "$d/x"; done; cmp "$d/x" "$d/www/f" && echo "PASS after cut"
# لا تمر حركة عبر w1 بعد القطع، فيكتشفه الفحص الدوري وحده: فحص كل 4 ث ثم تأكيد بمحاولة ثانية. الحد 12 ث
while ! grep -qi '"\?down' "$d/log"; do
  [ $(( ($(date +%s%N) - t0) / 1000000000 )) -lt 12 ] || { echo "FAIL no down event"; tail -5 "$d/log"; exit 1; }
  sleep .1
done
echo "PASS down event within $(( ($(date +%s%N) - t0) / 1000000 )) ms"; grep -i -m1 down "$d/log"
