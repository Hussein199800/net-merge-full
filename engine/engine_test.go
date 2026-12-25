package engine

import (
	"bytes"
	"context"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"fmt"
	"io"
	"math"
	"math/rand"
	"net"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"runtime"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"golang.org/x/net/dns/dnsmessage"
	"gvisor.dev/gvisor/pkg/buffer"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/icmp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"
)

// ---- خط محاكى: سعة وتأخير وتجميد صامت ----

type fakeLink struct {
	id     int64
	rate   float64 // بايت/ث، 0 = بلا حد
	delay  time.Duration
	slow   atomic.Int64 // تأخير يتغير أثناء الاختبار
	frozen atomic.Bool
	noDial atomic.Bool // لا اتصالات جديدة، والقائمة تعمل
	dials  atomic.Int64
	mu     sync.Mutex
	next   time.Time
}

func (f *fakeLink) take(n int) {
	if f.rate == 0 {
		return
	}
	f.mu.Lock()
	now := time.Now()
	if f.next.Before(now) {
		f.next = now
	}
	f.next = f.next.Add(time.Duration(float64(n) / f.rate * 1e9))
	w := f.next
	f.mu.Unlock()
	time.Sleep(time.Until(w))
}

type shaped struct {
	net.Conn
	f      *fakeLink
	closed chan struct{}
	once   sync.Once
}

func (s *shaped) hang() error {
	for s.f.frozen.Load() {
		select {
		case <-s.closed:
			return net.ErrClosed
		case <-time.After(10 * time.Millisecond):
		}
	}
	return nil
}
func (s *shaped) Read(b []byte) (int, error) {
	if len(b) > 8192 && s.f.rate > 0 {
		b = b[:8192]
	}
	n, err := s.Conn.Read(b)
	if e := s.hang(); e != nil {
		return 0, e
	}
	s.f.take(n)
	return n, err
}
func (s *shaped) Write(b []byte) (int, error) {
	if e := s.hang(); e != nil {
		return 0, e
	}
	return s.Conn.Write(b)
}
func (s *shaped) CloseWrite() error {
	if t, ok := s.Conn.(*net.TCPConn); ok {
		return t.CloseWrite()
	}
	return nil
}
func (s *shaped) Close() error { s.once.Do(func() { close(s.closed) }); return s.Conn.Close() }

// ---- هاتف محاكى: مكدس TCP/IP كامل يتصل بالمحرك عبر TUN في الذاكرة ----

type memTun struct {
	out    chan []byte // من الهاتف إلى المحرك
	ch     *channel.Endpoint
	closed chan struct{}
	once   sync.Once
}

func (m *memTun) Read(b []byte) (int, error) {
	select {
	case p := <-m.out:
		return copy(b, p), nil
	case <-m.closed:
		return 0, io.EOF
	}
}
func (m *memTun) Write(b []byte) (int, error) {
	p := stack.NewPacketBuffer(stack.PacketBufferOptions{Payload: buffer.MakeWithData(b)})
	m.ch.InjectInbound(header.IPv4ProtocolNumber, p)
	p.DecRef()
	return len(b), nil
}
func (m *memTun) Close() error { m.once.Do(func() { close(m.closed) }); return nil }

type lab struct {
	t      testing.TB
	e      *Engine
	phone  *stack.Stack
	links  map[int64]*fakeLink
	mu     sync.Mutex
	events []string
	uid    atomic.Int64
	remap  atomic.Pointer[func(l int64, network, addr string) string]
}

func (l *lab) Bind(int64, int) bool                    { return true }
func (l *lab) Owner(int, string, int, string, int) int { return int(l.uid.Load()) }
func (l *lab) Event(k, key, _ string) {
	l.mu.Lock()
	l.events = append(l.events, k+":"+key)
	l.mu.Unlock()
}
func (l *lab) has(ev string) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	for _, x := range l.events {
		if x == ev {
			return true
		}
	}
	return false
}

