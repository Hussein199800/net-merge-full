package engine

import (
	"context"
	"encoding/binary"
	"io"
	"net/netip"
	"sync"
	"time"

	"golang.org/x/net/dns/dnsmessage"
)

var zeroAddr netip.Addr

func dnsServers(l *Link) []string {
	return append(append([]string{}, l.Info().DNS...), "1.1.1.1", "8.8.8.8")
}

// resolve يمرر استعلام DNS كما هو إلى خوادم الخط، ويستعين بخط آخر إذا تأخر الرد 700ms.
func (e *Engine) resolve(q []byte, uid int, tcp bool) []byte {
	host, typ := question(q)
	if typ == dnsmessage.TypeAAAA {
		return reply(q, dnsmessage.RCodeSuccess) // النفق IPv4 فقط: جواب فارغ فوري بدل عنوان لن يعمل
	}
	ctx, cancel := context.WithTimeout(e.ctx, 6*time.Second)
	defer cancel()
	out := make(chan []byte, 8)
	tried := map[*Link]bool{}
	rule := e.ruleFor(uid, netip.Addr{}, host) // من الخط نفسه كي يناسب العنوان المُعاد موقع الخروج
	rule.dns = true
	d := e.config().DNS
	launch := func() error {
		l, err := e.pick(rule, true, 53, tried)
		if err != nil {
			return err
		}
		tried[l] = true
		go func() {
			if a := e.lookup(ctx, l, d, q, tcp); a != nil {
				out <- a
			} else if ctx.Err() == nil {
				l.wake()
			}
		}()
		return nil
	}
	if launch() == errBlocked {
		return reply(q, dnsmessage.RCodeServerFailure)
	}
	t := time.NewTicker(700 * time.Millisecond)
	defer t.Stop()
	for {
		select {
		case a := <-out:
			e.names.learn(host, a)
			return a
		case <-t.C:
			launch()
		case <-ctx.Done():
			return nil
		}
	}
}

func (e *Engine) ask(ctx context.Context, l *Link, server string, q []byte, tcp bool) []byte {
	ctx, cancel := context.WithTimeout(ctx, 2*time.Second)
	defer cancel()
	// كثير من خوادم Shadowsocks لا تمرر UDP، وDNS عبر TCP يعمل معها كلها
	if _, ok := l.core().(*ssCore); ok {
		tcp = true
	}
	network := "udp"
	if tcp {
		network = "tcp"
	}
	raw, err := e.open(ctx, l, network, hostPort(server))
	if err != nil {
		return nil
	}
	c := &counted{raw, l}
	defer c.Close()
	dl, _ := ctx.Deadline()
	c.SetDeadline(dl)
	if tcp {
		if writeFrame(c, q) != nil {
			return nil
		}
		a, _ := readFrame(c)
		return a
	}
	if _, err := c.Write(q); err != nil {
		return nil
	}
	b := make([]byte, 4096)
	for {
		n, err := c.Read(b)
		if err != nil {
			return nil
		}
		if n >= 12 && b[0] == q[0] && b[1] == q[1] {
			if rc := b[3] & 15; rc == 2 || rc == 5 {
				return nil // الخادم عاجز أو يرفض: جرّب التالي
			}
			return b[:n]
		}
	}
}

func readFrame(r io.Reader) ([]byte, error) {
	var h [2]byte
	if _, err := io.ReadFull(r, h[:]); err != nil {
		return nil, err
	}
	b := make([]byte, binary.BigEndian.Uint16(h[:]))
	_, err := io.ReadFull(r, b)
	return b, err
}

func writeFrame(w io.Writer, b []byte) error {
	_, err := w.Write(append(binary.BigEndian.AppendUint16(nil, uint16(len(b))), b...))
	return err
}

// nameCache آخر الأسماء التي أعادت كل عنوان، الأحدث أولاً، لتطبيق قواعد المواقع. في الذاكرة فقط ولا يُحفظ أبداً.
type nameCache struct {
	mu sync.Mutex
	m  map[netip.Addr][]string
}

func (c *nameCache) get(a netip.Addr) []string { c.mu.Lock(); defer c.mu.Unlock(); return c.m[a] }

func (c *nameCache) learn(host string, answer []byte) {
	if host == "" {
		return
	}
	var p dnsmessage.Parser
	if _, err := p.Start(answer); err != nil || p.SkipAllQuestions() != nil {
		return
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.m == nil || len(c.m) > 8192 {
		c.m = map[netip.Addr][]string{}
	}
	for {
		h, err := p.AnswerHeader()
		if err != nil {
			return
		}
		if h.Type != dnsmessage.TypeA {
			if p.SkipAnswer() != nil {
				return
			}
			continue
		}
		r, err := p.AResource()
		if err != nil {
			return
		}
		a := netip.AddrFrom4(r.A)
		names := []string{host}
		for _, x := range c.m[a] {
			if x != host && len(names) < 4 {
				names = append(names, x)
			}
		}
		c.m[a] = names
	}
}

func question(q []byte) (string, dnsmessage.Type) {
	var p dnsmessage.Parser
	if _, err := p.Start(q); err != nil {
		return "", 0
	}
	x, err := p.Question()
	if err != nil {
		return "", 0
	}
	return cleanHost(x.Name.String()), x.Type
}

func reply(q []byte, rc dnsmessage.RCode) []byte {
	var m dnsmessage.Message
	if m.Unpack(q) != nil {
		return nil
	}
	m.Response, m.RecursionAvailable, m.RCode = true, true, rc
	m.Answers, m.Authorities, m.Additionals = nil, nil, nil
	b, _ := m.Pack()
	return b
}
