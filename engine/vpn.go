package engine

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"gvisor.dev/gvisor/pkg/buffer"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"
)

// VPNKey مفتاح الخط الافتراضي: خادم VPN من إعداد المستخدم، يصل إليه المحرك من الخطوط الحقيقية.
// لا يُختار تلقائياً أبداً، ومن اختاره لا يخرج من غيره إذا سقط.
const VPNKey = "vpn"

// 1280 تمر من كل شبكة بعد إضافة ترويسة النفق دون تجزئة.
const vpnMTU = 1280

// أخطاء ملف الإعداد. نصوصها رموز تترجمها الواجهة.
var (
	errConf  = errors.New("conf")  // ليس إعداداً صالحاً
	errKind  = errors.New("kind")  // نوع معروف لا ندعمه
	errV4    = errors.New("ipv4")  // لا عنوان IPv4 فيه
	errSplit = errors.New("split") // لا يمرر كل الإنترنت
	errFiles = errors.New("files") // يشير إلى ملفات أخرى غير مضمنة
)

// vpnCore بروتوكول واحد: WireGuard أو OpenVPN أو Shadowsocks.
type vpnCore interface {
	dial(ctx context.Context, network, addr string) (net.Conn, error)
	close()
	rotate()         // لا يجيب من الخط الحالي: جرّب غيره
	via() []string   // مفاتيح الخطوط التي تحمله الآن
	since() int64    // آخر مصافحة ناجحة (ثوانٍ)، أو 0
	failure() string // سبب لا تنفع معه الإعادة (auth)، أو فارغ
}

type vpnTun struct {
	e    *Engine
	l    *Link
	text string
	core vpnCore
	ctx  context.Context
	stop context.CancelFunc
	once sync.Once

	mu    sync.Mutex
	avoid *Link // آخر خط لم يمر منه النفق، وقد يكون مزوده يحجب هذا البروتوكول
	ips   map[string]string
}

// VPNInfo ما يلزم الواجهة من ملف الإعداد، دون أسراره.
type VPNInfo struct {
	Kind string `json:"kind"` // wireguard | openvpn | shadowsocks
	Host string `json:"host"`
	Name string `json:"name"`
	Auth bool   `json:"auth"` // يحتاج اسم مستخدم وكلمة مرور
}

func vpnKind(text string) string {
	t := strings.ToLower(strings.TrimSpace(strings.TrimPrefix(text, "\ufeff")))
	for _, x := range []string{"vless://", "vmess://", "trojan://", "vpn://", "ssconf://", "hysteria2://", "hy2://", "tuic://"} {
		if strings.HasPrefix(t, x) {
			return "other"
		}
	}
	switch {
	case strings.HasPrefix(t, "ss://"):
		return "shadowsocks"
	case strings.Contains(t, "[interface]"):
		return "wireguard"
	case strings.Contains(t, "remote "), strings.Contains(t, "remote\t"):
		return "openvpn"
	}
	return ""
}

// CheckVPN يتحقق من إعداد دون استخدامه.
func CheckVPN(text string) (i VPNInfo, err error) {
	i.Kind = vpnKind(text)
	switch i.Kind {
	case "wireguard":
		var c wgConf
		c, err = parseWG(text)
		i.Host = c.host
	case "shadowsocks":
		var c ssConf
		c, err = parseSS(text)
		i.Host, i.Name = c.host, c.name
	case "openvpn":
		var c *ovConf
		if c, err = parseOV(text); err == nil {
			i.Host, i.Auth = c.remotes[0].host, c.needAuth && c.user == ""
		}
	case "other":
		err = errKind
	default:
		err = errConf
	}
	return
}