func newLab(t testing.TB, infos []LinkInfo, fl ...*fakeLink) *lab {
	probe, _ := net.Listen("tcp", "127.0.0.1:0")
	go func() {
		for {
			c, err := probe.Accept()
			if err != nil {
				return
			}
			c.Close()
		}
	}()
	l := &lab{t: t, links: map[int64]*fakeLink{}}
	for _, f := range fl {
		l.links[f.id] = f
	}
	l.e = New(l)
	l.e.probeTargets = []string{"192.0.2.1:443"} // عنوان وهمي: يصل إلى probe من الخط ومن داخل النفق
	l.e.ipURL = ""
	l.e.SetActive(true)
	l.e.dial = func(ctx context.Context, k *Link, network, addr string) (net.Conn, error) {
		f := l.links[k.Info().ID]
		f.dials.Add(1)
		if r := l.remap.Load(); r != nil {
			addr = (*r)(f.id, network, addr)
		}
		if addr == "192.0.2.1:443" {
			addr = probe.Addr().String()
		}
		select {
		case <-time.After(f.delay + time.Duration(f.slow.Load())):
		case <-ctx.Done():
			return nil, ctx.Err()
		}
		if (f.frozen.Load() || f.noDial.Load()) && network != "udp" {
			<-ctx.Done()
			return nil, ctx.Err()
		}
		c, err := (&net.Dialer{}).DialContext(ctx, network, addr)
		if err != nil {
			return nil, err
		}
		return &shaped{Conn: c, f: f, closed: make(chan struct{})}, nil
	}
	l.e.SetLinks(infos)

	ch := channel.New(4096, 1500, "")
	ch.LinkEPCapabilities |= stack.CapabilityRXChecksumOffload
	m := &memTun{out: make(chan []byte, 4096), ch: ch, closed: make(chan struct{})}
	l.phone = stack.New(stack.Options{
		NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol, udp.NewProtocol, icmp.NewProtocol4}})
	l.phone.CreateNIC(1, ch)
	l.phone.AddProtocolAddress(1, tcpip.ProtocolAddress{Protocol: ipv4.ProtocolNumber,
		AddressWithPrefix: netip.MustParsePrefix("10.111.222.1/24")}, stack.AddressProperties{})
	l.phone.SetRouteTable([]tcpip.Route{{Destination: header.IPv4EmptySubnet, NIC: 1}})
	ctx, cancel := context.WithCancel(context.Background())
	go func() {
		for {
			p := ch.ReadContext(ctx)
			if p == nil {
				return
			}
			v := p.ToView()
			b := append([]byte(nil), v.AsSlice()...)
			v.Release()
			p.DecRef()
			select {
			case m.out <- b:
			case <-ctx.Done():
				return
			}
		}
	}()
	if err := l.e.startDevice(m, 1500); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.e.Close(); cancel(); l.phone.Destroy(); probe.Close() })
	l.wait("links up", 5*time.Second, func() bool {
		for _, k := range l.e.all() {
			if k.st() != stUp {
				return false
			}
		}
		return true
	})
	return l
}

func (l *lab) wait(what string, d time.Duration, ok func() bool) {
	l.t.Helper()
	for end := time.Now().Add(d); time.Now().Before(end); time.Sleep(10 * time.Millisecond) {
		if ok() {
			return
		}
	}
	l.t.Fatalf("timeout waiting: %s; events %v", what, l.events)
}

func full(addr string) tcpip.FullAddress {
	a := netip.MustParseAddrPort(addr)
	return tcpip.FullAddress{NIC: 1, Addr: a.Addr(), Port: a.Port()}
}

func (l *lab) dial(addr string) (net.Conn, error) {
	ctx, c := context.WithTimeout(context.Background(), 8*time.Second)
	defer c()
	return gonet.DialContextTCP(ctx, l.phone, full(addr), ipv4.ProtocolNumber)
}

// fileServer يرسل data كاملة لكل اتصال بعد استلام بايت.
func fileServer(t testing.TB, data []byte) string {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { ln.Close() })
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go func() {
				defer c.Close()
				if _, err := c.Read(make([]byte, 1)); err == nil {
					c.Write(data)
				}
			}()
		}
	}()
	return ln.Addr().String()
}

func (l *lab) fetch(addr string) ([]byte, error) {
	c, err := l.dial(addr)
	if err != nil {
		return nil, err
	}
	defer c.Close()
	c.Write([]byte("x"))
	return io.ReadAll(c)
}

func random(n int) []byte { b := make([]byte, n); rand.New(rand.NewSource(1)).Read(b); return b }

// العناوين 127.x لا تعبر الشبكة في الهاتف المحاكى، فنستعمل عنواناً وهمياً يعاد توجيهه.
const site = "93.184.216.34:443"

func two() (*fakeLink, *fakeLink, []LinkInfo) {
	return &fakeLink{id: 1}, &fakeLink{id: 2}, []LinkInfo{{ID: 1, Key: "wifi", Name: "Wi-Fi"}, {ID: 2, Key: "cellular", Name: "5G", Metered: true}}
}

func (l *lab) site(real string) {
	p := l.e.probeTargets[0]
	r := func(_ int64, _, a string) string {
		if a == p {
			return a
		}
		return real
	}
	l.remap.Store(&r)
}

func TestDownloadIntegrity(t *testing.T) {
	a, b, in := two()
	l := newLab(t, in, a, b)
	data := random(8 << 20)
	l.site(fileServer(t, data))
	got, err := l.fetch(site)
	if err != nil || sha256.Sum256(got) != sha256.Sum256(data) {
		t.Fatalf("len %d err %v", len(got), err)
	}
}

