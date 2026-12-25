// labvpn خادم WireGuard للاختبار على منفذ محدد؛ يكتب ملف العميل ثم يبقى يعمل.
// الاستعمال: labvpn <port> <endpoint> <conf file>
package main

import (
	"os"
	"strconv"

	"rawafid/engine"
)

func main() {
	port, _ := strconv.Atoi(os.Args[1])
	conf, _, _, err := engine.LabVPN(port, os.Args[2], nil)
	if err == nil {
		err = os.WriteFile(os.Args[3], []byte(conf), 0o644)
	}
	if err != nil {
		panic(err)
	}
	select {}
}
