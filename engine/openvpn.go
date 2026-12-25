package engine

import (
	"bytes"
	"cmp"
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/hmac"
	"crypto/md5"
	"crypto/rand"
	"crypto/sha1"
	"crypto/sha256"
	"crypto/sha512"
	"crypto/subtle"
	"crypto/tls"
	"crypto/x509"
	"encoding/binary"
	"errors"
	"fmt"
	"hash"
	"io"
	"net"
	"net/netip"
	"os"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"golang.org/x/crypto/chacha20poly1305"
)

// عميل OpenVPN مكتوب من مواصفة البروتوكول (openvpn-wire-protocol): TLS فقط، وtun وIPv4.
// يدعم UDP وTCP، وtls-auth وtls-crypt وtls-crypt-v2، وAES-GCM وChaCha20 وAES-CBC.

const (
	opSoftReset  = 3
	opControl    = 4
	opAck        = 5
	opDataV1     = 6
	opResetV2    = 7
	opResetSrvV2 = 8
	opDataV2     = 9
	opResetV3    = 10
)

// قدراتنا: بيانات V2 (2) واشتقاق المفاتيح من TLS ‏(8). يغيّره المختبر ليجرب الاشتقاق القديم.
var ovProto = "10"

var (
	errAuth = errors.New("auth")
	errDead = errors.New("openvpn session ended")
	ovPing  = []byte{0x2a, 0x18, 0x7b, 0xf3, 0x64, 0x1e, 0xb4, 0xcb, 0x07, 0xed, 0x2d, 0x0a, 0x98, 0x1f, 0xc7, 0x48}
)

func hashOf(n string) (func() hash.Hash, error) {
	switch strings.ReplaceAll(strings.ToUpper(n), "-", "") {
	case "SHA1", "SHA":
		return sha1.New, nil
	case "SHA224":
		return sha256.New224, nil
	case "SHA256":
		return sha256.New, nil
	case "SHA384":
		return sha512.New384, nil
	case "SHA512":
		return sha512.New, nil
	case "MD5":
		return md5.New, nil
	}
	return nil, errKind
}

// ---- النواة: تبقي جلسة واحدة قائمة ----

type ovCore struct {
	v    *vpnTun
	cfg  *ovConf
	n    *netStack
	cur  atomic.Pointer[ovSession] // الجلسة العاملة
	try  atomic.Pointer[ovSession] // آخر جلسة بدأت
	last atomic.Int64
	fail atomic.Bool
	kick chan struct{}
	mu   sync.Mutex
	up   chan struct{} // يُغلق عند قيام جلسة
}

func newOV(v *vpnTun, text string) (*ovCore, error) {
	cfg, err := parseOV(text)
	if err != nil {
		return nil, err
	}
	c := &ovCore{v: v, cfg: cfg, kick: make(chan struct{}, 1), up: make(chan struct{})}
	if c.n, err = newNetStack(v.ctx, vpnMTU); err != nil {
		return nil, err
	}
	go c.run()
	go c.send()
	return c, nil
}

func (c *ovCore) failure() string {
	if c.fail.Load() {
		return "auth"
	}
	return ""
}
func (c *ovCore) since() int64 { return c.last.Load() }
func (c *ovCore) via() []string {
	if s := c.cur.Load(); s != nil {
		if o := s.out.Load(); o != nil {
			return []string{o.l.Info().Key}
		}
	}
	return nil
}
func (c *ovCore) close() {
	if s := c.try.Load(); s != nil {
		s.end(net.ErrClosed)
	}
	c.n.s.Destroy()
}

// rotate جلسة قائمة لا تمرر شيئاً. الجلسة التي ما زالت تتصل لها مهلتها.
func (c *ovCore) rotate() {
	if s := c.cur.Load(); s != nil {
		o := s.out.Load()
		if o != nil {
			c.v.avoidLine(o.l)
		}
		// قد يكون الخط هو الميت لا الخادم: ننقل الجلسة أولاً، فتبقى اتصالاتها، ثم ننهيها إن لم ينفع
		if now := nowMs(); now-s.floated.Swap(now) > 20_000 && o != nil && s.canFloat() {
			o.close()
			s.moved(o)
			return
		}
		s.end(errDead)
	}
	select {
	case c.kick <- struct{}{}:
	default:
	}
}

