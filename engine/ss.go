package engine

import (
	"bytes"
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/hkdf"
	"crypto/md5"
	"crypto/rand"
	"crypto/sha1"
	"encoding/base64"
	"encoding/binary"
	"io"
	"maps"
	"net"
	"net/netip"
	"net/url"
	"slices"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"golang.org/x/crypto/chacha20poly1305"
)

// Shadowsocks AEAD (SIP004) كما تصدره خوادم Outline بمفاتيح ss://.
// كل اتصال يصل إلى الخادم وحده، فتتوزع الاتصالات على كل الخطوط وتخرج كلها بعنوان واحد: دمج مع VPN.

type ssConf struct {
	host, port, name string
	key, prefix      []byte
	aead             func([]byte) (cipher.AEAD, error)
}

func gcm(k []byte) (cipher.AEAD, error) {
	b, err := aes.NewCipher(k)
	if err != nil {
		return nil, err
	}
	return cipher.NewGCM(b)
}

func parseSS(text string) (c ssConf, err error) {
	s := strings.TrimSpace(strings.TrimPrefix(text, "\ufeff"))
	if len(s) < 5 || !strings.EqualFold(s[:5], "ss://") || strings.ContainsAny(s, "\r\n") {
		return c, errConf
	}
	s, frag, _ := strings.Cut(s[5:], "#")
	c.name, _ = url.PathUnescape(frag)
	b64 := func(x string) string {
		x = strings.TrimRight(strings.NewReplacer("-", "+", "_", "/").Replace(x), "=")
		b, err := base64.RawStdEncoding.DecodeString(x)
		if err != nil {
			return ""
		}
		return string(b)
	}
	s, query, _ := strings.Cut(s, "?")
	s = strings.TrimSuffix(s, "/")
	i := strings.LastIndex(s, "@")
	if i < 0 { // الصيغة القديمة: كل شيء مرمّز
		if s = b64(s); s == "" {
			return c, errConf
		}
		i = strings.LastIndex(s, "@")
	}
	if i < 0 {
		return c, errConf
	}
	user := s[:i]
	if !strings.Contains(user, ":") {
		if d := b64(user); d != "" {
			user = d
		} else if u, e := url.PathUnescape(user); e == nil {
			user = u
		}
	} else if u, e := url.PathUnescape(user); e == nil {
		user = u
	}
	method, pass, ok := strings.Cut(user, ":")
	if !ok {
		return c, errConf
	}
	c.host, c.port, err = net.SplitHostPort(s[i+1:])
	if p, e := strconv.Atoi(c.port); err != nil || e != nil || p < 1 || p > 65535 || c.host == "" {
		return c, errConf
	}
	if ip, e := netip.ParseAddr(c.host); e == nil && !ip.Is4() {
		return c, errV4
	}
	q, _ := url.ParseQuery(query)
	if q.Get("plugin") != "" {
		return c, errKind
	}
	for _, r := range q.Get("prefix") { // Outline: بداية تشبه بروتوكولاً آخر
		c.prefix = append(c.prefix, byte(r))
	}
	n := 32
	switch strings.ToLower(method) {
	case "chacha20-ietf-poly1305", "aead_chacha20_poly1305":
		c.aead = chacha20poly1305.New
	case "aes-256-gcm", "aead_aes_256_gcm":
		c.aead = gcm
	case "aes-128-gcm", "aead_aes_128_gcm":
		c.aead, n = gcm, 16
	default:
		return c, errKind
	}
	if len(c.prefix) > n {
		return c, errConf
	}
	var last []byte
	for len(c.key) < n { // EVP_BytesToKey
		h := md5.Sum(append(last, pass...))
		last = h[:]
		c.key = append(c.key, last...)
	}
	c.key = c.key[:n]
	return c, nil
}

func (c *ssConf) session(salt []byte) (cipher.AEAD, error) {
	k, err := hkdf.Key(sha1.New, c.key, salt, "ss-subkey", len(c.key))
	if err != nil {
		return nil, err
	}
	return c.aead(k)
}

