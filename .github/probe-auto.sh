#!/bin/bash
# usage: probe-auto.sh <udid> <app>; prints one AUTO line per scenario
xcrun simctl install "$1" "$2"
id=$(/usr/libexec/PlistBuddy -c "Print :CFBundleIdentifier" "$2/Info.plist")
want() { case $1 in
  push) echo 'Home:(none)|Detail:Home|Home:Detail|Detail:Home';;
  navview) echo 'Home:(none)|Detail:Home|Home:Detail|Detail:Home';;
  deeplink|restored|deeplinkback|restoredback) echo 'Detail:(none)|List:Detail|Home:List';;
  tabs) echo 'A:(none)|B:A|A:B|B:A';;
  sheet) echo 'Home:(none)|Sheet:Home|Cover:Sheet';;
  deeplinkplain) echo '(none yet)';;
  restoredagain) echo 'Detail:(none)|Home:Detail|Detail:Home|Home:Detail';;
  pagesplain) echo 'One:(none)|Detail:One|One:Detail';;
  pages) echo 'One:(none)|Detail:One|Two:Detail';;
  nonfwd) echo 'Child:(none)';;
  swap) echo 'Home:(none)';; esac; }
bad=0
data=$(xcrun simctl get_app_container "$1" "$id" data)
for s in ${SCENARIOS:-pagesplain pagesplain@main pagesturn pagesturn@main pagesdeep pagesdeep@main lazy lazy@main deeplinkback deeplinkback@main restoredback restoredback@main push@main sheet sheet sheet@main}; do
  rm -f "$data/Documents/probe.txt"
  xcrun simctl launch --console --terminate-running-process "$1" "$id" -autograph-swiftui-screens -probe-auto $s > out.txt 2>&1 &
  p=$!; for _ in $(seq 60); do kill -0 $p 2>/dev/null || break; sleep 1; done; kill $p 2>/dev/null
  got=$(grep -a "^AUTO" "$data/Documents/probe.txt" | sed "s/^AUTO $s //")
  if [ "$got" = "$(want $s)" ]; then r=ok; else r=DIFFERENT; bad=1; echo "-- console"; tail -5 out.txt; fi
  if [ $r != ok ] || [ "${s#deeplink}" != "$s" ] || true; then command cat "$data/Documents/probe.txt"; fi
  echo "AUTORESULT $s $r got=$got"
done
exit 0