func (c *ovCore) run() {
	wait := time.Second
	for i := 0; c.v.ctx.Err() == nil; i++ {
		r := c.cfg.remotes[i%len(c.cfg.remotes)]
		s := &ovSession{c: c, tcp: r.tcp, r: r, done: make(chan struct{})}
		c.try.Store(s)
		err := s.run()
		if c.cur.CompareAndSwap(s, nil) {
			c.mu.Lock()
			c.up = make(chan struct{})
			c.mu.Unlock()
			wait = 200 * time.Millisecond
			i-- // الخادم نفسه كان يعمل
		} else if o := s.out.Load(); o != nil {
			c.v.avoidLine(o.l)
		}
		if errors.Is(err, errAuth) { // لا نكرر كلمة مرور مرفوضة: قد يقفل المزود الحساب
			c.fail.Store(true)
			return
		}
		select {
		case <-c.v.ctx.Done():
			return
		case <-c.kick:
			time.Sleep(200 * time.Millisecond)
		case <-time.After(wait):
		}
		wait = min(wait*2, 30*time.Second)
	}
}

func (c *ovCore) send() {
	b := make([]byte, 2048)
	for {
		n := c.n.next(b)
		if n == 0 {
			return
		}
		if s := c.cur.Load(); s != nil {
			s.sendData(b[:n])
		}
	}
}

func (c *ovCore) dial(ctx context.Context, network, addr string) (net.Conn, error) {
	c.mu.Lock()
	up := c.up
	c.mu.Unlock()
	select {
	case <-up:
	case <-ctx.Done():
		return nil, ctx.Err()
	case <-c.v.ctx.Done():
		return nil, net.ErrClosed
	}
	return c.n.dial(ctx, network, addr)
}

// ---- جلسة ----

type ovSession struct {
	c    *ovCore
	r    ovRemote
	tcp  bool
	out  atomic.Pointer[outer]
	done chan struct{}
	once sync.Once
	err  error

	sid, rsid [8]byte
	wrap      ovWrap

	mu      sync.Mutex
	keys    [8]*ovKey
	newest  atomic.Uint32
	floated atomic.Int64
	send    atomic.Pointer[ovKey] // مفتاح الإرسال الحالي

	// من PUSH_REPLY
	cipher string
	peer   int // -1 بلا
	ekm    bool
	ping   time.Duration
	comp   bool
	sent   atomic.Int64
}

func (s *ovSession) end(err error) {
	s.once.Do(func() {
		s.err = err
		close(s.done)
		if o := s.out.Load(); o != nil {
			o.close()
		}
		s.mu.Lock()
		ks := s.keys
		s.mu.Unlock()
		for _, k := range ks {
			if k != nil {
				k.in.close()
			}
		}
	})
}

func (s *ovSession) run() error {
	cfg := s.c.cfg
	rand.Read(s.sid[:])
	s.peer, s.comp = -1, cfg.comp
	if err := s.wrap.init(cfg); err != nil {
		s.end(err)
		return err
	}
	if err := s.attach(); err != nil {
		s.end(err)
		return err
	}
	k := s.newKey(0)
	op := byte(opResetV2)
	if cfg.wkc != nil {
		op = opResetV3
	}
	k.reliable(op, nil)
	go s.retry()
	limit := time.AfterFunc(20*time.Second, func() { s.end(errDead) })
	early := time.AfterFunc(6*time.Second, func() {
		if !k.heard.Load() {
			s.end(errDead) // لا جواب أبداً: جرّب خطاً أو خادماً آخر
		}
	})
	defer early.Stop()
	go func() {
		if err := s.negotiate(k, true); err != nil {
			s.end(err)
			return
		}
		limit.Stop()
	}()
	<-s.done
	limit.Stop()
	return s.err
}

// attach يفتح مقبساً على خط ويقرأ منه.
func (s *ovSession) attach() error {
	network := "udp"
	if s.tcp {
		network = "tcp"
	}
	o, err := s.c.v.carry(network, s.r.host, s.r.port, s.moved)
	if err != nil {
		return err
	}
	s.out.Store(o)
	select {
	case <-s.done:
		o.close()
		return errDead
	default:
	}
	if !s.tcp {
		go o.packets(s.handle)
		return nil
	}
	go func() {
		var h [2]byte
		b := make([]byte, 65535)
		for {
			if _, err := io.ReadFull(o.c, h[:]); err != nil {
				break
			}
			n := int(binary.BigEndian.Uint16(h[:]))
			if _, err := io.ReadFull(o.c, b[:n]); err != nil {
				break
			}
			o.last.Store(nowMs())
			s.handle(b[:n])
		}
		s.end(errDead)
	}()
	return nil
}

