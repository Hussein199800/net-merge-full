package engine

import "testing"

// خط سريع مقيس، وآخر لم يُقس وعليه اتصالات خلفية: متى يأخذ الثاني أول اتصال؟
func TestSpreadReachesUnmeasuredLine(t *testing.T) {
	for chatter, want := range map[int]int{0: 4, 2: 11, 4: 17} {
		fast, idle := newLink(LinkInfo{ID: 1, Key: "cellular"}), newLink(LinkInfo{ID: 2, Key: "wifi"})
		fast.peak = 50e6
		idle.opening.Store(int32(chatter))
		n := 1
		for ; n <= 40; n++ {
			l := spread([]*Link{fast, idle}, 1)
			if l == idle {
				break
			}
			l.opening.Add(1)
		}
		t.Logf("background flows=%d: connection #%d goes to the other line", chatter, n)
		if n > want {
			t.Errorf("chatter %d: #%d, want at most #%d", chatter, n, want)
		}
	}
}