// ثمانية اتصالات (كما يفعل مدير تنزيل) على خطين يجب أن تقارب مجموعهما.
func TestAggregation(t *testing.T) {
	a, b, in := two()
	a.rate, b.rate = 5e6, 2.5e6
	l := newLab(t, in, a, b)
	l.e.SetConfig(Config{Mode: "speed"})
	const part = 256 << 10
	l.site(fileServer(t, random(part)))
	run := func(d time.Duration) float64 {
		var n atomic.Int64
		var wg sync.WaitGroup
		t0 := time.Now()
		for i := 0; i < 8; i++ {
			wg.Add(1)
			go func() {
				defer wg.Done()
				for time.Since(t0) < d {
					g, err := l.fetch(site)
					if err != nil {
						t.Error(err)
						return
					}
					n.Add(int64(len(g)))
				}
			}()
		}
		wg.Wait()
		return float64(n.Load()) / time.Since(t0).Seconds()
	}
	// ازدحام جهاز الاختبار يخفض الرقم ولا يرفعه، فأفضل ثلاث محاولات هو القياس الصحيح
	var both float64
	for i := 0; i < 3 && both < 0.8*7.5e6; i++ {
		both = math.Max(both, run(4*time.Second))
	}
	t.Logf("merged %.1f Mbps of %.1f possible (rx a=%d b=%d)", both*8/1e6, 60.0, l.e.links[1].rx.Load(), l.e.links[2].rx.Load())
	if both < 0.8*7.5e6 {
		t.Fatalf("only %.0f B/s", both)
	}
}

// خط يموت بصمت (إشارة موجودة بلا إنترنت): اكتشاف، وإنهاء سريع للاتصال العالق، وخدمة الجديد من الآخر.
func TestSilentLinkDeath(t *testing.T) {
	a, b, in := two()
	a.rate = 1e6
	l := newLab(t, in, a, b)
	l.e.SetConfig(Config{Rules: map[int]string{7: "wifi"}})
	l.uid.Store(7)
	l.site(fileServer(t, random(4<<20)))
	res := make(chan error, 1)
	go func() { _, err := l.fetch(site); res <- err }()
	time.Sleep(500 * time.Millisecond)
	a.frozen.Store(true)
	t0 := time.Now()
	if g, err := l.fetch(site); err != nil || len(g) != 4<<20 {
		t.Fatalf("new connection during outage: %d %v", len(g), err)
	}
	t.Logf("new connection served %.1fs after outage", time.Since(t0).Seconds())
	select {
	case err := <-res:
		if err == nil {
			t.Fatal("stuck download reported as complete")
		}
		t.Logf("stuck connection released after %.1fs: %v", time.Since(t0).Seconds(), err)
	case <-time.After(20 * time.Second):
		t.Fatal("stuck connection never released")
	}
	l.wait("down event", time.Second, func() bool { return l.has("down:wifi") })
	a.frozen.Store(false)
	l.wait("recovery", 15*time.Second, func() bool { return l.e.links[1].st() == stUp })
}

// إزالة الشبكة من النظام (انطفأ Wi-Fi) يجب أن تنهي اتصالاتها فوراً.
func TestLinkRemoved(t *testing.T) {
	a, b, in := two()
	a.rate = 1e6
	l := newLab(t, in, a, b)
	l.e.SetConfig(Config{Rules: map[int]string{0: "wifi"}})
	l.site(fileServer(t, random(4<<20)))
	res := make(chan error, 1)
	go func() { _, err := l.fetch(site); res <- err }()
	time.Sleep(300 * time.Millisecond)
	l.e.SetLinks(in[1:])
	select {
	case err := <-res:
		if err == nil {
			t.Fatal("no error")
		}
	case <-time.After(time.Second):
		t.Fatal("not released within 1s")
	}
	if _, err := l.fetch(site); err != nil {
		t.Fatal(err)
	}
}

// خط بطيء جداً لدرجة فشل الفحص لكنه ينقل بيانات: يجب ألا تُقطع تنزيلاته.
func TestCongestedLinkKept(t *testing.T) {
	a, b, in := two()
	a.rate = 200e3
	l := newLab(t, in, a, b)
	l.e.SetConfig(Config{Rules: map[int]string{0: "wifi"}})
	l.site(fileServer(t, random(1400<<10)))
	k := l.e.links[1]
	res := make(chan error, 1)
	go func() { _, err := l.fetch(site); res <- err }()
	time.Sleep(300 * time.Millisecond)
	a.noDial.Store(true)
	k.wake()
	if err := <-res; err != nil {
		t.Fatal("download was cut on a congested link:", err)
	}
	if l.has("down:wifi") {
		t.Fatal("declared down while transferring")
	}
}

