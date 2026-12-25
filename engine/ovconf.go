package engine

import (
	"bufio"
	"crypto/tls"
	"crypto/x509"
	"encoding/hex"
	"encoding/pem"
	"net/netip"
	"strconv"
	"strings"
)

type ovRemote struct {
	host, port string
	tcp        bool
}

// ovConf ملف ‎.ovpn بعد قراءته. الأوامر التي تخص نظام التشغيل (routes وscripts) لا تُنفذ أبداً.
type ovConf struct {
	remotes      []ovRemote
	roots        *x509.CertPool
	certs        []tls.Certificate
	serverEKU    bool
	name, nameBy string // verify-x509-name
	cipher, auth string
	comp         bool
	needAuth     bool
	user, pass   string
	tlsAuth      []byte // 256 بايت، أو nil
	keyDir       int    // -1 بلا اتجاه
	tlsCrypt     []byte
	wkc          []byte // tls-crypt-v2
}

func staticKey(s string) ([]byte, error) {
	in := false
	var b strings.Builder
	for _, x := range strings.Split(s, "\n") {
		x = strings.TrimSpace(x)
		switch {
		case strings.HasPrefix(x, "-----BEGIN"):
			in = true
		case strings.HasPrefix(x, "-----END"):
			in = false
		case in:
			b.WriteString(x)
		}
	}
	k, err := hex.DecodeString(b.String())
	if err != nil || len(k) != 256 {
		return nil, errConf
	}
	return k, nil
}

func parseOV(text string) (*ovConf, error) {
	c := &ovConf{auth: "SHA1", keyDir: -1}
	inline := map[string]string{}
	port, proto := "1194", "udp"
	type rem struct{ host, port, proto string }
	var rems []rem
	var rows [][]string
	sc := bufio.NewScanner(strings.NewReader(strings.ReplaceAll(strings.TrimPrefix(text, "\ufeff"), "\r", "")))
	sc.Buffer(nil, 1<<20)
	for sc.Scan() {
		s := strings.TrimSpace(sc.Text())
		if s == "" || s[0] == '#' || s[0] == ';' {
			continue
		}
		if s[0] == '<' && strings.HasSuffix(s, ">") {
			tag := s[1 : len(s)-1]
			if tag == "connection" || tag == "/connection" {
				continue // محتواه أسطر remote عادية
			}
			var b strings.Builder
			closed := false
			for sc.Scan() {
				if strings.TrimSpace(sc.Text()) == "</"+tag+">" {
					closed = true
					break
				}
				b.WriteString(sc.Text() + "\n")
			}
			if !closed {
				return nil, errConf
			}
			inline[tag] = b.String()
			continue
		}
		if i := strings.IndexAny(s, "#;"); i > 0 && (s[i-1] == ' ' || s[i-1] == '\t') {
			s = s[:i]
		}
		f := strings.Fields(strings.ReplaceAll(s, `"`, ""))
		if len(f) > 0 {
			rows = append(rows, f)
		}
	}
	for _, f := range rows {
		arg := func(i int) string {
			if i < len(f) {
				return f[i]
			}
			return ""
		}
		switch strings.TrimPrefix(f[0], "--") {
		case "remote":
			rems = append(rems, rem{arg(1), arg(2), arg(3)})
		case "port", "rport":
			port = arg(1)
		case "proto":
			proto = arg(1)
		case "dev", "dev-type":
			if strings.HasPrefix(arg(1), "tap") {
				return nil, errKind
			}
		case "secret":
			return nil, errKind // مفتاح ثابت بلا TLS: قديم وغير آمن
		case "ca", "cert", "key", "tls-auth", "tls-crypt", "tls-crypt-v2", "pkcs12":
			if _, ok := inline[f[0]]; !ok && arg(1) != "[inline]" {
				return nil, errFiles
			}
			if f[0] == "tls-auth" && arg(2) != "" {
				c.keyDir, _ = strconv.Atoi(arg(2))
			}
		case "key-direction":
			c.keyDir, _ = strconv.Atoi(arg(1))
		case "cipher":
			c.cipher = strings.ToUpper(arg(1))
		case "auth":
			c.auth = strings.ToUpper(arg(1))
		case "comp-lzo", "compress":
			// نرسل بلا ضغط دائماً (الضغط ثغرة معروفة)، بالترويسة التي ينتظرها الخادم
			if f[0] == "compress" && arg(1) != "" && arg(1) != "lzo" {
				return nil, errKind
			}
			c.comp = f[0] == "comp-lzo" || arg(1) == "lzo"
		case "auth-user-pass":
			c.needAuth = true
		case "remote-cert-tls":
			c.serverEKU = arg(1) == "server"
		case "ns-cert-type":
			c.serverEKU = true
		case "verify-x509-name":
			c.nameBy = arg(len(f) - 1)
			if c.nameBy != "name" && c.nameBy != "name-prefix" {
				c.name, c.nameBy = strings.Join(f[1:], " "), "subject"
			} else {
				c.name = strings.Join(f[1:len(f)-1], " ")
			}
		}
	}
	for _, r := range rems {
		if r.port == "" {
			r.port = port
		}
		if r.proto == "" {
			r.proto = proto
		}
		if n, err := strconv.Atoi(r.port); err != nil || n < 1 || n > 65535 || r.host == "" {
			return nil, errConf
		}
		if ip, err := netip.ParseAddr(r.host); (err == nil && !ip.Is4()) || strings.HasSuffix(r.proto, "6") {
			continue
		}
		c.remotes = append(c.remotes, ovRemote{r.host, r.port, strings.HasPrefix(r.proto, "tcp")})
	}
	if len(rems) > 0 && len(c.remotes) == 0 {
		return nil, errV4
	}
	if len(c.remotes) == 0 || inline["ca"] == "" {
		return nil, errConf
	}
	c.roots = x509.NewCertPool()
	if !c.roots.AppendCertsFromPEM([]byte(inline["ca"])) {
		return nil, errConf
	}
	if inline["cert"] != "" && inline["key"] != "" {
		k, err := tls.X509KeyPair([]byte(inline["cert"]), []byte(inline["key"]))
		if err != nil {
			return nil, errConf
		}
		c.certs = []tls.Certificate{k}
	}
	if s, ok := inline["auth-user-pass"]; ok {
		c.needAuth = true
		l := strings.Split(s, "\n")
		if len(l) >= 2 {
			c.user, c.pass = l[0], l[1]
		}
	}
	var err error
	if s := inline["tls-auth"]; s != "" {
		if c.tlsAuth, err = staticKey(s); err != nil {
			return nil, err
		}
	}
	if s := inline["tls-crypt"]; s != "" {
		if c.tlsCrypt, err = staticKey(s); err != nil {
			return nil, err
		}
	}
	if s := inline["tls-crypt-v2"]; s != "" {
		p, _ := pem.Decode([]byte(s))
		if p == nil {
			return nil, errConf
		}
		b := p.Bytes
		if len(b) <= 256 {
			return nil, errConf
		}
		c.tlsCrypt, c.wkc = b[:256], b[256:]
	}
	if _, err := hashOf(c.auth); err != nil {
		return nil, errKind
	}
	return c, nil
}
