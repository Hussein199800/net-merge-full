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
}

// ruleFor الأخص أولاً: الموقع ثم التطبيق ثم عنوان الخروج العام.
func (e *Engine) ruleFor(uid int, dst netip.Addr) route { return e.ruleForName(uid, e.names.get(dst)) }

func (e *Engine) ruleForName(uid int, host string) route {
	cfg := e.config()
	for h := host; h != ""; {
		if k := cfg.Sites[h]; k != "" {
			return route{k, cfg.Strict}
		}
		_, h, _ = strings.Cut(h, ".")
	}
	if r := cfg.Rules[uid]; r != "" && r != "auto" {
		return route{key: r}
	}
	return route{cfg.Exit, cfg.Strict && cfg.Exit != ""}
}

// pick يختار خطاً لاتصال جديد حسب القاعدة ثم الوضع العام.
func (e *Engine) pick(r route, udp bool, port int, tried map[*Link]bool) (*Link, error) {
	cfg := e.config()
	rule := r.key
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
		return float64(l.busyFlows(now)+1) / w
	})
}
