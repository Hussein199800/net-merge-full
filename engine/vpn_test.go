package engine

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/binary"
	"fmt"
	"io"
	"net"
	"strings"
	"sync"
	"testing"
	"time"

	"golang.org/x/net/dns/dnsmessage"
)

// vpnLab خطّان وهاتف وخادم WireGuard حقيقي على UDP. كل ما يخرج من النفق يصل إلى real.
func vpnLab(t *testing.T, real string, rate float64) (*lab, *fakeLink, *fakeLink, string, func()) {
	a, b, in := two()
	a.rate, b.rate = rate, rate
	l := newLab(t, in, a, b)
	pc, _ := net.ListenPacket("udp", "127.0.0.1:0")
	port := pc.LocalAddr().(*net.UDPAddr).Port
	pc.Close()
	conf, _, stop, err := LabVPN(port, fmt.Sprintf("127.0.0.1:%d", port), labExit(t, real))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(stop)
	return l, a, b, conf, stop
}

// labExit ما بعد خادم VPN: موقع الاختبار يصل إلى real، والبقية إلى مستمع يقبل فقط.
func labExit(t *testing.T, real string) func(context.Context, string, string) (net.Conn, error) {
	p, _ := net.Listen("tcp", "127.0.0.1:0")
	t.Cleanup(func() { p.Close() })
	go func() {
		for {
			c, err := p.Accept()
			if err != nil {
				return
			}
			c.Close()
		}
	}()
	return func(ctx context.Context, network, a string) (net.Conn, error) {
		if a == site {
			a = real
		} else {
			a = p.Addr().String()
		}
		return (&net.Dialer{}).DialContext(ctx, network, a)
	}
}

func TestVPNConf(t *testing.T) {
	k := "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="
	ok := "\ufeff[Interface]\r\n# comment\nPrivateKey = " + k + "\nAddress = 10.2.0.2/32, fd00::2/128\nDNS = 10.2.0.1\n[Peer]\nPublicKey = " + k + "\nAllowedIPs = 0.0.0.0/0, ::/0\nEndpoint = 203.0.113.9:51820\n"
	c, err := parseWG(ok)
	if err != nil || c.addr.String() != "10.2.0.2" || c.dns[0] != "10.2.0.1" || c.host != "203.0.113.9" || c.port != "51820" || c.mtu != 1280 || c.keep != 25 {
		t.Fatalf("%+v %v", c, err)
	}
	for bad, want := range map[string]error{
		"": errConf, "hello": errConf,
		strings.Replace(ok, k, "short", 1):                      errConf,
		strings.Replace(ok, ":51820", "", 1):                    errConf,
		ok + "[Peer]\nPublicKey = " + k + "\n":                  errConf,
		strings.Replace(ok, "10.2.0.2/32, ", "", 1):             errV4,
		strings.Replace(ok, "203.0.113.9", "[2001:db8::1]", 1):  errV4,
		strings.Replace(ok, "0.0.0.0/0, ::/0", "10.0.0.0/8", 1): errSplit,
	} {
		if _, err := parseWG(bad); err != want {
			t.Errorf("%q: %v want %v", bad, err, want)
		}
	}
}