func (s *ovSession) canFloat() bool { return !s.tcp && s.send.Load() != nil && s.peer >= 0 }

// moved سقط الخط. مع UDP يعرفنا الخادم برقمنا (peer-id) فتكمل الجلسة من خط آخر.
func (s *ovSession) moved(*outer) {
	if !s.canFloat() || s.attach() != nil {
		s.end(errDead)
		return
	}
	s.sendData(ovPing)
	s.c.v.l.wake()
}

func (s *ovSession) write(p []byte) {
	o := s.out.Load()
	if o == nil {
		return
	}
	if s.tcp {
		p = append(binary.BigEndian.AppendUint16(make([]byte, 0, len(p)+2), uint16(len(p))), p...)
	}
	s.sent.Store(nowMs())
	o.last.Store(nowMs())
	if _, err := o.c.Write(p); err != nil && !errors.Is(err, syscall.ECONNREFUSED) && s.tcp {
		s.end(errDead)
	}
}

func (s *ovSession) newKey(id byte) *ovKey {
	k := &ovKey{s: s, id: id, ooo: map[uint32][]byte{}, in: newOVPipe(), room: make(chan struct{}, 1)}
	s.mu.Lock()
	s.keys[id] = k
	s.mu.Unlock()
	return k
}

func (s *ovSession) handle(p []byte) {
	if len(p) < 2 {
		return
	}
	op, id := p[0]>>3, p[0]&7
	s.mu.Lock()
	k := s.keys[id]
	s.mu.Unlock()
	if op == opDataV1 || op == opDataV2 {
		if k == nil {
			return
		}
		if d := k.data.Load(); d != nil {
			if b := d.open(p); b != nil {
				if s.comp {
					if len(b) == 0 || b[0] != 0xfa {
						return // مضغوط، ولم نطلب ضغطاً
					}
					b = b[1:]
				}
				if !bytes.Equal(b, ovPing) {
					s.c.n.inject(b)
				}
			}
		}
		return
	}
	b := s.wrap.open(p)
	if len(b) < 1 {
		return
	}
	var sid [8]byte
	copy(sid[:], p[1:9])
	n := int(b[0])
	b = b[1:]
	if len(b) < 4*n {
		return
	}
	acks := b[:4*n]
	b = b[4*n:]
	if n > 0 {
		if len(b) < 8 || !bytes.Equal(b[:8], s.sid[:]) {
			return
		}
		b = b[8:]
	}
	s.mu.Lock()
	if op == opResetSrvV2 && s.rsid == [8]byte{} {
		s.rsid = sid
	}
	ok := s.rsid == sid
	s.mu.Unlock()
	if !ok {
		return
	}
	if op == opSoftReset && s.send.Load() != nil && s.newest.Swap(uint32(id)) != uint32(id) { // الخادم يجدد المفاتيح
		k = s.newKey(id)
		k.reliable(opSoftReset, nil)
		go func() {
			if err := s.negotiate(k, false); err != nil {
				s.end(err)
			}
		}()
	}
	if k == nil {
		return
	}
	k.heard.Store(true)
	k.acked(acks)
	if op == opAck || len(b) < 4 {
		return
	}
	k.receive(binary.BigEndian.Uint32(b), op, b[4:])
}

func (s *ovSession) retry() {
	t := time.NewTicker(250 * time.Millisecond)
	defer t.Stop()
	for {
		select {
		case <-s.done:
			return
		case <-t.C:
		}
		s.mu.Lock()
		ks := s.keys
		s.mu.Unlock()
		for _, k := range ks {
			if k != nil {
				k.resend()
			}
		}
		if s.send.Load() != nil && s.ping > 0 && nowMs()-s.sent.Load() > s.ping.Milliseconds() {
			s.sendData(ovPing)
		}
	}
}

func (s *ovSession) sendData(b []byte) {
	k := s.send.Load()
	if k == nil {
		return
	}
	if s.comp {
		b = append([]byte{0xfa}, b...)
	}
	if p := k.data.Load().seal(k.id, s.peer, b); p != nil {
		s.write(p)
	}
}

