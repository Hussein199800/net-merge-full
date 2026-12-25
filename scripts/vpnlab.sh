#!/usr/bin/env bash
# خوادم VPN حقيقية (openvpn وshadowsocks-libev وWireGuard) مقابل محركنا، على نواة Linux وخطين. يحتاج root.
# كل حالة في شبكتها المعزولة، فتعمل الحالات معاً.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
if [ $# = 0 ]; then
  export D=$(mktemp -d); trap '[ -n "${KEEP:-}" ] || rm -rf "$D"' EXIT; chmod 755 "$D"; cd "$here/../engine"
  go build -o "$D/netlab" ./cmd/netlab; go build -o "$D/labvpn" ./cmd/labvpn
  go build -ldflags '-X rawafid/engine.ovProto=2' -o "$D/netlab-old" ./cmd/netlab # بلا TLS-EKM، كالخوادم القديمة
  cd "$D"; q() { openssl "$@" 2>/dev/null; }
  q req -x509 -newkey rsa:2048 -nodes -days 30 -keyout ca.key -out ca.crt -subj /CN=labca
  for n in server client; do
    q req -newkey rsa:2048 -nodes -keyout $n.key -out $n.csr -subj /CN=lab$n
    q x509 -req -in $n.csr -CA ca.crt -CAkey ca.key -CAcreateserial -days 30 -out $n.crt -extfile <(echo "extendedKeyUsage=${n}Auth")
  done
  openvpn --genkey secret ta.key; openvpn --genkey tls-crypt-v2-server v2s.key
  openvpn --tls-crypt-v2 v2s.key --genkey tls-crypt-v2-client v2c.key
  printf '#!/bin/sh\nread u < "$1"; [ "$u" = ali ] && [ "$(tail -1 "$1")" = "pass word" ]\n' > auth.sh; chmod 755 auth.sh
  head -c 12000000 /dev/urandom > f
  cat > www.py <<'P'
import http.server,time
class H(http.server.BaseHTTPRequestHandler):
    def do_GET(s):
        s.send_response(200); s.end_headers()
        if s.path=="/ip": s.wfile.write(s.client_address[0].encode()); return
        b=open("f","rb").read(); n=len(b)//100
        for i in range(100): # نحو 14 ثانية: يكفي لقطع الخط ولتجديد المفاتيح أثناءه
            s.wfile.write(b[i*n:(i+1)*n]); time.sleep(.14 if s.path=="/slow" else 0)
    def log_message(s,*a): pass
http.server.ThreadingHTTPServer(("",80),H).serve_forever()
P
  bad=0; i=0
  for c in ${CASES:-wg ov-udp ov-tcp-cbc ov-v2-reneg ov-badpass ss ss-aes}; do i=$((i+1)); (bash "$here/vpnlab.sh" $c $i > $c.log 2>&1 || echo $c >> bad) & done
  wait; grep -hE "PASS|FAIL" ./*.log || true
  [ ! -e bad ] || { for c in $(cat bad); do echo "== $c"; tail -25 $c.log; done; exit 1; }
  exit 0
fi

c=$1; P=vP$2; I=vI$2; cd "$D"; mkdir $c; w=$c
ip netns add $P; ip netns add $I
trap 'kill $(jobs -p) 2>/dev/null || true; ip netns del $P; ip netns del $I' EXIT
for n in 1 2; do ip -n $P link add w$n type veth peer name i$n netns $I; ip -n $P addr add 10.$n.0.2/24 dev w$n; ip -n $I addr add 10.$n.0.1/24 dev i$n; ip -n $P link set w$n up; ip -n $I link set i$n up; done
ip -n $P link set lo up; ip -n $I link set lo up
for a in 1.1.1.1 8.8.8.8 9.9.9.9 93.184.216.34 198.51.100.7; do ip -n $I addr add $a/32 dev lo; done
# ردود خوادم UDP تخرج بالعنوان الذي سُئل، كما في خادم له عنوان واحد
for n in 1 2; do ip -n $I route change 10.$n.0.0/24 dev i$n src 198.51.100.7; done
net() { ip netns exec $I "$@"; }
net python3 www.py & net python3 -c '
import socket,threading
# DNS وفحص الخطوط: يجيب كل سؤال بـ «لا اسم»، ويقبل اتصال 443
def dns():
    s=socket.socket(); s.setsockopt(1,2,1); s.bind(("",53)); s.listen(50)
    while 1:
        k,_=s.accept(); d=k.recv(999); k.sendall(d[:4]+b"\x81\x83"+d[6:]) if len(d)>6 else 0; k.close()
threading.Thread(target=dns).start()
s=socket.socket(); s.setsockopt(1,2,1); s.bind(("",443)); s.listen(50)
while 1: s.accept()[0].close()' &

inline() { echo "<$1>"; cat "$2"; echo "</$1>"; }
srv() { net openvpn --dev tun --server 10.8.0.0 255.255.255.0 --topology subnet --ca ca.crt --cert server.crt --key server.key --dh none --keepalive 5 60 --verb 3 --duplicate-cn --push "dhcp-option DNS 1.1.1.1" --push "redirect-gateway def1" "$@" > $w/srv.log 2>&1 & }
cli() { echo client; echo dev tun; echo remote-cert-tls server; inline ca ca.crt; inline cert client.crt; inline key client.key; cat; }
bin=netlab; want=10.8.0.
case $c in
  wg) net ./labvpn 51820 198.51.100.7:51820 $w/conf & want=93.184.216.34;; # المختبر يخرج بعنوان موقعه
  ov-udp) srv --port 1194 --proto udp --multihome --tls-crypt ta.key; { echo remote 198.51.100.7 1194 udp; echo verify-x509-name labserver name; inline tls-crypt ta.key; } | cli > $w/conf;;
  ov-tcp-cbc) bin=netlab-old; srv --port 1195 --proto tcp-server --tls-auth ta.key 0 --auth SHA256 --data-ciphers AES-128-CBC --cipher AES-128-CBC --tls-version-max 1.2 --script-security 3 --auth-user-pass-verify ./auth.sh via-file
    { echo proto tcp; echo remote 198.51.100.7 1195; echo auth SHA256; echo cipher AES-128-CBC; echo key-direction 1; echo auth-user-pass; inline tls-auth ta.key; printf '<auth-user-pass>\nali\npass word\n</auth-user-pass>\n'; } | cli > $w/conf;;
  ov-v2-reneg) srv --port 1196 --proto udp --multihome --tls-crypt-v2 v2s.key --data-ciphers CHACHA20-POLY1305 --reneg-sec 5 0; { echo remote 198.51.100.7 1196 udp; inline tls-crypt-v2 v2c.key; } | cli > $w/conf;;
  ov-badpass) srv --port 1197 --proto udp --multihome --script-security 3 --auth-user-pass-verify ./auth.sh via-file
    { echo remote 198.51.100.7 1197 udp; echo auth-user-pass; printf '<auth-user-pass>\nali\nwrong\n</auth-user-pass>\n'; } | cli > $w/conf;;
  ss|ss-aes) m=chacha20-ietf-poly1305; [ $c = ss ] || m=aes-128-gcm
    net ss-server -s 0.0.0.0 -p 8388 -k 'p@ss:w' -m $m -t 60 -d 1.1.1.1 & echo "ss://$(printf '%s' "$m:p@ss:w" | base64 -w0)@198.51.100.7:8388/?outline=1#Lab" > $w/conf; want=93.184.216.34;;
esac
sleep 1.5
NETLAB_CONFIG=$(python3 -c 'import json,sys;print(json.dumps({"mode":"speed","exit":"vpn","vpn":open(sys.argv[1]).read()}))' $w/conf) ip netns exec $P ./$bin rf0 w1,w2 > $w/log 2>&1 &
sleep .5; ip -n $P addr add 10.111.222.1/24 dev rf0; ip -n $P link set rf0 up; ip -n $P route add default dev rf0
for n in 1 2; do ip -n $P route add default via 10.$n.0.1 dev w$n metric 10$n; done
get() { ip netns exec $P curl --noproxy '*' -s -m 45 "http://93.184.216.34/$1"; }
state() { grep '^{' $w/log | tail -1 | python3 -c "import json,sys;v=json.loads(sys.stdin.read() or '{}').get('vpn') or {};print(v.get('$1'))"; }
die() { echo "FAIL $c: $*"; tail -3 $w/log; tail -30 $w/srv.log 2>/dev/null; exit 1; }
if [ $c = ov-badpass ]; then
  for i in $(seq 20); do sleep .5; [ "$(state err)" = auth ] && break; done
  [ "$(state err)" = auth ] || die "no auth error"; [ -z "$(get ip)" ] || die leaked
  echo "PASS $c: wrong password reported, nothing leaked"; exit 0
fi
for i in $(seq 40); do sleep .25; [ "$(state state)" = up ] && break; done
a=$(get ip); case $a in $want*) ;; *) die "exit address '$a', want $want";; esac
tx() { net cat /sys/class/net/i$1/statistics/tx_bytes; }
if [[ $c = ss* ]]; then
  x=$(tx 1); y=$(tx 2); r=""; for i in 1 2 3 4 5 6; do get f > $w/x$i & r="$r $!"; done; wait $r
  for i in 1 2 3 4 5 6; do cmp $w/x$i f || die integrity; done; x=$(( $(tx 1)-x )); y=$(( $(tx 2)-y ))
  [ $x -gt 10000000 ] && [ $y -gt 10000000 ] || die "not merged $x $y"
  echo "PASS $c: exit $a, six downloads merged over both lines ($x + $y bytes)"; exit 0
fi
get slow > $w/x & g=$!; sleep 4; v=$(state via | grep -o 'w[12]'); ip -n $I link set i${v#w} down; t=$(date +%s)
if [ $c = ov-tcp-cbc ]; then # TCP: تُبنى الجلسة من جديد، والعنوان نفسه يبقي التنزيل
  wait $g || true; cmp $w/x f && echo "PASS $c: exit $a, download survived a cut of $v" && exit 0
  sleep 1; a=$(get ip); [[ $a = $want* ]] && echo "PASS $c: exit $a, reconnected after a cut of $v (open download was lost)" || die "after cut '$a'"; exit 0
fi
wait $g || true; cmp $w/x f || die "download broken by cutting $v"
n=$(grep -c "Control Channel: TLS" $w/srv.log 2>/dev/null || true)
[ $c != ov-v2-reneg ] || [ "$n" -ge 2 ] || die "no rekey"
echo "PASS $c: exit $a, one download survived cutting $v (now $(state via)); TLS sessions: ${n:-—}"