// كل الحركة عبر النفق، وهو يخرج من خط حقيقي؛ وقاعدة موقع تستثني منه.
func TestVPNRoutes(t *testing.T) {
	data := random(6 << 20)
	inside, direct := fileServer(t, data), fileServer(t, []byte("direct"))
	l, _, _, conf, _ := vpnLab(t, inside, 0)
	p := l.e.probeTargets[0]
	r := func(_ int64, network, a string) string { // خارج النفق: كل TCP غير الفحص يصل إلى موقع آخر
		if a == p || network == "udp" {
			return a
		}
		return direct
	}
	l.remap.Store(&r)
	res, err := l.e.TestVPN(conf)
	if err != nil || res.Ping <= 0 {
		t.Fatalf("test %+v %v", res, err)
	}
	if g, _ := l.fetch(site); string(g) != "direct" {
		t.Fatal("tunnel used before it was chosen")
	}
	l.e.SetConfig(Config{Mode: "speed", Exit: VPNKey, VPN: conf, Rules: map[int]string{9: "wifi"}})
	// المفتاح نفسه استُعمل قبل لحظة في TestVPN: قد يتجاهل الخادم أول مصافحة، وWireGuard يعيدها كل 5 ثوانٍ. نسمح بثلاث
	t0 := time.Now()
	l.wait("vpn up", 17*time.Second, func() bool { return l.e.Snapshot().VPN.State == "up" })
	t.Logf("tunnel up after %.1fs", time.Since(t0).Seconds())
	t0 = time.Now()
	g, err := l.fetch(site)
	if err != nil || sha256.Sum256(g) != sha256.Sum256(data) {
		t.Fatalf("len %d %v", len(g), err)
	}
	t.Logf("%.0f Mbps through the tunnel", float64(len(g))*8/1e6/time.Since(t0).Seconds())
	s := l.e.Snapshot().VPN
	if s == nil || s.Since == 0 || len(s.Via) == 0 || s.Rx < 6<<20 {
		t.Fatalf("snapshot %+v", s)
	}
	l.uid.Store(9) // قاعدة تطبيق تستثني من النفق
	if g, _ := l.fetch(site); string(g) != "direct" {
		t.Fatalf("app rule ignored: %d", len(g))
	}
	l.uid.Store(0)
	l.e.SetConfig(Config{Mode: "speed"})
	if l.e.Snapshot().VPN != nil {
		t.Fatal("tunnel still open")
	}
	if g, _ := l.fetch(site); string(g) != "direct" {
		t.Fatal("still inside")
	}
}

// سقوط الخط الحامل بصمت: التنزيل الواحد نفسه يكمل من الخط الآخر، بلا انقطاع وبلا نقص.
func TestVPNSurvivesLinkLoss(t *testing.T) {
	data := random(6 << 20)
	l, a, b, conf, _ := vpnLab(t, fileServer(t, data), 1e6)
	l.e.SetConfig(Config{Mode: "speed", Exit: VPNKey, VPN: conf})
	res := make(chan error, 1)
	var got []byte
	go func() { var err error; got, err = l.fetch(site); res <- err }()
	l.wait("traffic", 10*time.Second, func() bool { s := l.e.Snapshot().VPN; return s != nil && s.Rx > 1<<20 })
	line := func() string { return strings.Join(l.e.currentVPN().core.via(), ",") }
	via := line()
	dead := a
	if via == "cellular" {
		dead = b
	}
	dead.frozen.Store(true)
	t0 := time.Now()
	l.wait("moved", 15*time.Second, func() bool { v := line(); return v != "" && v != via })
	t.Logf("moved off %s after %.1fs", via, time.Since(t0).Seconds())
	select {
	case err := <-res:
		if err != nil || sha256.Sum256(got) != sha256.Sum256(data) {
			t.Fatalf("len %d %v", len(got), err)
		}
	case <-time.After(30 * time.Second):
		t.Logf("%+v", l.e.Snapshot())
		for _, x := range l.events {
			t.Log(x)
		}
		t.Fatal("download did not continue")
	}
}

func dnsQuery(host string) []byte {
	q := dnsmessage.Message{Header: dnsmessage.Header{ID: 7, RecursionDesired: true}, Questions: []dnsmessage.Question{{Name: dnsmessage.MustNewName(host), Type: dnsmessage.TypeA, Class: dnsmessage.ClassINET}}}
	b, _ := q.Pack()
	return b
}

