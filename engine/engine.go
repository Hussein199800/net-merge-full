// Package engine محرك روافد: يستقبل حركة الجهاز من واجهة TUN، ويعيد فتح كل اتصال
// من خط الإنترنت المناسب، ويراقب الخطوط ويحوّل عنها عند سقوطها. مستقل عن أي واجهة.
package engine

import (
	"context"
	"crypto/tls"
	"encoding/json"
	"errors"
	"maps"
	"net"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
)

var (
	errBind    = errors.New("cannot bind socket to link")
	errNoLink  = errors.New("no usable link")
	errBlocked = errors.New("blocked by app rule")
	errWait    = errors.New("chosen link is still up")
)

// Host ما تقدمه المنصة للمحرك.
type Host interface {
	// Bind يربط مقبساً بخط محدد قبل اتصاله.
	Bind(link int64, fd int) bool
	// Owner معرّف التطبيق صاحب الاتصال، أو -1.
	Owner(proto int, srcIP string, srcPort int, dstIP string, dstPort int) int
	// Event تغير مهم: up | down | weak | recovered، أو tunnel إذا زال النفق فجأة.
	Event(kind, linkKey, linkName string)
}

// Config إعدادات التوزيع.
type Config struct {
	Mode  string         `json:"mode"`  // balanced | speed | stability | gaming | saver
	Rules map[int]string `json:"rules"` // معرّف التطبيق → auto | ping | nometered | مفتاح خط
	// Exit خط واحد يخرج منه كل شيء فيظهر عنوانه العام للمواقع. فارغ = كل الخطوط.
	Exit   string            `json:"exit"`
	Strict bool              `json:"strict"` // لا تستخدم عنواناً آخر إذا انقطع الخط المحدد في Exit أو Sites
	Sites  map[string]string `json:"sites"`  // نطاق (وما تحته) → مفتاح خط
	// LowPower يباعد فحص الخطوط الخاملة. الانقطاع أثناء الاستخدام يُكتشف بالسرعة نفسها.
	LowPower bool      `json:"lowPower"`
	DNS      DNSConfig `json:"dns"`
	VPN      string    `json:"vpn"` // إعداد WireGuard أو OpenVPN أو مفتاح ss://، أو فارغ. المفتاح vpn في Exit وRules وSites يشير إليه
}

type dialFunc func(ctx context.Context, l *Link, network, addr string) (net.Conn, error)

type Engine struct {
	host Host
	dial dialFunc // يُستبدل في الاختبارات

	mu     sync.RWMutex
	links  map[int64]*Link
	cfg    Config
	vpn    *vpnTun
	sticky int64 // الخط الأساسي في وضع الاستقرار

	active atomic.Bool // الواجهة مفتوحة: قياس أسرع
	ctx    context.Context
	cancel context.CancelFunc

	pickMu sync.Mutex
	vpnMu  sync.Mutex // تبديل النفق واحداً واحداً
	tunMu  sync.Mutex
	tun    *tunnel

	names   nameCache
	tickNow chan struct{}
	doh     dohPool
	dohTLS  *tls.Config // للاختبارات

	appMu sync.Mutex
	apps  map[int]*atomic.Int64

	probeTargets []string
	ipURL        string
}

func New(h Host) *Engine {
	ctx, cancel := context.WithCancel(context.Background())
	e := &Engine{host: h, links: map[int64]*Link{}, cfg: Config{Mode: "balanced"}, ctx: ctx, cancel: cancel,
		tickNow: make(chan struct{}, 1), apps: map[int]*atomic.Int64{}, probeTargets: []string{"1.1.1.1:443", "8.8.8.8:443", "9.9.9.9:443"}, ipURL: "https://1.1.1.1/cdn-cgi/trace"}
	e.dial = func(ctx context.Context, l *Link, network, addr string) (net.Conn, error) {
		d := net.Dialer{Control: controlFor(h, l.Info().ID), KeepAlive: 2 * time.Minute}
		return d.DialContext(ctx, network, addr)
	}
	go e.tickLoop()
	return e
}

// Close يوقف كل شيء نهائياً.
func (e *Engine) Close() {
	e.StopTun()
	e.setVPN("")
	e.cancel()
	e.SetLinks(nil)
}

