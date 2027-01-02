# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and from 1.0.0 the project follows
[Semantic Versioning](https://semver.org/spec/v2.0.0.html). What each artifact guarantees is in the
README's Stability section and in [ADR 0001](docs/adr/0001-public-api-evolution.md).

## [Unreleased]

### Changed

- **Built against Compose Multiplatform 1.12.2, up from 1.12.1** ([#320]). A patch release. The README's
  requirement stays at 1.12.0 as the version to build against, but Gradle's highest-version rule resolves
  1.12.2 for every consumer that does not ask for a newer one. A consumer that forces CMP back to an older
  version is on an untested combination. The `compileSdk` floor does not move. The cold-device tap check
  CONTRIBUTING requires for a CMP bump passed on 1.12.2: on a fresh iOS 26.4 simulator, verified cold on every
  press, 6/6 taps were attributed correctly and the two explicitly tracked ones were not double-reported.

### Fixed

- **Android: a native tap could carry another Activity's context if the screen capture was installed late**
  ([#332]). This needs all of: the tap capture already installed, `installAutographNativeScreenCapture` called
  on the same `ScopeStack` while an Activity was on screen, a second Activity resumed beside it (as in split
  screen), and a tap in the first before it resumed again. An app that installs both captures in
  `Application.onCreate()` records what it did before.

  What changes in the data, for those taps only: they no longer carry the second Activity's `screen`,
  `section`, `screen_view_id` or `autographScope` properties. They carry what the app declared outside any
  captured surface, such as a frame it pushed by hand or a `TrackedScreen` in the first Activity, which the
  second Activity could previously override or hide. Without such a declaration they have no screen. From the
  first Activity's next resume its taps carry its own context, as before.

## [1.0.0] - 2026-12-31

The first stable release. From here on, a breaking change to a stable artifact waits for 2.0.

### Stability

What each artifact guarantees within 1.x ([#283], [ADR 0001](docs/adr/0001-public-api-evolution.md) §1):

- **`autograph-core`, `autograph-context`**: SemVer ABI stable. Binary-compatible.
- **`autograph-compose`, `autograph-uikit`, `autograph-android`, `autograph-segment`**: stable API,
  constrained toolchain. The same source and binary rules, but a major bump of a dependency they do
  not control may force a break: the Compose compiler, the iOS SDK / Xcode, the Android SDK and AGP,
  and the Segment SDK, respectively.
- **`AutographUI`, `AutographSegmentSwift`** (Swift package products): stable API, constrained
  toolchain, for Swift source only. Swift code that compiles against one minor version compiles
  against the next. They are bounded by SwiftUI and Xcode, and by analytics-swift 1.x, respectively.
- **`autograph-test`, `autograph-schema`**: source-compatible on a best-effort basis, with no ABI
  guarantee.
- For the Kotlin/Native artifacts, the guarantee covers Swift source as well as binary
  compatibility. Declarations marked `@AutographInternalApi` are outside it.
- Use one version for every `dev.ynagai.autograph` artifact, and for the Swift package if you use it too. The
  artifacts call each other's `@AutographInternalApi` declarations, so a mix of versions can build and then
  fail at run time.
- The `context.instrumentation` envelope keeps its own guarantee, unchanged: no field is renamed or
  changes type within a major version.

**Events recorded by mistake are not part of the guarantee.** A minor release may correct events that do not
match their documented meaning, which can change how many are recorded, when, in what order, their
`previous_screen`, and the screen, `screen_view_id` and scope properties they carry (ADR 0001 §6). The entry
here says what changes in the data. Changing the documented meaning itself waits for a major version.

**Kotlin floor.** 1.0 needs Kotlin 2.3 or later. During 1.x, a **minor** release may raise that floor
when the library needs a newer line: a fix that needs Kotlin 2.4, or the Compose Multiplatform or AGP
baselines this library tracks moving to Kotlin 2.4 themselves. The release that raises it says so here.

### Changed

- **Six members of `ScopeStack` and `AmbientContext` are now `@AutographInternalApi`** ([#357]):
  `ScopeStack.pushSurface`, `reparent`, `setScreenMasked`, both `setActive` overloads, and
  `AmbientContext.screenMasked`. They drive Autograph's own screen and tap captures and are not a
  supported API. Kotlin code that calls them stops compiling, with no deprecation window (ADR 0001
  §5's pre-1.0 rule). Declare context with `push`, `update` and `remove` instead: push a frame when a
  surface comes on display and remove it when it leaves. Remove the frames nested in it as well. When you
  push it again, push them again too, with the new handle as their `parent`; otherwise their scope and
  the surface's are both dropped. There is no replacement for keeping an inactive frame's position or
  for masking a screen. If you need one of them, open an issue. Code already compiled keeps running, and
  Swift still sees these members, but they may change in any release. This is part of settling the public API for 1.0 ([#283]).
- **Android: Compose autocapture records only elements that have a `testTag`** ([#301]). Without one,
  `target` used to be the element's role (`Button`, `Checkbox`, `Tab`, …) or its accessibility label. A
  role is the same for every such element, and a label changes with the language and can contain user
  data. A tap on an element whose `testTag` is missing or blank is no longer recorded, as was already the
  case on iOS, and no setting brings the old values back.

  **You will see fewer `Element Clicked` events from Android.** The ones that stop are those whose
  `target` was a role name or an accessibility label, so a query for such values in your existing data
  lists the candidates. It also finds elements whose `testTag` is the same text, such as
  `testTag("Button")`, and those are still recorded, so check each one in your code. To keep recording a tap
  that would stop, add a `testTag` to the clickable element itself
  (a tag on its parent, or on the text inside it, does not count), or use `trackClick`. Elements with a
  `testTag` are recorded as before, and so is everything outside Compose autocapture on Android.

### Added

- **The Swift products accept captures from an app's own Kotlin framework** ([#345]). The README told a
  Kotlin Multiplatform app to pass its own `AutographScreenCapture`, `AutographElementCapture` and
  `SegmentStamper` to `AutographUI` and `AutographSegmentSwift`, but those are different types from
  `Autograph.xcframework`'s, so it did not compile. The app now declares that its types conform to
  `AutographScreenCapturing`, `AutographScreenViewing`, `AutographElementCapturing`,
  `AutographSegmentStamping` and `AutographSegmentStamped`, with empty extensions, and forwards its
  `SegmentBridge` to `AutographSegmentBridge.connect(stamping:)`. The README's "iOS: with your own Kotlin
  framework" has the code. Apps that use `Autograph.xcframework`'s types directly change nothing.

### Documentation

- **The known limits of `.autographScreen(_:)` are written down** ([#358]). The README lists where a SwiftUI
  screen is recorded without being seen, or missed. ADR 0001 §6 says that a minor release may correct such
  recordings.
- **Android: a tap can carry another Activity's context if the screen capture is installed late** ([#332]). The
  README now lists this too, and a minor release may correct it. An app that installs both captures in
  `Application.onCreate()` is not affected.
- **`SeqPersistence.Chunked(n)` skips numbers at every app restart, not only after a crash** ([#351]). The
  behavior is unchanged; the KDoc was wrong. With `n` above 1, a gap of up to `n` in `seq` at a restart is
  not evidence of a lost event. The default, `EveryEvent`, is not affected.
- **From 1.0 on, a deprecated API keeps compiling until the major release that removes it** ([#345]).
  ADR 0001 §5 used to raise a deprecation from `WARNING` to `ERROR` in its second minor release, which
  would have broken builds inside a major version. A deprecation will instead stay at `WARNING` for at
  least two minor releases. Releases before 1.0 are not covered. Nothing is deprecated today.

### Fixed

- **iOS: a tap beside a small `Modifier.autographIgnore()` element was recorded.** Compose grows the touch
  target of a clickable smaller than 48dp past its bounds, but the exclusion covered only the bounds. A
  tap in the grown part reached the ignored element and was reported as `Element Clicked` with its
  `testTag`. Such a tap is now left out ([#361]), unless something drawn later covers the element's top or
  start, or the element is completely scrolled out of sight. Android is not affected.

  **Some taps on elements that are not ignored are no longer recorded either**, because the element's frame cannot
  always show which one was reached: taps beside ignored content on a clickable no larger than 48dp on the side
  where it reaches past that content, taps on a control over the edge where ignored content is cut off, and some taps on the row before an ignored one in rows smaller than 48dp. The
  latter were recorded under the ignored row's `testTag`. The README lists the cases and what to do about them.
- **iOS: `.autographIgnore()` excluded nothing when the app's own Kotlin framework installed the tap
  capture** ([#345]). It compiled, and taps on the content it wrapped were still captured. The same held
  for `registerAutographIgnoredView` called through a different framework than the capture. Exclusions are
  now shared by every copy of Autograph in the process. Update the Swift package and the Kotlin
  dependencies together: an older version on either side does not share them.
- **SwiftUI: a screen that changes while it is mounted is reported correctly** ([#355]). Three wrong
  reports from `.autographScreen(_:)`:
  - A new name was reported one step late: Home, Detail, Third arrived as Home, Home, Detail, and taps
    carried the same late name.
  - After a new capture was passed to `.autographScreenCapture(_:)`, for example on logout, the screen
    view went to the old tracker and the new one got nothing.
  - Either change on a screen covered by a `NavigationStack` push reported that screen as viewed, and a
    new name also took over the taps of the screen on top. A covered screen is now reported when it is
    shown again.
- **iOS: `Autograph.xcframework` reports its own version** ([#356]). The published 0.14.0 framework put
  `autograph/0.0.0-SNAPSHOT` in the envelope's `sdk` field, because the release built it without the
  version. Releases since 0.3.0 ran the same build command. The Maven artifacts were right. **If you drop
  development traffic by that value, you also drop real events** from iOS apps on the Swift package:
  tell the two apart by the app's own version instead.

## [0.14.0] - 2026-12-18

### Removed

- **`Modifier.autocaptureScope(...)`**, both overloads ([#283]). It was deprecated in 0.6.0 in
  favour of `AutographElementScope`, with removal planned for 1.0 ([#185]). Wrap the element instead
  of modifying it:

  ```kotlin
  // before
  Row(Modifier.autocaptureScope("article_id" to article.id).clickable { open(article) }) { … }

  // after
  AutographElementScope("article_id" to article.id) {
      Row(Modifier.clickable { open(article) }) { … }
  }
  ```

  On Android the wrapper applies the same semantics node, so taps report the same properties. On
  iOS, where the modifier contributed nothing, the scope starts to arrive, and it travels in the
  wrapper's accessibility identifier: any accessibility client on the device can read its keys and
  values, so don't put anything in a scope you wouldn't put in a `testTag`. The wrapper is a real
  layout node: a `Modifier.weight` or `alignByBaseline` on the moved element stops compiling, and
  an `align` or `matchParentSize` quietly rebinds to the wrapper (see `AutographElementScope`'s
  kdoc). Removed under ADR 0001 §5's pre-1.0 rule, which named this deprecation explicitly.

### Fixed

- **iOS: events analytics-swift generates itself now carry the envelope** ([#347]). Its lifecycle
  events (`Application Installed`, `Opened`, `Updated`, `Foregrounded`, `Backgrounded`) and any
  `track` / `identify` / `screen` / `group` / `alias` an app sends to analytics-swift directly arrived
  with no `context.instrumentation` and with Segment's own `messageId`, so on iOS they could not be
  ordered by `seq`, deduplicated on `event_id` or attributed to a session. iOS now stamps inside
  analytics-swift's timeline, as Android does inside analytics-kotlin's: `AutographSegmentBridge`
  adds a `.before` plugin that stamps every event from the tracker's single envelope source, so the
  SDK's events take their `seq` from the same counter as the tracker's.

### Changed

- **iOS: `SegmentBridge` has a new shape** ([#347]). Apps that use `AutographSegmentBridge(analytics:)`
  need no source change. A bridge you implemented yourself stops compiling, on purpose: keeping the
  old shape working would have left its lifecycle events unstamped without a warning. The members
  are now `connect(stamper:)`, `track(name:propertiesJson:metadataJson:)`,
  `screen(name:propertiesJson:metadataJson:)`, `identify(userId:traitsJson:)`, `flush()` and
  `reset()`. Your bridge's pipeline now stamps each event once with the new `SegmentStamper`, sets the
  event's `messageId` to `SegmentStamp.eventId`, writes `instrumentationJson` to
  `context.instrumentation`, and merges `metadataJson` into that block; `reset()` only resets the
  SDK's identity, because `SegmentTransport` rotates the session itself. `SegmentBridge`'s KDoc and
  the README's iOS section spell the contract out. A test fake with no SDK behind it calls
  `stamper.stamp(eventTimestampMillis:)` once per event it receives. The removed members are also gone
  from `AutographSegmentBridge`. Changed under ADR 0001 §2c's pre-1.0 rule.
- **iOS: `SegmentTransport` now stamps in its pipeline** (`stampsInPipeline` is true), as on
  Android ([#347]). What follows from that on iOS:
  - **A hand-written `Transport` wrapper around it must forward `stampsInPipeline`, `connect` and
    `MetadataAwareTransport`** (or use `Transport.intercept`), as one around the Android transport
    already had to. 0.12.0 said a wrapper around the iOS transport needed no change; that is no longer
    true. A wrapper that keeps the defaults sends every event without an envelope.
  - **Stamping runs on the thread that fires the event**, often the main thread, because
    analytics-swift runs its timeline synchronously there. Under the default
    `SeqPersistence.EveryEvent` that includes writing the sequence high-water mark, and
    `tracker.reset()` writes the new session there too. Before, the tracker did both on its own
    dispatcher.
  - **`event_timestamp` is analytics-swift's own `timestamp` for the event**, set when it was fired and
    kept across analytics-swift's startup-queue replay, rather than the tracker's `clock`.
  - **Build the tracker right after `Analytics`.** The plugin is added when the tracker is built, and
    an event analytics-swift delivers before that carries no envelope.
  - **`tracker.reset()` rotates the session at once and durably, before it resets analytics-swift's
    identity.** An event analytics-swift is still holding — its startup queue holds events while
    settings load (on every return from the background, too), and an app plugin may buffer them — is
    stamped when it is replayed, so it lands in the new session even if it was fired before the reset;
    its `event_timestamp` is then earlier than its `session.start` (or within a millisecond of it).
    In 0.13.0 the tracker's own events kept call order across a reset. If the rotation fails (the
    store throws), nothing is stamped until a retry before the next event succeeds; the identity is
    reset either way.
  - **`EnvelopeSource.reset`'s KDoc no longer promises that an event enqueued before a reset keeps the
    old session.** A pipeline transport orders the rotation as its pipeline allows, and no transport
    can reach an event its SDK is still holding; on Android that was already so.
  - **One stamping plugin per `Analytics`**: building a second tracker over the same `Analytics`
    replaces the first one's plugin.
  - **An event a transform drops (`Transport.intercept`) no longer leaves a gap in `seq`** on iOS,
    since it was never stamped; `DebugTransport` logs `envelope=null` on iOS as it does on Android.
  - **After `close()`, the SDK's own events and direct analytics-swift calls are still stamped**, as on
    Android.

## [0.13.0] - 2026-11-12

### Added

- **`Transport.intercept { event -> … }` replaces a hand-written transport wrapper** ([#302]). The
  transform sees each `track`, `screen` and `identify` call once as a `TransportEvent` (its `type`,
  one of `TransportEventTypes`, its `name`, the user id for `identify`, and its `properties`), and
  returns it with new properties or `null` to drop it. The returned transport forwards
  `stampsInPipeline`, `connect`, `flush` and `reset`, transforms both delivery routes of an event
  that carries metadata exactly once, keeps the metadata wherever the transport underneath can take
  it (a core-stamped transport, or a pipeline transport that implements `MetadataAwareTransport`),
  implements `MetadataAwareTransport` exactly when the transport underneath does, and hands a delegate written in Swift nested values as
  JSON text ([#299]). The tracker's metadata warning looks through it and names the transport
  underneath, as it already did through `DebugTransport`. Kotlin only: it is hidden from Swift,
  because a Swift closure would receive the properties as a `[String: JsonElement]` dictionary and
  crash on a nested value. A dropped event leaves a gap in `seq` on a transport the core stamps for
  (`SegmentTransport` on iOS), and none on a pipeline transport (`SegmentTransport` on Android).
  Through the tracker, an identity transform changes nothing a transport receives: a reserved
  `__autograph` key the transform adds to a track or screen event is removed, and identify traits
  are passed on as returned. A transform that throws counts in `CloseResult.failedHandOffs`; a
  `null` drop does not. `DebugTransport(transport).intercept(...)` logs what is sent, and
  `DebugTransport(transport.intercept(...))` logs it before the transform. ADR 0001 §2g records how a
  declaration hidden from Swift is covered. The README's "Wrapping a transport" section now leads
  with it.

- **`Modifier.autographAutocaptureRoot()` captures taps inside a `Dialog`, `Popup` or
  `ModalBottomSheet`** ([#210]). Their content composes into a window of its own, so the provider's
  tap observer never saw it: every tap inside a bottom sheet went unreported, with no warning.
  Applied to the outermost node of that content, the modifier attaches the enclosing provider's
  observer there, with its tracker, config and scope stack, so the taps carry the screen, section and
  scope declared around the sheet. It sizes nothing, unlike a nested `AutographProvider`, which
  stretched a wrap-content sheet to the window. Android and iOS (on iOS through the accessibility tree
  like every Compose tap there, which needs no accessibility client; taps inside a `Dialog` and a
  `ModalBottomSheet` were reported in a cold process on a fresh iOS 26.4 simulator, not yet checked on
  a physical device). Outside a provider with autocapture, in the
  provider's own window, and on the JVM it does nothing and prints one warning.

- **`View.isAutographEmbedded` lets an Activity keep its own screen while a fragment sits beside
  its content** ([#281]). The Android native screen capture cannot tell a mini-player, banner or
  widget fragment added beside an Activity's content from a fragment that replaces the content, so
  it took the Activity for a fragment shell: its own taps carried no screen and it reported no
  `Screen Viewed` for itself, from its first resume or the first resume after a stop. Mark the
  container the fragment is added into, or the fragment's root view, and the Activity stays a screen
  of its own. A Compose view inside a marked subtree also no longer makes the Activity, or a
  fragment containing the mark, a Compose host. The marked fragment itself is classified as
  before: an excluded one beside an Activity still masks its own taps. Mark the slot, not a view
  above the content, or the Activity's real content fragment counts as embedded too. Without the mark
  nothing changes.

- **`Fragment.autographScope` and `ComponentActivity.autographScope` scope properties to one native
  Android surface** ([#239]), the counterpart of Compose's `AutographScope`. Called from `onCreate`,
  they put the properties on the frame `installAutographNativeScreenCapture` keeps for that
  Activity or Fragment, so they reach the taps captured in it, in the Compose content and child
  fragments nested in it (the inner value winning a key clash), and its own `Screen Viewed`, but not
  a sibling surface's events. The returned `AutographScopeHandle.update` revises them in place. The
  declaration is bound to the surface's lifecycle and survives a view re-creation; a second call on
  the same `ScopeStack` replaces it. Values are strings. Without the native screen capture on the
  same `ScopeStack` the scope is absent, never app-wide. Android only; the UIKit counterpart needs a per-controller
  boundary first.

### Fixed

- **A `Tracker` or `Transport` implemented in Swift no longer crashes on an event with a nested
  object or array value** ([#299]). Kotlin/Native hands such a value to Swift as an `NSDictionary`
  or `NSArray` instead of a `JsonElement`, and Swift casts every value as the call enters it, so the
  process trapped before the conformer's body ran, whether or not it read the value. Autograph now
  replaces each nested value with its JSON text when the receiver is written in Swift or
  Objective-C: in the tracker's delivery to its transport (`DebugTransport` included) and to its
  `EventValidator`, at every call the Compose, native and SwiftUI captures make on a tracker, and in
  `LocalTracker.current`, which `AutographProvider` now provides as a Kotlin stand-in when it is
  given a Swift tracker (it keeps `AwaitableCloseTracker` when the Swift tracker adopts it). A Swift
  conformer can decode the text with `JSONSerialization`, but nothing marks it as encoded, so a string
  value holding the same JSON text arrives identically. A Kotlin
  tracker, transport or validator still receives the objects and arrays themselves. Other Kotlin
  code that calls a Swift tracker or transport directly is not covered.

## [0.12.0] - 2026-10-19

### Added

- **Events carry their kind in the envelope instead of their properties** ([#287], [#243]).
  `Modifier.trackClick`, Compose autocapture, the Android and iOS native tap captures and SwiftUI's
  `AutographButton` mark their events `kind` `click`. `Modifier.trackImpression` marks its event
  `impression` with its `min_duration_ms` and `min_fraction_visible`; the float threshold arrives as
  the decimal you wrote, so `0.3f` is `0.3`. A plain `track` call carries no kind, and neither does
  SwiftUI's `autograph.track(_:)`, because it can be called from a timer as easily as from a touch.
  The two values are exported as `EventKinds.CLICK` and `EventKinds.IMPRESSION`: string constants
  rather than an enum, so a later kind is an addition (ADR 0001 §2e).
  `AutographElementCapture` gains `buttonClicked(...)`, the path `AutographButton` now uses. It
  works like this:
  - An emit site puts the metadata under the reserved properties key `__autograph`
    (`RESERVED_METADATA_KEY`), as a JSON object encoded as a string. A string, because Kotlin/Native
    hands a nested object to Swift as a dictionary, and a `Tracker` implemented in Swift crashes
    when it reads one. The tracker also accepts the object unencoded. It always removes the key
    before `EventValidator` runs, even when its value is malformed. It reads only `kind`,
    `impression.min_duration_ms` / `impression.min_fraction_visible` and `screen_view_id` from the
    value, and those fields cannot overwrite `event_id`, the sequence numbers or the session.
    `screen` reads the key as `track` does, so a screen view can carry metadata too.
  - The metadata is read from the call site only. The tracker discards a `DefaultProperties`
    entry under the key, and every scope merge discards a scope entry under it: `AutographScope`,
    a `ScopeStack` frame, an element's autocapture scope, and a SwiftUI `.autographScope`.
  - For a transport the core stamps for, the metadata goes on the new `Envelope.metadata`, and
    `toJson()` adds `kind` and a nested `impression` object to `context.instrumentation`. Those
    keys are additions to the stable envelope contract. Like any appended envelope property, it
    also changes what `Envelope`'s `equals`, `hashCode` and `toString` cover, which matters only to
    code that keys a map on an envelope (ADR 0001 §2a).
  - A transport that stamps in its own pipeline gets the metadata through the new
    `MetadataAwareTransport` interface, which the core checks with `is` (ADR 0001 §2c). It has a
    `track` and a `screen` member, and its member set is frozen once it ships. `SegmentTransport` on
    Android implements it and adds the fields to `context.instrumentation` through Segment's
    per-event enrichment closure, for track events and screen views alike. A pipeline transport
    that does not implement it still receives the event, without the metadata, and the tracker
    logs that once.
  - `DebugTransport` implements `MetadataAwareTransport` too. It forwards the metadata when its
    delegate does, so wrapping `SegmentTransport` loses nothing. Over a delegate that does not, the
    tracker treats the pair like the delegate alone: one warning through the logger.
  - **Migration for a `Transport` wrapper you wrote yourself** ([#302]). The wrapper keeps compiling,
    but it hides the new capability. Around a pipeline transport (`SegmentTransport` on Android) it
    delivers every event without the new metadata, and the tracker logs that once, naming the
    wrapper. To carry the metadata, implement `MetadataAwareTransport` too, and route both overloads
    of `track` and `screen` through the same logic, or the metadata route skips whatever the old
    overloads do (redaction, for example). The README's new "Wrapping a transport" section has the
    full list and an example. A wrapper around a transport the core stamps for (`SegmentTransport` on
    iOS) needs no change, because the metadata is on the envelope it already forwards.
  - `EventMetadata.screenViewId` (`screen_view_id` in `context.instrumentation`) carries the screen
    visit id of [#242].
  - `autograph-test` adds `testEventMetadata(...)` and a `metadata` parameter on `testEnvelope(...)`.

  The key is a convention, not proof that the library produced an event: an app can put the same
  shape in its own properties. A `Tracker` you implement yourself, such as a test fake, does not
  remove the key, so a fake standing in for the real tracker now sees `__autograph` in the
  properties of every event listed above.

- **Screen views start a visit, and the events made during it carry its id** ([#242]). Every
  `Screen Viewed` the Android Activity/Fragment capture, the iOS UIKit capture, SwiftUI's
  `AutographScreenCapture`, `TrackedScreen`, `TrackScreenView` and `NavController.TrackScreenViews`
  emit carries a new `screen_view_id`, and so do the taps the native tap captures, Compose
  autocapture and SwiftUI's `AutographElementCapture` record on that screen until it is left.
  `trackClick` and `trackImpression` carry the visit of the `TrackedScreen` they sit in, read
  lexically like its `screen`; outside one, and under a bare `TrackScreenView`, they carry none.
  Coming back to a screen is a new visit, even under the same name, when it emits another
  `Screen Viewed`; a dialog or a permission prompt over it is not. A Compose screen emits one only
  when it enters the composition or its name changes, so returning to an Activity whose composition
  stayed alive keeps the visit it had. It works like this:
  - The id comes from the new `ScopeStack.screenViewIdGenerator`, `EventId.UuidV7` by default.
    `Autograph { }` never sees the stack, so a custom `AutographConfig.eventId` is not applied to
    it: set the same generator on the stack if you want both in one format. A generator that
    throws or returns an empty string leaves that visit without an id, and the screen view is
    still emitted.
  - The stack answers it as the new `AmbientContext.screenViewId`. It comes from the frame that
    names the screen, so it is absent, never borrowed, when that frame has no visit: a fragment an
    app builds to replace the restored one while a configuration change re-creates its host (see
    below), a screen whose `AutographProvider` tracker (and with it
    the default stack) was replaced without the screen being reported again, and a screen whose name
    changed after its screen view (`ScopeStack.update` with a different `screen` ends the visit,
    which on Android includes a name the `fragmentScreenName` lambda only returns later). It is also
    absent when two surfaces on display side by side each name a screen (two Activities in
    multi-window, two named fragments beside each other) and an ambient read cannot tell which
    visit it is in; the screen name is still reported, and a tap the capture localizes to one of
    them gets that one's id. A surface that names nothing, such as a headless fragment, does not
    count. iOS screens are not surfaces, so there the id follows the screen name, a sheet included.
  - The id is minted before the tracker is called and is not withdrawn if the tracker rejects or
    throws, so events can carry an id no `Screen Viewed` row has.
  - An Android Activity or fragment re-created by a configuration change is not reported again, and
    it stays in the visit it was in. The capture matches each re-created surface to the one it
    replaces: a fragment by the identity its `FragmentManager` restores (its `mWho`, read through
    `putFragment`), an Activity by a token the capture saves in its instance state under
    `dev.ynagai.autograph.android.identity`. A surface whose screen name changed across the
    configuration change reports a new view instead. An app that discards the restored fragment in
    `onCreate` or `onResume` (with `commitNow`) and builds a replacement of the same class under the
    same parent is still not reported again, but the replacement does not get the visit: nothing
    proves it replaced that fragment rather than sitting beside it, and no id is better than a
    wrong one. Its events carry no id until its next view.

  A `Tracker` fake now sees `__autograph` in the properties of a native screen view, and in a
  SwiftUI `autograph.track(_:)` call made on a screen with a visit.

- **`closeAndAwait` closes a tracker without blocking and reports how the shutdown went** ([#261]).
  `Tracker.close()` blocks, returns nothing, and returns at once on a second call. The suspending
  `Tracker.closeAndAwait()` (or `closeAndAwait(timeoutMillis)`) returns a `CloseResult` instead:
  - `cutoffReached`: the tracker stopped accepting work. `isUnsupported` is the negation.
  - `waitCompleted` / `timedOut`: whether everything accepted before the cutoff was handed to the
    transport within the time allowed.
  - `failedHandOffs`: how many calls into the transport, or the stamping in front of it, threw. The
    tracker swallows and logs those, so a completed wait never meant they all succeeded.
  - `flushRequested` / `flushFailed`: whether the tracker called `Transport.flush()`, and whether
    that call threw.

  Network delivery is out of scope: nothing in the result says an event reached a server. With a
  transport that stamps in its own pipeline (Segment on Android), the wait covers the calls into the
  transport, not the pipeline's own queue.
  - It is a separate capability, `AwaitableCloseTracker`, which the tracker from `Autograph { }`
    implements and the helper probes with `is`, not a new `Tracker` member (a member would break
    every Swift conformer, [#283]). A tracker without it, such as the scoped view `AutographScope`
    provides, gets an unsupported result and is **not** closed: a view must not shut down the root.
    Close the tracker you created.
  - Concurrent and repeated calls all wait on the one shutdown, and a call after it finished returns
    the final result. A `close()` already running on another thread is waited for rather than
    repeated; `close()` itself still returns at once when a shutdown has already started.
  - The no-argument `closeAndAwait()` waits until the shutdown finishes and returns its final
    result: the same exposure as `close()`, which also returns only when the shutdown is done. It
    has no timer of its own, so it cannot race the shutdown. This is not because the shutdown is
    bounded: the drain is, but the `Transport.flush()` after it is not and cannot be interrupted
    ([#305]), so a transport whose flush blocks holds `close()` and `closeAndAwait()` alike.
  - `closeAndAwait(timeoutMillis)` bounds that caller's wait, not the shutdown. A caller that times
    out leaves the shutdown running, and a later call reports its outcome. A timeout at or above
    `closeDrainTimeoutMillis` still does not guarantee the final result, because the flush runs
    after the drain; use the no-argument form for that. `Long.MAX_VALUE` means the same as no
    argument.
  - `AutographConfig.closeDrainTimeoutMillis` is now public (default 5000). It bounds the drain
    for `close()` and `closeAndAwait` alike. A `timeoutMillis` of zero or less does not wait.
  - `AwaitableCloseTracker` has one member, `closeAndAwait(timeoutMillis)`; only `Autograph { }`
    implements it for real, since `CloseResult` has no public constructor.
  - From Swift the helper is `AwaitableCloseKt.closeAndAwait(tracker)` and
    `AwaitableCloseKt.closeAndAwait(tracker, timeoutMillis:)`, both `async throws`, returning
    `CloseResult`.

- **`Modifier.trackImpression` can report each item once per screen visit, not once per
  composable** ([#243]). A new overload takes a `key`, normally the value you pass to
  `LazyColumn(key = …)`. An item scrolled out of view and back, which a lazy list disposes and
  re-composes, then reports only once. The overload without a key is unchanged. It works like this:
  - The unit is the enclosing `TrackedScreen`'s visit, the same unit its `screen_view_id` names.
    Renaming the screen, or returning to it in a way that re-creates its composition, starts a new
    visit, and its items report again. Changing the section does not.
  - The new `ImpressionScope { … }` is a unit of its own, for content that has no `TrackedScreen`
    around it, such as a destination tracked only by `NavController.TrackScreenViews`. Wrap the
    list, not its items. The innermost unit wins, and inside a `TrackedScreen` the scope starts over
    whenever the visit does.
  - An impression is one definition applied to one item. Its name, both thresholds, its effective
    target (the `target` argument, else `properties["target"]`, else an enclosing
    `AutographScope`'s) and its key identify it. The same item in two lists with different names
    or targets reports in each list.
  - When the unit starts over, or an element's key changes, its visibility measurement starts over
    too. Time the element spent visible before does not count, and an element that stays on screen
    reports again after a fresh dwell.
  - Outside any unit, a keyed impression reports once per composable instance, like the overload
    without a key, and prints a one-time console warning.
  - "Once" means once per emission attempt: the key is recorded after `track` returns, so it marks
    an event handed to the tracker, not one delivered. A `track` that throws is not caught; it
    fails the effect that times the dwell, as it would any `LaunchedEffect`. The key is held in
    memory, not reported: put whatever identifies the item for analysis in `properties` as well.

### Changed

- **ADR 0001 freezes the member set of every interface a caller implements** ([#283]). §2c/§2d
  allowed a new member with a default body. That keeps a Kotlin implementor compiling, but not a
  Swift one: Kotlin/Native exports every interface member as `@required`, so a Swift class that
  conforms to `Tracker`, `Transport`, `SegmentBridge` or another §2c/§2d interface stops compiling.
  From 1.0, those member sets are frozen for the major version. A new capability is a separate
  interface the library checks with `is`, which was measured to work for Swift conformers, or a
  value object passed through an existing member.
- **Built against Compose Multiplatform 1.12.1, up from 1.12.0** ([#291]). A patch release.
  The README's requirement stays at 1.12.0 as the version to build against, but Gradle's
  highest-version rule resolves 1.12.1 for every consumer, so 1.12.1 is the version that runs; a
  consumer that forces CMP back to 1.12.0 is on an untested combination. No `compileSdk` floor
  moves: the androidx Compose 1.12.1 it resolves to still declares `minCompileSdk=37`. The cold-device tap check CONTRIBUTING requires for a CMP bump was run
  on 1.12.1 before this release: on a fresh simulator, verified cold on every press, 4/4 taps
  attributed correctly and the explicitly tracked one not double-reported.

### Fixed

- **Two Android fragments of one class on display together no longer report a second
  `Screen Viewed` after a rotation** ([#242]). A configuration change is one continuous view, so the
  native capture skips the re-created fragment's resume. It recognised that resume by class, so when
  two RESUMED fragments shared one (two panes, or `add` on top of the same class) the first to resume
  after the rotation used up the skip and the other reported a view. Each surface is now matched to
  the one it re-creates by instance (see the visit entry above), so two untagged fragments of one
  class in one container are told apart too. The skip also ends with the surface it was left for: a
  restored fragment that goes away without resuming, the re-created Activity stopping or finishing
  first, or another screen being reported while that Activity is only paused, leaves nothing for a
  fragment that resumes later, whose first view is reported. A replacement the app builds in
  `onCreate` or `onResume` while the host is re-created is still taken for the interrupted view,
  under any tag or container, when it has the restored fragment's class and parent.
- **An Android fragment that never resumed before a rotation reports its first view after it**
  ([#242]). A pager's off-screen page, held at `STARTED`, left the same skip behind when the rotation
  stopped it. When no resumed fragment shared its class to use the skip up, as with tabs of different
  fragments, its first resume afterwards — the swipe to it — reported nothing. Only a fragment
  whose view was reported leaves the skip now. The same holds for a resumed fragment whose screen
  name was still null when the rotation stopped it: its first resume with a name now reports it.
- **`close()` no longer throws when the transport's `flush()` does** ([#261]). The exception left
  `close()` before it released the tracker's scope. It is now logged, and `closeAndAwait` reports it
  as `flushFailed`.

## [0.11.1] - 2026-09-30

### Fixed

- **An Android Activity no longer reports its own `Screen Viewed` over its content fragment when it
  returns without a stop** ([#272]). An Activity that was a screen of its own at its first resume
  and has since taken a content fragment re-emitted its own name on a pause-only return — a
  permission prompt or a translucent Activity that reported a screen of its own — ahead of the
  fragment's, and shifted the fragment's `previous_screen` to it. It now leaves the return to a
  content fragment that paused with it and resumes with it, as a return through a stop already did.
  An Activity whose content sits beside an excluded fragment (a Compose mini-player), a demoted page
  — including one demoted while the Activity was paused — a hidden fragment or a shown sheet still
  reports its return. The mini-player case holds only for a return without a stop, and only while
  the Activity is still a screen of its own: one that first resumes, or resumes after a stop, with
  the mini-player attached is taken for a fragment shell — its own taps carry no screen and it
  reports nothing for itself — a limit that predates this fix ([#281]). One shape is unchanged: a
  content fragment swapped in **while** the Activity was paused has not been seen yet, so the
  Activity still reports itself before it. And when the content fragment was demoted while the
  Activity was paused, the Activity's return is only reported once its resume has finished — after
  a named sheet that is up at the same time, rather than before it.

### Documentation

- **README → Scoped context opens with a table of where a field belongs** ([#240]): the envelope for
  instrumentation, `identify` for who the user is, ingest for what the ingest side can derive, a
  default property for app-wide context and any key a tracking plan requires on every event,
  `AutographScope` / `AutographElementScope` for a screen's and an element's context, and the call
  site for the rest. The section had documented scope alone, so an adopter had to infer the others.

## [0.11.0] - 2026-09-26

### Added

- **`DefaultProperties` and `AutographConfig.defaultProperties`** ([#253]) — tracker-owned properties
  merged into every `track` and `screen` event: explicit calls from any code, `trackClick` /
  `trackImpression`, and every autocaptured tap and `Screen Viewed`. They are snapshotted on the
  caller's thread when the event is fired and merged **before** `EventValidator` runs, so a tracking
  plan may now require a key only a default supplies — the one thing a `Transport` wrapper, the
  README's previous recommendation, could not do. A default has the lowest precedence: a scope, a
  call-site property and the reserved `target` all win a clash. `set` / `remove` / `replaceAll` /
  `clear` are safe from any thread. `identify` traits do not carry them, and `Tracker.reset()` leaves
  them alone.

- **`ScopeStack.pushSurface(…)`** ([#255]) — the attribution-boundary frame the 0.9.0
  `push(…, boundary = true)` overload pushed, under its own name, replacing that overload (see
  Removed). Behaviour is identical; the frame's kind is now named by the call that creates it: `push`
  (a declaration) or `pushSurface` (a boundary).

- **`ScopeStack.setScreenMasked(handle, masked)`** ([#255]) — raises or **lifts** a frame's mask.
  `maskScreen` was one-way. Lifting the mask hands resolution back to the frame's contents, which
  `update` kept revising underneath: a frame that names nothing lets the screen beneath it show
  through again, and one that names a screen resolves to it. It replaces `maskScreen` (see
  Removed).

- **`ScopeStack.reparent(handle, parent)`** ([#255]) — moves a frame to a new parent (or makes it a
  root) without touching what it says. Until now the only way was `update(handle, …, parent = …)`,
  which replaces the frame's scope, screen and section along with the link, so a caller moving a
  frame had to restate them or blank them. It replaces `update`'s `parent` argument (see Removed).
  A link that would close a cycle is refused and the frame becomes a root.

### Fixed

- **`event_timestamp` means the same thing on Android Segment as everywhere else: when the event was
  fired, outside Segment's cold-start window** ([#254]). `SegmentTransport` on Android stamps inside
  Segment's pipeline, and used to record the moment the pipeline reached the event — however long it
  had waited in Segment's queue — while every core-stamped transport records the
  `track`/`screen`/`identify` call time. The plugin now stamps with the event's own `timestamp`,
  which analytics-kotlin sets on the caller's thread before queueing; an event the Segment SDK
  generates itself carries its own creation time. Pipeline stamping — and with it the sequence
  numbering of vendor-generated events — is unchanged. The README now states this observation point
  as part of the stable envelope contract, and says what a third-party pipeline transport has to do
  to meet it. One window stays open: an event fired before Segment has loaded its settings is held
  by Segment and replayed with a fresh `timestamp`, so its `event_timestamp` is still the replay
  time.

- **An event racing `Tracker.close()` is now either drained or refused — the race no longer loses it**
  ([#254]). Admission was a `closed` check followed by a separate launch, and `close()` fixed the work
  to drain from a snapshot in between, so a `track` on another thread could pass the check, launch
  after the snapshot, and be cancelled with the scope: the exact loss `close()`'s drain exists to
  prevent. The check, the launch and the snapshot now share one lock; the drain itself waits outside
  it, so a racing call is refused at once rather than blocked. A drain cut short by its timeout is now
  reported through `AutographConfig.logger` instead of returning silently.

- **An Android Activity that masked as a fragment shell reports itself again once it owns its content**
  ([#255]). `AndroidScreenCapture` re-derives what an Activity's frame says at every stop, but the mask
  it raised as a shell was one-way: an Activity whose fragments were all removed kept resolving
  `screen = null`, and emitted no `Screen Viewed`, for the rest of its life. The mask is now lifted
  with `ScopeStack.setScreenMasked` when the Activity re-derives itself as a screen, so its next return
  names it and reports the view.

- **An Android Activity resumed beside another no longer loses its screen name while it hosts a
  fragment** ([#255]). Under multi-resume (split screen), an Activity that was already a screen, took
  a content fragment and was resumed again without stopping had its name cleared, so removing the
  fragment left `screen = null` instead of the Activity. It keeps its name until its next stop
  re-derives it.

### Changed

- **`Tracker.close()` stops `track`/`screen`/`identify`/`flush`/`reset` whichever transport is plugged
  in** ([#254]). It used to stop them only when the core stamps; with a transport that stamps in its
  own pipeline (`SegmentTransport` on Android) they kept reaching the transport after `close()`, so
  swapping transport silently changed what closing a tracker meant. If you relied on a closed
  pipeline-mode tracker still delivering, keep the tracker open instead. `close()` still stops
  delivery *through this tracker* only: it does not claim the vendor client underneath, so events the
  app or the vendor SDK sends through that client directly are still delivered and stamped. In pipeline
  mode, `close()` now also waits for calls already inside the transport on other threads before it
  flushes, and flushes even if that wait times out.
  `notifyForeground`/`notifyBackground` are unaffected, as before.

- **`AutocaptureConfig` is built through an `Autocapture { }` builder** instead of a `data class`
  constructor, so autocapture can gain a knob without a major release ([#257]).
  `AutographProvider(tracker, autocapture = AutocaptureConfig())` becomes
  `AutographProvider(tracker, autocapture = Autocapture())`, and a knob is set in the lambda:
  `Autocapture { eventName = "Tapped" }`. One token at each call site; there is no deprecation
  window, per ADR 0001 §5's pre-1.0 rule.

  The old shape had no way to grow. Adding even a defaulted parameter to a `data class` constructor
  changes the synthetic `DefaultConstructorMarker` bridge, and on Kotlin/Native it changes the
  exported Swift initializer — so ADR 0001 §2b froze it, with "put the new knob on `AutographConfig`"
  as the escape hatch for a frozen carrier. **That escape hatch does not reach autocapture**:
  `AutographConfig` lives in `autograph-core`, is built by the `Autograph { }` DSL, and is not in
  scope at an `AutographProvider` call site. So every knob `AutocaptureConfig`'s own documentation
  anticipates — an identification strategy beyond `testTag`, a PII policy, how the iOS gaps surface —
  needed a major bump to arrive. Each is now a new `var`, which is what §2b's shape buys. The ABI dump
  records the trade exactly: `copy`, `componentN`, `equals`/`hashCode`/`toString` and the frozen
  constructor bridge leave; a settable `eventName` and the builder arrive.

- **`installAutographNativeTapCapture` / `installAutographNativeScreenCapture` and the handles they
  return are no longer `@AutographInternalApi`** ([#240]). They are the documented way to instrument a
  native surface and ADR 0001 already listed them as public surface — review-enforced in
  `autograph-android`, dump-covered in `autograph-uikit` — while the annotation said the opposite, that they are
  unsupported and removable in a patch. An adopter following the README had to opt out of a guarantee
  the project had already made, and could not tell which statement was the contract. **Adopters can
  delete the `@OptIn(AutographInternalApi::class)` they were forced to write**; the sample apps' three
  native entry points now compile with none. `defaultScreenName` (iOS) is public on the same grounds.
  Nothing about the functions changed, so this is source-compatible in the direction that matters: an
  existing `@OptIn` still compiles, now redundantly.

  The annotation was never able to enforce what it claimed: `RequiresOptIn` does not reach the
  Objective-C header a Swift consumer sees, and it is not recorded in the klib dump — removing it from
  five declarations left `autograph-uikit`'s ABI dump byte-identical. It stays on the genuine
  cross-module machinery (`ScopeStack` internals, the accessibility-tree walk, `Envelope`
  construction), and its KDoc now carries the test for when it applies.

- **ADR 0001 gains a removal rule** ([#240]). From 1.0, a public declaration in a tiered artifact is
  removed only after at least two minor releases carrying `@Deprecated` — `WARNING`, then `ERROR` —
  and only in a major release, with a `ReplaceWith` or a named successor. The ADR previously governed
  only what may be *added*. `Modifier.autocaptureScope` keeps its pre-1.0 no-window removal.

### Removed

- **`ScopeStack.pushGlobal(scope)`** ([#253]). Hand app-wide context to the tracker instead, as a
  `DefaultProperties` in `AutographConfig.defaultProperties`. A default has the same precedence
  (lowest: a scope and a call-site property win), and it reaches what a global frame never could —
  an explicit `track` / `trackClick` / `trackImpression` call — so a tracking plan may require a key
  a default supplies on every event, explicit ones included. Two differences to check when
  migrating. That extra reach: an explicit call that carried nothing from the global frame carries
  the default. And lifetime: a default contributes until it is changed or cleared, where a global
  frame stopped contributing on `setActive(handle, false)`, `remove(handle)`, or when you replaced
  the whole stack (as on logout) — each of those becomes an explicit `remove` / `clear` on the
  defaults at the same point, or the old context reaches later events. There is no mechanical
  rewrite: the move is from a frame on the stack to a holder handed to the tracker's config.
  A plain `push(scope = …)` with no `parent` is **not** a replacement — beside a screen's
  `AutographScope` it is an ambiguous sibling and both drop, as they have since [#237]. Removed with
  no deprecation window, per ADR 0001 §5's pre-1.0 rule.

- **`ScopeStack.push(…, boundary: Boolean)`** ([#255]). Call `pushSurface(…)` where you passed
  `boundary = true` and plain `push(…)` where you passed `false`. It is removed with no deprecation
  window, per ADR 0001 §5's pre-1.0 rule.

- **`ScopeStack.maskScreen(handle)`** ([#255]). Call `setScreenMasked(handle, true)`. Removed with no
  deprecation window, per ADR 0001 §5's pre-1.0 rule.

- **The `parent` argument of `ScopeStack.update`** ([#255]). Move a frame with `reparent(handle,
  parent)`; `update` now revises scope, screen and section only and **keeps the frame's parent
  link**. Before, omitting `parent` re-rooted a nested frame, so a caller that revised a frame
  without restating its parent silently cut it off its lineage. A caller that relied on that
  re-rooting calls `reparent(handle, null)`. Removed with no deprecation window, per ADR 0001 §5's
  pre-1.0 rule.

## [0.10.0] - 2026-09-22

### Added

- **`ScopeStack.pushGlobal(scope)`** — a frame whose scope is app-wide: a tenant, an install id, an
  experiment assignment pushed once at startup. It reaches every event that reads the stack —
  autocaptured taps on every pipeline and native screen views — whatever the event is nested in
  (a Compose `TrackedScreen`'s own `Screen Viewed` emits through `LocalTracker` and does not read
  it), and it is exempt from the ambiguity rule that drops sibling scopes, merging **outermost** so a
  screen's own scope still wins a key clash and an explicit call-site property wins over both
  ([#237]). Global is fixed for the life of the frame: `update` revises its scope but refuses a
  `parent` (one under a boundary would hide the frame from every other origin) and a `screen` /
  `section` (a frame every origin sees would name the screen of every surface at once). A plain
  `push()` with no `parent` does not mean this — see Fixed below.

### Fixed

- **A hand-pushed root frame and an `AutographScope` cancelled each other out** ([#237]). On a stack
  shared between `AutographProvider` and the native captures, a root the app pushed with
  `push(scope = …)` for its app-wide keys was its own tree in the forest — nothing declared it as a
  parent — so `resolveScope` treated it and a screen's `AutographScope` (nested under the provider's
  root) as ambiguous siblings and dropped **both**: adding app-wide context silently removed the
  screen scope the app already had, on every Compose tap in an instrumented screen. Native taps were
  unaffected. The fix declares app-wide frames rather than inferring them: push them with
  `pushGlobal`. A plain root beside a nested scope still resolves to no scope, deliberately —
  inferring "a root nothing references is global" would change a frame's meaning the moment
  something is pushed under it and reinterpret the roots existing pipelines push (the iOS native
  screen frames are roots). The `current(origin)` and `resolveScope` kdocs no longer contradict each
  other on this.
- **A native `Screen Viewed` carried no scope** ([#238]). The one emit path every native screen
  capture shares — the Android Activity/Fragment lifecycle capture, the iOS UIKit swizzle and the
  explicit SwiftUI path — sent `previous_screen` and nothing else, while a Compose `TrackedScreen`
  carried its lexical scope: one event name with a context that depended on which pipeline emitted
  it, invisibly. A native screen view now carries the scope resolved from its own surface's lineage,
  read through the origin-taking `current(origin)` the way a native tap is — so a hand-pushed root,
  an enclosing scope and a `pushGlobal` frame reach it, and a scope declared under a **sibling**
  surface does not where the surface frames are boundaries (Android's Activity/Fragment frames). The
  iOS native screen frames are roots, so on that boundary-free stack the screen view resolves the same
  members a native tap on that surface does, and the ambiguity rule is what keeps sibling scopes
  apart: one scoped sibling still reaches it, two drop. Scope only: the reserved `screen` / `section`
  keys are not written (the name already is the screen), and `previous_screen` keeps winning a key
  clash. `ScopeStack.emitScreenView` (`@AutographInternalApi`) now takes the emitting frame as a
  required `origin`.

### Changed

- **Compose Multiplatform 1.12.0, and the Android `compileSdk` floor is split in two** ([#224]).
  `autograph-compose` now requires `compileSdk` **37**, up from 35 — androidx Compose 1.12.0, which
  CMP 1.12.0 resolves to, declares `minCompileSdk=37`, so this is CMP's own requirement passed
  through, and a Compose consumer is already compiling there. The other Android artifacts
  (`autograph-core`, `-context`, `-segment`, `-test`, `-android`) now require **34**, down from 35:
  they carry no Compose, and 34 is what their own dependencies (`androidx.startup` 1.2.0,
  `androidx.fragment` 1.8.9) declare. A UIKit-, Fragment- or Segment-only consumer never sees the 37.

  This is the second floor move in quick succession — 0.8.0 lowered the single floor from 37 to
  35 ([#205]) — so the rule that decides it is recorded rather than the number: each floor is exactly
  what its group's own dependencies declare, never higher and never lower, and moves only when they
  do. Holding CMP at 1.11.1 to keep 35 would have meant never taking 1.12 (1.11.1 is the last of its
  line, with no patch path), and every consumer who does take CMP 1.12 needs 37 regardless of what
  this library asks. The cold-device tap check CONTRIBUTING requires for a CMP bump was run on
  1.12.0 before this change: 4/4 taps attributed identically to 1.11.1 on fresh simulators.

## [0.9.1] - 2026-09-20

### Changed

- **`event_id` and `session.id` come from the stdlib's `Uuid.generateV7()` again**; the
  `UuidV7Generator` that 0.8.0 added is deleted ([#205]). 0.8.0 wrote it on the claim that
  `Uuid.generateV7()` needed Kotlin 2.4 — it does not: it has been in `kotlin-stdlib` since 2.3.0
  (read off the published 2.3.0 and 2.3.21 JVM jars *and* the Kotlin/Native 2.3.0 stdlib klib's
  `kotlin.uuid` metadata, where 2.2.20's has no such symbol), so it always sat inside the floor
  0.8.0 lowered to. That was the second of #205's two premises to fail; the first — that KSP's
  2.3-numbered releases could not run on a Kotlin 2.4 project — is recorded on the issue. The floor
  itself stays on 2.3, now for the only reason that was ever real — a klib links only from a
  toolchain at least as new as the one that built it, so the build version is the floor, and it is
  kept on the oldest line the code allows, as `kotlinx` does.
  Nothing observable changes for consumers: ids are still UUIDv7, still time-ordered, and ids minted
  inside one millisecond are still ordered by a dedicated counter — the stdlib's instead of ours.
  One internal detail moves back to where 0.7.0 had it: a session id's timestamp is wall time, no
  longer the clock injected into `Stamper`; the clock still drives every session decision. One
  edge the deleted generator handled and the stdlib's (as of 2.3.21) does not: if the *first*
  `generateV7()` call in a process sees a wall clock at or before the Unix epoch, the generator's
  zero initial state takes its "clock not ticking" path and the ids it returns carry version nibble
  `0`, not `7`, until the clock passes the epoch or the counter overflows (32,767 ids). Ordering and
  uniqueness are unaffected. Left as is: no phone boots with such a clock (iOS's floor is 2001,
  Android's is the build date), the JVM artifact would need a host that hands the very first id out
  before NTP has ever set its clock, and a guard here would be dead code the day the stdlib fixes it.

- **`Autograph.xcframework` is linked at `minos 15.0` again, and stays there** ([#208], [#197]).
  0.8.0 and 0.9.0 shipped `minos 14.0` binaries without anyone choosing to (read off the published
  assets; 0.7.0's are 15.0): nothing in the Gradle build set a deployment target, so it was the
  Kotlin/Native toolchain's default, which is 15.0 on the 2.4 line and 14.0 on the 2.3 line that
  [#205] moved the build to. The umbrella now pins the value from a single catalog key
  (`ios-deploymentTarget`), through the same `-Xoverride-konan-properties` flag that 0.6.0's notes
  below declined to use for *lowering* the floor — the trade is different when the alternative is a
  floor that moves with every compiler bump. Because that flag is compiler-internal,
  the build going green is not taken as proof it worked: the `swift-package` CI job, the release dry
  run and the release itself now read `LC_BUILD_VERSION` and `MinimumOSVersion` back from every built
  slice and fail when they differ from `Package.swift`'s `.iOS(.v15)` — in either direction, since a
  manifest above the binary is also what the pin silently failing would look like (while the
  toolchain's default differs from the pin — on a line whose default is already 15.0 the check
  cannot tell the two apart). Measured against `main` before the pin, the check fails on the real
  14.0-vs-`.v15` mismatch; with it, both slices read 15.0. No consumer is affected: `.iOS(.v15)`
  already turned away everything below 15.

### Fixed

- **The ambient screen now follows what is on display, for screens declared in Compose too**
  ([#228]). A `TrackedScreen` composed inside a `ViewPager2` page that was moved off display, or
  inside an Activity paused behind a permission prompt, kept naming `ScopeStack.current()`'s
  screen — measured on a device as "the page most recently *composed*, not the one on display",
  because a pager composes its neighbouring pages at `STARTED`, before they are ever shown, and the
  frames of a composition were born active and never deselected. Two changes, and both halves are
  needed:
  - **An inactive frame takes everything nested under it with it.** `current()` now drops a frame
    whose ancestor on the stack is inactive, whatever the frame's own bit says — so a native surface
    the Android capture deselects silences the composition inside it, and a frame pushed under a
    demoted surface *while* it is demoted starts silent. `current(origin)` applies the same rule
    with one exemption, the origin's own surface (its lineage, and what sits beneath it with no
    boundary between): an origin is the pipeline asserting the event happened in that surface, so a
    tap on a page peeking beside the current one still attributes to that page's own
    `TrackedScreen` — landing on its Compose content or on a native button beside it — while a
    demoted *sibling* page's declarations stay off a tap on the current page exactly as they do
    ambiently. A parent link off the stack is transparent.
  - **A composition's frames follow its `LocalLifecycleOwner`.** `AutographProvider` marks the frame
    it pushes for the composition active exactly while the owner is `RESUMED`, seeded from the
    owner's state at composition; `RESUMED ↔ STARTED` is the demotion signal every host emits, so
    this holds with no native capture installed too, and on iOS, where Compose Multiplatform moves
    a `ComposeUIViewController`'s owner to `RESUMED` at `viewWillAppear` and off it at
    `viewDidDisappear` (two Compose tabs, or a pushed Compose screen, previously left the last
    *composed* one ambient). The two iOS readers of `current()` — the native tap capture and the
    explicit element capture — pick this up with no change of their own.

  The taps autograph captures itself resolve from an origin, so their own surface's demotion never
  gates them — which took two more changes. A Compose tap in a composition whose host view nothing
  claims (every Compose tap on iOS, and on Android without the native capture) used to fall back to
  the ambient read, which would now have dropped a visible page's own `TrackedScreen` whenever its
  host reported `STARTED` (a `ViewPager2` neighbour peeking beside the current page); such a tap now
  resolves from the composition's own frame, unlinked. What an app pushes by hand stays visible to
  it as before; what a *claimed* native surface beside it declares or masks no longer reaches it
  (absent rather than borrowed — the pipeline cannot place the composition under that surface). And
  the Android capture now selects every surface it sees resume, including one that declares nothing:
  a Compose-hosting fragment the adopter opted out by name was left deselected while on display,
  which under the propagation above would have silenced everything composed inside it and let the
  screen beneath answer instead. What changes for adopters is every read of `current()` — a host app
  enriching its own events, and the two iOS captures above. `Screen Viewed` is untouched: a demotion
  still ends no view and a return still reports none. What this does not reach: the retained
  off-screen pages of a Compose `HorizontalPager`, which share one lifecycle owner and emit no
  signal.

## [0.9.0] - 2026-09-13

### Added

- **`ScopeStack.current(origin)`** — the ambient context *as seen from* a frame: the origin's
  lineage (itself and every frame it is nested in), the declarations beneath it, and every frame
  under no boundary at all — nothing else. A sibling surface's screen or mask never reaches an event
  that did not happen in it, whatever the two frames' insertion order. The survivors resolve in
  insertion order, with one correction: a frame ranks no later than the content nested in it (and
  before it on a tie), so a surface adopted late (an Activity that predates the native capture's
  install) does not blank the `TrackedScreen` it hosts. A parent link that points off the stack — a frame since removed, or
  another stack's frame — is transparent: neither a contribution nor a boundary. Main-thread only,
  unlike the no-argument `current()`, because it is computed per event from the frame list rather
  than read from a published snapshot.

- **`ScopeStack.push(…, boundary = true)`** — a frame whose pipeline can tell, for every event it
  captures, whether the event happened inside that frame. A boundary is where `current(origin)`'s
  descent stops: an event resolved from a surface does not pick up the declarations of the surfaces
  nested inside it, because its pipeline has already established the event is not in them. Every
  surface the Android native capture reserves a frame for is one. The root frame a Compose
  `AutographProvider` now pushes for its composition deliberately is **not**: a composition is how
  the surface hosting it declares its screen, not a surface of its own, so a native tap on a toolbar
  beside the `ComposeView` (or on an `AndroidView` interop button inside it, which the native capture
  reports) still sees the `TrackedScreen` in it, and a provider nested inside another's composition
  stays visible to the outer provider's taps. And a frame under **no** boundary at all — a root the
  app pushes by hand, a UIKit screen frame, a declaration outside any claimed surface — applies to
  every origin exactly as it does ambiently, so installing the native capture never hides a
  hand-pushed frame from a tap. A separate overload with no default for the flag, so an existing
  `push()` still resolves to the plain one — additive in both dumps.

  Third of the [#216] dependency stack (`ScopeStack` API → Android capture → Compose/observer), and
  the one that connects the two pipelines: the native capture nests each surface's frame under the
  surface containing it and claims each surface's root view with its frame (`View.autographScopeOwner`,
  an `@AutographInternalApi` in `autograph-context`'s new `androidMain`); the native tap capture
  resolves a tap from the surface the tapped view belongs to, and the Compose provider links its root
  frame under the surface hosting its composition **at tap time** — a composition is created before
  `onFragmentViewCreated` claims a late-added fragment's view (measured), so a lookup at composition
  time finds the *Activity's* claim, a wrong owner rather than a missing one — and also from a posted
  runnable at composition and again when a surface above it claims its root later (a late install),
  so a composition nobody has tapped yet (a pager's off-screen page) is already nested under its
  surface and cannot lend its `TrackedScreen` to a tap on the page beside it. Where nothing claims the host view (no native screen capture, iOS/desktop, a `Dialog` window)
  a Compose tap resolves ambiently, as before. An Activity's claim goes on its decor, not
  `android.R.id.content`, so a Toolbar menu tap outside content still belongs to the Activity; and
  uninstalling the screen capture takes its claims with it.

- **`ScopeStack.maskScreen(handle)`** — turn an already-pushed frame into one that declares *there is
  no screen here*, clearing screen and section rather than naming one. It exists for a surface that
  comes to the foreground and names no screen of its own: without a mask the frame of the screen
  *underneath* stays innermost, and every event captured on the unnamed surface is attributed to the
  screen the user just left — a wrong value, not a missing one, and one that survives every schema
  check. Frames after a mask still win, so content that does name a screen for itself is unaffected.
  One-way: a mask states something about the frame's *contents*, which does not stop being true while
  the surface is off-screen.

- **`AmbientContext.screenMasked`** — whether a mask is what left `screen` null, as opposed to no
  frame ever having named a screen. Both read as `screen == null` but they are opposite instructions
  to a pipeline holding a screen name from elsewhere: an absence may be filled, an assertion must be
  respected — filling it reinstates the screen the user just left, the exact wrong value a mask
  exists to prevent. Autograph's own pipelines hold no such name any more (see the history change
  below) and report no screen for either, so the flag is published for a pipeline that does.
  Additive under [ADR 0001](docs/adr/0001-public-api-evolution.md) §2a — `AmbientContext` is
  library-produced with an `internal` constructor and gains properties freely.

- **`ScopeStack.setActive(handle, active)` and `setActive(handles, active)`** — mark a frame as taking
  part in resolution, or not. An inactive frame keeps its position and its contents but contributes
  nothing: no screen, no section, no scope.

  This is the "is this surface the one on display?" bit, and frame *position* cannot answer it.
  Position stands in for recency of becoming foreground, which holds only while a frame leaves when
  its surface does. A host that keeps several surfaces mounted and merely demotes the off-screen ones
  — a pager caching neighbouring pages, a container that pauses rather than destroys — breaks that:
  the demoted surface's frame stays where it was and, being later in the list than the surface the
  user came back to, wins. Removing the frame instead would be wrong for the opposite reason: it has
  to come back, at the same position, without the surface being rebuilt. Two consequences the tests
  pin directly: a demoted sibling no longer out-ranks the surface on display, and it can no longer
  out-rank a mask reserved before it.

  The batched overload takes a `List` and publishes **one** snapshot for the whole group. `List`
  rather than the wider `Collection` it only needs, because `ScopeStack` is exported into the
  Swift-facing `Autograph.xcframework` and Kotlin/Native maps only `List`/`Set`/`Map` to an
  Objective-C collection — a `Collection` parameter exports as an untyped `id`, i.e. `Any` in Swift. A surface owns more than one
  frame — its screen, its mask, the scopes under it — and switching them one at a time republishes an
  intermediate context in which some of a surface's frames answer and others do not; a tap captured
  against that snapshot reads a state the app was never in.

  Additive: no existing signature changed, so nothing moves in the `api/` dumps (ADR 0001 §2f — `ScopeStack` is a caller-constructed concrete class whose members may grow).
  `update` revises contents only: it never clears a mask and never changes whether a frame is active.

  This is the first of a dependency stack (`ScopeStack` API → Android capture → Compose/observer)
  replacing the design withdrawn in [#217]. The Android capture that drives these switches is below.
  Refs [#216].

### Changed

- **Every screen declaration in `autograph-compose` now pushes an ambient frame, and autocaptured
  taps read only those frames — never `ScreenHistory`** ([#216]). A bare `TrackScreenView` and
  `NavController.TrackScreenViews` used to record history and emit without declaring anything, and
  the tap observer filled the gap by falling back to `ScreenHistory.lastScreen`. History records what
  has been *seen* and outlives it by design, so it cannot answer what is on display: on a surface
  that names no screen the fallback supplied the screen the user just left — a wrong value that
  survives every schema check, and the last place #216's failure remained.

  What changes for an app:
  - A bare `TrackScreenView` now *declares* its screen for as long as it is in the composition, so
    the screen leaves when it does rather than when something overwrites history. The declaration is
    **ambient, not scoped to a subtree** — the composable wraps nothing — so it applies to every
    autocaptured tap in the composition while it is present, and, because a frame naming a screen
    owns its section, it clears the section of a `TrackedScreen` it sits inside. Nested inside one,
    an autocaptured tap says the inner name while an explicit `trackClick` says the enclosing one
    (this still does not provide `LocalScreenContext`); composed as a later sibling — a sheet, a
    dialog — it wins for taps on the content behind it too. Use `TrackedScreen` when the screen
    should be scoped to what it wraps and the two paths should agree.
  - `NavController.TrackScreenViews` declares the current destination, revised in place on every
    change. **Call it above the `NavHost`** — the README example now shows one — so its frame is
    pushed before the destination content and a `TrackedScreen` inside a destination refines the
    route rather than competing with it. Screen and section resolve by push order, so the call order
    is what settles this; written the other way round, the route name would override the declared
    screen and drop its section.
  - A destination `screenName` maps to `null` now declares **no** screen instead of leaving the
    previous route's name attributing taps on it.
  - Content inside a masked surface that names its screen is carried again rather than dropped —
    the one measured cost of the old unconditional gate, now paid back.
  - An app that only ever recorded history without declaring (nothing in this library does) sees
    taps carry no screen. The remedy is the same as it always was: declare one.
  - **Hybrid apps sharing one `ScopeStack` see this on the native side too.** The new frames are
    ambient, and `autograph-uikit`'s tap and explicit-element capture read the same stack, so on iOS
    a screen declared with `TrackScreenView` or a tracked navigation destination now attributes
    native events as well while that composition is alive — previously only `TrackedScreen` did.
    On Android the same is true unless `installAutographNativeScreenCapture` is also installed: it
    is what claims each surface's views, and only then does a native tap resolve from the surface it
    happened in (#222) and see just that surface's declarations. With the tap capture alone nothing
    claims anything, so a tap resolves ambiently and reads the composition's declaration like iOS.

### Fixed

- **A native Android surface that names no screen of its own no longer reports the screen the user
  just left** ([#216]) — an Activity or Fragment excluded by the capture's own filter (a Compose host,
  a fragment-hosting shell) now *masks* the ambient screen while it is on display, so events captured
  on it carry no screen instead of inheriting the frame of the screen underneath, which survives
  whenever that screen was only paused and never stopped (a fragment `add`ed on top, a dialog
  fragment). Content that names a screen for itself — a `TrackedScreen` inside the excluded host — is
  pushed above the mask and still wins.

  The capture was rebuilt around **selection** to make this hold, rather than patched. Each surface
  now owns one frame, reserved empty and inert when it is created or attached and dropped when it is
  destroyed or detached; `setActive` decides whether it takes part. Reserving the position that early
  is what puts a host's frame below the content it hosts (`AbstractComposeView` composes from
  `onAttachedToWindow`, before `onFragmentViewCreated` — measured) and a parent fragment below its
  children (a child resumes *before* its parent — measured, and resume order would invert it).

  Three defects the previous, position-only design could not express are fixed with it:

  - A named page attached *after* an unnamed one is showing no longer lends it its screen. Its frame
    sits above the mask by insertion order but is not selected, so it contributes nothing. Position
    could not distinguish "mounted later" from "on display".
  - Several surfaces `RESUMED` at once (`add` on top, `show()`/`hide()`, a child before its parent) no
    longer all re-emit `Screen Viewed` when the host is merely paused and resumed. Reporting is no
    longer inferred from `ScreenHistory.lastScreen` at resume — that test misfires whenever more than
    one surface is resumed — but tracked per surface, and a host interruption ends nobody's view.
  - A pager page swapped out **while its host was paused** is now handled, and it is described by no
    callback at all: both pages are already `STARTED`, so neither pauses nor resumes (measured). The
    page the host came back to reports, the one it did not is no longer attributed to, and returning
    to that one later reports it again. Which page the host returned to is only readable once its
    resume dispatch has finished, so that single check is posted to the main looper —
    `onActivityPostResumed` would be the exact hook but is API 29+ and this module's floor is 24.
    Bookkeeping only: attribution and reporting are both applied in the callback they belong to.

  Masking is narrower than the filter, because a mask also asserts that the surface *covers* what it
  hides — and every one of those narrowings had to be measured rather than assumed:

  - A `null` from `activityScreenName` / `fragmentScreenName` never causes a mask, and now also
    **suppresses** one the structural filter would have applied. Opting a Compose-based library
    fragment out of reporting must not blank the screen beside it, whichever reason excluded it.
  - A headless fragment (`view == null`) is not a surface, and an excluded fragment nested inside one
    that *names* a screen is part of it — a `DialogFragment` excepted, since it draws its own window.
    The nesting gate asks the ancestor the same *static* question it will ask itself rather than
    reading frames already pushed: a child resumes before its parent, and reading state turned an
    embedded Compose widget's host from `NestingFragment` into `null`.
  - A child is attached from inside its host's own `performAttach`, **before** the host's attach
    callback, so a frame reserved on `onFragmentAttached` put a host's mask above the named child it
    contains. Reservation happens on `onFragmentPreAttached`; nothing later is early enough.
  - An Activity masks only while it is the sole one on display. Under multi-resume (Android 10+ split
    screen) two Activities are `RESUMED` in two windows, and an excluded one otherwise blanked the
    screen of a named Activity it does not cover.
  - What a surface *is* is settled once per mounting, not re-derived per resume. Both inputs are
    time-varying while `maskScreen` is one-way, so a plain Activity that merely paused and resumed
    with a view-bearing dialog attached was masked permanently — it kept emitting its own name while
    reporting no screen at all.
  - A stop replaces the frame rather than just clearing it. A `detach()`ed fragment stops without
    ever reaching `onDetach`, so reusing its old position put the returning fragment underneath a
    sibling that mounted while it was away.

  Residuals are documented on `installAutographNativeScreenCapture` rather than silently
  mis-attributed. Two are one-sided — a screen goes *absent*, never wrong: `show()`/`hide()` gives no
  callback at all, and a `DialogFragment` that builds its content in `onCreateDialog()` has a null
  `view` and is indistinguishable from a worker fragment. (Three more that the selection rebuild
  left — an excluded *sibling* fragment or one added straight into a *capturable Activity* masking
  the screen beside it, and an opted-out surface lending its taps the name of the paused screen it
  covers — are closed by scoping a mask to the surface's own events; see below.)

- **What a surface says now reaches its own events and no others** ([#216]). A mask raised by an
  unnamed fragment, or the screen a fragment names, used to apply to every tap captured while that
  frame was innermost — so an embedded mini-player (an excluded fragment added as a sibling, or
  straight into a capturable Activity) blanked the screen of the taps *beside* it, an opted-out
  surface `add`ed over a paused screen lent that screen's name to its own taps (wrong, not absent),
  and a `ViewPager2` of Compose pages each declaring a `TrackedScreen` attributed a tap on one page
  to whichever page's frame was pushed last. Each surface's frame is now nested under the surface
  containing it and each surface's root view is claimed with its frame; a native tap resolves from
  the surface the tapped view belongs to and a Compose tap from the surface hosting its
  composition, through `ScopeStack.current(origin)`. The mini-player's mask reaches the taps inside
  it and leaves the Activity's own taps naming the Activity; the opted-out surface's taps carry the
  screen of what *contains* it, never the sibling it covers; a page's taps carry that page. The
  ambient `ScopeStack.current()` snapshot still shows the innermost frame — it has no event to go
  by — so what the snapshot shows is no longer what a captured tap carries. Every case is pinned on
  the tap payload the tracker receives, on both pipelines (`AndroidTapOriginTest`, and
  `ComposeTapOriginTest` in `sample-android`, which drives real `MotionEvent`s through a real
  `AutographProvider` composition — the previous `ComposeHostMaskTest` dropped `track` and could not
  see any of this).

  A mounting ends when a fragment's **view** is destroyed, not when it stops: a stop destroys nothing,
  so re-reserving there jumped the frame above the child frames and Compose compositions that outlive
  it — pressing home and returning turned a nested host's child screen into a masked null. An Activity
  never replaces its frame — its content view lives create-to-destroy — but what that frame *says* is
  re-derived at every stop, or one that has since become a fragment shell goes on emitting its own
  name on every foreground return. A `DialogFragment` no longer counts towards "is this Activity a
  shell": it covers the Activity rather than filling it, and counting it made an Activity that merely
  had a sheet up at its first resume report no screen at all for the rest of its life.

  A surface the capture only meets after installing is adopted rather than ignored — an Activity at
  its next resume, and the fragments already attached to it outermost-first. Gating on
  `onActivityCreated` / `onFragmentPreAttached` made such a surface invisible for its whole life while
  its host masked over it, and adopting the fragments lazily at resume instead inverted the nesting,
  because a child resumes inside its parent's `performResume`.

- **The ambient screen of a natively-named surface is now absent while its host Activity is
  paused** — a permission prompt, a translucent Activity — where it previously kept naming the paused
  screen. Autocapture reads this stack to answer "what was on display when the user acted", and
  nothing of this app is. No `Screen Viewed` changes: a pause still does not end a view, so returning
  stays silent. *Natively-named* is the scope, measured on a device: a screen the surface declares
  through `fragmentScreenName` / `activityScreenName` goes absent, while a `TrackedScreen` declared
  in a composition inside that surface still names the ambient screen — the active bit does not
  propagate to nested frames, by design. Events autograph captures from an origin
  (`ScopeStack.current(origin)`) are unaffected either way; what sees the difference is a
  `ScopeStack.current()` read — a host app enriching its own events, or a Compose tap under no
  claimed surface (a `Dialog` window), which resolves ambiently. Whether a composition's frames
  should follow its lifecycle instead is [#228].

## [0.8.0] - 2026-08-21

### Changed

- **The Kotlin floor is now 2.3, down from 2.4.10** ([#205]) — any `2.3.x` consumer, though the
  library itself is built with 2.3.21. KSP has no Kotlin 2.4 release, and
  the Kotlin plugin version is project-wide — so the old floor locked out every consumer that needs
  KSP and targets iOS (Room on KMP among them) with no version combination that could satisfy both.
  A klib carries its producing compiler's ABI version, so 0.7.0's iOS artifacts are rejected outright
  by a 2.3 toolchain: *"Skipping … having incompatible ABI version '2.4.0'"*. Consumers already on
  2.4 are unaffected — the compatibility runs the other way.

  The only thing that required 2.4 was one stdlib call, at two sites. `autograph-core` now generates
  UUIDv7 itself (`UuidV7Generator`, internal — no public API changed, and the `api/` dumps are
  unchanged). **The `event_id` format and its ordering guarantee are the same**: still UUIDv7 per
  RFC 9562, still sorting in generation order. Ids minted inside a single millisecond are ordered by
  a monotonic counter in `rand_a` (RFC 9562 §6.2 method 3) rather than by chance, and randomness
  still comes from the same cryptographically-strong source that backs `EventId.UuidV4`.

  Compose Multiplatform stays at 1.11.1 — it requires only Kotlin 2.3 — so nothing about the iOS
  accessibility bridging or the impression path moves with this.

  **One thing does move that is not source-level: `Autograph.xcframework`'s deployment target.**
  Nothing in the Gradle build sets one, so it is Kotlin/Native's default — `minos 15.0` under
  2.4.10, `minos 14.0` under 2.3.21. The Swift package keeps declaring `.iOS(.v15)`: over-declaring
  turns away a consumer the binary would have run, which is the harmless direction, and lowering it
  needs the iOS-15-API-without-`@available` sites in `AutographUI` audited first. Nothing to do for
  consumers on iOS 15+; iOS 14 support is a follow-up decision, not a side effect of this change.

- **The Android `compileSdk` floor is now 35, down from 37, and jetbrains `lifecycle` drops to
  2.9.6** ([#205]). The 37 requirement was never Compose Multiplatform's — CMP 1.11.1's own metadata
  asks for lifecycle 2.9.6, and it was Autograph's explicit 2.11.0 pin whose AAR metadata forced 37
  on every consumer. Since `compileSdk` 36 also needs a newer AGP than 35 does, this reaches the
  projects most likely to be pinned to an older toolchain — the ones blocked by an upstream release
  they do not control, which is what [#205] is about. Compose Multiplatform stays at 1.11.1.

  `sample-android` now compiles against its own `android-sampleCompileSdk` (36, which its
  `androidx.activity` dependency demands), so a demo app's dependencies can no longer raise the
  published floor. `sample-shared` stays on the library floor, where it doubles as a build-level
  check that a Compose consumer can compile at 35.

## [0.7.0] - 2026-08-16

### Added

- **Tap autocapture for Android View / XML content** ([#63]), via
  `installAutographNativeTapCapture` in `autograph-android`. Opt-in, like every other autocapture
  surface, and it closes the last asymmetry in the support table: a hybrid Android app now gets
  `Element Clicked` for its non-Compose screens, not only `Screen Viewed`.

  **It is not a hit test, and that is the whole design.** Touch dispatch already marks the view it
  delivered to as pressed, so the target is the *root of the pressed subtree* rather than whatever a
  geometric walk finds under the finger. Measured against such a walk on the same taps, on a device:
  the walk named the wrong sibling of an elevation-reordered overlapping pair (Android dispatches by
  Z, not by child order), named a **disabled** button no click ever reached, and named an element at
  the end of a **scroll** — three phantom or wrong events that the pressed-state rule does not have,
  because dispatch answered all three questions before it ran. Reading the deepest pressed view
  instead of the root is also wrong, and measurably so: `ViewGroup.dispatchSetPressed` propagates the
  pressed state down into non-clickable children, so a tap on a label inside a clickable row would
  name the label.

  `target` is the view's resource entry name and never displayed text. Views with no id are skipped —
  including ids from `View.generateViewId()`, which have no resource entry at all, and platform ids
  like the `text1` shared by every `simple_list_item_1` row. It is the entry name of whatever was
  pressed, though, not proof the app author chose it: an AAR's resources are merged into the
  application package at build time, so a Material or AppCompat id cannot be told apart from one of
  yours at runtime and is reported the same way. Exclude what should not be reported with
  `View.isAutographIgnored`, below — an editable `TextView` is clickable, so a tap that merely focuses
  a password field reports its id.

  Compose content inside a View tree needs no de-duplication and gets none: Compose routes pointer
  input itself and never sets the View pressed state, so those taps resolve to nothing here and stay
  the Compose pipeline's exactly once.

  What it does not reach is listed in the README rather than left to be discovered: dialogs and
  popups (a `Spinner` dropdown, an overflow menu), multi-touch on two elements, and — the one with a
  bias rather than a hole — any click that does not travel through touch dispatch, including keyboard,
  D-pad and accessibility-service clicks. One case is a misreport rather than a hole, and is listed
  there too: a long press consumed by an `OnLongClickListener` *is* reported, as a tap on the right
  element — the element named is correct, the gesture kind is not.

- **`View.isAutographIgnored`** ([#63]), the View counterpart of Compose's
  `Modifier.autographIgnore()`: a view carrying it, and everything under it, is excluded from the tap
  autocapture above. Explicit tracking inside an excluded subtree is unaffected. Marking a *container*
  is enough — the exclusion is checked on the resolved target and its ancestors, which is exactly the
  set of marks that can apply to a tap.

  Two boundaries the word "under" does not reach, both documented in the README. A mark *below* the
  view a tap resolves to is never consulted, which makes a mark on a `ListView` **row** a no-op —
  `AbsListView` presses the list too, so a row tap resolves to the list; mark the list itself
  (`RecyclerView` rows are unaffected). And it does not cross into Compose in either direction: a
  `ComposeView` inside a marked subtree is served by `autograph-compose`, which reads semantics and
  not View tags, so a region spanning both pipelines must be marked on both.

  A settable property rather than a one-way mark, because `RecyclerView` recycles views: a holder
  binding a mixed list has to be able to take the mark back, or the exclusion leaks onto whatever row
  inherited the view. A tap that *resolves* to an excluded view is not counted as a failure to
  resolve, so it does not spend the one-shot "a tap resolved to nothing" diagnostic — a tap inside an
  excluded region that presses nothing at all still can, being indistinguishable from any other
  unresolved tap. The marker is a view tag keyed by a resource id this library declares, so
  `View.getTag()` and other libraries' tags are untouched; ids merge by name, so an app declaring its
  own `autograph_ignore` shares the key.

  **Packaging note:** `autograph-android` now ships Android resources (that one id, and the generated
  `R` class) where every release through 0.6.0 shipped none. Nothing to do on upgrade, but a build
  that gates on resource merging or artifact contents will see the change.

### Fixed

- **Calling `ScopeStack.push` from Swift no longer kills the process** ([#193]). It was the
  framework-independent way for a native surface to contribute scope and screen frames, and it was
  unusable: the call compiled, then the app died at runtime — with an **empty** dictionary too.

  The cause is not what the issue guessed. Kotlin/Native converts a Swift dictionary to
  `NSDictionaryAsKMap`, a runtime wrapper implementing `kotlin.collections.Map`, and passes it into a
  parameter declared as a Map **subtype** — `JsonObject` — with no check whatsoever. Measured
  directly, by a probe typed `Any?`: what arrives is non-null, `isMap=true`, `isJsonObject=false`.
  The generated header still renders the parameter as a plain `NSDictionary`, because by supertype it
  is one, so nothing about the API looks wrong from Swift. Reading that object through its declared
  type then reads a layout it does not have and the process dies with **SIGSEGV — not a Kotlin
  exception**, which is why no `Uncaught Kotlin exception:` line, no log entry and no crash report
  ever appeared, and why the issue could not capture one.

  So this was a type-safety hole, not a single broken function. `AmbientContext.enrich` took the same
  parameter type and survived **by accident**: it short-circuits on its own empty scope and returns
  the argument untouched, never reading it through the declared type. `push` stored it and
  `resolveScope` dereferenced it. A call that happened to work was no evidence the API was sound.

### Changed

- **Every public API that accepted a `JsonObject` now declares `Map<String, JsonElement>`** —
  `Tracker.track` / `screen` / `identify`, `Transport.track` / `screen` / `identify`,
  `EventValidator.validate`, `ScopeStack.push` / `update`, and `AmbientContext.enrich` — with a new
  `Map<String, JsonElement>.asJsonObject()` doing the one conversion at each entry point.

  Declaring the interface rather than a subtype of it is what makes the bridge convert correctly, in
  **both** directions, so the fix covers the Swift-implements-the-interface direction as well as the
  Swift-calls-it one. It is also self-enforcing: with the parameter typed `Map`, a body cannot reach
  a `JsonObject`-only operation without an explicit conversion, so the unsound path can no longer be
  written by accident.

  **Kotlin call sites are unaffected at the source level** — `JsonObject` *is* a
  `Map<String, JsonElement>`, so every existing call compiles and behaves identically. It is still
  a **binary** break: the descriptor changes from `…JsonObject;…` to `…java/util/Map;…`, so a
  prebuilt library compiled against 0.6.0 that calls `Tracker.track` fails with `NoSuchMethodError`
  (and `IrLinkageError` on Kotlin/Native) until it is recompiled. **Kotlin implementers of
  `Tracker`, `Transport` or `EventValidator` must widen their overrides** to match.

  There is no deprecation window. [ADR 0001](docs/adr/0001-public-api-evolution.md) governs how the
  public API may evolve *after 1.0* — its ABI guarantee for `autograph-core`/`autograph-context`
  binds from that release onward, and it deliberately leaves signature changes before then
  unconstrained ("the window to decide … is before 1.0"). This is such a change, shipped in a 0.x
  release.

  This does not make non-empty properties expressible from Swift — `JsonElement` still has no
  Objective-C initializer, so a Swift caller can still only pass an empty dictionary. That is the
  separate gap `AutographElementCapture` works around, and it is tracked by [#94].

## [0.6.0] - 2026-08-15

### Added

- **Explicit click instrumentation for SwiftUI**: `AutographButton` and `autograph.track(…)` in the
  `AutographUI` product, over a new Kotlin `AutographElementCapture`. SwiftUI elements are not
  autocaptured and cannot be ([#191]), so this is not a fallback there — it is the whole story.

  Swift could not attach properties to an event at all before this. `Tracker.track` takes a
  `JsonObject`, and the umbrella exports core/context/uikit/segment but not
  kotlinx-serialization-json, so `JsonPrimitive` has no Objective-C counterpart and `JsonElement`
  arrives as an opaque class with no initializer: a Swift caller could pass an empty dictionary and
  nothing else. `AutographElementCapture` converts on the Kotlin side from values Swift can express —
  `[String: String]`, or a JSON object literal for numbers, booleans and nesting. Exporting the
  serialization library instead would have put a third party's whole surface into this SDK's public
  Objective-C API.

  **Two entry points, chosen by one question: can you edit the component's API?** `AutographButton`
  where you can, `autograph.track` inside the handler where you cannot (or for a `Button` initializer
  it does not mirror). Prefer the first: nothing called by hand can prove its caller was a real
  interaction — reached from a timer or a completion block, `track` records a click nobody made, the
  exact phantom event two rejected designs produced. Inside `AutographButton` the recording lives in
  the button's own action, and record-then-act is fixed by the type rather than by the call site.

  Three of its properties are pinned only by UI tests driving **real touches** (`SwiftUIExplicitUITests`),
  because no unit test can reach them: a `.disabled` button records nothing, the recording precedes the
  action, and a touch fires it at all. Activating a button through accessibility is unavailable in a
  headless process — measured; such a test always skips, and a skipping test grants false confidence,
  so none was written. The sample app therefore links the shipped `AutographUI` product itself, rather
  than a shape-identical copy driven through a facade the way `.autographScreen`'s sample does: that
  modifier is glue over a Kotlin facade, while `AutographButton` has no Kotlin half, so a copy would
  verify only the copy.

  Scope is **passed in per call rather than read from `ScopeStack`**, which is the load-bearing
  decision. `resolveScope()` drops sibling frames that are neither's ancestor, because an autocaptured
  tap carries no evidence of which sibling it hit — and a list whose rows each own a scope is exactly
  that shape. An explicit call site knows precisely which row it is, so `.autographScope` accumulates
  lexically through the SwiftUI environment (the analogue of Compose's `ScopedTracker`) and hands the
  result over. Screen and section are still read from the stack: at most one screen is current, so the
  ambiguity that forces the drop cannot arise, and the stack is the only place a SwiftUI screen name
  lives. `.autographScope` reaches **explicit** instrumentation only — not autocapture of UIKit hosted
  below it in a `UIViewRepresentable`, which resolves from the stack, where nothing is pushed.

  `AutographButton` mirrors a free-form label or a title and nothing else. `systemImage`, `role:` and
  `LocalizedStringResource` each arrived in a different iOS version, so mirroring them means an
  availability-gated overload per convenience, growing with every SDK release, for sugar the caller can
  already express — and holding that line is what leaves this API with no `@available` annotation of
  its own. (The effective floor is **iOS 15**, set by `Autograph.xcframework`'s `minos 15.0`, not by
  this API.) Modifiers applied from outside reach the underlying `Button` normally, and it composes
  inside `.alert`,
  `.confirmationDialog`, `Menu`, `.contextMenu`, `.swipeActions` and `.toolbar` exactly as a literal
  `Button` does; swapping the `Button` inside a design-system button of your own is appearance-neutral
  down to a custom `ButtonStyle`'s `isPressed`. All measured across seven container kinds and eight
  styles, not assumed.

  A missing `.autographElementCapture(_:)` is loud — it traps in debug and logs a fault in release —
  rather than silently dropping every event.

  A decorator form (`Button { … }.tracked("event")`) was built and **removed** before release: it
  cannot prevent the phantom event that motivates `AutographButton`, so it added a third way to do the
  same thing with none of the guarantee.

- `AutographElementScope { … }` attaches per-element properties to autocaptured taps on **both**
  Android and iOS ([#185]). The iOS half was declared impossible and [#68] was closed on it: the
  bridged accessibility tree was measured flat, leaving no ancestry for a scope to ride, and the
  three things Compose Multiplatform would have had to grow were enumerated. It grew none of them.
  Compose Multiplatform 1.11 instead began publishing a traversal group as its own accessibility
  element — a fourth route that enumeration did not anticipate — so a wrapper is now a real ancestor
  of the clickable on the bridged tree, and the scope travels in its accessibility identifier, the
  one bridged property that is both identity-bearing and never spoken aloud. Sibling rows attribute
  exactly, which is the case #68 was closed for being unable to do.

  The scope is read off the **same hit path** the identifier came from, so a misattributed tap
  carries the misattributed element's own scope rather than a mismatched pair. That is the property
  every geometric design lacked, and why none of them shipped: two exactly coincident clickables
  cannot be told apart by their rectangles, and the failure would land precisely when the hit test
  got the target right.

  On iOS this changes the host app's accessibility structure, and the change was measured rather
  than assumed — but measured on the *bridged hierarchy*, not by running a screen reader, and the
  distinction is worth stating. Reading order, stop count and spoken labels come out unchanged across
  four controlled A/Bs against identical unwrapped content, including a multi-child row and two
  sibling rows, which matches the mechanism: `clickable` merges its subtree into a single stop and the
  published container never takes focus. What is measured outright is the container type — the
  wrapper publishes `UIAccessibilityContainerTypeSemanticGroup` where the unwrapped control publishes
  none — so with the rotor set to Containers a scoped element becomes one more navigation target.
  That much is additive: nothing hidden, no stop lost, no order moved. **Not checked on a device:**
  whether VoiceOver announces the group's boundary on entry or exit. Being a change an analytics
  library makes to your app, it is opt-in per call site and stated in the API's own documentation. The
  scope's keys and values are also readable by any accessibility client, so treat them as you would a
  `testTag`.

  Requires Compose Multiplatform 1.11 or newer for the iOS half; older versions bridge the wrapper as
  a flat sibling and the scope is silently absent.

  The wrapper is a `Box` that propagates its constraints, minimums included, so it is layout-neutral —
  with one exception it cannot be: modifiers that are parent data for the *enclosing* layout do not
  cross it. `Modifier.weight` and `alignByBaseline` stop compiling when their element moves inside;
  `align` and `matchParentSize` are `BoxScope` members and rebind to the wrapper. Documented at the API
  and in the README migration note.

  On iOS a scope whose encoded form exceeds 2048 characters is dropped whole — it is parsed on the
  main thread inside a tap handler, so its size is a latency budget — and dropping it degrades to
  exactly what no wrapper does. Crossing the ceiling prints a one-line console diagnostic naming the
  size, once per process, because the drop is otherwise indistinguishable from a correctly configured
  app until someone reads the events. The number is a guard against the pathological, not a measured
  budget. The same ceiling is applied when *reading*, which is the side that has to hold: the reserved
  prefix sits in an identifier slot the host app owns, and the walk reaches UIKit interop subtrees, so
  a node this library did not write can carry a payload of any size and would otherwise be parsed on
  the main thread on every tap and folded into the event. An empty scope publishes no marker at all,
  for the same reason an oversized one is dropped whole — a container with no readable scope is this
  API's whole accessibility cost with none of its benefit.

  `autograph-compose` now declares `compose.foundation` as an `api` dependency rather than
  `implementation`: `BoxScope` is the wrapper's content receiver and so sits in the module's public
  signature, and an `implementation` dependency reaches consumers at runtime only.

  `autograph-uikit`'s `deepestAccessibilityHitPath` gained a parameter, so its klib signature is
  **replaced rather than extended** — the five-argument form is gone from the dump. It is
  `@AutographInternalApi` and both modules are released together from this repo, so the only way to
  reach it is a graph that resolves `autograph-compose` and `autograph-uikit` at *different* versions
  (adding `autograph-uikit` directly for the native tap pipeline, at a newer version than the compose
  artifact pulls in). That fails at runtime with `IrLinkageError` on the first tap, not at link time —
  the shape this repo measured for mixed-version klib diamonds. **Keep the two modules on the same
  version.** The previous release changed this signature the same way, silently.

### Changed

- **The Swift package now declares the iOS floor it actually has: 15.0, not 13.0** ([#195]). Every
  Swift product links `Autograph.xcframework`, which Kotlin/Native builds at `minos 15.0` — its
  default for the iOS targets, and nothing in the Gradle build sets a deployment target. The manifest
  nevertheless declared `.iOS(.v13)`, so SwiftPM would accept an iOS 13 or 14 consumer and let it link
  a binary it cannot run. Nothing enforced the declared floor, which is why the mismatch survived
  through 0.5.0 unnoticed.

  **Compatibility.** SwiftPM will now refuse to resolve this package for a consumer whose manifest
  declares an iOS deployment target below 15.0 — raise it to `.iOS(.v15)`. Such a consumer was already
  linking a binary it could not run, so nothing that worked stops working.

  Lowering the binary instead was considered and rejected. Apple's toolchain does not stand in the way
  — Xcode 26.3's SDK compiles a `-target arm64-apple-ios13.0` Swift module without so much as a
  warning, measured — but Kotlin/Native offers no supported way to set an iOS deployment target, only
  the internal `-Xoverride-konan-properties`; iOS 13 and 14 devices are essentially absent by now, and
  a compiler-internal override is a poor trade for them.

  The raised floor also removes the availability plumbing the false floor required: the four
  `@available(iOS 14.0, *)` annotations on `.autographScreen` and its modifier, and the
  `#available(iOS 14.0, *)` gate that kept `Logger` reachable in `autograph.track`'s missing-capture
  diagnostic. No Swift API in this package now carries an `@available` version annotation of its own,
  and the README's Requirements section states the iOS minimum for the first time.

- **iOS native tap capture no longer covers SwiftUI at all, and the accessibility resolver behind it
  is removed** ([#191]). Since [#189] a `hitTest` resolver has handled UIKit without touching
  accessibility state; behind it a second resolver walked the accessibility element tree, which UIKit
  and SwiftUI build only once an accessibility client has run in the process. With UIKit already
  covered, that fallback served exactly one remaining population — **SwiftUI in a process where
  VoiceOver, Voice Control, the Accessibility Inspector or an XCUITest runner happened to be running.**

  That is not partial capture, it is biased capture: the taps it recorded were the ones made by
  assistive-technology users and by test automation, and downstream its silence is indistinguishable
  from nobody having tapped. It also made a simulator you had run UI tests against look reliable while
  the same build dropped every SwiftUI tap on a user's device. Analytics quietly conditioned on a
  user's assistive technology is worse to ship than none, so it was removed rather than kept for the
  population it happened to serve. **Instrument SwiftUI surfaces explicitly.**

  Measured before removing, on a fresh simulator and on a warmed one, driving `hitTest` over a real
  `UITableView`, a real `UICollectionView`, a SwiftUI `List`, `Form`, `Picker` and a plain `Button`:
  no SwiftUI `.accessibilityIdentifier` appears anywhere in the view hierarchy, cold **or** warm. The
  cold half was already known; the warm half is what confirms nothing is lost on the surviving path.

  Two other things go with it. The container misattribution tracked as [#191]'s first item cannot
  happen any more — it was the accessibility walk that let a UIView-backed SwiftUI container claim a
  tap on its own contents. And the one-per-process console warning stopped asking whether the
  accessibility tree is cold, since that no longer decides anything: it now fires on the first tap
  that resolves to nothing, whatever the reason, and says what to do about it.

  What is lost beyond SwiftUI is warm-only too: a `UITableViewCell` or `UICollectionViewCell` whose
  selection is its delegate's, and `.onTapGesture` on a `Text`. Both resolved only on a warm tree
  before, and both are listed as known gaps in the README.

  API: `resolveNativeTapTarget` (`@AutographInternalApi`) keeps its name and its job — resolve a tap
  to the identifier that would be reported — but now answers through `hitTest`, so it takes the tap's
  position in **points as well as pixels** and no longer takes a scale. It exists for `AutographUI`,
  a separate Swift package whose `.autographIgnore()` contract can only be checked by asking what the
  pipeline would report. The accessibility walk itself (`deepestAccessibilityHitPath` and friends) is
  untouched — `autograph-compose`'s iOS resolver uses it, and Compose taps resolve in a cold process,
  so Compose autocapture is unaffected on both platforms.

- `Modifier.autocaptureScope` is deprecated in favour of `AutographElementScope`, and is removed at
  1.0 ([#185]). It is not fixable in place: its documented canonical usage puts the scope on the
  clickable's own chain, and iOS needs it on a layout node of its own, since two `testTag`s on one
  node collapse to the first and the element would lose either its scope or its name. A wrapper
  cannot be written that way. On Android the replacement applies the very same modifier node, so
  switching changes nothing there, and the modifier keeps behaving exactly as before until removal —
  including contributing nothing at all on iOS.

### Fixed

- **iOS native tap capture now works on UIKit in a cold process** ([#189]). Native taps resolved
  through the accessibility element tree, which UIKit and SwiftUI build only once an accessibility
  client has asked for it — so until VoiceOver, Voice Control, the Accessibility Inspector or an
  XCUITest runner had run, every native tap was dropped for the life of the process ([#135]). That was
  known from a freshly created simulator; whether real hardware behaved the same was recorded as
  unmeasured while the README already warned users it did. It has now been measured on a physical iPad
  Pro 11" (3rd gen), rebooted, unplugged and launched from the home screen: 0 of 15 views carried a
  non-zero accessibility frame and none carried any trait, and turning on a single accessibility
  client took the *same 15 views* to 15 of 15. A device is cold exactly like a fresh simulator.

  UIKit taps are now resolved first by `UIView.hitTest`, which never consults accessibility. In that
  same cold process the tap position returned the real `UIButton` **carrying its
  `accessibilityIdentifier`** — the exact string reported as the event's `target`. A `UIControl`, or
  any view with an enabled tap gesture recognizer, is therefore identified cold. (At the time, the
  accessibility resolver remained behind it as a second path covering SwiftUI on a warm tree; the entry
  above supersedes that — [#191] removed it before either change shipped.)

  Two things improve on UIKit as a side effect, because `hitTest` *is* the answer to which view
  receives a touch rather than an approximation of it: the overlap and z-order ambiguity documented
  against the accessibility walk ([#140]) does not arise, and `isUserInteractionEnabled`, `isHidden`
  and `alpha` are honoured — none of which the accessibility tree carries. `UIControl` target-action
  taps, previously listed as a gap on [#86], resolve for the same reason.

  **SwiftUI is unchanged and cannot be fixed this way.** Measured on the same device: under a SwiftUI
  button the cold `hitTest` returns a `PlatformGroupContainer` with a nil identifier and nil label, and
  the `.accessibilityIdentifier(_:)` set on that button appears nowhere in the view hierarchy — SwiftUI
  creates no per-element backing view, so the accessibility tree is its only enumeration and that tree
  is the thing that needs a client. The README's capture matrix and warning are now split accordingly.
  What is deliberately *not* claimed is the frequency: how large a share of real launches stay cold is
  unmeasured, and the mechanism being confirmed on hardware does not license a number.

  A `UIScrollView` — and so `UITableView`, `UICollectionView`, `UITextView`, and the backing view of a
  SwiftUI `List` or `ScrollView` — is never reported as the tapped element, and it **stops** the search
  for one rather than being stepped over. Its tap recognizers are UIKit's own scrolling and selection
  plumbing, and SwiftUI puts a `List`'s `.accessibilityIdentifier` on that backing view while the rows
  have no backing view at all, so treating one as interactive made the container claim its own content's
  taps. Caught by the sample app's XCUITest suite, which reported a `List` in place of the row inside it.
  Merely excluding the scroll view was measured to be half a fix: the search then carried on to the next
  interactive ancestor and let *that* shadow the content instead — a screen container with an
  `accessibilityIdentifier` and a tap-to-dismiss-keyboard recognizer, which is an ordinary UIKit shape,
  claimed every tap on every row.

  Only an element carrying an `accessibilityIdentifier` is ever reported, so an untagged control still
  falls through to the accessibility route and is still dropped cold. The flip side of resolving any
  `UIControl` is that taps which merely focus a `UITextField` now produce `Element Clicked`; use
  `registerAutographIgnoredView` on fields that should stay out of the stream.

  A view a developer excluded with `registerAutographIgnoredView` vetoes a tap on this route even when
  it cannot receive touches itself — the default for `UILabel` and `UIImageView`, and so the shape the
  opt-out is most often reached for. `hitTest` steps over such a view, which would otherwise have let
  the new route report a tap the accessibility route correctly dropped. The exclusion is checked against
  what is *drawn* under the tap, by two walks: `hitTest`'s own frontmost-branch descent with only the
  "declines touches" gate removed, which catches an excluded view drawn *over* a sibling, plus a sweep
  of the reported element's own subtree, which catches one sitting behind a transparent front sibling or
  drawn outside its parent's bounds. An excluded view *behind* whatever the user actually tapped, in
  another branch entirely, correctly does not veto. Note the corollary: registering a full-screen
  container silences native capture for every tap inside it, so register the content, not the chrome.

  One documented UIKit behaviour turned out to be wrong and is corrected here. A disabled `UIControl`
  does not "still get returned by `hitTest` while suppressing its own action" — measured for a bare
  `UIControl`, a `UISwitch` and a `UIButton` alike, it is declined by hit-testing entirely, subtree
  included, and the touch passes through to whatever is drawn behind it. So a tap near a disabled
  control now names the thing that actually received it, which on UIKit is the opposite of what
  [#128] measured for Compose, where a disabled clickable swallows the tap and fires nothing.

- An iOS tap on a `clickable` drawn outside its scope wrapper's own bounds — an overhanging badge, an
  `offset` decoration — was dropped entirely rather than reported ([#185]). The accessibility walk
  gates descent on geometric containment at every node below its starting one, so a container whose
  own frame misses the tap prunes before its child is reached; Compose Multiplatform 1.11 publishing
  traversal groups as containers made that latent gap newly reachable. Measured with an oracle: the
  element's `onClick` fired and no event followed. The exemption is the narrowest one that fixes it —
  an element carrying the reserved scope prefix, never a clickable one, and only on the Compose
  pipeline. Left global it could have let a branch resolve around the Compose host, which is how the
  two iOS pipelines avoid reporting one tap twice and is a privacy boundary rather than an
  attribution detail.

## [0.5.0] - 2026-08-11

### Added

- The release version gate moved into `.github/scripts/validate-release-version.sh`, gained a test
  suite that runs on every PR, and gained a dry-run workflow that calls it ([#167]). `cd.yml` runs
  only on a `v*` tag, so every guard it carries would otherwise first execute during a release that
  cannot be undone — the checks now execute on each PR instead, against a stubbed `gh` so that the
  API-failure branch is exercised rather than simulated. Each case asserts *why* a version was
  rejected and not merely that it was, since every rejection path exits non-zero and a status-only
  assertion would be satisfied by the script failing for the wrong reason. The suite was confirmed
  to fail when the fail-open form of the tag lookup is reintroduced, and when the leading-`v` check
  is removed, so a green result means something. It runs on both Linux and macOS: the gate only ever
  executes on macOS, where `grep`, `sort` and bash all differ from the GNU versions a contributor is
  likely to be writing against.

  `release-dry-run.yml` (`workflow_dispatch`, version input) runs that same script — not a copy —
  then publishes every module to a local repository, builds the xcframework and computes a
  checksum, and stops. It holds no publishing credential — no Maven Central login and no release
  signing key — does not use the `release` environment, and uploads nothing; its only credential is
  the automatic `github.token` at `contents: read`, which is what lets the validation list existing
  tags. The checksum it prints belongs to that build alone and is not the one a release would carry,
  since Kotlin/Native output is not reproducible.
  ADR 0002 lists a dry-run path as a prerequisite for the trigger redesign; this is the half of it
  that does not depend on which trigger wins.

  The local publish exists because `cd.yml` publishes to Maven Central as its *third* step, so a
  Gradle change breaking the POM, the signing wiring or the publication config would otherwise first
  surface mid-release, inside the run that cannot be undone ([#176]). Signing is not optional:
  measured on this tree, a keyless publish assembles every artifact and then fails at
  `signJvmPublication` with "no configured signatory", and skipping the `sign*Publication` tasks
  fails too because the publications declare the `.asc` files as artifacts. So the job generates a
  throwaway GPG key, which adds no repository secret and no publish target — the key lives for one
  run and its public half never reaches a keyserver, so Central could not verify a signature made
  with it even if something uploaded one. The run also fails if a `swiftpm-metadata`
  artifact reaches the publication: Maven Central rejects those and a local repository accepts them
  silently, so that break is invisible without an explicit check.

  It closes most of that gap rather than all of it, and the remainder is named in the workflow:
  `publishToMavenLocal` runs the same publications as `publishToMavenCentral` but not
  `prepareMavenCentralPublishing` or the upload tasks, the throwaway key exercises neither the
  key-id nor the passphrase path the release secrets use, and Central's own POM-field validation
  still runs for the first time during a release ([#176]).

  The `release` environment now also requires a review before a publish can proceed, with
  self-review permitted because the project has a single maintainer.

  The release-notes start tag is derived by `.github/scripts/derive-release-notes-start-tag.sh`,
  extracted from `cd.yml` for the same reason and tested the same way ([#174]). Inline it had the
  fail-open shape the version gate just lost: `set -e` without `pipefail` left a failed `gh api`
  exiting 0 with an empty result, which the caller read as "there is no previous release" and
  answered with the start-tag-less `--generate-notes` that [#166] removed — so an API blip would
  quietly reinstate that bug. An empty answer and a failed one are now distinguishable, and the
  release stops rather than mislabelling its notes — but it stops *before* the publish, not after
  it. The derivation runs in its own step alongside the version gate, because a fail-closed check
  placed after `publishToMavenCentral` would abort between an irreversible publish and
  `gh release upload`, leaving the tag's rewritten `Package.swift` pointing at an asset that was
  never uploaded. Extracting it put the derivation under test for the first time; it has never run
  during a release, having landed after v0.4.0 shipped. Every assertion was confirmed to fail
  against the code it replaces — among them the fail-open lookup, `--paginate` dying with earlier
  pages already read, a mistyped or unpaginated API request, the walk that answered with the highest
  existing tag whenever `gh` replied from a cache older than the tag being released, and an early
  `awk` exit that made a large tag list return the right answer with a SIGPIPE exit status.

- iOS native tap capture warns once via `NSLog` when it drops a tap because the accessibility tree is
  cold ([#170]). `installAutographNativeTapCapture` resolves nothing until some accessibility client
  (VoiceOver, Voice Control, the Accessibility Inspector, an XCUITest runner) has run in the process —
  a platform limit with no fix available from public API — and until now the drop was indistinguishable
  from "nothing was tapped". The first native tap that resolves to nothing now checks whether the whole
  tree still carries the measured cold signature (every node a zero `accessibilityFrame`, no traits) and,
  if so, names the limitation in the console once per process. An ordinary tap on empty background, on a
  warm tree, stays silent: the question is asked of the tree, not of the tap's position.

  Compose-host subtrees are excluded from that question, which is what makes it correct in a hybrid app.
  The same walk activates Compose Multiplatform's accessibility bridge on demand, so a
  `ComposeUIViewController` publishes real frames in a process whose UIKit/SwiftUI half is stone cold —
  counting them would answer "warm" and suppress the warning in exactly the app that needs it.

  The check is fail-closed on a signature measured against one app's cold tree, so an app that
  hand-publishes accessibility elements can still read as warm and never see the line. It is a
  diagnostic, not a guarantee: taps you cannot afford to lose still need explicit instrumentation.

- The release workflow validates the pushed tag before publishing anything ([#167]). Publishing runs
  with `automaticRelease = true` and therefore has no staging repository to inspect or drop, so the
  tag push was already irreversible with nothing checking it. A tag now has to be `vMAJOR.MINOR.PATCH`
  with no leading zeros, have a matching `## [X.Y.Z] - <date>` section in this file, and sort above
  every existing release tag. The middle one catches the transposition a regex cannot — `v0.41.0`
  for `v0.4.1` is well-formed, and only the changelog knows which was meant. A prerelease tag such
  as `v0.5.0-rc1` is rejected by the first: the trigger is `v*`, so pushing one starts the workflow
  and it stops there.

- The release workflow is serialized with `concurrency: release` ([#167]), following `docs.yml`
  (`ci.yml` also has a concurrency block, but a per-ref superseding one rather than a serializing
  one). Two tags pushed close together could otherwise run two publishes at once.
  `cancel-in-progress` stays false because an in-flight run may already have published to Maven
  Central, and `queue: max` is set alongside it because that flag protects only the *running*
  release: the default `queue: single` holds one pending run and cancels it when another arrives,
  so a third tag would have silently dropped the second release entirely.

- [ADR 0002](docs/adr/0002-release-trigger-and-tag-creation.md) records why the release tag is
  force-pushed to a new commit today, what that costs, and the two candidate redesigns ([#167]). The
  trigger choice is left open on purpose. Documented rather than fixed for now: a consumer resolving
  the package in the window between the tag push and the force-push gets an *older* release's binary
  with no error, because `Package.swift` interpolates `releaseVersion` into the download URL, so the
  stale version and stale checksum agree with each other. Measured at each tag's parent commit, that
  window served `v0.1.0` for `v0.1.1`, `v0.2.0` and `v0.3.0` alike, and `v0.3.0` for `v0.4.0`.

### Fixed

- iOS autocapture no longer decides "this element is already instrumented" by comparing rectangles.
  It observes whether `Modifier.trackClick`'s handler actually *ran* during the pointer dispatch
  being resolved, and suppresses that dispatch's `Element Clicked` when it did ([#179]). The public
  contract is unchanged on both platforms, and Android is untouched — it reads the marker off the
  semantics ancestry, which is stronger evidence than timing.

  The rectangle comparison could not be made correct. Compose expands a small element's touch target
  — and the accessibility frame it publishes — toward the minimum, but **clamps that expansion
  against neighbouring layout**, so the published frame is not a function of the element's own
  bounds. Measured on device, a sub-48dp `trackClick` in an unspaced `Column` registered a 72px-tall
  rect and published a 108px one: grown 36px upward, not at all downward, its bottom edge exactly the
  next element's top. Every rule tried over those rectangles picked one of two failures — leave the
  element double-reported, or match a merely-similar enclosing container too and drop *its* tap with
  no event at all. The decisive shape is a `fillMaxWidth` `trackClick` `Text` at the top of a
  `fillMaxWidth`, 48dp, uninstrumented `clickable`: the two publish frames of the same size that both
  contain the inner's bounds, differing only in where the clamp landed, so no comparison can tell
  which owns a tap. Execution needs no comparison — a tap on the host's exposed strip runs no
  `trackClick`. #151, #153, #158 and #159 were all bugs in that same apparatus, and it is now gone,
  along with the per-element rect, the recovered draw scale, and the minimum-touch-target
  reconciliation.

  The ways this breaks fall toward a duplicate rather than a dropped event, which is the property
  the previous design lacked: if the ordering it relies on stops holding, the mark lands outside any
  generation and does nothing, and when the observer cannot attribute a mark to the pointer it is
  reporting it discards the evidence rather than guessing. The one shape that would not degrade that
  way needs a handler running inside a *later* dispatch's window, since the mark records that a
  handler ran and not which element's; `CONTRIBUTING.md` names it as the case to treat as a
  correctness change. Two consequences worth knowing:

  - **A dispatch that consumes more than one pointer suppresses nothing**, so an instrumented element
    tapped as part of a genuine two-finger gesture reports both its explicit event and an
    `Element Clicked`. A second finger merely resting on the screen does not cause this.
  - The suppression now depends on `clickable` invoking its handler synchronously, before the tap
    observer's `Final` pass — measured on Compose Multiplatform 1.11.1, but an implementation detail
    rather than a documented guarantee. `CONTRIBUTING.md` records when to re-check it on device;
    `combinedClickable`, which delays `onClick` past a double-tap timeout, would break it outright.

### Documentation

- `CONTRIBUTING.md` now carries a concrete cold-device checklist to run before merging a
  `composeMultiplatform` bump ([#154]). The 0.4.0 notes named that check as the reason for spelling
  out the CMP dependency, but left it as tribal knowledge; it is now three runnable steps.
  The check cannot be automated in CI, and the checklist says why: `xcodebuild test` is itself an
  accessibility client, so it warms the exact state a cold launch starts without, and a bump that
  broke cold-start tap resolution would land fully green ([#135]). Two details are load-bearing
  rather than incidental — the device must be freshly *created* (`shutdown`+`boot` does not reset the
  accessibility subsystem), and log capture must start before the tap rather than after it.

- The native tap-capture kdoc records that a hybrid app's own Compose autocapture does **not** warm
  the native pipeline ([#135], measured). `autograph-compose`'s iOS resolver activates Compose
  Multiplatform's accessibility bridge on tap, but that is a *separate* on-demand activation from the
  one UIKit and SwiftUI sit behind: measured in sequence within one process, a Compose tap confirmed
  by its `Element Clicked` followed immediately by a tap on an unrelated SwiftUI element still
  resolved to nothing. So the cold-inertness is not narrowed to apps with no Compose anywhere — it
  applies to every hybrid app's native screens too, until a genuine accessibility client has run in
  the process.

- The accessibility-walk kdoc records a measured side effect and closes it as a non-issue ([#156]):
  the walk also flips Compose Multiplatform's internal "a screen reader is active" belief
  (`LocalPlatformScreenReader.current.isActive`) from `false` to `true`, where an identical tap
  through plain Compose leaves it `false`. This is what the already-documented activation call site
  implies rather than a new failure mode — that call site cannot distinguish an app from a screen
  reader, and the flag records exactly that. The flag is `@InternalComposeUiApi` with no supported
  read path from application code, so nothing downstream of Compose can observe it. Whether it
  perturbs real assistive-technology traversal order was **not** measurable, and the entry says so:
  observing AT-facing behaviour requires attaching a real AT, which sets the same flag by itself, so
  no walk-free baseline exists to compare against. What carries the non-issue classification despite
  that gap is not the absence of a measurement but a property that does not need one: the walk cannot
  manufacture a state a genuine AT visit would not already produce, so it can only make Compose
  believe that arrival happened earlier and more often than it otherwise would — a state every
  screen-reader user reaches anyway, not a new one.

## [0.4.0] - 2026-08-06

### Changed

- `Modifier.trackImpression` no longer suppresses autocapture on the element it marks ([#158]).
  It reports a **visibility** event and never a click, so there was no click of its own for
  autocapture to double-report — and marking it cost an event rather than saving one: a tappable
  element that also reported an impression fired no click event at all, on either platform. An
  element that should report neither is what `Modifier.autographIgnore()` is for. `trackClick`, which
  does fire a click, is unchanged.

  On iOS this also removes a whole class of defect rather than picking a side of it. The UIKit
  accessibility bridge carries no custom semantics key, so the resolver compared a registered rect
  against the resolved clickable's frame — and a `trackImpression` element coincident with the
  clickable enclosing it publishes that clickable's frame exactly, so the host's real tap was
  silently dropped. Measured on device (iPhone 17 Pro, iOS 26.2, CMP 1.11.1): tapping a 48dp
  `clickable` containing a `trackImpression` `Text` that fills it fired the `clickable`'s own
  `onClick` and reported nothing. Qualifying the match to save that tap would have double-reported
  the opposite shape — an element that is itself both `trackImpression` and `clickable`, with a
  descendant filling it — and the two were measured **byte-identical** from the accessibility tree
  (same clickable frame, same claim rect, one descendant publishing the same rect in each), so no
  geometry could have told them apart. Removing the claim removes the ambiguity. Android read the
  marker off the semantics ancestry and was never ambiguous, but changes behaviour the same way.

### Fixed

- Autocapture on iOS no longer double-reports a `Modifier.trackClick` element under a **scale
  transform** ([#159]). Compose qualifies the touch target on the element's *measured* size and then
  draws the result through the transform, while the claim the modifier registers is
  `boundsInWindow()` — already transformed. Deriving the plain minimum from it therefore matched
  nothing and both the explicit event and an `Element Clicked` fired. Claims now carry the scale the
  element was drawn through alongside the drawn bounds, and the minimum is scaled before the
  expansion — the identity whenever there is no transform. Measured on device: a `scale(0.5f)` `Text`
  drawn at `246x36px` from a measured `492x72px` publishes its frame at `246x72px`, the 144px minimum
  halved on the axis that needed expanding, to the pixel. That scale is read off the element's own
  corners rather than as `boundsInWindow()` over the measured size: `boundsInWindow()` is clipped, so
  the ratio of the two reports an ancestor's clip as a scale (measured: an element centred in a host
  half its height reports the same `0.5` a genuine `scale(0.5f)` does), which would have shrunk a
  clipped element's derived touch target below the plain minimum it matches on today. Android reads
  the marker off the semantics ancestry and is unaffected. Only a scale is recovered, and only an
  axis-aligned one: under a rotation the corners span the rotated diagonal, so the ratio is not the
  scale — the same axis-aligned assumption the Android hit test already documents. That costs the
  expansion alone, leaving a rotated element *below* the minimum touch target double-reporting
  exactly as it did before.

- Autocapture on iOS no longer double-reports a `Modifier.trackClick` / `Modifier.trackImpression`
  element that is **smaller than the minimum touch target** ([#151]). The explicit event fired and an
  `Element Clicked` fired alongside it, contradicting the README's "never double-reported" — Compose
  expands such an element's touch target, and the accessibility frame it publishes with it, to 48dp
  centred on the element, while the claim the modifier registers stays the unexpanded layout bounds,
  so the rect-equality match iOS uses in place of a readable semantics key stopped applying. Measured
  on device: a natural-height `Text` registered a 72px-tall claim and published a 144px-tall frame.
  Android was never affected (it reads the marker off the semantics ancestry, with no geometry
  involved). Nothing caught it because the sample's only explicitly instrumented element was a
  56dp box, above the threshold — the sample now carries both shapes, and the XCUITest suite asserts
  the ordered event-name log rather than the last target, which cannot tell a double report from a
  single one since both entries carry the same target. The residual this left for a **scaled**
  element is fixed above ([#159]).

- Autocapture on iOS no longer drops a tap on an **uninstrumented clickable** that merely contains a
  small `Modifier.trackImpression` element ([#153]). Expanding a claim to the minimum touch target is
  not injective, so a sub-minimum instrumented element centred in a clickable exactly at the minimum
  expands onto that clickable's accessibility frame precisely — and the fix above then read the
  clickable as already-instrumented and suppressed an event nothing else reported. Measured on device:
  an inner frame of `(16, 636, 370x24)` expanding onto a host at `(16, 624, 370x48)`, to the point.
  `trackImpression` is what makes this reachable where a `trackClick` inner element cannot — it adds
  no `clickable`, so Compose leaves the tap with the enclosing element instead of routing it inward,
  which is the premise the previous entry's reassurance rested on. Claims now record which modifier
  registered them, and a `trackImpression` claim's expansion match was honoured only when no
  accessibility descendant of the resolved clickable published that claim unexpanded. Android was
  never affected, on either count. Introduced by the fix above and never released. That qualification
  is itself superseded below: it narrowed the ambiguity rather than removing it, and the residual it
  left — a `trackImpression` element *coincident* with the clickable enclosing it, which matches with
  no expansion at all — is what [#158] turned out to be.

- `Package.swift` on `main` no longer names a stale binary target. CD's self-correcting checksum
  commit is pushed to `refs/tags/<tag>` only, so it landed on no branch and `main` still described
  v0.1.0's xcframework after three releases; CD now replays the same rewrite onto `main`, and this
  release backfills the v0.3.0 values by hand. Tagged consumers (`from: "…"`) were never affected —
  they resolve the manifest at the tag, where the values have always been correct.

### Documentation

- `Package.swift`'s comment above `releaseVersion`/`releaseChecksum` no longer describes a
  mechanism that was removed in [#34]. It told maintainers to bump both by hand before tagging and
  claimed CD "fails the release if it doesn't match" — that pre-verify design was replaced with the
  self-correcting one precisely because Kotlin/Native checksums can't be pre-computed, and #34
  updated `cd.yml`, `ci.yml` and the README but not this comment.

- [ADR 0001](docs/adr/0001-public-api-evolution.md) §4 now rests on a measurement instead of an
  admitted guess ([#104]). The mixed-version klib diamond — an app resolving a newer
  `autograph-core` than the `autograph-segment` klib in its graph was compiled against — was
  reproduced for all three change kinds the ADR permits, and all three link and run on
  Kotlin/Native, unchanged across a 2.2.20 → 2.4.10 compiler skew. So the §2 rules are trusted on
  Kotlin/Native as well as the JVM, and lockstep release is no longer load-bearing. **No Gradle
  version constraint is shipped**: the direction that does fail is a *downgrade*, which Gradle's
  highest-wins conflict resolution never produces on its own. Worth knowing for reading a crash
  report: version skew here surfaces as a runtime `IrLinkageError` at the first call, not as a
  build failure. Fixture and full results in `fixtures/klib-diamond/`, re-runnable in about a
  minute when Kotlin is bumped.

- The reason given for why iOS Compose autocapture survives a cold process is corrected ([#157]).
  `AccessibilityTree.kt`, `NativeTapResolution.kt` and the README said Compose Multiplatform bridges
  its semantics "unconditionally", so the tree is there "from the first layout pass". Since CMP 1.8
  (compose-multiplatform-core#1780) it is built *on demand*, and "populated at layout" was never
  observable from application code in the first place — reading the tree is what populates it. What
  actually holds is narrower: the activation call site cannot distinguish one caller from another, so
  this library's own walk triggers it, and the two gates in front of it (whether a `focusable` layer
  sits above this scene, and the traversal itself) are neither of them tied to assistive technology. The
  measured evidence is unchanged and still load-bearing — on a freshly created simulator no
  accessibility client had touched, CMP's bridged elements carry correct frames, identifiers and
  traits while UIKit and SwiftUI supply nothing at all in the same process. Naming the dependency is
  the point: it is what makes the cold-device check on a Compose Multiplatform bump ([#154]) more
  than superstition. The shipped `0.3.0` entry below is left as released history.

## [0.3.0] - 2026-08-02

### Added

- Native (non-Compose) autocapture for hybrid apps: native iOS tap capture through a window-level
  gesture recognizer and the UIKit accessibility-tree resolver ([#62]), screen-view capture on iOS
  (UIKit `viewDidAppear` swizzle) and Android (`Activity`/`Fragment` lifecycle) ([#65]), and the
  explicit SwiftUI `.autographScreen("Name")` API ([#65]).
- Native tap opt-out markers: `registerAutographIgnoredView` / `registerAutographIgnoredBounds`
  (UIKit) and SwiftUI `.autographIgnore()` ([#86]).
- `AutographScope` for screen-scoped event context, mirrored into a framework-agnostic ambient
  scope/screen-context stack (`autograph-context`) that native surfaces can push into too, so a hybrid
  app can share one `ScopeStack` and keep a continuous `previous_screen` chain across Compose and
  native ([#49], [#64], [#76]).
- `TrackedScreen` can name a `section`, so autocaptured taps carry one ([#67]).
- `Modifier.autocaptureScope(...)` attaches per-element properties to the autocaptured taps under one
  element — the case `AutographScope` cannot serve, where sibling scopes are mounted at once (a
  list's rows each carrying their own id). Read back off the tapped element's own ancestry, so it
  describes the element actually hit. **Android only**, and not a gap awaiting work on this side:
  Compose Multiplatform's iOS accessibility bridge carries no custom semantics, and nothing it does
  carry identifies the tapped element's scope soundly, so an iOS tap carries none. Instrument such
  elements explicitly with `Modifier.trackClick` there — see the modifier's kdoc for the full account
  and the tradeoffs ([#68]).
- `AutographLogger`: a caller-implemented sink for the library's own operational diagnostics — a
  delivery that failed, an event dropped for failing validation — installed via
  `AutographConfig.logger`, so a host can route them into Logcat / `os_log` / Timber or silence them
  entirely. These previously went to `println`, unsilenceable and invisible in production; the default
  logger still prints, so behaviour is unchanged unless one is set. A single `log(message)` line by
  design (ADR 0001 §2c): anything richer — a severity, a structured payload — arrives as a separate
  optional interface the core probes for, never as a new method here ([#56]).
- New modules: `autograph-context` (the ambient stack), `autograph-uikit` (the iOS accessibility-tree
  hit-test), and `autograph-android` (native Android screen capture).
- [ADR 0001](docs/adr/0001-public-api-evolution.md): how each public type may evolve after 1.0, with a
  `CONTRIBUTING` section and a README pointer ([#53]).

### Changed

- `Tracker.close()` now drains already-enqueued events (stamp + hand to transport + flush, bounded by
  an internal timeout) instead of cancelling and silently dropping them ([#52]).
- Construction-time disk I/O is deferred off the caller thread: building a tracker no longer reads or
  writes the sequence/session store synchronously, which could trip StrictMode on the main thread
  ([#55]).
- `Envelope` and `SessionInfo` construction is frozen (`@ConsistentCopyVisibility` + `internal
  constructor`) so envelope fields can be added without an ABI break; obtain envelopes via
  `EnvelopeSource.stamp()`, and use `autograph-test` to build one in tests ([#53]).
- The iOS XCFramework is emitted as a single `Autograph` umbrella (renamed from `AutographSegment`)
  ([#91]).
- `event_timestamp` is captured on the caller's thread at call time, and `sdk` carries the real build
  version instead of a hardcoded literal ([#60]).
- Android `compileSdk` raised to 37, required by the `androidx.lifecycle` 2.11.0 bump; consumers of
  `autograph-compose` must now compile against Android SDK 37 or later ([#122]).

### Fixed

- Compose autocapture on iOS resolves taps on a device where nothing has connected to the accessibility
  subsystem ([#135]). The UIKit accessibility-tree walk tested containment against its own *starting*
  node before looking at any child, and in that cold state Compose Multiplatform's `OverlayInputView` —
  the view the Compose resolver starts from — reports an empty `accessibilityFrame`, while every bridged
  element beneath it already carries a correct frame. So the walk gave up immediately and **every**
  Compose tap resolved to nothing, for the life of the process. Containment now gates the descent at
  every node *except* the starting one, which is the caller's choice of where to search rather than a
  candidate to filter on. **Compose taps that this dropped now report an event**, naming the element
  whose handler actually fired; taps dropped for any of the other documented reasons (no `testTag`, no
  button trait, a disabled element, an intermediate container that misses the tap, an exhausted walk
  budget) still drop. No tap that already reported an event changes which element it names.
  Misattribution is guarded on both sides: a starting node that does not contain the tap is never
  reported on its own, and one that is itself clickable keeps its gate entirely, since it would
  otherwise be attributed the tap whenever an inert child contained it. Anything that connects to the
  accessibility subsystem — XCUITest, VoiceOver, the Accessibility Inspector — populates that frame and
  hides the failure completely, which is why the `sample-ios` XCUITest suite passed throughout: its
  runner is itself such a client. The contract is therefore pinned by `autograph-uikit`'s unit tests,
  which drive the walk directly. This does not fix the native (UIKit/SwiftUI) pipeline, whose own
  cold-start failure has a deeper cause — see the known limitation below ([#135]).
- Android autocapture attributes a tap to the element Compose actually routed the pointer to when a
  `clickable` is drawn outside its parent's bounds — an overhanging badge, a `Modifier.offset`
  decoration ([#126]). The hit test no longer refuses to descend past a parent whose bounds miss the
  tap; instead an element must contain the tap *itself* to be reported. Such taps were previously
  dropped, and, where the overhanging element was itself clickable, attributed to whichever element
  it happened to cover — so **some taps that reported nothing now report an event, and a few report
  a different `target` than before.** A non-clickable decoration overhanging a neighbouring row
  still cannot take that row's tap, which is the behaviour the prune existed to protect. iOS keeps its
  per-level prune (only the walk's starting node is exempt, see above), and measurement showed the
  *prune* cannot bite there: the bridged accessibility tree is flat, so an overhanging element is a
  *sibling* rather than a descendant and no parent frame excludes it ([#134]). The divergence itself
  does survive on iOS, by a different mechanism — the bridge does not emit overlapping siblings in
  z-order, so where the overlap is not one the bridge trims away, an overhanging element can lose the
  tap to the neighbour it covers. Measured for a corner overhang straight up ([#140]).
- Android autocapture attributes a tap in a small element's expanded touch target to that element
  ([#127]). Compose grows the touch target of anything measured below
  `ViewConfiguration.minimumTouchTargetSize` (48dp by default) past its drawn bounds, so a tap a few
  pixels outside a 16dp icon button fires the icon — while autocapture reported whatever was drawn
  underneath, naming the wrong element in the `target` and in any scope read off it. Small icon
  buttons inside a larger clickable surface (a row's trailing overflow icon, a card's favourite
  toggle) are the common shape, so **taps near such an element now report a different `target` than
  before, and any scope that differs between the two elements changes with it.** The hit test now
  ranks candidates by the rules observed from Compose's own: a hit inside an element's real bounds
  outranks an expanded-target hit in another branch whatever the stacking order, competing expanded
  targets go to the nearest, and a descendant is still reported ahead of its ancestor. An element
  already at the minimum on both axes is never reached outside its own bounds. The [#128] veto covers
  the expanded margin too, so a disabled element still reports nothing out there. Unchanged: an
  element is hit-tested as an axis-aligned rectangle, so a rotated element or a non-rectangular
  `graphicsLayer` clip still takes taps in the corners of its bounding box that Compose routes
  underneath. An element that is both scaled and ancestor-clipped can newly report a tap Compose
  routed nowhere, or drop one it routed to that element; neither was observed to misattribute a tap
  to a different element. iOS needs no counterpart: measurement showed Compose Multiplatform already
  publishes the *expanded* touch target as an element's `accessibilityFrame` (a 16dp icon reports a
  48pt frame centred on its drawn bounds), so a tap in that margin already resolved to the small
  element there ([#134]).
- Android autocapture no longer reports a tap on a disabled element as a click ([#128]).
  `Modifier.clickable(enabled = false)` publishes the click action alongside `Disabled`, so such an
  element was picked as the tap's target and **an event was emitted for a click that never fired** —
  those taps now report nothing. It still takes the hit rather than being skipped, because it really
  does consume the pointer: falling through would name the element underneath, which never received
  the tap either (measured, including that a disabled child blocks its own enabled clickable
  ancestor). A disabled *ancestor* does not suppress an enabled clickable child. One shape this
  costs: a live `Modifier.clickable` whose semantics were hand-marked `disabled()` does fire and is
  now dropped — semantics cannot tell it from a real `clickable(enabled = false)`. iOS now behaves the
  same way — see the next entry.
- iOS autocapture no longer reports a tap on a disabled element as a click ([#134]), matching the
  Android behaviour above. Compose Multiplatform bridges `Modifier.clickable(enabled = false)` as
  `Button|NotEnabled`, and UIKit and SwiftUI mark a disabled control the same way, so such an element
  passed Autograph's clickability predicate and **an event was emitted for a click that never fired**
  — those taps now report nothing, on both the Compose and the native (UIKit/SwiftUI) pipeline. As on
  Android, the disabled element still *takes* the hit rather than being skipped during the walk,
  because it really does swallow the touch: measured on-device, tapping a disabled clickable nested in
  an enabled clickable parent fires nothing at all, so falling through would name an ancestor that
  never received the tap either — trading a phantom event for a misattributed one. The veto applies
  only to the element a tap resolves to, so a disabled *ancestor* still does not suppress an enabled
  clickable descendant. It costs the same shape the Android entry above describes, for the same
  reason: the trait is the element's own claim about itself, so a live handler behind a hand-published
  `NotEnabled` — or an app's own tap handler on a container *around* a disabled control, which a
  gesture recognizer does still see — is now dropped.
  This closes the third of the three divergences from Android that [#134] tracked, and with it that
  issue. The other two do **not** reproduce on the accessibility tree as measured (Compose
  Multiplatform 1.11.1, iOS 26.2): [#126]'s parent-bounds prune cannot arise, because the bridged
  tree is flat and an overhanging element is a *sibling* rather than a descendant, and [#127] needs
  no port, because the bridge already publishes the *expanded* minimum touch target as an element's
  `accessibilityFrame` (measured: a 16dp icon reports a 48pt frame, and so does a 40dp one).
  Measuring this one turned up a fourth divergence, distinct from all three and now tracked by
  [#140]: among *overlapping siblings* the walk resolves in reverse emitted order, which is not
  z-order — so a tap in the overhanging part of a clickable drawn over a neighbour can still be
  attributed to the neighbour.
- A blank autocapture identifier is treated as absent instead of being reported as an empty `target`
  ([#81]). `Modifier.testTag("")` short-circuited the identity chain, so the element reported
  `target = ""` — a blank name presented as if it were deliberate — and the role/label fallback never
  ran. A blank tag usually arrives from a template or a nil-coalesced binding (`testTag(id ?: "")`)
  rather than a real choice. **On Android, an element with a blank tag and a usable role now reports
  that role instead of an empty string, and one whose only identity is blank now emits no event at
  all.** Non-blank values still pass through byte for byte — rejected when blank, never trimmed. The
  check lives in `commonMain`, so it also removes the divergence created by dropping blank
  `accessibilityIdentifier`s on the iOS side only.
- iOS autocapture resolves taps correctly when the Compose root doesn't fill its window (coordinate
  space) ([#42]), reads `accessibilityIdentifier` off plain UIKit views ([#77]), backs out of
  empty passthrough overlays to reach the clickable beneath ([#82]), bounds the accessibility walk
  against cycles and pathological depth ([#74]), and no longer resolves a tap against a stale
  scroll-begin position ([#83]).

### Documentation

- **The iOS overlapping-sibling gap is documented per platform, at the precision measurement
  supports** ([#140]). Two earlier descriptions of it were wrong and are corrected here and in the
  kdoc. The bridged tree *does* carry a z-order signal: Compose Multiplatform trims a covered
  sibling's `accessibilityFrame` down to the part its neighbour does not cover, when what remains is
  still a rectangle — measured in three fixtures, one per trimmed edge — so the ambiguity is already
  gone before the tie-break for a full-width overlay and a horizontal overlap. Misattribution needs
  *both* an overlap the trim cannot express (measured for corner overhangs) *and* the element on top
  sorting earlier in the emitted order — which fit `(left, top)`, x-primary, across nine fixtures, and
  is measurably neither declaration order nor reading order. A badge overhanging to the top-right is
  spared by the second condition rather than the trim: its corner overlap is untrimmable, but the badge
  sits further right and so sorts later. On **native** — measured on SwiftUI only, no UIKit hierarchy
  run — no trim was observed in the one geometry Compose does trim, so that protection is absent there;
  reproduced end to end through the native resolver.
  Documented rather than fixed: there is no view hierarchy to recover draw order from (bridged
  elements are not view-backed, and the view subtree under the Compose host is four zero-framed
  containers over one Metal surface), and each ranking tried — last-emitted, smallest-area,
  first-emitted — was measured wrong against the oracle, the one in use included.
- An aggregated Dokka API reference across the published modules is built and deployed to GitHub
  Pages on every push to `main`: <https://uny.github.io/autograph/> ([#58]).
- The supported target matrix is stated outright, with the reasoning behind each omission ([#57]).
  iOS ships `iosArm64` and `iosSimulatorArm64`; the Intel-Mac simulator target `iosX64` is
  deliberately not published, because Apple-silicon simulators cover current development and every
  added target costs a Kotlin/Native link on each CI run — open an issue if you need it. Compose Web
  / `wasmJs` is out of scope by design rather than oversight: a browser target has no filesystem for
  the sequence/session store and needs a different transport story, which makes it a design task, not
  a target flag to flip.
- Named the two boundaries of the sequence-uniqueness guarantee — the single-process assumption and
  the corrupt-file reset ([#54]).
- A per-surface capture matrix (Compose/native × Android/iOS/desktop) and the dual-framework
  fail-open warning ([#102]); the iOS consumption model and the pure-Swift epic ([#94]).
- **iOS native tap capture is documented as best-effort**, because it reports nothing until some
  accessibility client has run in the process ([#135]). UIKit and SwiftUI build the accessibility element
  tree only when asked for it — by VoiceOver, Voice Control, the Accessibility Inspector, an XCUITest
  runner. Measured on a freshly created simulator: the walk finds only plain `UIView`s, every one
  reporting an empty `accessibilityFrame` and no traits, with no button trait anywhere in the tree, so
  **every native tap is dropped silently for the life of the process**; once any client connects, the
  targets this pipeline otherwise supports resolve again (its pre-existing gaps still drop either way). No public API asks UIKit to populate that tree, so this is a property of the mechanism
  rather than a defect this library can fix, and any tap capture built on the accessibility tree inherits
  it. Anything that must not be lost needs explicit instrumentation. The capture matrix now marks the
  surface conditional, and `installAutographNativeTapCapture` / `resolveNativeTapTarget` say so on the
  way in. Compose autocapture on iOS is unaffected: Compose Multiplatform bridges its own semantics into
  accessibility elements unconditionally. This also corrects the note added with the fix above, which had
  attributed the native failure to a valid-framed `UIWindow` — measured false, the window reports
  `CGRectZero` when cold as well.

## [0.2.0] - 2026-07-13

### Added

- Opt-in autocapture of taps on Compose surfaces — Android ([#36]) and iOS via the UIKit
  accessibility bridge ([#37]).
- `autograph-test`: an in-memory transport and `assert*` helpers for unit-testing instrumentation
  ([#47]).
- `autograph-schema`: typed `Tracker.track<EventName>(...)` functions generated from a JSON Schema
  tracking plan ([#48]).
- Runnable Android ([#39]) and iOS ([#40]) sample apps, with an iOS XCUITest suite for the
  autocapture resolver ([#41]).

### Changed

- Committed to semver stability for the envelope fields ahead of the rest of the API ([#46]).

## [0.1.1] - 2026-07-12

### Added

- OSS community-health files, and a refreshed publish status ([#35]).

## [0.1.0] - 2026-07-11

Initial release.

### Added

- `autograph-core`: the `Tracker` facade and envelope stamping — time-ordered `event_id` (UUIDv7),
  per-session / device-lifetime `seq`, timeout-based sessions (`session_id` / `session_start`) that
  survive process restarts, `event_timestamp` captured at call time ([#20]), and a configurable
  `schema_version` ([#19]). Sequence/session state persists to an atomically-written file.
- `autograph-segment`: the Segment adapter (Android `analytics-kotlin` in-pipeline stamping; an iOS
  bridge for `analytics-swift`), plus the `autograph-segment-swift` SwiftPM companion ([#30]).
- `autograph-compose`: `AutographProvider`, screen tracking, and `Modifier.trackImpression` /
  `Modifier.trackClick` ([#25]).
- `Tracker.close()` ([#18]), a `target` parameter on `Tracker.track` for element identification
  ([#22]), pluggable `EventValidator` ([#24]), and `DebugTransport` for on-device event inspection
  ([#27]).
- Maven Central publishing ([#31]).

[Unreleased]: https://github.com/uny/autograph/compare/v1.0.0...HEAD
[1.0.0]: https://github.com/uny/autograph/compare/v0.14.0...v1.0.0
[0.14.0]: https://github.com/uny/autograph/compare/v0.13.0...v0.14.0
[0.13.0]: https://github.com/uny/autograph/compare/v0.12.0...v0.13.0
[0.12.0]: https://github.com/uny/autograph/compare/v0.11.1...v0.12.0
[0.11.1]: https://github.com/uny/autograph/compare/v0.11.0...v0.11.1
[0.11.0]: https://github.com/uny/autograph/compare/v0.10.0...v0.11.0
[0.10.0]: https://github.com/uny/autograph/compare/v0.9.1...v0.10.0
[0.9.1]: https://github.com/uny/autograph/compare/v0.9.0...v0.9.1
[0.9.0]: https://github.com/uny/autograph/compare/v0.8.0...v0.9.0
[0.8.0]: https://github.com/uny/autograph/compare/v0.7.0...v0.8.0
[0.7.0]: https://github.com/uny/autograph/compare/v0.6.0...v0.7.0
[0.6.0]: https://github.com/uny/autograph/compare/v0.5.0...v0.6.0
[0.5.0]: https://github.com/uny/autograph/compare/v0.4.0...v0.5.0
[0.4.0]: https://github.com/uny/autograph/compare/v0.3.0...v0.4.0
[0.3.0]: https://github.com/uny/autograph/compare/v0.2.0...v0.3.0
[0.2.0]: https://github.com/uny/autograph/compare/v0.1.1...v0.2.0
[0.1.1]: https://github.com/uny/autograph/compare/v0.1.0...v0.1.1
[0.1.0]: https://github.com/uny/autograph/releases/tag/v0.1.0

[#18]: https://github.com/uny/autograph/issues/18
[#19]: https://github.com/uny/autograph/issues/19
[#20]: https://github.com/uny/autograph/issues/20
[#22]: https://github.com/uny/autograph/issues/22
[#24]: https://github.com/uny/autograph/issues/24
[#25]: https://github.com/uny/autograph/issues/25
[#27]: https://github.com/uny/autograph/issues/27
[#30]: https://github.com/uny/autograph/issues/30
[#31]: https://github.com/uny/autograph/issues/31
[#34]: https://github.com/uny/autograph/issues/34
[#35]: https://github.com/uny/autograph/issues/35
[#36]: https://github.com/uny/autograph/issues/36
[#37]: https://github.com/uny/autograph/issues/37
[#39]: https://github.com/uny/autograph/issues/39
[#40]: https://github.com/uny/autograph/issues/40
[#41]: https://github.com/uny/autograph/issues/41
[#42]: https://github.com/uny/autograph/issues/42
[#46]: https://github.com/uny/autograph/issues/46
[#47]: https://github.com/uny/autograph/issues/47
[#48]: https://github.com/uny/autograph/issues/48
[#49]: https://github.com/uny/autograph/issues/49
[#52]: https://github.com/uny/autograph/issues/52
[#53]: https://github.com/uny/autograph/issues/53
[#54]: https://github.com/uny/autograph/issues/54
[#55]: https://github.com/uny/autograph/issues/55
[#56]: https://github.com/uny/autograph/issues/56
[#57]: https://github.com/uny/autograph/issues/57
[#58]: https://github.com/uny/autograph/issues/58
[#60]: https://github.com/uny/autograph/issues/60
[#62]: https://github.com/uny/autograph/issues/62
[#63]: https://github.com/uny/autograph/issues/63
[#64]: https://github.com/uny/autograph/issues/64
[#65]: https://github.com/uny/autograph/issues/65
[#67]: https://github.com/uny/autograph/issues/67
[#68]: https://github.com/uny/autograph/issues/68
[#74]: https://github.com/uny/autograph/issues/74
[#76]: https://github.com/uny/autograph/issues/76
[#77]: https://github.com/uny/autograph/issues/77
[#81]: https://github.com/uny/autograph/issues/81
[#82]: https://github.com/uny/autograph/issues/82
[#83]: https://github.com/uny/autograph/issues/83
[#86]: https://github.com/uny/autograph/issues/86
[#91]: https://github.com/uny/autograph/issues/91
[#94]: https://github.com/uny/autograph/issues/94
[#102]: https://github.com/uny/autograph/issues/102
[#104]: https://github.com/uny/autograph/issues/104
[#122]: https://github.com/uny/autograph/pull/122
[#126]: https://github.com/uny/autograph/issues/126
[#127]: https://github.com/uny/autograph/issues/127
[#128]: https://github.com/uny/autograph/issues/128
[#134]: https://github.com/uny/autograph/issues/134
[#135]: https://github.com/uny/autograph/issues/135
[#140]: https://github.com/uny/autograph/issues/140
[#151]: https://github.com/uny/autograph/issues/151
[#153]: https://github.com/uny/autograph/issues/153
[#154]: https://github.com/uny/autograph/issues/154
[#156]: https://github.com/uny/autograph/issues/156
[#157]: https://github.com/uny/autograph/issues/157
[#158]: https://github.com/uny/autograph/issues/158
[#159]: https://github.com/uny/autograph/issues/159
[#166]: https://github.com/uny/autograph/pull/166
[#167]: https://github.com/uny/autograph/issues/167
[#170]: https://github.com/uny/autograph/issues/170
[#174]: https://github.com/uny/autograph/issues/174
[#176]: https://github.com/uny/autograph/issues/176
[#179]: https://github.com/uny/autograph/issues/179
[#185]: https://github.com/uny/autograph/issues/185
[#189]: https://github.com/uny/autograph/issues/189
[#191]: https://github.com/uny/autograph/issues/191
[#193]: https://github.com/uny/autograph/issues/193
[#195]: https://github.com/uny/autograph/issues/195
[#197]: https://github.com/uny/autograph/issues/197
[#205]: https://github.com/uny/autograph/issues/205
[#208]: https://github.com/uny/autograph/issues/208
[#210]: https://github.com/uny/autograph/issues/210
[#216]: https://github.com/uny/autograph/issues/216
[#217]: https://github.com/uny/autograph/pull/217
[#224]: https://github.com/uny/autograph/issues/224
[#228]: https://github.com/uny/autograph/issues/228
[#237]: https://github.com/uny/autograph/issues/237
[#238]: https://github.com/uny/autograph/issues/238
[#239]: https://github.com/uny/autograph/issues/239
[#240]: https://github.com/uny/autograph/issues/240
[#242]: https://github.com/uny/autograph/issues/242
[#243]: https://github.com/uny/autograph/issues/243
[#253]: https://github.com/uny/autograph/issues/253
[#254]: https://github.com/uny/autograph/issues/254
[#255]: https://github.com/uny/autograph/issues/255
[#257]: https://github.com/uny/autograph/issues/257
[#261]: https://github.com/uny/autograph/issues/261
[#272]: https://github.com/uny/autograph/issues/272
[#281]: https://github.com/uny/autograph/issues/281
[#283]: https://github.com/uny/autograph/issues/283
[#287]: https://github.com/uny/autograph/issues/287
[#291]: https://github.com/uny/autograph/pull/291
[#299]: https://github.com/uny/autograph/issues/299
[#301]: https://github.com/uny/autograph/issues/301
[#302]: https://github.com/uny/autograph/issues/302
[#305]: https://github.com/uny/autograph/issues/305
[#320]: https://github.com/uny/autograph/pull/320
[#332]: https://github.com/uny/autograph/issues/332
[#345]: https://github.com/uny/autograph/issues/345
[#347]: https://github.com/uny/autograph/issues/347
[#351]: https://github.com/uny/autograph/pull/351
[#355]: https://github.com/uny/autograph/pull/355
[#356]: https://github.com/uny/autograph/pull/356
[#357]: https://github.com/uny/autograph/pull/357
[#358]: https://github.com/uny/autograph/issues/358
[#361]: https://github.com/uny/autograph/pull/361