func TestUDPSurvivesLinkLoss(t *testing.T) {
	a, b, in := two()
	l := newLab(t, in, a, b)
	pc, _ := net.ListenPacket("udp", "127.0.0.1:0")
	defer pc.Close()
	go func() {
		x := make([]byte, 2000)
		for {
			n, from, err := pc.ReadFrom(x)
			if err != nil {
				return
			}
			pc.WriteTo(x[:n], from)
		}
	}()
	l.site(pc.LocalAddr().String())
	l.e.SetConfig(Config{Rules: map[int]string{0: "wifi"}})
	r := full(site)
	c, err := gonet.DialUDP(l.phone, nil, &r, ipv4.ProtocolNumber)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	echo := func() bool {
		for i := 0; i < 5; i++ {
			m := []byte(fmt.Sprint("m", rand.Int()))
			c.Write(m)
			c.SetReadDeadline(time.Now().Add(time.Second))
			x := make([]byte, 2000)
			if n, err := c.Read(x); err == nil && bytes.Equal(x[:n], m) {
				return true
			}
		}
		return false
	}
	if !echo() {
		t.Fatal("no echo")
	}
	l.e.SetLinks(in[1:])
	if !echo() {
		t.Fatal("same UDP session did not move to the other link")
	}
}

func TestRules(t *testing.T) {
	a, b, in := two()
	l := newLab(t, in, a, b)
	l.site(fileServer(t, []byte("ok")))
	l.e.SetConfig(Config{Mode: "speed", Rules: map[int]string{1: "cellular", 2: "nometered"}})
	count := func(uid int) (int64, int64) {
		l.uid.Store(int64(uid))
		x, y := l.e.links[1].rx.Load(), l.e.links[2].rx.Load()
		for i := 0; i < 10; i++ {
			if _, err := l.fetch(site); err != nil {
				t.Fatal(err)
			}
		}
		return l.e.links[1].rx.Load() - x, l.e.links[2].rx.Load() - y
	}
	if w, c := count(1); w != 0 || c == 0 {
		t.Fatalf("pinned app leaked: wifi %d cell %d", w, c)
	}
	if w, c := count(2); c != 0 || w == 0 {
		t.Fatalf("nometered app used cellular: %d %d", w, c)
	}
	l.e.SetLinks(in[1:])
	if _, err := l.fetch(site); err == nil {
		t.Fatal("nometered app must be blocked when only cellular remains")
	}
	l.uid.Store(3)
	if _, err := l.fetch(site); err != nil {
		t.Fatal(err)
	}
}

// عنوان خروج واحد: كل شيء من الخط المختار، ويتحول عند انقطاعه إلا في الوضع الصارم.
func TestExitAndSites(t *testing.T) {
	a, b, in := two()
	l := newLab(t, in, a, b)
	l.site(fileServer(t, []byte("ok")))
	used := func(want error) (w, c bool) {
		t.Helper()
		x, y := l.e.links[1].rx.Load(), l.e.links[2].rx.Load()
		for i := 0; i < 8; i++ {
			if _, err := l.fetch(site); (err != nil) != (want != nil) {
				t.Fatal(err)
			}
		}
		return l.e.links[1].rx.Load() > x, l.e.links[2].rx.Load() > y
	}
	l.e.SetConfig(Config{Mode: "speed", Exit: "cellular"})
	if w, c := used(nil); w || !c {
		t.Fatal("exit line not respected", w, c)
	}
	// قاعدة الموقع أخص من عنوان الخروج، وتُطبق على العنوان الذي أعاده DNS لاسمه الفرعي
	host := dnsmessage.MustNewName("api.blocked.example.")
	msg := dnsmessage.Message{Header: dnsmessage.Header{Response: true},
		Questions: []dnsmessage.Question{{Name: host, Type: dnsmessage.TypeA, Class: dnsmessage.ClassINET}},
		Answers:   []dnsmessage.Resource{{Header: dnsmessage.ResourceHeader{Name: host, Type: dnsmessage.TypeA, Class: dnsmessage.ClassINET}, Body: &dnsmessage.AResource{A: [4]byte{93, 184, 216, 34}}}}}
	p, err := msg.Pack()
	if err != nil {
		t.Fatal(err)
	}
	l.e.names.learn("api.blocked.example", p)
	l.e.SetConfig(Config{Mode: "speed", Exit: "cellular", Sites: map[string]string{"blocked.example": "wifi"}})
	if w, c := used(nil); !w || c {
		t.Fatal("site rule not respected", w, c)
	}
	l.e.SetConfig(Config{Exit: "cellular"})
	l.e.SetLinks(in[:1])
	if _, err := l.fetch(site); err != nil {
		t.Fatal("non-strict must fall back:", err)
	}
	l.e.SetConfig(Config{Exit: "cellular", Strict: true})
	if _, err := l.fetch(site); err == nil {
		t.Fatal("strict exit leaked through another line")
	}
}

// الاتصال البطيء لا يخرج من عنوان آخر ما دام الخط المختار يعمل.
func TestPinnedNeverLeaksOnSlowSite(t *testing.T) {
	a, b, in := two()
	l := newLab(t, in, a, b)
	l.site(fileServer(t, []byte("ok")))
	l.e.SetConfig(Config{Exit: "wifi"})
	time.Sleep(200 * time.Millisecond)
	a.slow.Store(int64(1900 * time.Millisecond)) // أبطأ من مهلة التسابق، والفحص ينجح ضمن مهلته
	n := b.dials.Load()
	c := l.e.links[2].rx.Load()
	if _, err := l.fetch(site); err != nil {
		t.Fatal(err)
	}
	if l.e.links[2].rx.Load() != c {
		t.Fatalf("slow connection leaked to the other address (dials %d)", b.dials.Load()-n)
	}
}

