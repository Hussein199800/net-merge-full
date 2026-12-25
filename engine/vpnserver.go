package engine

import (
	"context"
	"crypto/ecdh"
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"fmt"
	"io"
	"net"
	"os"
	"sync"

	"golang.zx2c4.com/wireguard/conn"
	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun"
)

// LabVPN خادم WireGuard حقيقي للاختبارات فقط (المختبر والمحاكي). لا يستدعيه التطبيق، فلا يدخل في مكتبته.
// يفك الحزم ثم يخرجها إلى الإنترنت بمحرك ثانٍ. يعيد ملف إعداد العميل.
func LabVPN(port int, endpoint string, dial func(ctx context.Context, network, addr string) (net.Conn, error)) (conf string, out *Engine, stop func(), err error) {
	key := func() *ecdh.PrivateKey { k, _ := ecdh.X25519().GenerateKey(rand.Reader); return k }
	srv, cli := key(), key()
	p := &labPipe{up: make(chan []byte, 1024), down: make(chan []byte, 1024), done: make(chan struct{}), ev: make(chan tun.Event, 1)}
	d := device.NewDevice(p, conn.NewDefaultBind(), device.NewLogger(device.LogLevelError, "labvpn "))
	if err = d.IpcSet(fmt.Sprintf("private_key=%s\nlisten_port=%d\npublic_key=%s\nallowed_ip=10.2.0.2/32\n", hex.EncodeToString(srv.Bytes()), port, hex.EncodeToString(cli.PublicKey().Bytes()))); err == nil {
		err = d.Up()
	}
	if err != nil {
		d.Close()
		return
	}
	out = New(labHost{})
	out.ipURL = ""
	if dial != nil {
		out.dial = func(ctx context.Context, _ *Link, network, addr string) (net.Conn, error) {
			return dial(ctx, network, addr)
		}
	}
	out.SetLinks([]LinkInfo{{ID: 1, Key: "wan", Name: "wan"}})
	if err = out.startDevice(labEnd{p}, vpnMTU); err != nil {
		return
	}
	noRACK(out.tun.s)
	b := base64.StdEncoding.EncodeToString
	conf = fmt.Sprintf("[Interface]\nPrivateKey = %s\nAddress = 10.2.0.2/32\nDNS = %s\n\n[Peer]\nPublicKey = %s\nAllowedIPs = 0.0.0.0/0, ::/0\nEndpoint = %s\n", b(cli.Bytes()), VirtualDNS, b(srv.PublicKey().Bytes()), endpoint)
	return conf, out, func() { d.Close(); out.Close() }, nil
}

type labHost struct{}

func (labHost) Bind(int64, int) bool                    { return true }
func (labHost) Owner(int, string, int, string, int) int { return -1 }
func (labHost) Event(string, string, string)            {}

// labPipe جهاز TUN في الذاكرة: طرف لـ WireGuard وطرف (labEnd) للمحرك.
type labPipe struct {
	up, down chan []byte
	done     chan struct{}
	once     sync.Once
	ev       chan tun.Event
}

func (p *labPipe) File() *os.File           { return nil }
func (p *labPipe) MTU() (int, error)        { return vpnMTU, nil }
func (p *labPipe) Name() (string, error)    { return "lab", nil }
func (p *labPipe) Events() <-chan tun.Event { return p.ev }
func (p *labPipe) BatchSize() int           { return 1 }
func (p *labPipe) Close() error             { p.once.Do(func() { close(p.done); close(p.ev) }); return nil }
func (p *labPipe) Read(b [][]byte, sizes []int, off int) (int, error) {
	select {
	case x := <-p.down:
		sizes[0] = copy(b[0][off:], x)
		return 1, nil
	case <-p.done:
		return 0, os.ErrClosed
	}
}
func (p *labPipe) Write(b [][]byte, off int) (int, error) {
	for _, x := range b {
		select {
		case p.up <- append([]byte(nil), x[off:]...):
		case <-p.done:
			return 0, os.ErrClosed
		}
	}
	return len(b), nil
}

type labEnd struct{ p *labPipe }

func (e labEnd) Close() error { return nil }
func (e labEnd) Read(b []byte) (int, error) {
	select {
	case x := <-e.p.up:
		return copy(b, x), nil
	case <-e.p.done:
		return 0, io.EOF
	}
}
func (e labEnd) Write(b []byte) (int, error) {
	select {
	case e.p.down <- append([]byte(nil), b...):
		return len(b), nil
	case <-e.p.done:
		return 0, io.EOF
	}
}