// negotiate مصافحة TLS ثم تبادل المفاتيح، وفي المرة الأولى طلب الإعدادات.
func (s *ovSession) negotiate(k *ovKey, first bool) error {
	cfg := s.c.cfg
	select {
	case <-k.in.first: // رد الخادم على طلب البدء
	case <-s.done:
		return errDead
	case <-time.After(20 * time.Second):
		return errDead
	}
	t := tls.Client(ovControl{k}, &tls.Config{Certificates: cfg.certs, InsecureSkipVerify: true, VerifyConnection: cfg.verify, SessionTicketsDisabled: true})
	ctx, cancel := context.WithTimeout(s.c.v.ctx, 15*time.Second)
	defer cancel()
	if err := t.HandshakeContext(ctx); err != nil {
		return err
	}
	var secret [112]byte // pre-master 48، ثم عشوائيان 32
	rand.Read(secret[:])
	msg := append([]byte{0, 0, 0, 0, 2}, secret[:]...)
	str := func(x string) {
		if x == "" {
			msg = append(msg, 0, 0)
			return
		}
		msg = append(append(binary.BigEndian.AppendUint16(msg, uint16(len(x)+1)), x...), 0)
	}
	name := cmp.Or(cfg.cipher, "AES-256-GCM")
	str("V4,dev-type tun,link-mtu 1549,tun-mtu 1500,proto UDPv4,cipher " + name + ",auth " + cfg.auth + ",keysize 256,key-method 2,tls-client")
	str(cfg.user)
	str(cfg.pass)
	list := "AES-256-GCM:AES-128-GCM:CHACHA20-POLY1305"
	if strings.HasSuffix(cfg.cipher, "-CBC") {
		list += ":" + cfg.cipher
	}
	str("IV_VER=2.6.0\nIV_PLAT=android\nIV_NCP=2\nIV_PROTO=" + ovProto + "\nIV_CIPHERS=" + list + "\n")
	if _, err := t.Write(msg); err != nil {
		return err
	}
	b := make([]byte, 17000)
	n, err := t.Read(b)
	if err != nil {
		return err
	}
	if n < 69 || b[4] != 2 {
		if bytes.Contains(b[:n], []byte("AUTH_FAILED")) {
			return errAuth
		}
		return errDead
	}
	var remote [64]byte
	copy(remote[:], b[5:69])
	if first {
		push, err := s.pull(t, b)
		if err != nil {
			return err
		}
		if err := s.apply(push); err != nil {
			return err
		}
	}
	key := make([]byte, 256)
	if s.ekm {
		cs := t.ConnectionState()
		if key, err = cs.ExportKeyingMaterial("EXPORTER-OpenVPN-datakeys", nil, 256); err != nil {
			return err
		}
	} else {
		master := make([]byte, 48)
		prf10(master, secret[:48], "OpenVPN master secret", secret[48:80], remote[:32])
		prf10(key, master, "OpenVPN key expansion", secret[80:], remote[32:], s.sid[:], s.rsid[:])
	}
	d, err := newOVData(s.cipher, cfg.auth, key)
	if err != nil {
		return err
	}
	k.data.Store(d)
	s.c.last.Store(time.Now().Unix())
	if first {
		s.send.Store(k)
		s.c.cur.Store(s)
		s.c.mu.Lock()
		close(s.c.up)
		s.c.mu.Unlock()
		s.c.v.l.wake()
	} else {
		time.AfterFunc(time.Second, func() { s.send.Store(k) }) // الخادم يحتاج لحظة كي يفعّل مفتاحه الجديد
	}
	go func() { // رسائل لاحقة: إعادة تشغيل الخادم مثلاً
		for {
			n, err := t.Read(b)
			if err != nil {
				return
			}
			if m := string(b[:n]); strings.HasPrefix(m, "RESTART") || strings.HasPrefix(m, "HALT") || strings.HasPrefix(m, "AUTH_FAILED") {
				s.end(errDead)
				return
			}
		}
	}()
	return nil
}

func (s *ovSession) pull(t *tls.Conn, b []byte) (string, error) {
	got := make(chan struct{})
	defer close(got)
	go func() {
		for {
			t.Write([]byte("PUSH_REQUEST\x00"))
			select {
			case <-got:
				return
			case <-s.done:
				return
			case <-time.After(2 * time.Second):
			}
		}
	}()
	all := ""
	for {
		n, err := t.Read(b)
		if err != nil {
			return "", err
		}
		for _, m := range strings.Split(string(b[:n]), "\x00") {
			switch {
			case strings.HasPrefix(m, "AUTH_FAILED"):
				return "", errAuth
			case strings.HasPrefix(m, "PUSH_REPLY"):
				all += strings.TrimPrefix(m, "PUSH_REPLY")
				if !strings.HasSuffix(m, "push-continuation 2") {
					return all, nil
				}
			}
		}
	}
}