func (e *Engine) newVPN(text string) (*vpnTun, error) {
	v := &vpnTun{e: e, text: text, ips: map[string]string{}}
	v.ctx, v.stop = context.WithCancel(e.ctx)
	v.l = newLink(LinkInfo{ID: -1, Key: VPNKey, Name: "VPN", Validated: true})
	v.l.vpn = v
	var err error
	switch vpnKind(text) {
	case "wireguard":
		v.core, err = newWG(v, text)
	case "shadowsocks":
		v.core, err = newSS(v, text)
	case "openvpn":
		v.core, err = newOV(v, text)
	default:
		err = errConf
	}
	if err != nil {
		v.stop()
		return nil, err
	}
	return v, nil
}

func (v *vpnTun) close() {
	v.once.Do(func() {
		v.stop()
		v.l.mu.Lock()
		v.l.gone = true
		v.l.mu.Unlock()
		close(v.l.stop)
		v.l.dropFlows()
		v.core.close()
		v.e.doh.forget(v.l)
	})
}

func (v *vpnTun) setDNS(s []string) { v.l.mu.Lock(); v.l.info.DNS = s; v.l.mu.Unlock() }

func (v *vpnTun) avoidLine(l *Link) {
	v.mu.Lock()
	v.avoid = l
	clear(v.ips) // قد يكون عنوان الخادم نفسه تغير
	v.mu.Unlock()
}

// line الخط الذي يحمل النفق: كأي اتصال جديد، مع تجنب ما لم يمر منه إن وُجد غيره.
func (v *vpnTun) line(udp bool) (*Link, error) {
	v.mu.Lock()
	a := v.avoid
	v.mu.Unlock()
	if l, err := v.e.pick(route{}, udp, 443, map[*Link]bool{a: true}); err == nil {
		return l, nil
	}
	return v.e.pick(route{}, udp, 443, nil)
}

// ip عنوان الخادم، يُسأل عنه من الخط l.
func (v *vpnTun) ip(ctx context.Context, l *Link, host string) (string, error) {
	if net.ParseIP(host) != nil {
		return host, nil
	}
	v.mu.Lock()
	s := v.ips[host]
	v.mu.Unlock()
	if s != "" {
		return s, nil
	}
	ips, err := v.e.resolver(l).LookupNetIP(ctx, "ip4", host)
	if err != nil || len(ips) == 0 {
		l.wake()
		return "", errNoLink
	}
	s = ips[0].Unmap().String()
	v.mu.Lock()
	v.ips[host] = s
	v.mu.Unlock()
	return s, nil
}

// outer اتصال النفق بخادمه على خط حقيقي. اتصال كغيره: يُغلق إذا سقط الخط أو خالف الإعدادات.
type outer struct {
	c    net.Conn
	l    *Link
	down func(*outer)
	last atomic.Int64
}

func (o *outer) route() route        { return route{} }
func (o *outer) busy(now int64) bool { return now-o.last.Load() < 2000 }
func (o *outer) linkDown() {
	o.c.Close()
	if o.down != nil {
		go o.down(o)
	}
}
func (o *outer) close() { o.c.Close(); o.l.remove(o) }

func (v *vpnTun) carry(network, host, port string, down func(*outer)) (*outer, error) {
	l, err := v.line(network == "udp")
	if err != nil {
		return nil, err
	}
	ctx, cancel := context.WithTimeout(v.ctx, 5*time.Second)
	defer cancel()
	ip, err := v.ip(ctx, l, host)
	if err != nil {
		return nil, err
	}
	c, err := v.e.open(ctx, l, network, net.JoinHostPort(ip, port))
	if err != nil {
		l.wake()
		v.avoidLine(l)
		return nil, err
	}
	return v.hold(&counted{c, l}, l, down)
}

func (v *vpnTun) hold(c net.Conn, l *Link, down func(*outer)) (*outer, error) {
	o := &outer{c: c, l: l, down: down}
	o.last.Store(nowMs())
	if !l.add(o) {
		c.Close()
		return nil, errNoLink
	}
	return o, nil
}

