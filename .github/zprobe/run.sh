# usage: run.sh <simulator udid>...   Builds the probe once and traces every mode on each simulator.
cd "$(dirname "$0")"; S=$(xcrun --sdk iphonesimulator --show-sdk-path); O=$(mktemp -d); cp -R P.app "$O"
F="-target arm64-apple-ios16.0-simulator -sdk $S -swift-version 5"
xcrun swiftc $F -parse-as-library -emit-library -static -emit-module -module-name Autograph Autograph.swift -o "$O/libAutograph.a" -emit-module-path "$O/Autograph.swiftmodule"
xcrun swiftc $F -module-name P -I "$O" -L "$O" -lAutograph ../../Sources/AutographUI/AutographScreen.swift ../../Sources/AutographUI/AppFrameworkCaptures.swift main.swift -o "$O/P.app/P" 2>&1 | grep error: 
codesign -s - --force "$O/P.app"
one() { xcrun simctl bootstatus "$1" -b >/dev/null 2>&1; xcrun simctl install "$1" "$O/P.app"
  for m in ${MODES:-push restored restoredPager pagedUnder lazyUnder tabUnder popRoot nonfwd}; do
    for try in 1 2 3 4; do
      out=$(xcrun simctl launch --console-pty --terminate-running-process "$1" probe.za $m 2>&1)
      if grep -aq "^ZA" <<< "$out"; then grep -a "^ZA" <<< "$out"; break; fi
      echo "-- $m, try $try:"; echo "$out" | head -20; sleep 15
    done
  done; }
for u in "$@"; do one "$u" > "$O/$u.log" & done; wait
for u in "$@"; do echo "=== $(xcrun simctl list devices | grep "$u")"; cat "$O/$u.log"; done