func (s *ovSession) apply(push string) error {
	s.cipher = cmp.Or(s.c.cfg.cipher, "BF-CBC")
	s.ping = 25 * time.Second
	var addr netip.Addr
	var dns []string
	for _, o := range strings.Split(push, ",") {
		f := strings.Fields(o)
		if len(f) < 2 {
			if o == "comp-lzo" {
				s.comp = true
			}
			continue
		}
		switch f[0] {
		case "ifconfig":
			addr, _ = netip.ParseAddr(f[1])
		case "peer-id":
			s.peer, _ = strconv.Atoi(f[1])
		case "cipher":
			s.cipher = strings.ToUpper(f[1])
		case "key-derivation", "protocol-flags":
			s.ekm = s.ekm || strings.Contains(o, "tls-ekm")
		case "ping":
			if n, err := strconv.Atoi(f[1]); err == nil && n > 0 {
				s.ping = time.Duration(max(n, 10)) * time.Second // أقل من ذلك يوقظ الراديو بلا داعٍ
			}
		case "dhcp-option":
			if len(f) > 2 && f[1] == "DNS" {
				if ip, err := netip.ParseAddr(f[2]); err == nil && ip.Is4() {
					dns = append(dns, f[2])
				}
			}
		case "comp-lzo":
			s.comp = true
		case "compress":
			return errKind
		}
	}
	if !addr.Is4() {
		return errDead
	}
	s.c.v.setDNS(dns)
	if s.c.n.setAddr(addr) {
		s.c.v.l.dropFlows() // عنوان جديد: ما كان مفتوحاً لن يكمل، فلتعد التطبيقات فتحه الآن
	}
	return nil
}

func (c *ovConf) verify(cs tls.ConnectionState) error {
	if len(cs.PeerCertificates) == 0 {
		return errDead
	}
	leaf := cs.PeerCertificates[0]
	in := x509.NewCertPool()
	for _, x := range cs.PeerCertificates[1:] {
		in.AddCert(x)
	}
	use := x509.ExtKeyUsageAny
	if c.serverEKU {
		use = x509.ExtKeyUsageServerAuth
	}
	if _, err := leaf.Verify(x509.VerifyOptions{Roots: c.roots, Intermediates: in, KeyUsages: []x509.ExtKeyUsage{use}}); err != nil {
		return err
	}
	cn := leaf.Subject.CommonName
	if (c.nameBy == "name" && cn != c.name) || (c.nameBy == "name-prefix" && !strings.HasPrefix(cn, c.name)) || (c.nameBy == "subject" && !strings.Contains(c.name, "CN="+cn)) {
		return errors.New("server name")
	}
	return nil
}

// ---- قناة التحكم الموثوقة ----

type ovSent struct {
	pid  uint32
	op   byte
	data []byte
	at   int64
	wait int64
}

type ovKey struct {
	s     *ovSession
	id    byte
	data  atomic.Pointer[ovData]
	heard atomic.Bool

	mu     sync.Mutex
	txNext uint32
	sent   []*ovSent
	rxNext uint32
	ooo    map[uint32][]byte
	in     *ovPipe
	room   chan struct{}
}

func (k *ovKey) packet(op byte, acks []uint32, pid *uint32, data []byte) []byte {
	b := []byte{byte(len(acks))}
	for _, a := range acks {
		b = binary.BigEndian.AppendUint32(b, a)
	}
	if len(acks) > 0 {
		k.s.mu.Lock()
		b = append(b, k.s.rsid[:]...)
		k.s.mu.Unlock()
	}
	if pid != nil {
		b = append(binary.BigEndian.AppendUint32(b, *pid), data...)
	}
	return k.s.wrap.seal(op<<3|k.id, k.s.sid, b)
}

func (k *ovKey) reliable(op byte, data []byte) {
	k.mu.Lock()
	p := &ovSent{pid: k.txNext, op: op, data: data, at: nowMs(), wait: 1000}
	k.txNext++
	k.sent = append(k.sent, p)
	k.mu.Unlock()
	k.s.write(k.packet(op, nil, &p.pid, data))
}