func (c *ssConf) salt(prefix bool) []byte {
	b := make([]byte, len(c.key))
	rand.Read(b)
	if prefix {
		copy(b, c.prefix)
	}
	return b
}

type ssCore struct {
	v    *vpnTun
	cfg  ssConf
	last atomic.Int64
	mu   sync.Mutex
	open map[*outer]struct{}
	used map[string]int64 // خط → آخر حركة عليه، لعرض ما يحمل النفق
}

func newSS(v *vpnTun, text string) (*ssCore, error) {
	c, err := parseSS(text)
	if err != nil {
		return nil, err
	}
	return &ssCore{v: v, cfg: c, open: map[*outer]struct{}{}, used: map[string]int64{}}, nil
}

func (s *ssCore) close() {
	s.mu.Lock()
	o := maps.Clone(s.open)
	s.mu.Unlock()
	for x := range o {
		x.close()
	}
}
func (s *ssCore) rotate()         { s.v.avoidLine(nil) } // connect يجرب الخطوط كلها أصلاً
func (s *ssCore) since() int64    { return s.last.Load() }
func (s *ssCore) failure() string { return "" }
func (s *ssCore) via() (r []string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	for o := range s.open {
		s.note(o)
	}
	for k, at := range s.used {
		if nowMs()-at < 15_000 {
			r = append(r, k)
		}
	}
	slices.Sort(r)
	return
}

func (s *ssCore) track(o *outer) *outer { s.mu.Lock(); s.open[o] = struct{}{}; s.mu.Unlock(); return o }
func (s *ssCore) forget(o *outer) {
	o.close()
	s.mu.Lock()
	s.note(o)
	delete(s.open, o)
	s.mu.Unlock()
}
func (s *ssCore) note(o *outer) { k := o.l.Info().Key; s.used[k] = max(s.used[k], o.last.Load()) }

func (s *ssCore) dial(ctx context.Context, network, addr string) (net.Conn, error) {
	a, err := netip.ParseAddrPort(addr)
	if err != nil || !a.Addr().Is4() {
		return nil, errNoLink
	}
	if s.v.ctx.Err() != nil {
		return nil, net.ErrClosed
	}
	ip4 := a.Addr().As4()
	target := binary.BigEndian.AppendUint16(append([]byte{1}, ip4[:]...), a.Port())
	if strings.HasPrefix(network, "udp") {
		o, err := s.v.carry("udp", s.cfg.host, s.cfg.port, nil)
		if err != nil {
			return nil, err
		}
		return &ssPacket{Conn: o.c, s: s, o: s.track(o), target: target}, nil
	}
	l, err := s.v.line(false)
	if err != nil {
		return nil, err
	}
	ip, err := s.v.ip(ctx, l, s.cfg.host)
	if err != nil {
		return nil, err
	}
	c, l, err := s.v.e.connect(ctx, route{}, "tcp", net.JoinHostPort(ip, s.cfg.port), 443)
	if err != nil {
		return nil, err
	}
	o, err := s.v.hold(c, l, nil)
	if err != nil {
		return nil, err
	}
	k := &ssStream{Conn: c, s: s, o: s.track(o)}
	salt := s.cfg.salt(true)
	if k.enc, err = s.cfg.session(salt); err == nil {
		k.wn = make([]byte, k.enc.NonceSize())
		// العنوان مع البداية؛ والخادم لا يؤكد وصوله إلى الموقع، فذلك يظهر مع أول رد
		_, err = c.Write(k.seal(salt, target))
	}
	if err != nil {
		k.Close()
		return nil, err
	}
	return k, nil
}

func inc(n []byte) {
	for i := range n {
		if n[i]++; n[i] != 0 {
			return
		}
	}
}

const ssChunk = 0x3fff

type ssStream struct {
	net.Conn
	s        *ssCore
	o        *outer
	enc, dec cipher.AEAD
	wn, rn   []byte
	wmu, rmu sync.Mutex
	rest     []byte
	buf      []byte
}

