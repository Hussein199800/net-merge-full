package engine

import (
	"bufio"
	"context"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"strconv"
	"strings"
	"sync"
	"syscall"

	"golang.zx2c4.com/wireguard/conn"
	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun"
)

type wgConf struct {
	priv, pub, psk string // hex
	addr           netip.Addr
	dns            []string
	host, port     string
	mtu, keep      int
}

func wgKey(s string) (string, error) {
	b, err := base64.StdEncoding.DecodeString(s)
	if err != nil || len(b) != 32 {
		return "", errConf
	}
	return hex.EncodeToString(b), nil
}

// parseWG يقرأ ملف ‎.conf القياسي كما يصدره المزود، لخادم واحد وIPv4.
func parseWG(text string) (c wgConf, err error) {
	c.mtu, c.keep = vpnMTU, 25
	section, peers := "", 0
	all, v6 := map[string]bool{}, false
	list := func(v string) (r []string) {
		for _, x := range strings.Split(v, ",") {
			if x = strings.TrimSpace(x); x != "" {
				r = append(r, x)
			}
		}
		return
	}
	sc := bufio.NewScanner(strings.NewReader(strings.TrimPrefix(text, "\ufeff")))
	for sc.Scan() {
		s, _, _ := strings.Cut(sc.Text(), "#")
		if s = strings.TrimSpace(s); s == "" {
			continue
		}
		if s[0] == '[' {
			if section = strings.ToLower(s); section == "[peer]" {
				peers++
			}
			continue
		}
		k, v, ok := strings.Cut(s, "=")
		if !ok {
			return c, errConf
		}
		v = strings.TrimSpace(v)
		switch section + strings.ToLower(strings.TrimSpace(k)) {
		case "[interface]privatekey":
			c.priv, err = wgKey(v)
		case "[peer]publickey":
			c.pub, err = wgKey(v)
		case "[peer]presharedkey":
			c.psk, err = wgKey(v)
		case "[interface]address":
			for _, a := range list(v) {
				a, _, _ = strings.Cut(a, "/")
				ip, e := netip.ParseAddr(a)
				if e != nil {
					return c, errConf
				}
				if ip.Is4() && !c.addr.IsValid() {
					c.addr = ip
				}
			}
		case "[interface]dns":
			for _, a := range list(v) {
				if ip, e := netip.ParseAddr(a); e == nil && ip.Is4() {
					c.dns = append(c.dns, a)
				}
			}
		case "[interface]mtu":
			n, e := strconv.Atoi(v)
			if e != nil {
				return c, errConf
			}
			c.mtu = max(576, min(n, vpnMTU))
		case "[peer]allowedips":
			for _, a := range list(v) {
				all[a] = true
			}
		case "[peer]persistentkeepalive":
			if n, e := strconv.Atoi(v); e == nil && n >= 0 && n < 65536 {
				c.keep = n
			}
		case "[peer]endpoint":
			c.host, c.port, err = net.SplitHostPort(v)
			if p, e := strconv.Atoi(c.port); err != nil || e != nil || p < 1 || p > 65535 || c.host == "" {
				return c, errConf
			}
			ip, e := netip.ParseAddr(c.host)
			v6 = e == nil && !ip.Is4()
		}
		if err != nil {
			return c, errConf
		}
	}
	switch {
	case c.priv == "" || c.pub == "" || c.host == "" || peers != 1:
		return c, errConf
	case !c.addr.IsValid() || v6:
		return c, errV4
	case !all["0.0.0.0/0"] && !(all["0.0.0.0/1"] && all["128.0.0.0/1"]):
		return c, errSplit
	}
	return c, nil
}

// wgCore عميل WireGuard. انتقاله بين الخطوط لا يقطع ما بداخله: الخادم يعرف العميل بمفتاحه لا بعنوانه.
type wgCore struct {
	v   *vpnTun
	cfg wgConf
	n   *netStack
	dev *device.Device
	ev  chan tun.Event
	in  chan []byte

	mu   sync.Mutex
	out  *outer
	quit chan struct{} // إغلاق المقبس، ويتجدد مع كل Open
}

func newWG(v *vpnTun, text string) (*wgCore, error) {
	c, err := parseWG(text)
	if err != nil {
		return nil, err
	}
	w := &wgCore{v: v, cfg: c, ev: make(chan tun.Event, 1), in: make(chan []byte, 512), quit: make(chan struct{})}
	v.setDNS(c.dns)
	if w.n, err = newNetStack(v.ctx, c.mtu); err != nil {
		return nil, err
	}
	w.n.setAddr(c.addr)
	// بلا سجل: لا نكتب شيئاً عن مفاتيح المستخدم أو خادمه
	quiet := func(string, ...any) {}
	w.dev = device.NewDevice(w, wgBind{w}, &device.Logger{Verbosef: quiet, Errorf: quiet})
	set := fmt.Sprintf("private_key=%s\npublic_key=%s\nendpoint=vpn\nallowed_ip=0.0.0.0/0\npersistent_keepalive_interval=%d\n", c.priv, c.pub, c.keep)
	if c.psk != "" {
		set += "preshared_key=" + c.psk + "\n"
	}
	if err = w.dev.IpcSet(set); err == nil {
		err = w.dev.Up()
	}
	if err != nil {
		w.close()
		return nil, errConf
	}
	return w, nil
}

func (w *wgCore) dial(ctx context.Context, network, addr string) (net.Conn, error) {
	return w.n.dial(ctx, network, addr)
}
func (w *wgCore) close()          { w.dev.Close(); w.n.s.Destroy() }
func (w *wgCore) failure() string { return "" }

