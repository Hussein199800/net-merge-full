package engine

import (
	"math"
	"net/netip"
	"strings"
)

// route قاعدة اتصال: خط أو سلوك، وهل يُمنع الخروج من غيره.
type route struct {
	key    string
	strict bool
	dns    bool // سؤال DNS لا يكشف عنوانك للموقع، فيجوز أن يستعين بخط آخر إذا تأخر
}

// ruleFor الأخص أولاً: الموقع ثم التطبيق ثم عنوان الخروج العام.
// host الاسم المقروء من الاتصال إن عُرف؛ وإلا فأحدث اسم أعطاه DNS للعنوان.
func (e *Engine) ruleFor(uid int, dst netip.Addr, host string) route {
	cfg := e.config()
	if len(cfg.Sites) > 0 {
		if k := siteRule(&cfg, host); k != "" {
			return siteRoute(k, cfg.Strict)
		}
		if host == "" || strings.HasSuffix(host, "cloudflare-ech.com") { // اسم ظاهري يخفي الحقيقي
			if n := e.names.get(dst); len(n) > 0 {
				if k := siteRule(&cfg, n[0]); k != "" {
					return siteRoute(k, cfg.Strict)
				}
			}
		}
	}
	if r := cfg.Rules[uid]; r != "" && r != "auto" {
		return route{key: r}
	}
	return route{key: cfg.Exit, strict: cfg.Strict && cfg.Exit != ""}
}

// siteRoute قاعدة موقع: خط بعينه، أو ping، أو auto أي كل الخطوط حتى مع عنوان خروج عام.
func siteRoute(k string, strict bool) route {
	if k == "auto" {
		return route{}
	}
	r := route{key: k}
	r.strict = strict && r.pinned()
	return r
}

// pinned هل القاعدة خط بعينه؟
func (r route) pinned() bool { return r.key != "" && r.key != "ping" && r.key != "nometered" }

// misplaced هل صار مكان اتصال جارٍ مخالفاً للإعدادات؟
func (e *Engine) misplaced(l *Link, r route) bool {
	i := l.Info()
	if (r.key == VPNKey) != (i.Key == VPNKey) {
		return true
	}
	other := func(ok func(LinkInfo) bool) bool {
		for _, x := range e.all() {
			if n := x.Info(); x != l && x.st() == stUp && !n.Disabled && ok(n) {
				return true
			}
		}
		return false
	}
	switch {
	case r.pinned():
		return i.Key != r.key && (r.strict || other(func(n LinkInfo) bool { return n.Key == r.key }))
	case r.key == "nometered":
		return i.Metered
	}
	return i.Metered && e.config().Mode == "saver" && other(func(n LinkInfo) bool { return !n.Metered && !n.Backup })
}

// reroute ينهي الاتصالات المخالفة وحدها كي تعيد التطبيقات فتحها من الخط الصحيح.
func (e *Engine) reroute() {
	for _, l := range e.every() {
		l.mu.Lock()
		fs := make([]flow, 0, len(l.flows))
		for f := range l.flows {
			fs = append(fs, f)
		}
		l.mu.Unlock()
		for _, f := range fs {
			if e.misplaced(l, f.route()) {
				l.remove(f)
				f.linkDown()
			}
		}
	}
}