// الخادم ميت: لا شيء يخرج بعنوان آخر، ويبقى باقي الحركة يعمل.
func TestVPNNeverLeaks(t *testing.T) {
	l, _, _, conf, stop := vpnLab(t, fileServer(t, []byte("inside")), 0)
	direct := fileServer(t, []byte("direct"))
	p := l.e.probeTargets[0]
	var leaked = make(chan string, 64)
	r := func(_ int64, network, a string) string {
		if network == "udp" && !strings.HasPrefix(a, "127.") {
			leaked <- a
		}
		if a == p || network == "udp" {
			return a
		}
		return direct
	}
	l.remap.Store(&r)
	l.e.SetConfig(Config{Mode: "speed", Rules: map[int]string{7: VPNKey}, VPN: conf})
	l.uid.Store(7)
	if g, err := l.fetch(site); string(g) != "inside" {
		t.Fatalf("%q %v", g, err)
	}
	stop()
	for range 3 {
		if c, err := l.dial(site); err == nil {
			c.SetDeadline(time.Now().Add(3 * time.Second))
			c.Write([]byte("x"))
			if g, _ := io.ReadAll(c); string(g) == "direct" {
				t.Fatal("leaked over a plain line")
			}
			c.Close()
		}
		l.e.resolve(dnsQuery("blocked.test."), 7, false) // ولا سؤال DNS
	}
	l.wait("down", 25*time.Second, func() bool { return l.has("down:vpn") })
	select {
	case a := <-leaked:
		t.Fatal("dns leaked to " + a)
	default:
	}
	// ملف تالف مع قاعدة VPN: منع أيضاً
	l.e.SetConfig(Config{Mode: "speed", Rules: map[int]string{7: VPNKey}, VPN: "broken"})
	if g, _ := l.fetch(site); len(g) > 0 {
		t.Fatal("leaked with a broken file")
	}
	l.uid.Store(0)
	if g, _ := l.fetch(site); string(g) != "direct" {
		t.Fatal("other apps must keep working")
	}
}

// خط يحجب مزوده WireGuard: ينتقل النفق إلى الخط الآخر وحده.
func TestVPNAvoidsBlockingLine(t *testing.T) {
	l, _, _, conf, _ := vpnLab(t, fileServer(t, []byte("inside")), 0)
	l.wait("up", 5*time.Second, func() bool { return l.e.links[1].st() == stUp && l.e.links[2].st() == stUp })
	r := func(id int64, network, a string) string {
		if network == "udp" && id == 1 {
			return "127.0.0.1:9" // لا يجيب
		}
		return a
	}
	l.remap.Store(&r)
	l.e.SetConfig(Config{Mode: "speed", Exit: VPNKey, VPN: conf})
	l.wait("vpn up", 30*time.Second, func() bool {
		s := l.e.Snapshot().VPN
		return s != nil && s.State == "up" && len(s.Via) == 1 && s.Via[0] == "cellular"
	})
	if g, err := l.fetch(site); string(g) != "inside" {
		t.Fatalf("%q %v", g, err)
	}
}

// ssLab خادم Shadowsocks صغير بالشفرة نفسها؛ التوافق مع خادم حقيقي يختبره scripts/vpnlab.sh.
func ssLab(t *testing.T, real string) string {
	const k = "ss://chacha20-ietf-poly1305:pw@"
	ln, _ := net.Listen("tcp", "127.0.0.1:0")
	t.Cleanup(func() { ln.Close() })
	key := k + ln.Addr().String() + "#Test"
	cfg, err := parseSS(key)
	if err != nil {
		t.Fatal(err)
	}
	exit := labExit(t, real)
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go func() {
				defer c.Close()
				s := &ssStream{Conn: c, s: &ssCore{cfg: cfg}, o: &outer{}}
				h := make([]byte, 7)
				if _, err := io.ReadFull(s, h); err != nil {
					return
				}
				salt := cfg.salt(false)
				s.enc, _ = cfg.session(salt)
				s.wn = make([]byte, 12)
				c.Write(salt)
				if binary.BigEndian.Uint16(h[5:]) == 53 { // DNS: جواب بالسؤال نفسه يكفي الفحص
					q, _ := readFrame(s)
					writeFrame(s, reply(q, 0))
					return
				}
				up, err := exit(context.Background(), "tcp", fmt.Sprintf("%d.%d.%d.%d:%d", h[1], h[2], h[3], h[4], binary.BigEndian.Uint16(h[5:])))
				if err != nil {
					return
				}
				defer up.Close()
				go func() { io.Copy(up, s); up.(*net.TCPConn).CloseWrite() }()
				io.Copy(s, up)
			}()
		}
	}()
	return key
}

