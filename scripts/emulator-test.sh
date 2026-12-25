#!/usr/bin/env bash
# يشغّل اختبار النفق الحقيقي على محاكٍ متصل، ثم يتأكد أن نسخة release تعمل.
set -uo pipefail
P=com.rawafid.app; mkdir -p emu; ok=0
adb install -r -g apk/debug/app-x86_64-debug.apk && adb install -r -t apk/androidTest/debug/*.apk || exit 1
adb logcat -c
adb shell am instrument -w $P.test/androidx.test.runner.AndroidJUnitRunner | tee emu/result.txt
grep -q "^OK (" emu/result.txt || ok=1
adb pull /sdcard/Android/data/$P/files emu/ 2>/dev/null
adb logcat -d > emu/logcat.txt
grep -E "rawafid|AndroidRuntime|GoLog" emu/logcat.txt | tail -60

# release: مصغّر بـ R8، فنتأكد أن المحرك والواجهة يعملان فيه أيضاً
adb uninstall $P.test >/dev/null; adb uninstall $P >/dev/null; adb logcat -c
adb install -g apk/release/app-x86_64-release.apk || exit 1
adb shell appops set $P ACTIVATE_VPN allow
adb shell am start -W -n $P/.MainActivity
sleep 8
tap() { adb shell uiautomator dump /sdcard/u.xml >/dev/null; adb shell cat /sdcard/u.xml | python3 -c "
import re,sys
m=re.search(r'text=\"$1\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"',sys.stdin.read())
if not m: sys.exit('no $1 button')
a=list(map(int,m.groups()));print((a[0]+a[2])//2,(a[1]+a[3])//2)" | xargs -r adb shell input tap; }
tap Start; sleep 12
adb exec-out screencap -p > emu/release.png
adb shell ip addr | grep -q 10.111.222.1 && echo "release: tunnel up" || { echo "release: NO TUNNEL"; ok=1; }
n=$(adb shell "curl -s -m 25 -o /dev/null -w %{size_download} https://speed.cloudflare.com/__down?bytes=1000000"); echo "release: downloaded $n"
[ "$n" = 1000000 ] || ok=1
adb logcat -d | grep -A15 "FATAL EXCEPTION" && ok=1
exit $ok