// packets يقرأ حزم UDP حتى إغلاق المقبس.
func (o *outer) packets(f func([]byte)) {
	b := make([]byte, 4096)
	for {
		n, err := o.c.Read(b)
		if errors.Is(err, syscall.ECONNREFUSED) {
			time.Sleep(50 * time.Millisecond)
			continue
		}
		if err != nil {
			return
		}
		o.last.Store(nowMs())
		f(b[:n])
	}
}

// ---- مكدس TCP/IP لما بداخل النفق (WireGuard وOpenVPN) ----

// noRACK كشف الفقد RACK في gVisor يبطئ الاستعادة بعد انقطاع إلى حزمتين كل عدة ثوانٍ (gvisor#9707).
// بدونه يعود SACK المعتاد خلال رحلة أو اثنتين.
func noRACK(s *stack.Stack) {
	r := tcpip.TCPRecovery(0)
	s.SetTransportProtocolOption(tcp.ProtocolNumber, &r)
}

type netStack struct {
	s    *stack.Stack
	ch   *channel.Endpoint
	ctx  context.Context
	mu   sync.Mutex
	addr netip.Addr
}

func newNetStack(ctx context.Context, mtu int) (*netStack, error) {
	n := &netStack{ctx: ctx, ch: channel.New(1024, uint32(mtu), ""), s: stack.New(stack.Options{
		NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol, udp.NewProtocol},
	})}
	sack, tune := tcpip.TCPSACKEnabled(true), tcpip.TCPModerateReceiveBufferOption(true)
	n.s.SetTransportProtocolOption(tcp.ProtocolNumber, &sack)
	n.s.SetTransportProtocolOption(tcp.ProtocolNumber, &tune)
	noRACK(n.s)
	rb := tcpip.TCPReceiveBufferSizeRangeOption{Min: 4 << 10, Default: 1 << 20, Max: 4 << 20}
	n.s.SetTransportProtocolOption(tcp.ProtocolNumber, &rb)
	sb := tcpip.TCPSendBufferSizeRangeOption{Min: 4 << 10, Default: 512 << 10, Max: 4 << 20}
	n.s.SetTransportProtocolOption(tcp.ProtocolNumber, &sb)
	if err := n.s.CreateNIC(1, n.ch); err != nil {
		n.s.Destroy()
		return nil, errors.New(err.String())
	}
	n.s.SetRouteTable([]tcpip.Route{{Destination: header.IPv4EmptySubnet, NIC: 1}})
	return n, nil
}

// setAddr عنواننا داخل النفق. إذا بقي نفسه بعد إعادة الاتصال تكمل الاتصالات المفتوحة.
func (n *netStack) setAddr(a netip.Addr) (changed bool) {
	n.mu.Lock()
	defer n.mu.Unlock()
	if a == n.addr {
		return false
	}
	if changed = n.addr.IsValid(); changed {
		n.s.RemoveAddress(1, tcpip.AddrFrom4(n.addr.As4()))
	}
	n.s.AddProtocolAddress(1, tcpip.ProtocolAddress{Protocol: ipv4.ProtocolNumber, AddressWithPrefix: netip.PrefixFrom(a, 32)}, stack.AddressProperties{})
	n.addr = a
	return
}

// next الحزمة التالية الخارجة، أو 0 عند الإغلاق.
func (n *netStack) next(b []byte) int {
	p := n.ch.ReadContext(n.ctx)
	if p == nil {
		return 0
	}
	w := p.ToView()
	k := copy(b, w.AsSlice())
	w.Release()
	p.DecRef()
	return k
}

func (n *netStack) inject(b []byte) {
	if len(b) < 20 || b[0]>>4 != 4 {
		return
	}
	p := stack.NewPacketBuffer(stack.PacketBufferOptions{Payload: buffer.MakeWithData(b)})
	n.ch.InjectInbound(header.IPv4ProtocolNumber, p)
	p.DecRef()
}