func TestShadowsocksKeys(t *testing.T) {
	b := base64.StdEncoding.EncodeToString
	for _, k := range []string{
		"ss://" + b([]byte("chacha20-ietf-poly1305:p:w")) + "@203.0.113.5:8388/?outline=1#My%20Key",
		"ss://" + b([]byte("chacha20-ietf-poly1305:p:w@203.0.113.5:8388")) + "#My%20Key",
		" ss://chacha20-ietf-poly1305:p%3Aw@203.0.113.5:8388#My Key\n",
	} {
		c, err := parseSS(k)
		if err != nil || c.host != "203.0.113.5" || c.port != "8388" || c.name != "My Key" || len(c.key) != 32 {
			t.Errorf("%q: %+v %v", k, c, err)
		}
	}
	c, _ := parseSS("ss://aes-128-gcm:x@h.example:1?prefix=%16%03%01%C2%A8")
	if !bytes.Equal(c.prefix, []byte{0x16, 3, 1, 0xa8}) || len(c.key) != 16 {
		t.Errorf("prefix % x", c.prefix)
	}
	for k, want := range map[string]error{"ss://": errConf, "ss://rc4-md5:x@1.2.3.4:5": errKind, "ss://aes-256-gcm:x@1.2.3.4": errConf, "ss://aes-256-gcm:x@1.2.3.4:5?plugin=obfs": errKind} {
		if _, err := parseSS(k); err != want {
			t.Errorf("%q: %v want %v", k, err, want)
		}
	}
	if _, err := CheckVPN("vless://a@b:1"); err != errKind {
		t.Error(err)
	}
}

// دمج مع VPN: التنزيلات المتوازية تتوزع على الخطين وتخرج كلها من الخادم نفسه، بسرعة تفوق خطاً واحداً.
func TestShadowsocksMerges(t *testing.T) {
	data := random(3 << 20)
	a, b, in := two()
	in[1].Metered = false
	a.rate, b.rate = 2e6, 2e6
	l := newLab(t, in, a, b)
	key := ssLab(t, fileServer(t, data))
	if r, err := l.e.TestVPN(key); err != nil || r.Ping <= 0 {
		t.Fatal(r, err)
	}
	if _, err := l.e.TestVPN(strings.Replace(key, ":pw@", ":bad@", 1)); err == nil {
		t.Fatal("wrong password accepted")
	}
	l.e.SetConfig(Config{Mode: "speed", Exit: VPNKey, VPN: key})
	l.wait("vpn up", 5*time.Second, func() bool { return l.e.Snapshot().VPN.State == "up" })
	t0 := time.Now()
	var wg sync.WaitGroup
	for range 6 {
		wg.Go(func() {
			if g, err := l.fetch(site); err != nil || sha256.Sum256(g) != sha256.Sum256(data) {
				t.Errorf("len %d %v", len(g), err)
			}
		})
	}
	wg.Wait()
	mb := 18 * 1.048576 / time.Since(t0).Seconds()
	s := l.e.Snapshot()
	t.Logf("%.2f MB/s over two 2 MB/s lines; via %v", mb, s.VPN.Via)
	if mb < 2.8 || len(s.VPN.Via) != 2 {
		t.Fatalf("not merged: %.2f MB/s via %v", mb, s.VPN.Via)
	}
	a.frozen.Store(true)
	t0 = time.Now()
	if g, err := l.fetch(site); err != nil || len(g) != len(data) {
		t.Fatalf("after line loss: %d %v", len(g), err)
	}
	t.Logf("new connection after line loss %.1fs", time.Since(t0).Seconds())
}