func hello(t testing.TB, name string) []byte {
	a, b := net.Pipe()
	defer a.Close()
	go tls.Client(b, &tls.Config{ServerName: name, InsecureSkipVerify: true}).Handshake()
	buf := make([]byte, 16<<10)
	n, err := a.Read(buf)
	if err != nil {
		t.Fatal(err)
	}
	return buf[:n]
}

func TestClientName(t *testing.T) {
	h := hello(t, "Video.Example.com")
	if n, more := clientName(h); n != "video.example.com" || more {
		t.Fatal(n, more)
	}
	for i := 0; i < len(h); i++ { // أي قطع يعني «انتظر» ولا ينهار
		if n, more := clientName(h[:i]); n != "" || !more {
			t.Fatal(i, n, more)
		}
	}
	for i := range h { // بايتات تالفة لا تسبب انهياراً
		x := bytes.Clone(h)
		x[i] ^= 0xff
		clientName(x)
	}
	if n, more := clientName([]byte("GET / HTTP/1.1\r\nA: b\r\nHost: x.com:8080\r\n\r\n")); n != "x.com" || more {
		t.Fatal(n, more)
	}
	if n, more := clientName([]byte("SSH-2.0-x\r\n")); n != "" || more {
		t.Fatal(n, more)
	}
}

// DNS مشفر: المحرك لا يعرف الاسم إلا من الاتصال نفسه. وQUIC المجهول يُرفض فوراً ليعود المتصفح إلى TCP.
func TestSiteRuleWithEncryptedDNS(t *testing.T) {
	a, b, in := two()
	l := newLab(t, in, a, b)
	ln, _ := net.Listen("tcp", "127.0.0.1:0")
	defer ln.Close()
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go func() { defer c.Close(); x := make([]byte, 16<<10); n, _ := c.Read(x); c.Write(x[:n]) }()
		}
	}()
	l.site(ln.Addr().String())
	l.e.SetConfig(Config{Mode: "speed", Exit: "wifi", Sites: map[string]string{"example.com": "cellular"}})
	send := func(name string) (w, c int64) {
		x, y := l.e.links[1].rx.Load(), l.e.links[2].rx.Load()
		k, err := l.dial(site)
		if err != nil {
			t.Fatal(err)
		}
		defer k.Close()
		h := hello(t, name)
		k.Write(h[:7]) // مجزأة كما قد تصل
		time.Sleep(20 * time.Millisecond)
		k.Write(h[7:])
		got := make([]byte, len(h))
		if _, err := io.ReadFull(k, got); err != nil || !bytes.Equal(got, h) {
			t.Fatal("bytes changed", err)
		}
		return l.e.links[1].rx.Load() - x, l.e.links[2].rx.Load() - y
	}
	if w, c := send("www.example.com"); w != 0 || c == 0 {
		t.Fatal("site rule by SNI", w, c)
	}
	if w, c := send("other.org"); w == 0 || c != 0 {
		t.Fatal("other site on the same address", w, c)
	}
	// QUIC لعنوان مجهول الاسم: رد ICMP صحيح فوراً (جُرّب مع نواة Linux في scripts/netlab.sh)
	r := full(site)
	u, err := gonet.DialUDP(l.phone, nil, &r, ipv4.ProtocolNumber)
	if err != nil {
		t.Fatal(err)
	}
	defer u.Close()
	n := l.phone.Stats().ICMP.V4.PacketsReceived.DstUnreachable.Value()
	u.Write([]byte("quic"))
	l.wait("ICMP port unreachable", time.Second, func() bool { return l.phone.Stats().ICMP.V4.PacketsReceived.DstUnreachable.Value() > n })
}

// تغيير القاعدة ينقل الاتصالات المخالفة وحدها.
func TestRerouteOnlyMisplaced(t *testing.T) {
	a, b, in := two()
	l := newLab(t, in, a, b)
	ln, _ := net.Listen("tcp", "127.0.0.1:0")
	defer ln.Close()
	go func() {
		for {
			if c, err := ln.Accept(); err != nil {
				return
			} else {
				go io.Copy(c, c)
			}
		}
	}()
	l.site(ln.Addr().String())
	l.e.SetConfig(Config{Rules: map[int]string{1: "wifi", 2: "wifi"}})
	open := func(uid int64) net.Conn {
		l.uid.Store(uid)
		c, err := l.dial(site)
		if err != nil {
			t.Fatal(err)
		}
		return c
	}
	alive := func(c net.Conn) bool {
		c.Write([]byte("x"))
		c.SetReadDeadline(time.Now().Add(time.Second))
		_, err := c.Read(make([]byte, 1))
		return err == nil
	}
	x, y := open(1), open(2)
	if !alive(x) || !alive(y) {
		t.Fatal("setup")
	}
	l.e.SetConfig(Config{Rules: map[int]string{1: "cellular", 2: "wifi"}})
	if alive(x) {
		t.Fatal("connection of the changed app stayed on the old line")
	}
	if !alive(y) {
		t.Fatal("an unrelated connection was cut")
	}
}