func (n *netStack) dial(ctx context.Context, network, addr string) (net.Conn, error) {
	a, err := netip.ParseAddrPort(addr)
	if err != nil || !a.Addr().Is4() {
		return nil, errNoLink
	}
	if n.ctx.Err() != nil {
		return nil, net.ErrClosed
	}
	to := tcpip.FullAddress{NIC: 1, Addr: tcpip.AddrFrom4(a.Addr().As4()), Port: a.Port()}
	if strings.HasPrefix(network, "udp") {
		c, err := gonet.DialUDP(n.s, nil, &to, ipv4.ProtocolNumber)
		if err != nil {
			return nil, err
		}
		return c, nil
	}
	c, err := gonet.DialContextTCP(ctx, n.s, to, ipv4.ProtocolNumber)
	if err != nil {
		if strings.Contains(err.Error(), "refused") {
			return nil, syscall.ECONNREFUSED
		}
		return nil, err
	}
	return c, nil
}

// ---- الربط بالمحرك ----

// open يفتح اتصالاً من خط، حقيقياً كان أو النفق.
func (e *Engine) open(ctx context.Context, l *Link, network, addr string) (net.Conn, error) {
	if l.vpn != nil {
		return l.vpn.core.dial(ctx, network, addr)
	}
	return e.dial(ctx, l, network, addr)
}

func (e *Engine) currentVPN() *vpnTun { e.mu.RLock(); defer e.mu.RUnlock(); return e.vpn }

// every الخطوط الحقيقية ومعها النفق إن وُجد.
func (e *Engine) every() []*Link {
	r := e.all()
	if v := e.currentVPN(); v != nil {
		r = append(r, v.l)
	}
	return r
}

// setVPN يشغّل النفق أو يبدله أو يوقفه (نص فارغ).
func (e *Engine) setVPN(text string) {
	e.vpnMu.Lock()
	defer e.vpnMu.Unlock()
	old := e.currentVPN()
	if (old == nil && text == "") || (old != nil && old.text == text) {
		return
	}
	e.mu.Lock()
	e.vpn = nil
	e.mu.Unlock()
	if old != nil {
		old.close()
	}
	if text == "" {
		return
	}
	v, err := e.newVPN(text)
	if err != nil {
		return // لا نفق: قواعد VPN تمنع ولا تكشف
	}
	e.mu.Lock()
	e.vpn = v
	e.mu.Unlock()
	go e.probeLoop(v.l)
}

type VPNSnap struct {
	LinkSnap
	Via   []string `json:"via"`   // مفاتيح الخطوط الحقيقية التي تحمله الآن
	Since int64    `json:"since"` // آخر مصافحة، ثوانٍ منذ 1970، أو 0
	Err   string   `json:"err"`
}

type VPNTest struct {
	IP      string  `json:"ip"`
	Country string  `json:"country"`
	Ping    float64 `json:"ping"`
}

// TestVPN يتصل فعلاً بالخادم ويقرأ العنوان والدولة من خارجه. يجرب خطاً ثانياً إذا لم يمر من الأول.
func (e *Engine) TestVPN(text string) (r VPNTest, err error) {
	v := e.currentVPN()
	if v == nil || v.text != text {
		// لا نفقان بالمفتاح نفسه معاً: الخادم يجيب آخرهما فقط
		if v, err = e.newVPN(text); err != nil {
			return
		}
		defer v.close()
	}
	for range 3 {
		if ms, _, ok := e.probeAny(v.l, 7*time.Second); ok {
			r.Ping = ms
			if ms, _, ok = e.probeAny(v.l, 3*time.Second); ok { // دون زمن المصافحة
				r.Ping = ms
			}
			if e.ipURL != "" {
				e.fetchIP(v.l)
			}
			v.l.mu.Lock()
			r.IP, r.Country = v.l.publicIP, v.l.country
			v.l.mu.Unlock()
			return r, nil
		}
		if f := v.core.failure(); f != "" {
			return r, errors.New(f)
		}
		v.core.rotate()
	}
	if v.core.since() == 0 {
		return r, errors.New("handshake")
	}
	return r, errors.New("net")
}
