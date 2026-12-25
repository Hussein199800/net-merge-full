//go:build linux

// netlab يشغّل المحرك على TUN حقيقي في لينكس، بخطوط = واجهات شبكة (SO_BINDTODEVICE).
// الاستعمال: netlab <tun> <iface>[,<iface>...]  ويطبع لقطة كل ثانية.
package main

import (
	"encoding/json"
	"fmt"
	"os"
	"strings"
	"syscall"
	"time"
	"unsafe"

	"rawafid/engine"
)

type host struct{ names []string }

func (h host) Bind(l int64, fd int) bool {
	return syscall.SetsockoptString(fd, syscall.SOL_SOCKET, syscall.SO_BINDTODEVICE, h.names[l]) == nil
}
func (host) Owner(int, string, int, string, int) int { return -1 }
func (host) Event(k, key, n string)                  { fmt.Println("EVENT", k, n) }

func main() {
	fd, err := syscall.Open("/dev/net/tun", syscall.O_RDWR, 0)
	if err != nil {
		panic(err)
	}
	var ifr [40]byte
	copy(ifr[:15], os.Args[1])
	*(*uint16)(unsafe.Pointer(&ifr[16])) = syscall.IFF_TUN | syscall.IFF_NO_PI
	if _, _, e := syscall.Syscall(syscall.SYS_IOCTL, uintptr(fd), syscall.TUNSETIFF, uintptr(unsafe.Pointer(&ifr))); e != 0 {
		panic(e)
	}
	h := host{strings.Split(os.Args[2], ",")}
	e := engine.New(h)
	e.SetActive(true)
	var ls []engine.LinkInfo
	for i, n := range h.names {
		ls = append(ls, engine.LinkInfo{ID: int64(i), Key: n, Name: n})
	}
	e.SetLinks(ls)
	e.SetConfig(engine.Config{Mode: "speed"})
	if c, err := engine.ParseConfig(os.Getenv("NETLAB_CONFIG")); err == nil {
		e.SetConfig(c)
	}
	if err := e.StartTun(fd, 1500); err != nil {
		panic(err)
	}
	for range time.Tick(time.Second) {
		b, _ := json.Marshal(e.Snapshot())
		fmt.Println(string(b))
	}
}