// خط متقطع لا يعود من أول فحص ناجح، والإرسال بلا رد يُكتشف دون انتظار موعد الفحص.
func TestStallDetectedInBackground(t *testing.T) {
	a, b, in := two()
	l := newLab(t, in, a, b)
	ln, _ := net.Listen("tcp", "127.0.0.1:0")
	defer ln.Close()
	go func() {
		for {
			if c, err := ln.Accept(); err != nil {
				return
			} else {
				go io.Copy(c, c)
			}
		}
	}()
	l.site(ln.Addr().String())
	l.e.SetConfig(Config{Rules: map[int]string{0: "wifi"}, LowPower: true})
	c, err := l.dial(site)
	if err != nil {
		t.Fatal(err)
	}
	c.Write([]byte("x"))
	c.Read(make([]byte, 1))
	l.e.SetActive(false)
	time.Sleep(4500 * time.Millisecond) // حتى يدخل الفاحص دورته الطويلة
	k := l.e.links[1]
	a.noDial.Store(true)
	t0 := time.Now()
	go func() {
		for i := 0; i < 60; i++ {
			k.tx.Add(100) // التطبيق يرسل والخط لا يرد
			time.Sleep(200 * time.Millisecond)
		}
	}()
	l.wait("down in background", 14*time.Second, func() bool { return k.st() == stDown })
	t.Logf("detected in %.1fs with a 5 minute probe interval", time.Since(t0).Seconds())
}

// خادم DNS المختار: مشفر، من كلا الخطين، ولا رجوع صامتاً إلى DNS الخط إذا فشل.
func TestChosenEncryptedDNS(t *testing.T) {
	a, b, in := two()
	l := newLab(t, in, a, b)
	var hits atomic.Int64
	var broken atomic.Bool
	srv := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits.Add(1)
		q, _ := io.ReadAll(r.Body)
		if broken.Load() || r.Header.Get("Content-Type") != "application/dns-message" || q[0]|q[1] != 0 {
			w.WriteHeader(500)
			return
		}
		var m dnsmessage.Message
		m.Unpack(q)
		m.Response = true
		m.Answers = []dnsmessage.Resource{{Header: dnsmessage.ResourceHeader{Name: m.Questions[0].Name, Type: dnsmessage.TypeA, Class: dnsmessage.ClassINET, TTL: 60}, Body: &dnsmessage.AResource{A: [4]byte{1, 2, 3, 4}}}}
		x, _ := m.Pack()
		w.Header().Set("Content-Type", "application/dns-message")
		w.Write(x)
	}))
	srv.EnableHTTP2 = true
	srv.StartTLS()
	defer srv.Close()
	pool := x509.NewCertPool()
	pool.AddCert(srv.Certificate())
	l.e.dohTLS = &tls.Config{RootCAs: pool}
	l.site(srv.Listener.Addr().String())
	d := DNSConfig{Servers: []string{"1.1.1.1"}, DoH: "https://example.com/dns-query"}
	l.e.SetConfig(Config{DNS: d})
	r := full(VirtualDNS + ":53")
	c, err := gonet.DialUDP(l.phone, nil, &r, ipv4.ProtocolNumber)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	ask := func(wait time.Duration) (dnsmessage.Message, error) {
		q := dnsmessage.Message{Header: dnsmessage.Header{ID: uint16(rand.Int()), RecursionDesired: true}, Questions: []dnsmessage.Question{{Name: dnsmessage.MustNewName("a.test."), Type: dnsmessage.TypeA, Class: dnsmessage.ClassINET}}}
		p, _ := q.Pack()
		c.Write(p)
		c.SetReadDeadline(time.Now().Add(wait))
		x := make([]byte, 2000)
		n, err := c.Read(x)
		var m dnsmessage.Message
		if err == nil {
			if err = m.Unpack(x[:n]); err == nil && m.ID != q.ID {
				err = errors.New("wrong id")
			}
		}
		return m, err
	}
	for i := 0; i < 3; i++ {
		if m, err := ask(3 * time.Second); err != nil || len(m.Answers) != 1 {
			t.Fatal(err, m)
		}
	}
	if n := l.e.names.get(netip.MustParseAddr("1.2.3.4")); len(n) != 1 || n[0] != "a.test" {
		t.Fatal("site rules must still learn names", n)
	}
	if ms, err := l.e.TestDNS(d); err != nil || ms <= 0 {
		t.Fatal(ms, err)
	}
	a.noDial.Store(true)
	l.e.doh.forget(l.e.links[1])
	if _, err := ask(4 * time.Second); err != nil {
		t.Fatal("must use the other line:", err)
	}
	broken.Store(true)
	if m, err := ask(8 * time.Second); err == nil && len(m.Answers) > 0 {
		t.Fatal("silently fell back to the line DNS")
	}
	if _, err := l.e.TestDNS(d); err == nil {
		t.Fatal("test must report failure")
	}
}