func (k *ovKey) resend() {
	k.mu.Lock()
	var due []*ovSent
	for _, p := range k.sent {
		if now := nowMs(); now-p.at >= p.wait {
			p.at, p.wait = now, min(p.wait*2, 8000)
			due = append(due, p)
		}
	}
	k.mu.Unlock()
	for _, p := range due {
		k.s.write(k.packet(p.op, nil, &p.pid, p.data))
	}
}

func (k *ovKey) acked(b []byte) {
	k.mu.Lock()
	for ; len(b) >= 4; b = b[4:] {
		id := binary.BigEndian.Uint32(b)
		for i, p := range k.sent {
			if p.pid == id {
				k.sent = append(k.sent[:i:i], k.sent[i+1:]...)
				break
			}
		}
	}
	k.mu.Unlock()
	select {
	case k.room <- struct{}{}:
	default:
	}
}

func (k *ovKey) receive(pid uint32, op byte, data []byte) {
	k.s.write(k.packet(opAck, []uint32{pid}, nil, nil))
	k.mu.Lock()
	defer k.mu.Unlock()
	if pid < k.rxNext || pid > k.rxNext+32 {
		return
	}
	k.ooo[pid] = bytes.Clone(data)
	for {
		d, ok := k.ooo[k.rxNext]
		if !ok {
			return
		}
		delete(k.ooo, k.rxNext)
		if k.rxNext++; k.rxNext == 1 {
			k.in.start() // الأولى طلب البدء نفسه
			continue
		}
		k.in.put(d)
	}
}

// ovControl قناة التحكم كما يراها TLS.
type ovControl struct{ k *ovKey }

func (c ovControl) Read(b []byte) (int, error) { return c.k.in.Read(b) }
func (c ovControl) Write(b []byte) (int, error) {
	n := len(b)
	for len(b) > 0 {
		for {
			c.k.mu.Lock()
			full := len(c.k.sent) >= 4
			c.k.mu.Unlock()
			if !full {
				break
			}
			select {
			case <-c.k.room:
			case <-c.k.s.done:
				return 0, errDead
			}
		}
		m := min(len(b), 1100)
		c.k.reliable(opControl, bytes.Clone(b[:m]))
		b = b[m:]
	}
	return n, nil
}
func (c ovControl) Close() error                     { c.k.in.close(); return nil }
func (c ovControl) LocalAddr() net.Addr              { return &net.UDPAddr{} }
func (c ovControl) RemoteAddr() net.Addr             { return &net.UDPAddr{} }
func (c ovControl) SetDeadline(time.Time) error      { return nil }
func (c ovControl) SetReadDeadline(time.Time) error  { return nil }
func (c ovControl) SetWriteDeadline(time.Time) error { return nil }

type ovPipe struct {
	mu    sync.Mutex
	cond  *sync.Cond
	b     []byte
	shut  bool
	first chan struct{}
	once  sync.Once
}

func newOVPipe() *ovPipe {
	p := &ovPipe{first: make(chan struct{})}
	p.cond = sync.NewCond(&p.mu)
	return p
}
func (p *ovPipe) start() { p.once.Do(func() { close(p.first) }) }
func (p *ovPipe) put(b []byte) {
	p.mu.Lock()
	p.b = append(p.b, b...)
	p.mu.Unlock()
	p.cond.Broadcast()
}
func (p *ovPipe) close() { p.mu.Lock(); p.shut = true; p.mu.Unlock(); p.cond.Broadcast() }
func (p *ovPipe) Read(b []byte) (int, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	for len(p.b) == 0 {
		if p.shut {
			return 0, os.ErrClosed
		}
		p.cond.Wait()
	}
	n := copy(b, p.b)
	p.b = p.b[n:]
	return n, nil
}

// ---- حماية قناة التحكم: tls-auth وtls-crypt ----

type ovWrap struct {
	mode   int // 0 بلا، 1 tls-auth، 2 tls-crypt
	hash   func() hash.Hash
	ko, ki []byte // مفاتيح HMAC للإرسال والاستقبال
	co, ci cipher.Block
	wkc    []byte
	pid    atomic.Uint32
	at     uint32
}

