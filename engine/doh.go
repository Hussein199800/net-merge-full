package engine

import (
	"bytes"
	"context"
	"errors"
	"io"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"

	"golang.org/x/net/dns/dnsmessage"
)

// DNSConfig خادم أسماء يختاره المستخدم لكل التطبيقات. فارغ = خوادم كل خط.
type DNSConfig struct {
	Servers []string `json:"servers"` // عناوين IPv4؛ ومع DoH هي عناوين خادمه
	DoH     string   `json:"doh"`     // رابط https للطلبات المشفرة، أو فارغ
}

func (d DNSConfig) custom() bool { return d.DoH != "" || len(d.Servers) > 0 }
func (d DNSConfig) same(o DNSConfig) bool {
	return d.DoH == o.DoH && strings.Join(d.Servers, ",") == strings.Join(o.Servers, ",")
}

// dohPool عميل HTTPS لكل خط، يبقى اتصاله مفتوحاً بين الطلبات كي لا تتكرر المصافحة.
type dohPool struct {
	mu  sync.Mutex
	cfg DNSConfig
	m   map[*Link]*http.Client
}

func (e *Engine) dohClient(l *Link, d DNSConfig) *http.Client {
	p := &e.doh
	p.mu.Lock()
	defer p.mu.Unlock()
	if !p.cfg.same(d) || p.m == nil {
		p.closeLocked()
		p.cfg, p.m = d, map[*Link]*http.Client{}
	}
	if c := p.m[l]; c != nil {
		return c
	}
	c := e.newDoH(l, d)
	p.m[l] = c
	return c
}

func (p *dohPool) closeLocked() {
	for _, c := range p.m {
		c.CloseIdleConnections()
	}
	p.m = nil
}

// forget يتخلص من اتصال خط سقط أو أزيل: لا ننتظر مهلته عند أول طلب بعد العودة.
func (p *dohPool) forget(l *Link) {
	p.mu.Lock()
	c := p.m[l]
	delete(p.m, l)
	p.mu.Unlock()
	if c != nil {
		c.CloseIdleConnections()
	}
}

func (e *Engine) newDoH(l *Link, d DNSConfig) *http.Client {
	c := e.httpClient(l)
	t := c.Transport.(*http.Transport)
	t.ForceAttemptHTTP2 = true
	t.IdleConnTimeout = 60 * time.Second
	t.TLSHandshakeTimeout = 4 * time.Second
	t.TLSClientConfig = e.dohTLS
	if len(d.Servers) > 0 { // العناوين معروفة: لا نسأل DNS الخط عن اسم الخادم
		t.DialContext = func(ctx context.Context, _, addr string) (net.Conn, error) {
			_, port, _ := net.SplitHostPort(addr)
			var last error
			for _, s := range d.Servers {
				one, cancel := context.WithTimeout(ctx, 2*time.Second)
				k, err := e.dial(one, l, "tcp", net.JoinHostPort(s, port))
				cancel()
				if err == nil {
					return &counted{k, l}, nil
				}
				last = err
			}
			return nil, last
		}
	}
	return c
}

func askDoH(ctx context.Context, c *http.Client, u string, q []byte) ([]byte, error) {
	b := bytes.Clone(q)
	b[0], b[1] = 0, 0 // معرّف صفري كما توصي RFC 8484
	r, err := http.NewRequestWithContext(ctx, "POST", u, bytes.NewReader(b))
	if err != nil {
		return nil, err
	}
	r.Header.Set("Content-Type", "application/dns-message")
	r.Header.Set("Accept", "application/dns-message")
	r.Header.Set("User-Agent", "")
	res, err := c.Do(r)
	if err != nil {
		return nil, err
	}
	defer res.Body.Close()
	a, err := io.ReadAll(io.LimitReader(res.Body, 65535))
	if err != nil {
		return nil, err
	}
	if res.StatusCode != 200 || len(a) < 12 {
		return nil, errors.New("dns server: " + res.Status)
	}
	a[0], a[1] = q[0], q[1]
	return a, nil
}

// truncate يناسب رداً كبيراً مع UDP: يطلب من التطبيق الإعادة عبر TCP.
func truncate(q, a []byte) []byte {
	if len(a) <= 1400 {
		return a
	}
	r := reply(q, dnsmessage.RCodeSuccess)
	if r != nil {
		r[2] |= 2 // TC
	}
	return r
}

// lookup يسأل من خط واحد، حسب اختيار المستخدم. لا يرجع إلى DNS الخط إذا فشل الخادم المختار:
// ذلك يلغي الحماية أو الحجب الذي اختاره دون علمه.
func (e *Engine) lookup(ctx context.Context, l *Link, d DNSConfig, q []byte, tcp bool) []byte {
	if d.DoH != "" {
		a, err := askDoH(ctx, e.dohClient(l, d), d.DoH, q)
		if err != nil {
			if ctx.Err() == nil {
				e.doh.forget(l)
			}
			return nil
		}
		if !tcp {
			a = truncate(q, a)
		}
		return a
	}
	servers := d.Servers
	if len(servers) == 0 {
		servers = dnsServers(l)
	}
	for _, s := range servers {
		if a := e.ask(ctx, l, s, q, tcp); a != nil || ctx.Err() != nil {
			return a
		}
	}
	return nil
}

// TestDNS زمن جواب حقيقي من الخادم عبر أفضل خط متاح (ms). اتصال جديد ثم سؤال ثانٍ يمثل الاستخدام المعتاد.
func (e *Engine) TestDNS(d DNSConfig) (float64, error) {
	if d.DoH != "" {
		if u, err := url.Parse(d.DoH); err != nil || u.Scheme != "https" || u.Host == "" {
			return 0, errors.New("bad DoH address")
		}
	}
	l, err := e.pick(e.ruleFor(-1, zeroAddr, ""), true, 53, nil)
	if err != nil {
		return 0, err
	}
	m := dnsmessage.Message{Header: dnsmessage.Header{ID: 0x5256, RecursionDesired: true},
		Questions: []dnsmessage.Question{{Name: dnsmessage.MustNewName("example.com."), Type: dnsmessage.TypeA, Class: dnsmessage.ClassINET}}}
	q, _ := m.Pack()
	ctx, cancel := context.WithTimeout(e.ctx, 6*time.Second)
	defer cancel()
	var one func() []byte
	if d.DoH != "" {
		c := e.newDoH(l, d)
		defer c.CloseIdleConnections()
		one = func() []byte { a, _ := askDoH(ctx, c, d.DoH, q); return a }
	} else {
		one = func() []byte { return e.lookup(ctx, l, d, q, false) }
	}
	if one() == nil {
		return 0, errors.New("no answer")
	}
	t := time.Now()
	if one() == nil {
		return 0, errors.New("no answer")
	}
	return float64(time.Since(t).Microseconds()) / 1000, nil
}