// pick يختار خطاً لاتصال جديد حسب القاعدة ثم الوضع العام.
func (e *Engine) pick(r route, udp bool, port int, tried map[*Link]bool) (*Link, error) {
	cfg := e.config()
	rule := r.key
	if rule == VPNKey { // هو أو لا شيء: من طلب إخفاء عنوانه لا نكشفه إذا سقط النفق
		v := e.currentVPN()
		switch {
		case v == nil || v.l.st() == stDown:
			return nil, errBlocked
		case tried[v.l]:
			return nil, errWait
		}
		return v.l, nil
	}
	if r.pinned() && !r.dns {
		for l := range tried { // الخط المختار يعمل لكن الموقع بطيء: لا نكشف عنواناً آخر بسبب البطء
			if i := l.Info(); i.Key == rule && !i.Disabled && l.st() == stUp {
				return nil, errWait
			}
		}
	}
	var up, maybe []*Link
	for _, l := range e.all() {
		if tried[l] || l.Info().Disabled {
			continue
		}
		if r.strict && l.Info().Key != rule {
			continue
		}
		if rule == "nometered" && l.Info().Metered {
			continue
		}
		switch l.st() {
		case stUp:
			up = append(up, l)
		case stUnknown:
			maybe = append(maybe, l)
		}
	}
	c := up
	if len(c) == 0 {
		c = maybe
	}
	if len(c) == 0 {
		if rule == "nometered" || r.strict {
			return nil, errBlocked
		}
		return nil, errNoLink
	}
	// خط محدد للتطبيق: يُستخدم ما دام متاحاً، وإلا نكمل بالبقية كي لا ينقطع التطبيق
	for _, l := range c {
		if l.Info().Key == rule {
			return l, nil
		}
	}
	if main := filter(c, func(l *Link) bool { return !l.Info().Backup }); len(main) > 0 {
		c = main
	}
	if len(c) == 1 {
		return c[0], nil
	}
	if rule == "ping" {
		return best(c, latency), nil
	}
	switch cfg.Mode {
	case "speed":
		return spread(c, 1), nil
	case "stability":
		return e.steady(c), nil
	case "gaming":
		g := best(c, latency)
		if udp || (port != 80 && port != 443) {
			return g, nil
		}
		// التصفح والتنزيل بعيداً عن خط اللعبة
		return spread(filter(c, func(l *Link) bool { return l != g }), 1), nil
	case "saver":
		if free := filter(c, func(l *Link) bool { return !l.Info().Metered }); len(free) > 0 {
			return spread(free, 1), nil
		}
		return spread(c, 1), nil
	default:
		return spread(c, 0.35), nil
	}
}

func filter(in []*Link, ok func(*Link) bool) (r []*Link) {
	for _, l := range in {
		if ok(l) {
			r = append(r, l)
		}
	}
	return
}

func best(c []*Link, score func(*Link) float64) *Link {
	var b *Link
	bs := math.Inf(1)
	for _, l := range c {
		if s := score(l); b == nil || s < bs {
			b, bs = l, s
		}
	}
	return b
}

func latency(l *Link) float64 {
	p, j, loss, ok := l.quality()
	if !ok {
		return 1e6
	}
	return p + 2*j + 10*loss
}

func stabilityScore(l *Link) float64 {
	p, j, loss, ok := l.quality()
	if !ok {
		return 1e6
	}
	return p + 4*j + 40*loss
}

// steady يبقى على الخط الحالي ما لم يصبح غيره أفضل بوضوح، تجنباً للتنقل المتكرر.
func (e *Engine) steady(c []*Link) *Link {
	b := best(c, stabilityScore)
	e.mu.Lock()
	defer e.mu.Unlock()
	for _, l := range c {
		if l.Info().ID == e.sticky && stabilityScore(l) < 1.5*stabilityScore(b)+20 {
			return l
		}
	}
	e.sticky = b.Info().ID
	return b
}

// spread يوزع بحسب (الاتصالات النشطة+1)/السعة المقيسة. الخط غير المجرَّب لا يقل وزنه عن 30%
// من الأسرع حتى يحصل على فرصة قياس. meteredFactor يخفف الاعتماد على الخطوط المحدودة.
func spread(c []*Link, meteredFactor float64) *Link {
	if len(c) == 1 {
		return c[0]
	}
	max := 250e3
	peaks := make(map[*Link]float64, len(c))
	for _, l := range c {
		l.mu.Lock()
		peaks[l] = l.peak
		l.mu.Unlock()
		max = math.Max(max, peaks[l])
	}
	now := nowMs()
	return best(c, func(l *Link) float64 {
		w := math.Max(peaks[l], 0.3*max)
		if l.Info().Metered {
			w *= meteredFactor
		}
		return float64(l.busyFlows(now)+int(l.opening.Load())+1) / w
	})
}