func (w *ovWrap) init(c *ovConf) (err error) {
	w.at = uint32(time.Now().Unix())
	part := func(k []byte, i int) (enc, mac []byte) { return k[i*128 : i*128+64], k[i*128+64 : i*128+128] }
	switch {
	case c.tlsCrypt != nil:
		w.mode, w.hash, w.wkc = 2, sha256.New, c.wkc
		eo, mo := part(c.tlsCrypt, 1) // العميل يرسل بالنصف الثاني
		ei, mi := part(c.tlsCrypt, 0)
		w.ko, w.ki = mo[:32], mi[:32]
		if w.co, err = aes.NewCipher(eo[:32]); err == nil {
			w.ci, err = aes.NewCipher(ei[:32])
		}
	case c.tlsAuth != nil:
		w.mode = 1
		if w.hash, err = hashOf(c.auth); err != nil {
			return
		}
		o, i := 0, 0
		if c.keyDir == 1 {
			o = 1
		} else if c.keyDir == 0 {
			i = 1
		}
		_, mo := part(c.tlsAuth, o)
		_, mi := part(c.tlsAuth, i)
		n := w.hash().Size()
		w.ko, w.ki = mo[:n], mi[:n]
	}
	return
}

func (w *ovWrap) mac(k []byte, parts ...[]byte) []byte {
	h := hmac.New(w.hash, k)
	for _, p := range parts {
		h.Write(p)
	}
	return h.Sum(nil)
}

func (w *ovWrap) seal(op byte, sid [8]byte, body []byte) []byte {
	head := append([]byte{op}, sid[:]...)
	if w.mode == 0 {
		return append(head, body...)
	}
	id := binary.BigEndian.AppendUint32(nil, w.pid.Add(1))
	id = binary.BigEndian.AppendUint32(id, w.at)
	if w.mode == 1 {
		m := w.mac(w.ko, id, head, body)
		return append(append(append(head, m...), id...), body...)
	}
	head = append(head, id...)
	m := w.mac(w.ko, head, body)
	enc := make([]byte, len(body))
	cipher.NewCTR(w.co, m[:16]).XORKeyStream(enc, body)
	head = append(append(head, m...), enc...)
	if op>>3 == opResetV3 {
		head = append(head, w.wkc...)
	}
	return head
}

// open يعيد ما بعد رقم الجلسة، أو nil إذا لم تصح الحزمة.
func (w *ovWrap) open(p []byte) []byte {
	if len(p) < 9 {
		return nil
	}
	head, p := p[:9], p[9:]
	switch w.mode {
	case 0:
		return p
	case 1:
		n := len(w.ki)
		if len(p) < n+8 {
			return nil
		}
		m, id, body := p[:n], p[n:n+8], p[n+8:]
		if !hmac.Equal(m, w.mac(w.ki, id, head, body)) {
			return nil
		}
		return body
	}
	if len(p) < 40 {
		return nil
	}
	id, m, enc := p[:8], p[8:40], p[40:]
	body := make([]byte, len(enc))
	cipher.NewCTR(w.ci, m[:16]).XORKeyStream(body, enc)
	if !hmac.Equal(m, w.mac(w.ki, head, id, body)) {
		return nil
	}
	return body
}

// ---- قناة البيانات ----

type ovData struct {
	eo, ei   cipher.AEAD
	ivo, ivi []byte
	bo, bi   cipher.Block // CBC
	ho, hi   []byte
	hash     func() hash.Hash
	pid      atomic.Uint32
	mu       sync.Mutex
	top      uint32
	seen     uint64 // نافذة منع إعادة الإرسال: آخر 64 حزمة
}

func newOVData(name, auth string, key []byte) (*ovData, error) {
	d := &ovData{}
	co, mo, ci, mi := key[:64], key[64:128], key[128:192], key[192:]
	n := 32
	if strings.Contains(name, "128") {
		n = 16
	} else if strings.Contains(name, "192") {
		n = 24
	}
	var err error
	switch {
	case strings.HasPrefix(name, "AES-") && strings.HasSuffix(name, "-GCM"):
		if d.eo, err = gcm(co[:n]); err == nil {
			d.ei, err = gcm(ci[:n])
		}
	case name == "CHACHA20-POLY1305":
		if d.eo, err = chacha20poly1305.New(co[:32]); err == nil {
			d.ei, err = chacha20poly1305.New(ci[:32])
		}
	case strings.HasPrefix(name, "AES-") && strings.HasSuffix(name, "-CBC"):
		if d.hash, err = hashOf(auth); err != nil {
			return nil, err
		}
		k := d.hash().Size()
		d.ho, d.hi = mo[:k], mi[:k]
		if d.bo, err = aes.NewCipher(co[:n]); err == nil {
			d.bi, err = aes.NewCipher(ci[:n])
		}
		return d, err
	default:
		return nil, fmt.Errorf("cipher %s", name)
	}
	d.ivo, d.ivi = mo[:8], mi[:8]
	return d, err
}

