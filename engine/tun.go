package engine

import (
	"errors"
	"io"
	"net"
	"net/netip"
	"os"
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
	"gvisor.dev/gvisor/pkg/waiter"
)

// VirtualDNS عنوان DNS الذي تراه التطبيقات؛ يجيب عنه المحرك من خوادم الخطوط نفسها.
const VirtualDNS = "10.111.222.2"

const (
	udpIdle    = 90 * time.Second
	copyBuffer = 32 << 10
)

type tunnel struct {
	e       *Engine
	dev     io.ReadWriteCloser
	s       *stack.Stack
	once    sync.Once
	dns     netip.Addr
	udpOpen atomic.Int32
}

// tunEndpoint يكتب الحزم مباشرة إلى TUN بدل صف وسيط قد يُسقط بعضها.
type tunEndpoint struct {
	*channel.Endpoint
	w io.Writer
}

func (t *tunEndpoint) WritePackets(ps stack.PacketBufferList) (int, tcpip.Error) {
	n := 0
	for _, p := range ps.AsSlice() {
		v := p.ToView()
		_, err := t.w.Write(v.AsSlice())
		v.Release()
		if err != nil {
			return n, &tcpip.ErrClosedForSend{}
		}
		n++
	}
	return n, nil
}

// StartTun يبدأ خدمة واجهة TUN من واصف ملف يملكه المحرك من الآن.
func (e *Engine) StartTun(fd, mtu int) error {
	if err := syscall.SetNonblock(fd, true); err != nil {
		return err
	}
	return e.startDevice(os.NewFile(uintptr(fd), "tun"), mtu)
}

func (e *Engine) startDevice(dev io.ReadWriteCloser, mtu int) error {
	e.StopTun()
	s := stack.New(stack.Options{
		NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol, udp.NewProtocol},
	})
	t := &tunnel{e: e, dev: dev, s: s, dns: netip.MustParseAddr(VirtualDNS)}
	sack := tcpip.TCPSACKEnabled(true)
	s.SetTransportProtocolOption(tcp.ProtocolNumber, &sack)
	rb := tcpip.TCPReceiveBufferSizeRangeOption{Min: 4 << 10, Default: 256 << 10, Max: 2 << 20}
	s.SetTransportProtocolOption(tcp.ProtocolNumber, &rb)
	sb := tcpip.TCPSendBufferSizeRangeOption{Min: 4 << 10, Default: 256 << 10, Max: 2 << 20}
	s.SetTransportProtocolOption(tcp.ProtocolNumber, &sb)

	// TUN محلي لا يفقد الحزم؛ انتظار الإغلاق الطويل يعطل إعادة استخدام المنافذ
	tw := tcpip.TCPTimeWaitTimeoutOption(500 * time.Millisecond)
	s.SetTransportProtocolOption(tcp.ProtocolNumber, &tw)

	ch := channel.New(1, uint32(mtu), "")
	ch.LinkEPCapabilities |= stack.CapabilityRXChecksumOffload // الحزم من نواة الجهاز نفسه
	for _, err := range []tcpip.Error{
		s.CreateNIC(1, &tunEndpoint{ch, dev}),
		s.SetPromiscuousMode(1, true),
		s.SetSpoofing(1, true),
	} {
		if err != nil {
			s.Destroy()
			dev.Close()
			return errors.New(err.String())
		}
	}
	s.SetRouteTable([]tcpip.Route{{Destination: header.IPv4EmptySubnet, NIC: 1}})
	s.SetTransportProtocolHandler(tcp.ProtocolNumber, tcp.NewForwarder(s, 0, 4096, t.onTCP).HandlePacket)
	s.SetTransportProtocolHandler(udp.ProtocolNumber, udp.NewForwarder(s, t.onUDP).HandlePacket)

	e.tunMu.Lock()
	e.tun = t
	e.tunMu.Unlock()
	e.wakeAll()
	go t.readLoop(ch, mtu)
	return nil
}

func (t *tunnel) readLoop(ch *channel.Endpoint, mtu int) {
	b := make([]byte, mtu+64)
	for {
		n, err := t.dev.Read(b)
		if err != nil {
			t.e.tunMu.Lock()
			died := t.e.tun == t // لم يوقفه أحد: زال النفق من تحتنا
			t.e.tunMu.Unlock()
			t.e.stop(t)
			if died {
				t.e.host.Event("tunnel", "", "")
			}
			return
		}
		// IPv4 وTCP/UDP فقط. لا نجيب عن ICMP بدل الخادم الحقيقي، فذلك قياس مزيف.
		if n < 20 || b[0]>>4 != 4 || (b[9] != 6 && b[9] != 17) {
			continue
		}
		if dst, ok := udpDst(b[:n]); ok && t.e.quicUnclear(dst) {
			t.dev.Write(unreachable(b[:n]))
			continue
		}
		p := stack.NewPacketBuffer(stack.PacketBufferOptions{Payload: buffer.MakeWithData(b[:n])})
		ch.InjectInbound(header.IPv4ProtocolNumber, p)
		p.DecRef()
	}
}

