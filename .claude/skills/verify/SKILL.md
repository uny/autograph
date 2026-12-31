---
name: verify
description: Check on a cold iOS simulator what CI cannot see. Use it before merging a composeMultiplatform bump (Dependabot PRs included), and after changing Modifier.trackClick, the autocaptureTaps pointer loop, or the accessibility-tree walk in autograph-uikit.
---

# Verify Autograph on a cold device

CI already runs the unit tests, the sample-android instrumented tests and the sample-ios UI tests. A green CI
does not cover the changes below: `xcodebuild test` is an accessibility client, so it warms the state that a
real cold launch starts without.

| Change | Run |
|:--|:--|
| `composeMultiplatform` in `gradle/libs.versions.toml`, including a Dependabot PR | the cold check |
| `Modifier.trackClick`, or the `autocaptureTaps` pointer loop | the two unit tests that CONTRIBUTING.md names, then the cold check |
| `AccessibilityTree.kt`, or how a tap finds its element on iOS | the cold check |
| Anything else | CI is enough. Say that this check was not needed |

## The cold check

Read "Bumping dependencies" in [CONTRIBUTING.md](../../../CONTRIBUTING.md) first, from "needs a cold-device check" to
the end of "The second iOS check". It is the source for the steps and for the facts behind them. In short, from the
branch under test:

1. `.github/scripts/ios-cold-check.sh prepare --probe`. It builds the XCFramework and the sample, so run it in the
   background.
2. While it builds, call the iOS Simulator tool's `attach` with the UDID that `prepare` printed. Every run creates a new
   device, so the person has to grant access each time, and the taps cannot start until they do.
3. Take a screenshot with the simulator tool, then make the six taps that `prepare` prints, in that order. Read the
   positions from that screenshot: the tool states its own tap space (721x1568 on an iPhone 17 Pro on 2026-12-31), which
   is not the pixels / 3 that `prepare` prints.
4. `.github/scripts/ios-cold-check.sh verify`.
5. `.github/scripts/ios-cold-check.sh teardown`, always: also when `verify` failed, and when `prepare` failed or was
   interrupted. The probe patch and the simulator stay behind otherwise, and the next `prepare` stops.

What makes a run worthless:

- **Do not use the simulator tool's `inspect`, or `read_screen` on a tap, before the six taps are done.** They read the
  accessibility tree, and nobody has measured whether that warms the device. `screenshot` and plain taps by
  coordinate do not warm it.
- Do not run the UI tests on this simulator, and do not reuse one from an earlier run.
- A pass without `--probe` proves nothing. If `verify` says the device was warm, tear down and start again.

## Report

Give the output of `verify` as it is, the commit it ran on, and what was not checked. Do not commit the probe patch. If
the taps could not be made, say that the check did not run. A successful `prepare` only shows that the app launched.
