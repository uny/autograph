#!/bin/bash
# usage: probe-auto.sh <udid> <app>; prints one AUTO line per scenario
xcrun simctl install "$1" "$2"
id=$(/usr/libexec/PlistBuddy -c "Print :CFBundleIdentifier" "$2/Info.plist")
want() { case $1 in
  push) echo 'Home:(none)|Detail:Home|Home:Detail|Detail:Home';;
  navview) echo 'Home:(none)|Detail:Home|Home:Detail|Detail:Home';;
  deeplink|restored) echo 'Detail:(none)|List:Detail|Home:List';;
  tabs) echo 'A:(none)|B:A|A:B|B:A';;
  sheet) echo 'Home:(none)|Sheet:Home|Cover:Sheet';;
  swap) echo 'Home:(none)';; esac; }
bad=0
for s in push navview deeplink restored tabs sheet swap; do
  xcrun simctl launch --console --terminate-running-process "$1" "$id" -autograph-swiftui-screens -probe-auto $s > out.txt 2>&1 &
  p=$!; for _ in $(seq 60); do kill -0 $p 2>/dev/null || break; sleep 1; done; kill $p 2>/dev/null
  got=$(grep -a "^AUTO" out.txt | sed "s/^AUTO $s //"); [ "$got" = "$(want $s)" ] && r=ok || { r=DIFFERENT; bad=1; tail -3 out.txt; }
  echo "AUTORESULT $s $r got=$got"
done
exit $bad
