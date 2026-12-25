#!/usr/bin/env bash
#
# Tests for check-xcframework-version.sh. The "binaries" are files holding UTF-16LE strings between other
# bytes, which is how Kotlin/Native stores a string literal.
#
# Usage: .github/scripts/check-xcframework-version.test.sh

set -euo pipefail

script_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
subject="$script_dir/check-xcframework-version.sh"

workdir=$(mktemp -d)
trap 'rm -rf "$workdir"' EXIT

# $1 = xcframework dir, $2 = slice name, then the strings its binary holds.
add_slice() {
  local fw="$1/$2/Autograph.framework"
  mkdir -p "$fw"
  shift 2
  perl -e 'binmode STDOUT; print "\xcf\xfa\xed\xfe"; for (@ARGV) { print "\x01\xff", (map { "$_\0" } split //), "\0\0" }' \
    -- "$@" >"$fw/Autograph"
}

fresh() {
  local dir="$workdir/$1.xcframework"
  rm -rf "$dir"
  mkdir -p "$dir"
  printf '%s\n' "$dir"
}

failures=0
# $1 = case name, $2 = expected exit code, $3 = xcframework, $4 = version, $5 = expected stderr substring
expect() {
  local name="$1" want="$2" want_err="${5:-}" got=0 err
  err=$("$subject" "$3" "$4" 2>&1 >/dev/null) || got=$?
  if [ "$got" != "$want" ]; then
    echo "FAIL $name: exit $got, wanted $want"; echo "  stderr: $err"; failures=$((failures + 1)); return
  fi
  if [ -n "$want_err" ] && [[ "$err" != *"$want_err"* ]]; then
    echo "FAIL $name: stderr lacks '$want_err'"; echo "  stderr: $err"; failures=$((failures + 1)); return
  fi
  echo "ok   $name"
}

xcf=$(fresh match); add_slice "$xcf" ios-arm64 screen autograph/1.0.0; add_slice "$xcf" ios-arm64-simulator autograph/1.0.0
expect "both slices name the version" 0 "$xcf" 1.0.0
mkdir "$xcf/_CodeSignature"
expect "_CodeSignature is not a slice" 0 "$xcf" 1.0.0

xcf=$(fresh prerelease); add_slice "$xcf" ios-arm64 autograph/1.0.0-rc.1
expect "a pre-release version matches" 0 "$xcf" 1.0.0-rc.1
expect "a pre-release is not the release" 1 "$xcf" 1.0.0 "reports 'autograph/1.0.0-rc.1'"

xcf=$(fresh path); add_slice "$xcf" ios-arm64 autograph/context autograph/1.0.0
expect "a path is not a version" 0 "$xcf" 1.0.0

# The published 0.14.0 framework.
xcf=$(fresh snapshot); add_slice "$xcf" ios-arm64 autograph/0.0.0-SNAPSHOT
expect "a build without -Pversion fails" 1 "$xcf" 0.14.0 "reports 'autograph/0.0.0-SNAPSHOT', expected 'autograph/0.14.0'"

xcf=$(fresh prefix); add_slice "$xcf" ios-arm64 autograph/1.0.01
expect "a longer version is not a match" 1 "$xcf" 1.0.0 "reports 'autograph/1.0.01'"

xcf=$(fresh one); add_slice "$xcf" ios-arm64 autograph/1.0.0; add_slice "$xcf" ios-arm64-simulator autograph/0.0.0-SNAPSHOT
expect "a single stale slice fails" 1 "$xcf" 1.0.0 "ios-arm64-simulator: the framework reports"

xcf=$(fresh two); add_slice "$xcf" ios-arm64 autograph/0.9.0 autograph/1.0.0
expect "two versions in one binary fail" 1 "$xcf" 1.0.0 "autograph/0.9.0 autograph/1.0.0"

# --- no vacuous green -----------------------------------------------------------------------

xcf=$(fresh none); add_slice "$xcf" ios-arm64 screen
expect "a binary without the string fails" 1 "$xcf" 1.0.0 "no 'autograph/<version>' string"

xcf=$(fresh empty)
expect "empty xcframework fails" 1 "$xcf" 1.0.0 "no framework slices"

xcf=$(fresh halfbuilt); add_slice "$xcf" ios-arm64 autograph/1.0.0; mkdir "$xcf/ios-arm64-simulator"
expect "a slice without a framework fails" 1 "$xcf" 1.0.0 "ios-arm64-simulator: no .framework bundle"

xcf=$(fresh nobinary); mkdir -p "$xcf/ios-arm64/Autograph.framework"
expect "framework without a binary fails" 1 "$xcf" 1.0.0 "no binary at"

expect "missing xcframework is a usage error" 2 "$workdir/nope.xcframework" 1.0.0 "usage:"
expect "missing version is a usage error" 2 "$xcf" "" "usage:"

if [ "$failures" -ne 0 ]; then
  echo "$failures failing case(s)"
  exit 1
fi
echo "all cases passed"
