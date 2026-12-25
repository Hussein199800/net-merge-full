package engine

import (
	"context"
	"errors"
	"io"
	"net"
	"net/http"
	"strings"
	"syscall"
	"time"
)

// pingDNS سؤال عن الجذر، يجيبه كل خادم أسماء.
var pingDNS = []byte{0x52, 0x56, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 2, 0, 1}

// probeOnce زمن فتح اتصال TCP حقيقي عبر الخط. رفض الاتصال يعني أن الخط يعمل.
func (e *Engine) probeOnce(l *Link, target string, limit time.Duration) (float64, bool) {
	ctx, cancel := context.WithTimeout(e.ctx, limit)
	defer cancel()
	t := time.Now()
	if _, ok := l.core().(*ssCore); ok {
		// خادم Shadowsocks يقبل الاتصال حتى بمفتاح خاطئ: لا يثبت عمله إلا جواب حقيقي
		h, _, _ := net.SplitHostPort(target)
		ok := e.ask(ctx, l, h, pingDNS, true) != nil
		return float64(time.Since(t).Microseconds()) / 1000, ok
	}
	c, err := e.open(ctx, l, "tcp", target)
	if err != nil && !errors.Is(err, syscall.ECONNREFUSED) {
		return 0, false
	}
	if c != nil {
		c.Close()
	}
	return float64(time.Since(t).Microseconds()) / 1000, true
}

// probeAny يسأل كل الأهداف معاً ويكتفي بأول جواب.
func (e *Engine) probeAny(l *Link, limit time.Duration) (float64, int, bool) {
	type r struct {
		ms float64
		i  int
		ok bool
	}
	ch := make(chan r, len(e.probeTargets))
	for i, t := range e.probeTargets {
		go func() { ms, ok := e.probeOnce(l, t, limit); ch <- r{ms, i, ok} }()
	}
	for range e.probeTargets {
		if x := <-ch; x.ok {
			return x.ms, x.i, true
		}
	}
	return 0, 0, false
}

// limit مهلة فحص الخط المشتبه به: قصيرة لسرعة التحويل، وأطول للخطوط بطيئة الاستجابة.
func (l *Link) limit() time.Duration {
	p, _, _, ok := l.quality()
	if !ok {
		return 2500 * time.Millisecond
	}
	return time.Duration(min(max(4*p, 1500), 3000)) * time.Millisecond
}

func (e *Engine) probeLoop(l *Link) {
	n, good, skipped, downs := 0, 0, 0, 0
	suspect := false
	lastRx := int64(-1)
	for {
		rx := l.rx.Load()
		var ms float64
		ok, passive := false, false
		if !suspect && !e.active.Load() && l.st() == stUp && lastRx >= 0 && rx-lastRx > 2048 && skipped < 4 {
			// يستقبل بيانات فعلاً، فلا حاجة إلى إيقاظ الراديو لسؤاله
			ok, passive = true, true
			skipped++
		} else {
			skipped = 0
			if !suspect && l.st() == stUp {
				// الهدف ثابت ما دام يجيب كي تكون قياسات التذبذب متجانسة
				ms, ok = e.probeOnce(l, e.probeTargets[good], 2*time.Second)
			}
			if !ok {
				ms, good, ok = e.probeAny(l, l.limit())
			}
		}
		lastRx = l.rx.Load()
		select {
		case <-l.stop:
			return
		case <-e.ctx.Done():
			return
		default:
		}
		if !ok && l.st() == stUp && lastRx-rx > 4096 {
			ok = true // الخط مزدحم لكنه ينقل بيانات فعلاً: لا نقطع اتصالاته ولا نسجل قياساً
		} else if !passive {
			e.record(l, ms, ok)
		}
		if ok && n%60 == 0 && e.ipURL != "" && !passive {
			go e.fetchIP(l)
		}
		var wait time.Duration
		switch {
		case l.st() == stDown:
			if suspect = true; ok {
				wait = 700 * time.Millisecond // تأكيد العودة
			} else {
				downs++
				wait = min(time.Duration(downs)*4*time.Second, 30*time.Second)
			}
		case !ok:
			suspect, wait = true, 300*time.Millisecond // تأكيد سريع قبل إعلان السقوط
		default:
			suspect, downs = false, 0
			wait = e.probeEvery(rx != lastRx || passive)
		}
		if ok {
			n++
		} else {
			n = 0
		}
		select {
		case <-l.stop:
			return
		case <-e.ctx.Done():
			return
		case <-time.After(wait):
		case <-l.kick:
			suspect = true
			time.Sleep(100 * time.Millisecond)
		}
	}
}

// probeEvery كل كم يُفحص خط سليم. كل فحص على خط خامل يوقظ راديو الهاتف نحو عشر ثوانٍ، وهو أكبر
// مصدر لاستهلاك البطارية. والانقطاع أثناء الاستخدام لا ينتظر هذا الموعد: يوقظ الفاحصَ أول تأخر.
func (e *Engine) probeEvery(traffic bool) time.Duration {
	low := e.config().LowPower
	switch {
	case e.active.Load():
		return 4 * time.Second
	case !e.running():
		return 30 * time.Minute // لا دمج ولا شاشة: لا داعي للفحص
	case low && !traffic:
		return 5 * time.Minute
	case low:
		return time.Minute
	case !traffic:
		return 90 * time.Second
	}
	return 20 * time.Second
}

func (e *Engine) record(l *Link, ms float64, ok bool) {
	l.mu.Lock()
	if ok {
		l.fails = 0
	} else {
		ms = -1
		l.fails++
		l.good = 0
	}
	l.samples = append(l.samples, ms)
	if len(l.samples) > probeWindow {
		l.samples = l.samples[1:]
	}
	fails := l.fails
	if !ok && l.vpn != nil && fails%2 == 0 {
		defer l.vpn.core.rotate()
	}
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

	prev := l.st()
	if ok && prev == stDown { // خط متقطع: لا نعيد إليه الاتصالات من أول نجاح
		l.mu.Lock()
		l.good++
		early := l.good < 2
		l.mu.Unlock()
		if early {
			return
		}
	}
	switch {
	case ok && prev != stUp:
		l.mu.Lock()
		l.samples = []float64{ms} // بداية قياس جديدة بعد العودة
		l.weak = false
		l.good = 0
		l.mu.Unlock()
		l.state.Store(int32(stUp))
		e.event("up", l)
		if v := e.currentVPN(); v != nil && l.vpn == nil && v.l.st() != stUp {
			v.l.wake() // خط جديد قد يصل إلى خادم النفق
		}
		if e.config().Mode == "saver" {
			e.reroute() // عاد خط غير محدود: لا نكمل على بيانات الهاتف
		}
	case !ok && prev != stDown && fails >= 2:
		l.state.Store(int32(stDown))
		if prev == stUp {
			e.event("down", l)
		}
		if l.vpn == nil { // ما بداخل النفق يكمل إذا عاد من خط آخر
			l.dropFlows()
		}
		e.doh.forget(l)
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
