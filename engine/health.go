package engine

import (
	"context"
	"errors"
	"io"
	"net/http"
	"strings"
	"syscall"
	"time"
)

// probeOnce زمن فتح اتصال TCP حقيقي عبر الخط. رفض الاتصال يعني أن الخط يعمل.
func (e *Engine) probeOnce(l *Link, target string) (float64, bool) {
	ctx, cancel := context.WithTimeout(e.ctx, 2*time.Second)
	defer cancel()
	t := time.Now()
	c, err := e.dial(ctx, l, "tcp", target)
	if err != nil && !errors.Is(err, syscall.ECONNREFUSED) {
		return 0, false
	}
	if c != nil {
		c.Close()
	}
	return float64(time.Since(t).Microseconds()) / 1000, true
}

func (e *Engine) probeRest(l *Link, skip int) (float64, int, bool) {
	type r struct {
		ms float64
		i  int
		ok bool
	}
	ch := make(chan r, len(e.probeTargets))
	n := 0
	for i, t := range e.probeTargets {
		if i != skip {
			n++
			go func() { ms, ok := e.probeOnce(l, t); ch <- r{ms, i, ok} }()
		}
	}
	for ; n > 0; n-- {
		if x := <-ch; x.ok {
			return x.ms, x.i, true
		}
	}
	return 0, skip, false
}

func (e *Engine) probeLoop(l *Link) {
	n, good := 0, 0
	for {
		// الهدف ثابت ما دام يجيب كي تكون قياسات التذبذب متجانسة، وعند فشله تُجرب البقية معاً
		rx := l.rx.Load()
		ms, ok := e.probeOnce(l, e.probeTargets[good])
		if !ok {
			ms, good, ok = e.probeRest(l, good)
		}
		select {
		case <-l.stop:
			return
		case <-e.ctx.Done():
			return
		default:
		}
		if !ok && l.st() == stUp && l.rx.Load()-rx > 4096 {
			ok = true // الخط مزدحم لكنه ينقل بيانات فعلاً: لا نقطع اتصالاته ولا نسجل قياساً
		} else {
			e.record(l, ms, ok)
		}
		if ok && n%60 == 0 && e.ipURL != "" {
			go e.fetchIP(l)
		}
		if ok {
			n++
		} else {
			n = 0
		}
		wait := 20 * time.Second
		if e.active.Load() {
			wait = 4 * time.Second
		}
		if !ok && l.st() != stDown {
			wait = 500 * time.Millisecond // تأكيد سريع قبل إعلان السقوط
		} else if !ok {
			wait = 8 * time.Second
		}
		select {
		case <-l.stop:
			return
		case <-e.ctx.Done():
			return
		case <-time.After(wait):
		case <-l.kick:
			time.Sleep(200 * time.Millisecond)
		}
	}
}

func (e *Engine) record(l *Link, ms float64, ok bool) {
	l.mu.Lock()
	if ok {
		l.fails = 0
	} else {
		ms = -1
		l.fails++
	}
	l.samples = append(l.samples, ms)
	if len(l.samples) > probeWindow {
		l.samples = l.samples[1:]
	}
	fails := l.fails
	p, _, loss, meas := quality(l.samples)
	weakBefore := l.weak
	if len(l.samples) >= 5 && meas {
		if l.weak {
			l.weak = loss >= 10 || p > 350
		} else {
			l.weak = loss >= 20 || p > 500
		}
	}
	weak := l.weak
	l.mu.Unlock()

	switch prev := l.st(); {
	case ok && prev != stUp:
		l.mu.Lock()
		l.samples = []float64{ms} // بداية قياس جديدة بعد العودة
		l.weak = false
		l.mu.Unlock()
		l.state.Store(int32(stUp))
		e.event("up", l)
	case !ok && prev != stDown && fails >= 2:
		l.state.Store(int32(stDown))
		if prev == stUp {
			e.event("down", l)
		}
		l.dropFlows()
	case ok && weak != weakBefore:
		if weak {
			e.event("weak", l)
		} else {
			e.event("recovered", l)
		}
	}
}

// fetchIP العنوان العام للخط، لاكتشاف خطين على الاشتراك نفسه.
func (e *Engine) fetchIP(l *Link) {
	ctx, cancel := context.WithTimeout(e.ctx, 8*time.Second)
	defer cancel()
	req, _ := http.NewRequestWithContext(ctx, "GET", e.ipURL, nil)
	hc := e.httpClient(l)
	defer hc.CloseIdleConnections()
	r, err := hc.Do(req)
	if err != nil {
		return
	}
	defer r.Body.Close()
	b, _ := io.ReadAll(io.LimitReader(r.Body, 4096))
	for _, s := range strings.Split(string(b), "\n") {
		if ip, ok := strings.CutPrefix(s, "ip="); ok {
			l.mu.Lock()
			l.publicIP = strings.TrimSpace(ip)
			l.mu.Unlock()
		}
		if cc, ok := strings.CutPrefix(s, "loc="); ok {
			l.mu.Lock()
			l.country = strings.TrimSpace(cc)
			l.mu.Unlock()
		}
	}
}