func TestTunnelLossReported(t *testing.T) {
	a, b, in := two()
	l := newLab(t, in, a, b)
	l.e.tunMu.Lock()
	dev := l.e.tun.dev
	l.e.tunMu.Unlock()
	dev.Close()
	l.wait("tunnel event", time.Second, func() bool { return l.has("tunnel:") })
	m := &memTun{out: make(chan []byte), closed: make(chan struct{})}
	if err := l.e.startDevice(m, 1500); err != nil {
		t.Fatal(err)
	}
	l.mu.Lock()
	l.events = nil
	l.mu.Unlock()
	l.e.StopTun()
	time.Sleep(50 * time.Millisecond)
	if l.has("tunnel:") {
		t.Fatal("a normal stop is not a loss")
	}
}

func TestDNSLocalAnswers(t *testing.T) {
	a, b, in := two()
	l := newLab(t, in, a, b)
	q := dnsmessage.Message{Header: dnsmessage.Header{ID: 7, RecursionDesired: true}, Questions: []dnsmessage.Question{{Name: dnsmessage.MustNewName("x.com."), Type: dnsmessage.TypeAAAA, Class: dnsmessage.ClassINET}}}
	p, _ := q.Pack()
	var r dnsmessage.Message
	if err := r.Unpack(l.e.resolve(p, 0, false)); err != nil || r.ID != 7 || !r.Response || r.RCode != 0 || len(r.Answers) != 0 {
		t.Fatal(err, r)
	}
	l.e.SetConfig(Config{Exit: "ethernet", Strict: true})
	q.Questions[0].Type = dnsmessage.TypeA
	p, _ = q.Pack()
	t0 := time.Now()
	if err := r.Unpack(l.e.resolve(p, 0, false)); err != nil || r.RCode != dnsmessage.RCodeServerFailure || time.Since(t0) > time.Second {
		t.Fatal(err, r.RCode, time.Since(t0))
	}
}

func TestRefusedIsFast(t *testing.T) {
	a, b, in := two()
	l := newLab(t, in, a, b)
	ln, _ := net.Listen("tcp", "127.0.0.1:0")
	l.site(ln.Addr().String())
	ln.Close()
	t0 := time.Now()
	if _, err := l.dial(site); err == nil {
		t.Fatal("expected refusal")
	}
	if d := time.Since(t0); d > time.Second {
		t.Fatalf("refusal took %v", d)
	}
}

func TestDNSFallsBackToOtherLink(t *testing.T) {
	a, b, in := two()
	l := newLab(t, in, a, b)
	pc, _ := net.ListenPacket("udp", "127.0.0.1:0")
	defer pc.Close()
	go func() {
		x := make([]byte, 600)
		for {
			n, from, err := pc.ReadFrom(x)
			if err != nil {
				return
			}
			pc.WriteTo(append(x[:n:n], "answer"...), from)
		}
	}()
	dead, _ := net.ListenPacket("udp", "127.0.0.1:0") // لا يجيب
	defer dead.Close()
	p := l.e.probeTargets[0]
	rm := func(id int64, _, a string) string {
		if a == p {
			return a
		}
		if id == 1 {
			return dead.LocalAddr().String()
		}
		return pc.LocalAddr().String()
	}
	l.remap.Store(&rm)
	l.e.SetConfig(Config{Rules: map[int]string{0: "wifi"}})
	r := full(VirtualDNS + ":53")
	c, err := gonet.DialUDP(l.phone, nil, &r, ipv4.ProtocolNumber)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	q := []byte{0x12, 0x34, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 1, 'a', 0, 0, 1, 0, 1}
	t0 := time.Now()
	c.Write(q)
	c.SetReadDeadline(time.Now().Add(4 * time.Second))
	x := make([]byte, 600)
	n, err := c.Read(x)
	if err != nil || !bytes.HasSuffix(x[:n], []byte("answer")) {
		t.Fatalf("%v %q", err, x[:n])
	}
	if d := time.Since(t0); d > 1500*time.Millisecond {
		t.Fatalf("slow fallback %v", d)
	}
}

func TestNoLeaks(t *testing.T) {
	a, b, in := two()
	l := newLab(t, in, a, b)
	l.site(fileServer(t, random(10000)))
	l.fetch(site)
	time.Sleep(300 * time.Millisecond)
	base := runtime.NumGoroutine()
	var wg sync.WaitGroup
	for w := 0; w < 20; w++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for i := 0; i < 50; i++ {
				if g, err := l.fetch(site); err != nil || len(g) != 10000 {
					t.Errorf("%d %v", len(g), err)
					return
				}
			}
		}()
	}
	wg.Wait()
	l.wait("goroutines to drain", 10*time.Second, func() bool { return runtime.NumGoroutine() < base+20 })
	l.wait("flows to close", 5*time.Second, func() bool {
		n := 0
		for _, k := range l.e.Snapshot().Links {
			n += k.Flows
		}
		return n == 0
	})
}