// StopTun يوقف النفق ويغلق اتصالاته؛ تبقى مراقبة الخطوط.
func (e *Engine) StopTun() {
	e.tunMu.Lock()
	t := e.tun
	e.tunMu.Unlock()
	if t != nil {
		e.stop(t)
	}
}

func (e *Engine) stop(t *tunnel) {
	e.tunMu.Lock()
	if e.tun == t {
		e.tun = nil
	}
	e.tunMu.Unlock()
	t.once.Do(func() {
		t.dev.Close()
		for _, l := range e.every() {
			l.dropFlows()
		}
		t.s.Destroy()
	})
}

func (t *tunnel) owner(proto int, src, dst netip.AddrPort) int {
	return t.e.host.Owner(proto, src.Addr().String(), int(src.Port()), dst.Addr().String(), int(dst.Port()))
}

// ---- TCP ----

type tcpFlow struct {
	t    *tunnel
	uid  int
	dst  netip.AddrPort
	host string
	app  *gonet.TCPConn
	ep   tcpip.Endpoint
	up   net.Conn
	last atomic.Int64
	born int64
}

func (f *tcpFlow) route() route { return f.t.e.ruleFor(f.uid, f.dst.Addr(), f.host) }
func (f *tcpFlow) linkDown()    { f.ep.Abort(); f.up.Close() }

// busy نشط خلال آخر ثانيتين؛ الاتصالات الخاملة لا تؤثر في التوزيع.
func (f *tcpFlow) busy(now int64) bool { return now-f.last.Load() < 2000 || now-f.born < 2000 }

func (t *tunnel) onTCP(r *tcp.ForwarderRequest) {
	id := r.ID()
	dst, src := id.Local, id.Remote
	uid := t.owner(6, src, dst)
	var up net.Conn
	var l *Link
	isDNS := dst.Addr() == t.dns
	// مع قواعد المواقع نقبل اتصال التطبيق أولاً لنعرف الموقع، ثم نختار الخط
	peek := !isDNS && (dst.Port() == 443 || dst.Port() == 80) && len(t.e.config().Sites) > 0
	host := ""
	if isDNS {
		if dst.Port() != 53 {
			r.Complete(true)
			return
		}
	} else if !peek {
		var err error
		if up, l, err = t.e.connect(t.e.ctx, t.e.ruleFor(uid, dst.Addr(), ""), "tcp", dst.String(), int(dst.Port())); err != nil {
			r.Complete(true)
			return
		}
	}
	var wq waiter.Queue
	ep, terr := r.CreateEndpoint(&wq)
	if terr != nil {
		r.Complete(true)
		if up != nil {
			up.Close()
		}
		return
	}
	r.Complete(false)
	app := gonet.NewTCPConn(&wq, ep)
	if isDNS {
		defer app.Close()
		for {
			app.SetReadDeadline(time.Now().Add(20 * time.Second))
			q, err := readFrame(app)
			if err != nil {
				return
			}
			a := t.e.resolve(q, uid, true)
			if a == nil || writeFrame(app, a) != nil {
				return
			}
		}
	}
	var from net.Conn = app
	if peek {
		name, p, err := peekName(app)
		if err != nil {
			app.Close()
			return
		}
		host, from = name, p
		if up, l, err = t.e.connect(t.e.ctx, t.e.ruleFor(uid, dst.Addr(), host), "tcp", dst.String(), int(dst.Port())); err != nil {
			ep.Abort()
			return
		}
	}
	f := &tcpFlow{t: t, uid: uid, dst: dst, host: host, app: app, ep: ep, up: up, born: nowMs()}
	if !l.add(f) {
		f.linkDown()
		return
	}
	defer l.remove(f)
	cnt := t.e.appCounter(uid)
	done := make(chan struct{})
	go func() { f.pipe(up, from, cnt); close(done) }()
	f.pipe(app, up, cnt)
	<-done
	app.Close()
	up.Close()
}

var bufs = sync.Pool{New: func() any { b := make([]byte, copyBuffer); return &b }}

// pipe ينقل اتجاهاً واحداً ويمرر نهاية الإرسال؛ وبعدها يمهل الاتجاه الآخر ليكمل.
func (f *tcpFlow) pipe(dst, src net.Conn, cnt *atomic.Int64) {
	bp := bufs.Get().(*[]byte)
	defer bufs.Put(bp)
	b := *bp
	for {
		n, err := src.Read(b)
		if n > 0 {
			f.last.Store(nowMs())
			cnt.Add(int64(n))
			if _, werr := dst.Write(b[:n]); werr != nil {
				src.Close()
				dst.Close()
				return
			}
		}
		if err == io.EOF {
			if w, ok := dst.(interface{ CloseWrite() error }); ok {
				w.CloseWrite()
			}
			return
		}
		if err != nil {
			f.ep.Abort() // خطأ حقيقي: أبلغ التطبيق بـ RST لا بنهاية تبدو سليمة
			f.up.Close()
			return
		}
	}
}