func (e *Engine) SetActive(a bool) {
	e.active.Store(a)
	if a {
		e.wakeAll()
	}
}

func (e *Engine) SetConfig(c Config) {
	e.mu.Lock()
	old := e.cfg
	e.cfg = c
	e.mu.Unlock()
	e.setVPN(c.VPN)
	if old.VPN != c.VPN || old.Exit != c.Exit || old.Strict != c.Strict || old.Mode != c.Mode || !maps.Equal(old.Sites, c.Sites) || !maps.Equal(old.Rules, c.Rules) {
		e.reroute()
	}
}

func (e *Engine) config() Config { e.mu.RLock(); defer e.mu.RUnlock(); return e.cfg }

func (e *Engine) all() []*Link {
	e.mu.RLock()
	defer e.mu.RUnlock()
	r := make([]*Link, 0, len(e.links))
	for _, l := range e.links {
		r = append(r, l)
	}
	return r
}

// SetLinks يحدّث قائمة الخطوط: يضيف الجديد ويزيل الغائب ويغلق اتصالاته فوراً.
func (e *Engine) SetLinks(in []LinkInfo) {
	var gone, off []*Link
	e.mu.Lock()
	seen := map[int64]bool{}
	for _, i := range in {
		seen[i.ID] = true
		if l := e.links[i.ID]; l != nil {
			l.mu.Lock()
			if i.Disabled && !l.info.Disabled {
				off = append(off, l)
			}
			if l.info.Validated && !i.Validated {
				l.wake() // النظام نفسه يشك في إنترنت هذه الشبكة
			}
			l.info = i
			l.mu.Unlock()
			continue
		}
		l := newLink(i)
		e.links[i.ID] = l
		go e.probeLoop(l)
	}
	for id, l := range e.links {
		if !seen[id] {
			delete(e.links, id)
			gone = append(gone, l)
		}
	}
	e.mu.Unlock()
	for _, l := range off {
		l.dropFlows()
	}
	for _, l := range gone {
		l.mu.Lock()
		l.gone = true
		l.mu.Unlock()
		close(l.stop)
		if l.st() == stUp {
			e.event("down", l)
		}
		l.dropFlows()
		e.doh.forget(l)
	}
}

func (e *Engine) event(kind string, l *Link) {
	i := l.Info()
	go e.host.Event(kind, i.Key, i.Name)
}

func (e *Engine) running() bool { e.tunMu.Lock(); defer e.tunMu.Unlock(); return e.tun != nil }

func (e *Engine) wakeAll() {
	for _, l := range e.every() {
		l.wake()
	}
	select {
	case e.tickNow <- struct{}{}:
	default:
	}
}

func (e *Engine) tickLoop() {
	last := time.Now()
	for {
		d := time.Second
		if !e.active.Load() {
			if d = 3 * time.Second; !e.running() {
				d = time.Minute
			}
		}
		select {
		case <-e.ctx.Done():
			return
		case <-time.After(d):
		case <-e.tickNow:
			if time.Since(last) < 500*time.Millisecond {
				continue
			}
		}
		now := time.Now()
		for _, l := range e.every() {
			if l.tick(now.Sub(last).Seconds()) {
				l.wake()
			}
		}
		last = now
	}
}

