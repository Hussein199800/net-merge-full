#!/usr/bin/env bash
# يشغّل اختبار النفق الحقيقي على محاكٍ متصل، ثم يتأكد أن نسخة release تعمل.
set -u
adb() { timeout 120 adb "$@"; } # محاكٍ متجمد لا يعلق الجولة كلها
P=com.rawafid.app; rm -rf emu; mkdir -p emu; ok=0
adb install -r -g apk/debug/app-x86_64-debug.apk && adb install -r -t apk/androidTest/debug/*.apk || exit 1
# للتشخيص فقط: هل بيانات الهاتف متصلة في هذه الصورة؟ لا نطفئ Wi-Fi هنا، فذلك علّق محاكي Android 14
timeout 20 adb shell svc data enable
timeout 20 adb shell dumpsys telephony.registry | grep -oE "mDataConnectionState=[0-9-]+|mDataRegState=[0-9]+\([A-Z_]+\)" | sort | uniq -c
adb logcat -c
# خادما VPN حقيقيان على هذا الجهاز؛ يراه المحاكي بالعنوان 10.0.2.2. المنفذ 8388 تحجزه خدمة الحزمة نفسها
chmod +x apk/labvpn; apk/labvpn 51820 10.0.2.2:51820 wg.conf & srv=$!
ss-server -s 0.0.0.0 -p 18388 -k lab-only -m chacha20-ietf-poly1305 -u >ss.log 2>&1 & srv="$srv $!"
timeout 900 adb logcat > emu/live.txt & srv="$srv $!"
(while sleep 3; do echo "$(date +%T) free=$(free -m | awk '/Mem/{print $7}')MB $(ps -C qemu-system-x86_64,qemu-system-x86_64-headless,netsimd -o comm=,rss= | xargs)"; done > emu/host.txt) & srv="$srv $!"
# emu/died: توقفت عملية المحاكي نفسها. هذه وحدها تستحق إعادة، لا فشل الاختبار
trap 'kill $srv 2>/dev/null; pgrep -f qemu-system >/dev/null || touch emu/died' EXIT
sleep 2; [ -s wg.conf ] || { echo "no WireGuard server"; exit 1; }
ss="ss://$(printf 'chacha20-ietf-poly1305:lab-only' | base64 -w0)@10.0.2.2:18388"
timeout 480 adb shell am instrument -w -e wg "$(base64 -w0 wg.conf)" -e ss "$(printf %s "$ss" | base64 -w0)" $P.test/androidx.test.runner.AndroidJUnitRunner | tee emu/result.txt
grep -q "^OK (" emu/result.txt || ok=1
adb pull /sdcard/Android/data/$P/files emu/ 2>/dev/null
adb logcat -d > emu/logcat.txt || { echo "device not answering; last lines:"; cp emu/live.txt emu/logcat.txt; tail -25 emu/live.txt; tail -12 emu/host.txt; sudo dmesg | tail -25; }
grep -E " rawafid|AndroidRuntime|GoLog" emu/logcat.txt | tail -60

# release: مصغّر بـ R8، فنتأكد أن المحرك والواجهة يعملان فيه أيضاً
adb uninstall $P >/dev/null; adb logcat -c
adb install -g apk/release/app-x86_64-release.apk || exit 1
adb shell appops set $P ACTIVATE_VPN allow
adb shell am start -W -n $P/.MainActivity
sleep 8
tap() { adb shell uiautomator dump /sdcard/u.xml >/dev/null; adb shell cat /sdcard/u.xml | python3 -c "
import re,sys
m=re.search(r'text=\"$1\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"',sys.stdin.read())
if not m: sys.exit('no button')
a=list(map(int,m.groups()));print((a[0]+a[2])//2,(a[1]+a[3])//2)" | xargs -r adb shell input tap; }
tap "Start merging"; sleep 12
adb exec-out screencap -p > emu/release.png
adb shell ip addr | grep -q 10.111.222.1 && echo "release: tunnel up" || { echo "release: NO TUNNEL"; ok=1; }
get() { local r; r=$(adb shell "content call --uri content://$P.test.traffic --method get --arg 'https://speed.cloudflare.com/__down?bytes=1000000'" | tr -d '\r' | cut -c1-300); echo "$r" | grep -aoE "n=[0-9]+|e=.*"; echo "$r" | grep -aq "n=1000000"; }
get && echo "release: download ok" || { echo "release: DOWNLOAD FAILED"; ok=1; }
adb logcat -d | grep -A15 "FATAL EXCEPTION" && ok=1

# قتل العملية فجأة: يجب أن تعود الخدمة والنفق وحدهما
adb root >/dev/null; sleep 3; adb wait-for-device
a=$(adb shell pidof $P); adb shell kill -9 $a; up=0
for i in $(seq 40); do sleep 1; b=$(adb shell pidof $P); if [ -n "$b" ] && [ "$a" != "$b" ] && adb shell ip addr | grep -q 10.111.222.1; then up=$i; break; fi; done
sleep 4
[ $up -gt 0 ] && get && echo "release: recovered ${up}s after kill" || { echo "release: DID NOT RECOVER"; ok=1; }
adb logcat -d > emu/logcat-release.txt
exit $ok
