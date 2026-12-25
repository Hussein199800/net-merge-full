// Package mobile واجهة المحرك لـ Android عبر gomobile (أنواع بسيطة وJSON فقط).
package mobile

import (
	"context"
	"encoding/json"
	"runtime/debug"
	"sync"

	"rawafid/engine"
)

type Host interface {
	Bind(link int64, fd int) bool
	Owner(proto int, srcIP string, srcPort int, dstIP string, dstPort int) int
	Event(kind string, linkKey string, linkName string)
}

type Engine struct {
	e      *engine.Engine
	mu     sync.Mutex
	cancel context.CancelFunc
}

func NewEngine(h Host) *Engine {
	debug.SetMemoryLimit(160 << 20) // يشدد جمع الذاكرة قبل أن يضيّق النظام على الخدمة
	return &Engine{e: engine.New(h)}
}

func VirtualDNS() string { return engine.VirtualDNS }

func (m *Engine) StartTun(fd int, mtu int) error { return m.e.StartTun(fd, mtu) }
func (m *Engine) StopTun()                       { m.e.StopTun() }
func (m *Engine) Close()                         { m.e.Close() }
func (m *Engine) SetActive(a bool)               { m.e.SetActive(a) }

func (m *Engine) SetLinks(js string) error {
	l, err := engine.ParseLinks(js)
	if err == nil {
		m.e.SetLinks(l)
	}
	return err
}

func (m *Engine) SetConfig(js string) error {
	c, err := engine.ParseConfig(js)
	if err == nil {
		m.e.SetConfig(c)
	}
	return err
}

// CheckVPN يتعرف على إعداد VPN ويعيد وصفه JSON. نص الخطأ رمز: conf، kind، ipv4، split، files.
func CheckVPN(conf string) (string, error) {
	i, err := engine.CheckVPN(conf)
	if err != nil {
		return "", err
	}
	b, _ := json.Marshal(i)
	return string(b), nil
}

// TestVPN يتصل بالخادم فعلاً ويعيد JSON فيه ip وcountry وping. نص الخطأ: handshake أو auth أو net.
func (m *Engine) TestVPN(conf string) (string, error) {
	r, err := m.e.TestVPN(conf)
	if err != nil {
		return "", err
	}
	b, _ := json.Marshal(r)
	return string(b), nil
}

// TestDNS زمن جواب الخادم بالمللي ثانية.
func (m *Engine) TestDNS(js string) (float64, error) {
	var d engine.DNSConfig
	if err := json.Unmarshal([]byte(js), &d); err != nil {
		return 0, err
	}
	return m.e.TestDNS(d)
}

func (m *Engine) Snapshot() string { b, _ := json.Marshal(m.e.Snapshot()); return string(b) }

// SpeedTest ينتظر حتى الانتهاء. idsJSON قائمة معرّفات الخطوط.
func (m *Engine) SpeedTest(idsJSON string) (string, error) {
	var ids []int64
	if err := json.Unmarshal([]byte(idsJSON), &ids); err != nil {
		return "", err
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	m.mu.Lock()
	m.cancel = cancel
	m.mu.Unlock()
	r, err := m.e.SpeedTest(ctx, ids)
	if err != nil {
		return "", err
	}
	b, _ := json.Marshal(r)
	return string(b), nil
}

func (m *Engine) CancelSpeedTest() {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.cancel != nil {
		m.cancel()
	}
}