func TestScheduler(t *testing.T) {
	mk := func(id int64, key string, metered, backup bool, peak float64, ping ...float64) *Link {
		l := newLink(LinkInfo{ID: id, Key: key, Metered: metered, Backup: backup})
		l.peak, l.samples = peak, ping
		l.state.Store(int32(stUp))
		return l
	}
	set := func(mode string, ls ...*Link) *Engine {
		e := &Engine{cfg: Config{Mode: mode}, links: map[int64]*Link{}}
		for _, l := range ls {
			e.links[l.info.ID] = l
		}
		return e
	}
	get := func(e *Engine, udp bool, port int) string {
		l, err := e.pick(e.ruleFor(0, netip.Addr{}, ""), udp, port, nil)
		if err != nil {
			return err.Error()
		}
		return l.info.Key
	}
	wifi, cell := mk(1, "wifi", false, false, 5e6, 40, 42), mk(2, "cellular", true, false, 6e6, 15, 16)
	for _, c := range []struct {
		name, mode string
		udp        bool
		port       int
		want       string
	}{
		{"balanced prefers unmetered", "balanced", false, 443, "wifi"},
		{"speed picks fastest", "speed", false, 443, "cellular"},
		{"game UDP takes lowest ping", "gaming", true, 27015, "cellular"},
		{"web kept off game link", "gaming", false, 443, "wifi"},
		{"saver avoids metered", "saver", false, 443, "wifi"},
		{"stability takes best quality", "stability", false, 443, "cellular"},
	} {
		if g := get(set(c.mode, wifi, cell), c.udp, c.port); g != c.want {
			t.Errorf("%s: %s", c.name, g)
		}
	}
	wifi.state.Store(int32(stDown))
	if g := get(set("saver", wifi, cell), false, 443); g != "cellular" {
		t.Error("saver must fall back to metered:", g)
	}
	bk := mk(3, "ethernet", false, true, 9e6, 5)
	if g := get(set("speed", cell, bk), false, 443); g != "cellular" {
		t.Error("backup used while primary up:", g)
	}
	cell.state.Store(int32(stDown))
	if g := get(set("speed", cell, bk), false, 443); g != "ethernet" {
		t.Error("backup not used:", g)
	}
	if e := set("speed", cell); !errors.Is(func() error { _, err := e.pick(route{}, false, 1, nil); return err }(), errNoLink) {
		t.Error("expected no link")
	}
}

func TestSpeedCap(t *testing.T) {
	e := &Engine{}
	chunk := func(ctx context.Context, _ *http.Client, n *atomic.Int64) error { // نحو 8 Gbps
		time.Sleep(time.Millisecond)
		n.Add(250_000)
		return ctx.Err()
	}
	t0 := time.Now()
	bps, used, err := e.phase(context.Background(), []*Link{{}}, 7*time.Second, 200e6, chunk)
	if err != nil || used < 200e6 || used > 260e6 || time.Since(t0) > 3*time.Second || bps < 1e9 {
		t.Fatal(bps, used, err, time.Since(t0))
	}
}

func TestSiteRoutes(t *testing.T) {
	e := &Engine{cfg: Config{Exit: "wifi", Strict: true, Sites: map[string]string{"a.com": "auto", "b.com": "ping", "c.com": "cellular"}}}
	for h, want := range map[string]route{"x.a.com": {}, "b.com": {key: "ping"}, "c.com": {key: "cellular", strict: true}, "d.com": {key: "wifi", strict: true}} {
		if g := e.ruleFor(0, netip.Addr{}, h); g != want {
			t.Error(h, g)
		}
	}
}

func TestQuality(t *testing.T) {
	p, j, loss, ok := quality([]float64{10, 20, -1, 30})
	if p != 20 || j != 10 || loss != 25 || !ok {
		t.Fatal(p, j, loss, ok)
	}
	if p, _, loss, _ := quality([]float64{20, 1020, 20, 20}); p != 20 || loss != 25 {
		t.Fatal("a retransmitted SYN is a lost packet, not a slow ping:", p, loss)
	}
	if _, _, loss, ok := quality([]float64{-1, -1}); ok || loss != 100 {
		t.Fatal("no successful sample must not report ping")
	}
}

func BenchmarkThroughput(b *testing.B) {
	x, y, in := two()
	l := newLab(b, in, x, y)
	data := random(32 << 20)
	l.site(fileServer(b, data))
	b.SetBytes(int64(len(data)))
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		if g, err := l.fetch(site); err != nil || len(g) != len(data) {
			b.Fatal(len(g), err)
		}
	}
}
