package engine

import (
	"math"
	"net"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
)

// LinkInfo وصف خط إنترنت كما ترسله المنصة.
type LinkInfo struct {
	ID       int64    `json:"id"`   // مقبض الشبكة في النظام
	Key      string   `json:"key"`  // wifi | wifi2 | ethernet | cellular | other
	Name     string   `json:"name"` // اسم للعرض والسجل
	Metered  bool     `json:"metered"`
	Disabled bool     `json:"disabled"` // استبعده المستخدم أو بلغ حده أو يحتاج تسجيل دخول
	Backup   bool     `json:"backup"`   // لا يُستخدم إلا إذا سقطت البقية
	DNS      []string `json:"dns"`
}

type linkState int32

const (
	stUnknown linkState = iota
	stUp
	stDown
)

const probeWindow = 20

// Link خط واحد مع قياساته.
type Link struct {
	rx, tx atomic.Int64
	state  atomic.Int32

	mu       sync.Mutex
	info     LinkInfo
	gone     bool
	samples  []float64 // زمن الفحص بالمللي ثانية، و-1 للفشل
	fails    int
	weak     bool
	peak     float64 // أعلى معدل تنزيل حديث، بايت/ث
	rxRate   float64
	txRate   float64
	lastRx   int64
	lastTx   int64
	publicIP string
	country  string
	flows    map[flow]struct{}
	kick     chan struct{} // يوقظ الفاحص فوراً
	stop     chan struct{}
}

// flow اتصال جارٍ على خط.
type flow interface {
	linkDown()
	busy(now int64) bool
}

func newLink(i LinkInfo) *Link {
	return &Link{info: i, flows: map[flow]struct{}{}, kick: make(chan struct{}, 1), stop: make(chan struct{})}
}

func (l *Link) Info() LinkInfo { l.mu.Lock(); defer l.mu.Unlock(); return l.info }
func (l *Link) st() linkState  { return linkState(l.state.Load()) }

func (l *Link) wake() {
	select {
	case l.kick <- struct{}{}:
	default:
	}
}

func (l *Link) add(f flow) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.gone || l.st() == stDown {
		return false
	}
	l.flows[f] = struct{}{}
	return true
}

func (l *Link) remove(f flow) { l.mu.Lock(); delete(l.flows, f); l.mu.Unlock() }

// dropFlows ينهي اتصالات الخط الساقط لتعيد التطبيقات الاتصال فوراً بدل الانتظار.
func (l *Link) dropFlows() {
	l.mu.Lock()
	fs := make([]flow, 0, len(l.flows))
	for f := range l.flows {
		fs = append(fs, f)
	}
	l.flows = map[flow]struct{}{}
	l.mu.Unlock()
	for _, f := range fs {
		f.linkDown()
	}
}

func (l *Link) busyFlows(now int64) int {
	l.mu.Lock()
	defer l.mu.Unlock()
	n := 0
	for f := range l.flows {
		if f.busy(now) {
			n++
		}
	}
	return n
}

// quality متوسط الاستجابة وتذبذبها ونسبة الفشل. ok=false إذا لا قياس ناجحاً بعد.
func quality(s []float64) (ping, jitter, loss float64, ok bool) {
	var sum, dj, prev float64
	n, nj, bad := 0, 0, 0
	prev = -1
	for _, v := range s {
		if v < 0 {
			bad++
			continue
		}
		if prev >= 0 {
			dj += math.Abs(v - prev)
			nj++
		}
		prev = v
		sum += v
		n++
	}
	if len(s) > 0 {
		loss = float64(bad) * 100 / float64(len(s))
	}
	if n == 0 {
		return 0, 0, loss, false
	}
	if nj > 0 {
		jitter = dj / float64(nj)
	}
	return sum / float64(n), jitter, loss, true
}

func (l *Link) quality() (float64, float64, float64, bool) {
	l.mu.Lock()
	defer l.mu.Unlock()
	return quality(l.samples)
}

func (l *Link) tick(dt float64) {
	rx, tx := l.rx.Load(), l.tx.Load()
	l.mu.Lock()
	defer l.mu.Unlock()
	l.rxRate = float64(rx-l.lastRx) / dt
	l.txRate = float64(tx-l.lastTx) / dt
	l.lastRx, l.lastTx = rx, tx
	l.peak = math.Max(l.peak*math.Pow(0.998, dt), l.rxRate) // ينخفض تدريجياً ليلحق بتغير الشبكة
}

// counted يعدّ كل بايت يعبر مقبس الخط.
type counted struct {
	net.Conn
	l *Link
}

func (c *counted) Read(b []byte) (int, error) {
	n, e := c.Conn.Read(b)
	c.l.rx.Add(int64(n))
	return n, e
}
func (c *counted) Write(b []byte) (int, error) {
	n, e := c.Conn.Write(b)
	c.l.tx.Add(int64(n))
	return n, e
}
func (c *counted) CloseWrite() error {
	if w, ok := c.Conn.(interface{ CloseWrite() error }); ok {
		return w.CloseWrite()
	}
	return nil
}

func controlFor(h Host, id int64) func(string, string, syscall.RawConn) error {
	return func(_, _ string, rc syscall.RawConn) error {
		ok := false
		if e := rc.Control(func(fd uintptr) { ok = h.Bind(id, int(fd)) }); e != nil {
			return e
		}
		if !ok {
			return errBind
		}
		return nil
	}
}

func nowMs() int64 { return time.Now().UnixMilli() }