// connect يفتح اتصالاً من أفضل خط، ويجرب التالي إذا تأخر الأول 1.5 ثانية أو فشل.
func (e *Engine) connect(ctx context.Context, rule route, network, addr string, port int) (net.Conn, *Link, error) {
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	type res struct {
		c   net.Conn
		l   *Link
		err error
	}
	ch := make(chan res, 8)
	tried := map[*Link]bool{}
	pending := 0
	var last error = errNoLink
	launch := func() bool {
		e.pickMu.Lock() // اتصالات تُفتح في اللحظة نفسها ترى بعضها فلا تختار كلها خطاً واحداً
		l, err := e.pick(rule, false, port, tried)
		if err == nil {
			l.opening.Add(1)
		}
		e.pickMu.Unlock()
		if err != nil {
			if len(tried) == 0 {
				last = err
			}
			return false
		}
		tried[l] = true
		pending++
		go func() {
			c, err := e.open(ctx, l, network, addr)
			time.AfterFunc(50*time.Millisecond, func() { l.opening.Add(-1) })
			ch <- res{c, l, err}
		}()
		return true
	}
	if !launch() {
		return nil, nil, last
	}
	t := time.NewTimer(700 * time.Millisecond)
	defer t.Stop()
	early := true
	for pending > 0 {
		select {
		case <-t.C:
			for l := range tried {
				l.wake() // تأخر الاتصال قد يعني خطاً ميتاً: افحصه الآن
			}
			if early {
				early = false
				t.Reset(800 * time.Millisecond)
				continue
			}
			launch()
			t.Reset(500 * time.Millisecond) // نعيد السؤال: قد يُعلن سقوط الخط المختار أثناء الانتظار
		case r := <-ch:
			pending--
			if r.err == nil {
				if n := pending; n > 0 { // أغلق الخاسر إن وصل لاحقاً
					go func() {
						for ; n > 0; n-- {
							if x := <-ch; x.c != nil {
								x.c.Close()
							}
						}
					}()
				}
				return &counted{r.c, r.l}, r.l, nil
			}
			last = r.err
			if errors.Is(r.err, syscall.ECONNREFUSED) {
				continue // الموقع نفسه رفض، وليس الخط
			}
			r.l.wake()
			launch()
		}
	}
	return nil, nil, last
}

func (e *Engine) appCounter(uid int) *atomic.Int64 {
	e.appMu.Lock()
	defer e.appMu.Unlock()
	c := e.apps[uid]
	if c == nil {
		c = &atomic.Int64{}
		e.apps[uid] = c
	}
	return c
}

type LinkSnap struct {
	ID       int64   `json:"id"`
	Key      string  `json:"key"`
	Name     string  `json:"name"`
	State    string  `json:"state"` // unknown | up | down
	Rx       int64   `json:"rx"`
	Tx       int64   `json:"tx"`
	RxRate   float64 `json:"rxRate"`
	TxRate   float64 `json:"txRate"`
	Measured bool    `json:"measured"`
	Ping     float64 `json:"ping"`
	Jitter   float64 `json:"jitter"`
	Loss     float64 `json:"loss"`
	Weak     bool    `json:"weak"`
	Flows    int     `json:"flows"`
	IP       string  `json:"ip"`
	Country  string  `json:"country"`
}

type Snap struct {
	Running bool          `json:"running"`
	Links   []LinkSnap    `json:"links"`
	VPN     *VPNSnap      `json:"vpn"` // عداداته داخلة أصلاً في عدادات الخط الذي يحمله
	Apps    map[int]int64 `json:"apps"`
}

func (e *Engine) Snapshot() Snap {
	s := Snap{Links: []LinkSnap{}, Apps: map[int]int64{}}
	e.tunMu.Lock()
	s.Running = e.tun != nil
	e.tunMu.Unlock()
	for _, l := range e.all() {
		s.Links = append(s.Links, l.snap())
	}
	if v := e.currentVPN(); v != nil {
		s.VPN = &VPNSnap{v.l.snap(), v.core.via(), v.core.since(), v.core.failure()}
	}
	e.appMu.Lock()
	for u, c := range e.apps {
		s.Apps[u] = c.Load()
	}
	e.appMu.Unlock()
	return s
}

func (l *Link) snap() LinkSnap {
	l.mu.Lock()
	defer l.mu.Unlock()
	p, j, lo, ok := quality(l.samples)
	return LinkSnap{ID: l.info.ID, Key: l.info.Key, Name: l.info.Name, State: []string{"unknown", "up", "down"}[l.st()],
		Rx: l.rx.Load(), Tx: l.tx.Load(), RxRate: l.rxRate, TxRate: l.txRate, Measured: ok, Ping: p, Jitter: j, Loss: lo,
		Weak: l.weak, Flows: len(l.flows), IP: l.publicIP, Country: l.country}
}

func ParseLinks(s string) (r []LinkInfo, err error) { err = json.Unmarshal([]byte(s), &r); return }
func ParseConfig(s string) (c Config, err error)    { err = json.Unmarshal([]byte(s), &c); return }

func hostPort(ip string) string {
	if strings.Contains(ip, ":") {
		return "[" + ip + "]:53"
	}
	return ip + ":53"
}
