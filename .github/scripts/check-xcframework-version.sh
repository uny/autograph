#!/usr/bin/env bash
#
# Refuse an Autograph.xcframework that names a version other than the one being released.
#
# Every envelope carries `sdk: autograph/<version>`, and the version is compiled into the framework
# from Gradle's `-Pversion`. A build without it succeeds and stamps `0.0.0-SNAPSHOT`. The published
# 0.14.0 framework did, while the Maven artifacts of the same release were right, because cd.yml
# passed the property to the publish and not to the framework build. Nothing else in the release looks
# at the value.
#
# Reads the string out of every slice's binary. Kotlin/Native stores string literals as UTF-16LE, so
# `strings` and `grep` do not see it.
#
# Usage:  check-xcframework-version.sh <path/to/Autograph.xcframework> <version without the leading v>
#
# Tested by check-xcframework-version.test.sh on every PR. ci.yml also runs it on a real framework, so a
# Kotlin upgrade that changes how the string is stored fails there and not during a release.

set -euo pipefail

xcframework="${1:-}"
version="${2:-}"
if [ -z "$xcframework" ] || [ ! -d "$xcframework" ] || [ -z "$version" ]; then
  echo "usage: $(basename "$0") <path/to/Name.xcframework> <version> (got '$xcframework' '$version')" >&2
  exit 2
fi

fail() {
  echo "::error::$1" >&2
  exit 1
}

# Every distinct `autograph/<version>` in the file, one per line. perl, because neither BSD nor GNU grep
# matches UTF-16. The version has to start with a digit, so a path such as `autograph/context` is not one.
sdk_ids() {
  LC_ALL=C perl -0777 -ne '
    my $prefix = join "", map { "$_\0" } split //, "autograph/";
    my %seen;
    while (/\Q$prefix\E((?:[0-9]\0)(?:[0-9A-Za-z.+\-]\0)*)/g) { (my $v = $1) =~ s/\0//g; $seen{$v} = 1 }
    print "autograph/$_\n" for sort keys %seen;
  ' "$1"
}

checked=0
for slice in "$xcframework"/*/; do
  slice="${slice%/}"
  [ -d "$slice" ] || continue
  # The only non-slice directory an xcframework root can hold is a code signature.
  case "$(basename "$slice")" in _*) continue ;; esac
  framework=$(find "$slice" -maxdepth 1 -name '*.framework' -type d | head -n 1)
  [ -n "$framework" ] || fail "$(basename "$slice"): no .framework bundle"
  binary="$framework/$(basename "$framework" .framework)"
  [ -f "$binary" ] || fail "$slice: no binary at $binary"

  found=$(sdk_ids "$binary")
  # Not a pass: it means this check can no longer read the binary, or the version is gone from it.
  [ -n "$found" ] || fail "$(basename "$slice"): no 'autograph/<version>' string in $binary"
  if [ "$found" != "autograph/$version" ]; then
    fail "$(basename "$slice"): the framework reports '$(printf '%s' "$found" | tr '\n' ' ')', expected 'autograph/$version' — was it built with -Pversion=$version?"
  fi
  echo "$(basename "$slice"): $found — ok"
  checked=$((checked + 1))
done

[ "$checked" -gt 0 ] || fail "$xcframework contains no framework slices"