// since وقت آخر مصافحة ناجحة مع الخادم (ثوانٍ)، أو 0.
func (w *wgCore) since() int64 {
	s, err := w.dev.IpcGet()
	if err != nil {
		return 0
	}
	for _, x := range strings.Split(s, "\n") {
		if t, ok := strings.CutPrefix(x, "last_handshake_time_sec="); ok {
			n, _ := strconv.ParseInt(t, 10, 64)
			return n
		}
	}
	return 0
}

func (w *wgCore) via() []string {
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.out == nil {
		return nil
	}
	return []string{w.out.l.Info().Key}
}

func (w *wgCore) rotate() {
	w.mu.Lock()
	o := w.out
	w.out = nil
	w.mu.Unlock()
	if o != nil {
		w.v.avoidLine(o.l)
		o.close()
	}
}

// moved سقط الخط الحامل. نخبر الخادم بالخط الجديد فوراً، كي يكمل تنزيل جارٍ دون انتظار أن نرسل نحن.
func (w *wgCore) moved(o *outer) {
	w.drop(o)
	var k device.NoisePublicKey
	if w.v.ctx.Err() == nil && k.FromHex(w.cfg.pub) == nil {
		if p := w.dev.LookupPeer(k); p != nil {
			p.SendKeepalive()
		}
	}
}

func (w *wgCore) drop(o *outer) {
	o.close()
	w.mu.Lock()
	if w.out == o {
		w.out = nil
	}
	w.mu.Unlock()
}

func (w *wgCore) socket() (*outer, error) {
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.out != nil {
		return w.out, nil
	}
	select {
	case <-w.quit:
		return nil, net.ErrClosed
	default:
	}
	o, err := w.v.carry("udp", w.cfg.host, w.cfg.port, w.moved)
	if err != nil {
		return nil, err
	}
	w.out = o
	go o.packets(func(p []byte) {
		select {
		case w.in <- append([]byte(nil), p...):
		default: // امتلأ الصف: كما تفعل أي شبكة مزدحمة
		}
	})
	return o, nil
}

// ---- tun.Device: ما بين WireGuard ومكدسنا ----

func (w *wgCore) File() *os.File           { return nil }
func (w *wgCore) MTU() (int, error)        { return w.cfg.mtu, nil }
func (w *wgCore) Name() (string, error)    { return "vpn", nil }
func (w *wgCore) Events() <-chan tun.Event { return w.ev }
func (w *wgCore) BatchSize() int           { return 1 }

// Close يستدعيه جهاز WireGuard عند إغلاقه.
func (w *wgCore) Close() error { w.v.stop(); close(w.ev); return nil }

func (w *wgCore) Read(bufs [][]byte, sizes []int, off int) (int, error) {
	n := w.n.next(bufs[0][off:])
	if n == 0 {
		return 0, os.ErrClosed
	}
	sizes[0] = n
	return 1, nil
}

func (w *wgCore) Write(bufs [][]byte, off int) (int, error) {
	for _, b := range bufs {
		w.n.inject(b[off:])
	}
	return len(bufs), nil
}

// ---- conn.Bind: ما بين WireGuard والخطوط ----

// wgEnd الخادم. عنوانه ثابت، ونحن من يختار الخط.
type wgEnd struct{}

func (wgEnd) ClearSrc()           {}
func (wgEnd) SrcToString() string { return "" }
func (wgEnd) DstToString() string { return "vpn" }
func (wgEnd) DstToBytes() []byte  { return []byte("vpn") }
func (wgEnd) DstIP() netip.Addr   { return netip.IPv4Unspecified() }
func (wgEnd) SrcIP() netip.Addr   { return netip.IPv4Unspecified() }

// wgBind نوع مستقل لأن Close في tun.Device وconn.Bind باسم واحد ومعنيين.
type wgBind struct{ w *wgCore }

func (b wgBind) SetMark(uint32) error                        { return nil }
func (b wgBind) BatchSize() int                              { return 1 }
func (b wgBind) ParseEndpoint(string) (conn.Endpoint, error) { return wgEnd{}, nil }
func (b wgBind) Open(uint16) ([]conn.ReceiveFunc, uint16, error) {
	w := b.w
	w.mu.Lock()
	defer w.mu.Unlock()
	quit := make(chan struct{})
	w.quit = quit
	return []conn.ReceiveFunc{func(bufs [][]byte, sizes []int, eps []conn.Endpoint) (int, error) {
		select {
		case p := <-w.in:
			sizes[0], eps[0] = copy(bufs[0], p), wgEnd{}
			return 1, nil
		case <-quit:
			return 0, net.ErrClosed
		}
	}}, 1, nil
}
func (b wgBind) Close() error {
	w := b.w
	w.mu.Lock()
	o := w.out
	w.out = nil
	select {
	case <-w.quit:
	default:
		close(w.quit)
	}
	w.mu.Unlock()
	if o != nil {
		o.close()
	}
	return nil
}
func (b wgBind) Send(bufs [][]byte, _ conn.Endpoint) error {
	o, err := b.w.socket()
	if err != nil {
		return err
	}
	for _, p := range bufs {
		o.last.Store(nowMs())
		if _, err := o.c.Write(p); err != nil && !errors.Is(err, syscall.ECONNREFUSED) {
			b.w.drop(o) // الحزمة التالية تفتح مقبساً جديداً
			return err
		}
	}
	return nil
}
