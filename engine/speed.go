package engine

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"sync"
	"sync/atomic"
	"time"
)

const speedHost = "https://speed.cloudflare.com"

// httpClient عميل تمر كل طلباته، ومنها DNS، عبر الخط المحدد.
func (e *Engine) httpClient(l *Link) *http.Client {
	res := &net.Resolver{PreferGo: true, Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
		var last error
		for _, s := range dnsServers(l) {
			c, err := e.dial(ctx, l, network, hostPort(s))
			if err == nil {
				return c, nil
			}
			last = err
		}
		return nil, last
	}}
	return &http.Client{Transport: &http.Transport{
		DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
			h, p, err := net.SplitHostPort(addr)
			if err != nil {
				return nil, err
			}
			ips := []string{h}
			if net.ParseIP(h) == nil {
				if ips, err = res.LookupHost(ctx, h); err != nil {
					return nil, err
				}
			}
			var last error = errNoLink
			for _, ip := range ips {
				c, err := e.dial(ctx, l, "tcp", net.JoinHostPort(ip, p))
				if err == nil {
					return &counted{c, l}, nil
				}
				last = err
			}
			return nil, last
		},
		TLSHandshakeTimeout: 8 * time.Second, MaxIdleConnsPerHost: 8, DisableCompression: true,
	}}
}

type SpeedResult struct {
	Down float64 `json:"down"` // بت/ث
	Up   float64 `json:"up"`
	Used int64   `json:"used"` // بايت
}

// SpeedTest قياس حقيقي على الخطوط المطلوبة معاً (خط واحد، أو كلها للسرعة الإجمالية).
func (e *Engine) SpeedTest(ctx context.Context, ids []int64) (SpeedResult, error) {
	var ls []*Link
	for _, id := range ids {
		e.mu.RLock()
		if l := e.links[id]; l != nil {
			ls = append(ls, l)
		}
		e.mu.RUnlock()
	}
	if len(ls) == 0 {
		return SpeedResult{}, errNoLink
	}
	var r SpeedResult
	d, n, err := e.phase(ctx, ls, 7*time.Second, func(ctx context.Context, c *http.Client, cnt *atomic.Int64) error {
		req, _ := http.NewRequestWithContext(ctx, "GET", speedHost+"/__down?bytes=50000000", nil)
		resp, err := c.Do(req)
		if err != nil {
			return err
		}
		defer resp.Body.Close()
		if resp.StatusCode != 200 {
			return fmt.Errorf("speed server: %s", resp.Status)
		}
		_, err = io.Copy(io.Discard, io.TeeReader(resp.Body, adder{cnt}))
		return err
	})
	r.Down, r.Used = d, n
	if err != nil {
		return r, err
	}
	u, n, _ := e.phase(ctx, ls, 5*time.Second, func(ctx context.Context, c *http.Client, cnt *atomic.Int64) error {
		body := io.TeeReader(io.LimitReader(zeros{}, 25e6), adder{cnt})
		req, _ := http.NewRequestWithContext(ctx, "POST", speedHost+"/__up", body)
		req.ContentLength = 25e6
		resp, err := c.Do(req)
		if err != nil {
			return err
		}
		resp.Body.Close()
		return nil
	})
	r.Up = u
	r.Used += n
	return r, nil
}

// phase يشغّل 4 اتصالات لكل خط ويقيس بعد أول ثانية ونصف (تجاهل بداية TCP البطيئة).
func (e *Engine) phase(ctx context.Context, ls []*Link, d time.Duration, f func(context.Context, *http.Client, *atomic.Int64) error) (float64, int64, error) {
	ctx, cancel := context.WithTimeout(ctx, d)
	defer cancel()
	var cnt atomic.Int64
	var wg sync.WaitGroup
	var emu sync.Mutex
	var first error
	for _, l := range ls {
		hc := e.httpClient(l)
		defer hc.CloseIdleConnections()
		for i := 0; i < 4; i++ {
			wg.Add(1)
			go func() {
				defer wg.Done()
				for ctx.Err() == nil {
					if err := f(ctx, hc, &cnt); err != nil {
						if ctx.Err() == nil {
							emu.Lock()
							first = err
							emu.Unlock()
						}
						return
					}
				}
			}()
		}
	}
	done := make(chan struct{})
	go func() { wg.Wait(); close(done) }()
	select {
	case <-time.After(1500 * time.Millisecond):
	case <-done:
	}
	b0, t0 := cnt.Load(), time.Now()
	<-done
	n := cnt.Load()
	el := time.Since(t0).Seconds()
	if n == 0 {
		if first == nil {
			first = errors.New("no data received")
		}
		return 0, 0, first
	}
	if el < 0.2 {
		return 0, n, errors.New("test ended early")
	}
	return float64(n-b0) * 8 / el, n, nil
}

type adder struct{ n *atomic.Int64 }

func (a adder) Write(b []byte) (int, error) { a.n.Add(int64(len(b))); return len(b), nil }

type zeros struct{}

func (zeros) Read(b []byte) (int, error) { clear(b); return len(b), nil }
