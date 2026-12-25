#!/usr/bin/env bash
# يشغّل اختبار النفق الحقيقي على محاكٍ متصل، ثم يتأكد أن نسخة release تعمل.
set -u
P=com.rawafid.app; mkdir -p emu; ok=0
adb install -r -g apk/debug/app-x86_64-debug.apk && adb install -r -t apk/androidTest/debug/*.apk || exit 1
# بعض صور المحاكي لا تشغّل بيانات الهاتف بعد الإقلاع؛ نتأكد من وجودها قبل اختبار الدمج
cell() { for i in $(seq 25); do adb shell dumpsys connectivity | grep -E "NetworkAgentInfo.*CELLULAR|NetworkAgentInfo.*MOBILE" | grep -q "CONNECTED" && return 0; sleep 1; done; return 1; }
adb shell svc data enable; adb shell svc wifi disable
if ! cell; then
  echo "emulator: no mobile data, toggling airplane mode"
  adb shell cmd connectivity airplane-mode enable; sleep 3; adb shell cmd connectivity airplane-mode disable
  cell && echo "emulator: mobile data is up" || { echo "emulator: STILL NO MOBILE DATA"; adb shell dumpsys telephony.registry | grep -E "mServiceState|mDataConnectionState|mDataActivity" | cut -c1-300; }
fi
adb shell svc wifi enable; sleep 5
adb logcat -c
timeout 480 adb shell am instrument -w $P.test/androidx.test.runner.AndroidJUnitRunner | tee emu/result.txt
grep -q "^OK (" emu/result.txt || ok=1
adb pull /sdcard/Android/data/$P/files emu/ 2>/dev/null
adb logcat -d > emu/logcat.txt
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
