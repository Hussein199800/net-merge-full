package engine

import (
	"bytes"
	"net"
	"net/netip"
	"strings"
	"time"
)

// قواعد المواقع تحتاج إلى اسم الموقع. DNS وحده لا يكفي: قد يكون مشفراً، وقد يشترك موقعان في عنوان واحد.
// لذلك يُقرأ الاسم من بداية الاتصال نفسه (SNI في TLS أو Host في HTTP) حين توجد قواعد فقط.

// clientName يستخرج الاسم من أول بايتات الاتصال. more=true إذا لم تكتمل الرسالة بعد.
func clientName(b []byte) (name string, more bool) {
	if len(b) == 0 {
		return "", true
	}
	if b[0] != 22 {
		return httpHost(b)
	}
	// تجميع رسالة المصافحة من سجلات TLS
	var hs []byte
	for p := b; ; {
		if len(p) < 5 {
			more = true
			break
		}
		if p[0] != 22 {
			break
		}
		n := int(p[3])<<8 | int(p[4])
		if len(p) < 5+n {
			hs = append(hs, p[5:]...)
			more = true
			break
		}
		hs = append(hs, p[5:5+n]...)
		p = p[5+n:]
		if len(hs) >= 4 && len(hs) >= 4+(int(hs[1])<<16|int(hs[2])<<8|int(hs[3])) {
			more = false
			break
		}
	}
	if more {
		return "", true
	}
	if len(hs) < 4 || hs[0] != 1 {
		return "", false
	}
	p := hs[4:]
	skip := func(n int) bool {
		if n < 0 || len(p) < n {
			return false
		}
		p = p[n:]
		return true
	}
	vec := func(size int) bool { // متجه مسبوق بطوله
		if len(p) < size {
			return false
		}
		n := 0
		for _, x := range p[:size] {
			n = n<<8 | int(x)
		}
		return skip(size + n)
	}
	if !skip(34) || !vec(1) || !vec(2) || !vec(1) || !skip(2) {
		return "", false
	}
	for len(p) >= 4 {
		typ, n := int(p[0])<<8|int(p[1]), int(p[2])<<8|int(p[3])
		if len(p) < 4+n {
			return "", false
		}
		if typ == 0 && n > 5 && p[6] == 0 {
			k := int(p[7])<<8 | int(p[8])
			if 5+k <= n {
				return cleanHost(string(p[9 : 9+k])), false
			}
			return "", false
		}
		p = p[4+n:]
	}
	return "", false
}

func httpHost(b []byte) (string, bool) {
	if i := bytes.IndexByte(b, ' '); i < 3 || i > 8 {
		return "", len(b) < 9 && b[0] >= 'A' && b[0] <= 'Z'
	}
	head, _, done := bytes.Cut(b, []byte("\r\n\r\n"))
	for _, s := range strings.Split(string(head), "\r\n")[1:] {
		if k, v, ok := strings.Cut(s, ":"); ok && strings.EqualFold(k, "host") && (done || strings.Contains(string(b), s+"\r\n")) {
			v = strings.TrimSpace(v)
			if h, _, err := net.SplitHostPort(v); err == nil {
				v = h
			}
			return cleanHost(v), false
		}
	}
	return "", !done
}

func cleanHost(s string) string { return strings.ToLower(strings.TrimSuffix(s, ".")) }

// peeked اتصال التطبيق مع إعادة ما قُرئ من بدايته.
type peeked struct {
	net.Conn
	head []byte
}

func (p *peeked) Read(b []byte) (int, error) {
	if len(p.head) > 0 {
		n := copy(b, p.head)
		p.head = p.head[n:]
		return n, nil
	}
	return p.Conn.Read(b)
}
func (p *peeked) CloseWrite() error { return p.Conn.(interface{ CloseWrite() error }).CloseWrite() }

// peekName ينتظر أول رسالة من التطبيق حتى 3 ثوانٍ. الفشل في معرفة الاسم ليس خطأ.
func peekName(c net.Conn) (string, *peeked, error) {
	p := &peeked{Conn: c}
	buf := make([]byte, 16<<10)
	n := 0
	c.SetReadDeadline(time.Now().Add(3 * time.Second))
	defer c.SetReadDeadline(time.Time{})
	for n < len(buf) {
		k, err := c.Read(buf[n:])
		n += k
		p.head = buf[:n]
		if name, more := clientName(p.head); !more {
			return name, p, nil
		}
		if err != nil {
			if ne, ok := err.(net.Error); ok && ne.Timeout() {
				break
			}
			if n > 0 {
				break
			}
			return "", nil, err
		}
	}
	return "", p, nil
}

// siteRule قاعدة أول اسم له قاعدة، بمطابقة النطاق وما تحته.
func siteRule(cfg *Config, host string) string {
	for h := host; h != ""; {
		if k := cfg.Sites[h]; k != "" {
			return k
		}
		_, h, _ = strings.Cut(h, ".")
	}
	return ""
}

// quicUnclear هل يتعذر تطبيق قواعد المواقع على QUIC لهذا العنوان؟ عندها يُرفض فوراً فينتقل المتصفح
// إلى TCP حيث يظهر الاسم. دون ذلك يخرج الموقع من خط غير الذي اختاره المستخدم.
func (e *Engine) quicUnclear(dst netip.AddrPort) bool {
	cfg := e.config()
	if len(cfg.Sites) == 0 || dst.Port() != 443 {
		return false
	}
	names := e.names.get(dst.Addr())
	if len(names) == 0 {
		return true
	}
	first := siteRule(&cfg, names[0])
	for _, n := range names[1:] {
		if siteRule(&cfg, n) != first {
			return true
		}
	}
	return false
}

// unreachable رد ICMP «المنفذ غير متاح» على حزمة UDP كي يعرف التطبيق فوراً بدل انتظار المهلة.
func unreachable(p []byte) []byte {
	h := int(p[0]&15) * 4
	o := p[:min(len(p), h+8)]
	r := make([]byte, 28+len(o))
	r[0], r[3], r[8], r[9] = 0x45, byte(len(r)), 64, 1
	copy(r[12:16], p[16:20])
	copy(r[16:20], p[12:16])
	r[20], r[21] = 3, 3
	copy(r[28:], o)
	sum := func(b []byte) (byte, byte) {
		s := uint32(0)
		for i := 0; i < len(b); i += 2 {
			s += uint32(b[i]) << 8
			if i+1 < len(b) {
				s += uint32(b[i+1])
			}
		}
		for s>>16 != 0 {
			s = s&0xffff + s>>16
		}
		return byte(^s >> 8), byte(^s)
	}
	r[10], r[11] = sum(r[:20])
	r[22], r[23] = sum(r[20:])
	return r
}

// udpDst وجهة حزمة UDP أولى غير مجزأة.
func udpDst(p []byte) (netip.AddrPort, bool) {
	h := int(p[0]&15) * 4
	if p[9] != 17 || h < 20 || len(p) < h+8 || (p[6]&0x1f)|p[7] != 0 {
		return netip.AddrPort{}, false
	}
	return netip.AddrPortFrom(netip.AddrFrom4([4]byte(p[16:20])), uint16(p[h+2])<<8|uint16(p[h+3])), true
}