func (d *ovData) seal(id byte, peer int, b []byte) []byte {
	n := d.pid.Add(1)
	if n > 1<<32-1000 {
		return nil // نفد العداد؛ يجدد الخادم المفاتيح قبل ذلك بكثير
	}
	p := make([]byte, 0, len(b)+80)
	if peer >= 0 {
		p = binary.BigEndian.AppendUint32(p, uint32(opDataV2<<3|id)<<24|uint32(peer)&0xffffff)
	} else {
		p = append(p, opDataV1<<3|id)
	}
	h := len(p)
	if d.eo != nil {
		p = binary.BigEndian.AppendUint32(p, n)
		aad := p[h:]
		if peer >= 0 {
			aad = p
		}
		nonce := append(binary.BigEndian.AppendUint32(make([]byte, 0, 12), n), d.ivo...)
		ct := d.eo.Seal(nil, nonce, b, aad)
		tag := len(ct) - 16 // الوسم أولاً في OpenVPN
		return append(append(p, ct[tag:]...), ct[:tag]...)
	}
	plain := append(binary.BigEndian.AppendUint32(nil, n), b...)
	pad := 16 - len(plain)%16
	plain = append(plain, bytes.Repeat([]byte{byte(pad)}, pad)...)
	iv := make([]byte, 16, 16+len(plain))
	rand.Read(iv)
	cipher.NewCBCEncrypter(d.bo, iv).CryptBlocks(plain, plain)
	iv = append(iv, plain...)
	m := hmac.New(d.hash, d.ho)
	m.Write(iv)
	return append(m.Sum(p), iv...)
}

func (d *ovData) open(p []byte) []byte {
	h := 1
	if p[0]>>3 == opDataV2 {
		h = 4
	}
	if d.ei != nil {
		if len(p) < h+20 {
			return nil
		}
		aad := p[h : h+4]
		if h == 4 {
			aad = p[:8]
		}
		nonce := append(append(make([]byte, 0, 12), p[h:h+4]...), d.ivi...)
		ct := append(append(make([]byte, 0, len(p)), p[h+20:]...), p[h+4:h+20]...)
		b, err := d.ei.Open(ct[:0], nonce, ct, aad)
		if err != nil || !d.fresh(binary.BigEndian.Uint32(p[h:])) {
			return nil
		}
		return b
	}
	k := len(d.hi)
	if len(p) < h+k+32 || (len(p)-h-k)%16 != 0 {
		return nil
	}
	m := hmac.New(d.hash, d.hi)
	m.Write(p[h+k:])
	if subtle.ConstantTimeCompare(m.Sum(nil), p[h:h+k]) != 1 {
		return nil
	}
	iv, b := p[h+k:h+k+16], bytes.Clone(p[h+k+16:])
	cipher.NewCBCDecrypter(d.bi, iv).CryptBlocks(b, b)
	pad := int(b[len(b)-1])
	if pad < 1 || pad > 16 || len(b) < 4+pad || !d.fresh(binary.BigEndian.Uint32(b)) {
		return nil
	}
	return b[4 : len(b)-pad]
}

func (d *ovData) fresh(n uint32) bool {
	d.mu.Lock()
	defer d.mu.Unlock()
	switch {
	case n > d.top:
		d.seen = d.seen<<(n-d.top) | 1
		d.top = n
		return true
	case d.top-n >= 64 || d.seen>>(d.top-n)&1 == 1:
		return false
	}
	d.seen |= 1 << (d.top - n)
	return true
}

// prf10 دالة TLS 1.0 التي يشتق بها OpenVPN مفاتيحه مع الخوادم الأقدم من 2.6.
func prf10(out, secret []byte, label string, seeds ...[]byte) {
	seed := append([]byte(label), bytes.Join(seeds, nil)...)
	half := (len(secret) + 1) / 2
	clear(out)
	x := func(h func() hash.Hash, s []byte) {
		a := seed
		for o := out; len(o) > 0; {
			m := hmac.New(h, s)
			m.Write(a)
			a = m.Sum(nil)
			m = hmac.New(h, s)
			m.Write(a)
			m.Write(seed)
			o = o[subtle.XORBytes(o, o, m.Sum(nil)):]
		}
	}
	x(md5.New, secret[:half])
	x(sha1.New, secret[len(secret)-half:])
}