func (c *ssStream) seal(out, p []byte) []byte {
	var n [2]byte
	binary.BigEndian.PutUint16(n[:], uint16(len(p)))
	out = c.enc.Seal(out, c.wn, n[:], nil)
	inc(c.wn)
	out = c.enc.Seal(out, c.wn, p, nil)
	inc(c.wn)
	return out
}

func (c *ssStream) Write(p []byte) (int, error) {
	c.wmu.Lock()
	defer c.wmu.Unlock()
	done := 0
	for len(p) > 0 {
		k := min(len(p), ssChunk)
		if _, err := c.Conn.Write(c.seal(make([]byte, 0, k+64), p[:k])); err != nil {
			return done, err
		}
		c.o.last.Store(nowMs())
		p, done = p[k:], done+k
	}
	return done, nil
}

func (c *ssStream) Read(p []byte) (int, error) {
	c.rmu.Lock()
	defer c.rmu.Unlock()
	if len(c.rest) == 0 {
		if c.dec == nil {
			salt := make([]byte, len(c.s.cfg.key))
			if _, err := io.ReadFull(c.Conn, salt); err != nil {
				return 0, err
			}
			d, err := c.s.cfg.session(salt)
			if err != nil {
				return 0, err
			}
			c.dec, c.rn, c.buf = d, make([]byte, d.NonceSize()), make([]byte, ssChunk+d.Overhead())
		}
		over := c.dec.Overhead()
		h := c.buf[:2+over]
		if _, err := io.ReadFull(c.Conn, h); err != nil {
			return 0, err // EOF بين قطعتين نهاية سليمة
		}
		if _, err := c.dec.Open(h[:0], c.rn, h, nil); err != nil {
			return 0, err
		}
		inc(c.rn)
		b := c.buf[:int(binary.BigEndian.Uint16(h)&ssChunk)+over]
		if _, err := io.ReadFull(c.Conn, b); err != nil {
			return 0, io.ErrUnexpectedEOF
		}
		x, err := c.dec.Open(b[:0], c.rn, b, nil)
		if err != nil {
			return 0, err
		}
		inc(c.rn)
		c.rest = x
		c.o.last.Store(nowMs())
		c.s.last.Store(time.Now().Unix())
	}
	n := copy(p, c.rest)
	c.rest = c.rest[n:]
	return n, nil
}

func (c *ssStream) CloseWrite() error {
	if w, ok := c.Conn.(interface{ CloseWrite() error }); ok {
		return w.CloseWrite()
	}
	return nil
}
func (c *ssStream) Close() error { c.s.forget(c.o); return nil }

type ssPacket struct {
	net.Conn
	s      *ssCore
	o      *outer
	target []byte
}

func (c *ssPacket) Write(p []byte) (int, error) {
	salt := c.s.cfg.salt(false)
	a, err := c.s.cfg.session(salt)
	if err != nil {
		return 0, err
	}
	c.o.last.Store(nowMs())
	_, err = c.Conn.Write(a.Seal(salt, make([]byte, a.NonceSize()), append(bytes.Clone(c.target), p...), nil))
	return len(p), err
}

func (c *ssPacket) Read(p []byte) (int, error) {
	b := make([]byte, 65535)
	k := len(c.s.cfg.key)
	for {
		n, err := c.Conn.Read(b)
		if err != nil {
			return 0, err
		}
		if n < k {
			continue
		}
		a, err := c.s.cfg.session(b[:k])
		if err != nil {
			return 0, err
		}
		x, err := a.Open(nil, make([]byte, a.NonceSize()), b[k:n], nil)
		if err != nil || len(x) < 7 || x[0] != 1 {
			continue
		}
		c.o.last.Store(nowMs())
		c.s.last.Store(time.Now().Unix())
		return copy(p, x[7:]), nil
	}
}
func (c *ssPacket) Close() error { c.s.forget(c.o); return nil }