// ---- UDP ----

type udpFlow struct {
	t    *tunnel
	app  *gonet.UDPConn
	uid  int
	dst  netip.AddrPort
	last atomic.Int64
	mu   sync.Mutex
	up   net.Conn
	l    *Link
	shut bool
}

func (f *udpFlow) route() route        { return f.t.e.ruleFor(f.uid, f.dst.Addr(), "") }
func (f *udpFlow) busy(now int64) bool { return now-f.last.Load() < 2000 }

// linkDown لا ينهي الجلسة: الحزمة التالية تُرسل من خط آخر، وبروتوكولات مثل QUIC قد تتابع دون انقطاع.
func (f *udpFlow) linkDown() {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.up != nil {
		f.up.Close()
		go f.l.remove(f) // dropFlows قد يكون ممسكاً بالقائمة
		f.up, f.l = nil, nil
	}
}

func (f *udpFlow) close() {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.shut {
		return
	}
	f.shut = true
	if f.up != nil {
		f.up.Close()
		f.l.remove(f)
	}
	f.app.Close()
}

func (f *udpFlow) upstream() (net.Conn, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.shut {
		return nil, net.ErrClosed
	}
	if f.up != nil {
		return f.up, nil
	}
	l, err := f.t.e.pick(f.route(), true, int(f.dst.Port()), nil)
	if err != nil {
		return nil, err
	}
	raw, err := f.t.e.open(f.t.e.ctx, l, "udp", f.dst.String())
	if err != nil {
		l.wake()
		return nil, err
	}
	c := &counted{raw, l}
	if !l.add(f) {
		c.Close()
		return nil, errNoLink
	}
	f.up, f.l = c, l
	go f.replies(c)
	return c, nil
}

func (f *udpFlow) replies(c net.Conn) {
	b := make([]byte, 65535)
	cnt := f.t.e.appCounter(f.uid)
	for {
		n, err := c.Read(b)
		if err != nil {
			if errors.Is(err, syscall.ECONNREFUSED) {
				continue
			}
			return
		}
		f.last.Store(nowMs())
		cnt.Add(int64(n))
		if _, err := f.app.Write(b[:n]); err != nil {
			f.close()
			return
		}
	}
}

func (t *tunnel) onUDP(r *udp.ForwarderRequest) bool {
	id := r.ID()
	dst, src := id.Local, id.Remote
	if t.udpOpen.Load() > 4096 || dst.Addr().IsMulticast() || dst.Addr() == netip.AddrFrom4([4]byte{255, 255, 255, 255}) {
		return true
	}
	var wq waiter.Queue
	ep, terr := r.CreateEndpoint(&wq)
	if terr != nil {
		return true
	}
	app := gonet.NewUDPConn(&wq, ep)
	t.udpOpen.Add(1)
	go func() {
		defer t.udpOpen.Add(-1)
		uid := t.owner(17, src, dst)
		if dst.Addr() == t.dns {
			t.serveDNS(app, uid, dst.Port())
			return
		}
		f := &udpFlow{t: t, app: app, uid: uid, dst: dst}
		defer f.close()
		f.last.Store(nowMs())
		cnt := t.e.appCounter(uid)
		b := make([]byte, 65535)
		for {
			app.SetReadDeadline(time.Now().Add(udpIdle))
			n, err := app.Read(b)
			if err != nil {
				var ne net.Error
				if errors.As(err, &ne) && ne.Timeout() && nowMs()-f.last.Load() < udpIdle.Milliseconds() {
					continue // ما زال يستقبل
				}
				return
			}
			f.last.Store(nowMs())
			up, err := f.upstream()
			if err != nil {
				if errors.Is(err, errBlocked) || errors.Is(err, net.ErrClosed) {
					return
				}
				continue // UDP: التطبيق يعيد الإرسال
			}
			cnt.Add(int64(n))
			if _, err := up.Write(b[:n]); err != nil && !errors.Is(err, syscall.ECONNREFUSED) {
				f.linkDown() // المقبس لم يعد صالحاً؛ الحزمة التالية تختار خطاً من جديد
			}
		}
	}()
	return true
}

func (t *tunnel) serveDNS(app *gonet.UDPConn, uid int, port uint16) {
	defer app.Close()
	if port != 53 {
		return
	}
	for {
		b := make([]byte, 4096)
		app.SetReadDeadline(time.Now().Add(10 * time.Second))
		n, err := app.Read(b)
		if err != nil {
			return
		}
		go func() {
			if a := t.e.resolve(b[:n], uid, false); a != nil {
				app.Write(a)
			}
		}()
	}
}
