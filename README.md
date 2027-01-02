# Autograph

[![CI](https://github.com/uny/autograph/actions/workflows/ci.yml/badge.svg)](https://github.com/uny/autograph/actions/workflows/ci.yml)
[![Maven Central](https://img.shields.io/maven-central/v/dev.ynagai.autograph/autograph-core)](https://central.sonatype.com/namespace/dev.ynagai.autograph)
[![API docs](https://img.shields.io/badge/API-docs-4c1)](https://uny.github.io/autograph/)

> Your app signs its own story.

**Autograph** is an analytics *instrumentation* layer for Kotlin Multiplatform and
Compose Multiplatform. It makes your app write its own analytics — automatically
tracked screens, impressions, and clicks, with a verifiable envelope
stamped onto every event:

- **`event_id`** — time-ordered [UUIDv7](https://www.rfc-editor.org/rfc/rfc9562) by
  default (pluggable), reused as the transport's message id for deduplication.
- **`seq`** — a per-session and/or device-lifetime sequence number. Gaps reveal event
  loss (with `SeqPersistence.Chunked`, an app restart also skips numbers); the sequence restores
  in-session ordering without trusting client timestamps.
- **`session_id` / `session_start`** — timeout-based sessions that survive process
  restarts.
- **`event_timestamp`** — captured the moment `track`/`screen`/`identify` is called, whichever
  transport is plugged in, so it does not move with however long the transport queues or
  batches before sending (one Android cold-start exception, noted under the stability contract).

The on-disk sequence/session store is written via a write-tmp-then-atomic-rename, so a
process crash mid-write can never leave a corrupt or partially-written file. It does not
`fsync`, though, so on a hard power loss the last write may not have reached the disk
platter yet — that's a gap in the guarantee, not in the atomicity.

Two further boundaries of *"a sequence number is never reused"* are worth naming rather than
implying:

- **It assumes a single process.** The store is an in-memory map persisted last-write-wins, so it
  expects one Autograph instance to own the file. That holds for a normal app, but on Android
  `Application.onCreate` runs in **every** process — a `:webview`/`:service`/push-SDK process, not just
  the main one — and a second Autograph built there would share the same file: the two could hand out
  the same sequence numbers and clobber each other's session state. If your app runs Autograph in more
  than one process, give each its own `AutographConfig.store` pointed at a process-named directory. A
  built-in per-process split (a name suffix, or a file lock) is deliberately deferred until that need is
  observed rather than guessed at.
- **A corrupt state file resets to zero.** An unreadable or half-parsed file is treated as *absent*, so
  the counters restart from 0 — a reuse, not a crash on launch (starting a fresh session beats refusing
  to open the app). The atomic write above is exactly what keeps this unreachable in practice: a reader
  only ever sees a complete old or complete new file. It is stated because a "never reused" guarantee
  deserves its one exception named.

Autograph deliberately owns **no transport**: queueing, batching, and retries stay in
the battle-tested SDK underneath. The first adapter targets
[Segment](https://segment.com) (`analytics-kotlin` / `analytics-swift`); the transport
SPI is vendor-neutral.

Artifacts are published to Maven Central (group `dev.ynagai.autograph`) and, for iOS, as a Swift
package from this repository.

## Stability

From 1.0.0 the project follows [Semantic Versioning](https://semver.org/spec/v2.0.0.html), and each
artifact states what that covers:

| Artifact | Guarantee within a major version |
|:--|:--|
| `autograph-core`, `autograph-context` | **SemVer ABI stable.** Binary-compatible. |
| `autograph-compose`, `autograph-uikit`, `autograph-android`, `autograph-segment` | **Stable API, constrained toolchain.** The same source and binary rules, but each is bounded by a dependency it does not control: the Compose compiler, the iOS SDK / Xcode, the Android SDK and AGP, and the Segment SDK, respectively. A major bump in one of those may force a break. |
| `AutographUI`, `AutographSegmentSwift` (Swift package products) | **Stable API, constrained toolchain, for Swift source only.** Swift code that compiles against one minor version compiles against the next. SwiftPM builds both from source inside your app, so there is no binary to keep compatible. Bounded by SwiftUI and Xcode, and by analytics-swift 1.x, respectively. |
| `autograph-test`, `autograph-schema` | **Best effort.** Source-compatible where practical, with no ABI guarantee: a test transport and a code generator, not code your release depends on. |

For the Kotlin/Native artifacts the guarantee covers Swift source as well as binary compatibility.
Declarations marked `@AutographInternalApi` are outside every tier and may change in a patch release.

**Use one version for every `dev.ynagai.autograph` artifact, and for the Swift package if you use it too.** The
artifacts call each other's `@AutographInternalApi` declarations, so a mix of versions can build and then
fail at run time.

[ADR 0001](docs/adr/0001-public-api-evolution.md) has the full rules: what may be added to each public
type, how a declaration is deprecated and removed, and which surfaces are checked mechanically.

**What a minor release may still change:**

- **Events recorded by mistake.** What an event means is what this README and the API documentation say.
  A minor release may correct events that do not match that, which can change how many are recorded, when,
  in what order, their `previous_screen`, and the screen, `screen_view_id` and scope properties they carry.
  The CHANGELOG says what changes in the data. The errors known
  today are described with the feature they affect: under [Autocapture](#autocapture), under
  [`.autographScreen`](#ios-swiftui-screens-with-autographscreen), and, for overlapping or overhanging
  Compose elements, in the API documentation of `AutocaptureConfig`. Changing what an event is documented to
  mean waits for a major version.
- **The Kotlin version you need.** 1.0 needs Kotlin 2.3 or later. A minor release may raise that when a fix
  needs Kotlin 2.4, or when the Compose Multiplatform or AGP version this library builds on moves to Kotlin 2.4.

**The envelope is stable too, separately from the API.** The fields stamped under
`context.instrumentation` (or wherever a given transport places it) — `event_id`, `seq`,
`global_seq`, `session_id`, `session_start`, `sdk`, `event_timestamp`, `schema_version`,
`kind`, `screen_view_id`, `impression` — and that object's top-level shape follow semver: no
renames or type changes without a major version bump. Their meaning is part of that contract:
`event_timestamp` is when the event was fired — the `track`/`screen`/`identify` call for Autograph's
events, and the vendor SDK's own creation time for an event it generates itself (e.g. Segment's
`Application Backgrounded`) — not the later moment a transport's pipeline got round to stamping it. A
third-party transport that stamps in its own pipeline meets this by passing the event's creation time
to `EnvelopeSource.stamp(eventTimestampMillis)`. One known exception: on Android, an event fired
before Segment has loaded its settings is held and replayed by Segment, which re-times it, so for that
cold-start window `event_timestamp` (like Segment's own `timestamp`) is the replay time.
analytics-swift keeps the original time across its replay, so iOS has no such window. The envelope is
the part of Autograph that gets persisted into a downstream analytics pipeline, so it's safe to build
dashboards, data-quality checks, and schema migrations on top of it.

## Modules

| Module | What it does |
|:--|:--|
| `autograph-core` | `Tracker` facade, envelope stamping (id / seq / session), transport SPI. Zero UI dependencies. |
| `autograph-segment` | Segment adapter. Stamps inside Segment's pipeline on both platforms, so even SDK-generated lifecycle events carry the envelope. Android: wraps `analytics-kotlin` (a `Before` plugin). iOS: bridge interface for `analytics-swift`, implemented by the `AutographSegmentSwift` reference adapter (a `.before` plugin; see below). |
| `autograph-compose` | Compose Multiplatform instrumentation: `AutographProvider`, `TrackScreenView` / `TrackedScreen`, automatic screen tracking for navigation-compose, `Modifier.trackImpression` / `Modifier.trackClick`, `AutographScope` for screen-scoped event context, and opt-in autocapture of taps (Android and iOS). |
| `autograph-context` | The ambient scope / screen-context stack that autocapture reads at tap time. Framework-agnostic (no Compose dependency), so native UIKit / SwiftUI / Android View surfaces can push context too. `autograph-compose` mirrors every screen declaration (`TrackedScreen`, `TrackScreenView`, `NavController.TrackScreenViews`) and `AutographScope` into it for you — you only touch this module directly when instrumenting a non-Compose surface. |
| `autograph-uikit` | iOS-only, and two mechanisms rather than one. Native (non-Compose) taps are mapped to an element through `UIView.hitTest`, which needs no accessibility state and so works in a cold process; the accessibility-tree walk in the same module is what `autograph-compose`'s iOS resolver uses for Compose Multiplatform. Supported public API: `installAutographNativeTapCapture`, `installAutographNativeScreenCapture` and its `defaultScreenName`, the tap opt-outs `registerAutographIgnoredView` / `registerAutographIgnoredBounds`, the captures the SwiftUI products take (`AutographScreenCapture`, `AutographElementCapture`), and the objects these return. The rest of the module is `@AutographInternalApi` — don't depend on it directly. |
| `autograph-android` | Android-only, and the non-Compose half of an Android app: Compose content on Android is served by `autograph-compose`, not by this. Two mechanisms. `installAutographNativeScreenCapture` auto-emits `Screen Viewed` from `Activity` / `Fragment` lifecycle; `installAutographNativeTapCapture` reports taps on View/XML content, naming the view that actually received the touch by its resource id, with `View.isAutographIgnored` as its opt-out. Both are opt-in, and a hybrid app runs them beside the Compose pipeline — see [What is and isn't captured](#what-is-and-isnt-captured) for what tap capture does not reach. |
| `autograph-test` | `InMemoryTestTransport` and `assert*` helpers for unit-testing your own instrumentation, with no real transport or network involved (see [Testing](#testing) below). |
| `autograph-schema` | Generates typed `Tracker.track<EventName>(...)` extension functions from a JSON Schema tracking-plan document, as a compile-time alternative to `EventValidator` (see [Typed event schemas](#typed-event-schemas) below). |

## Quick start

```kotlin
// Android — build on your existing Segment client
val analytics = Analytics("WRITE_KEY", context)
val tracker = Autograph {
    transport(SegmentTransport(analytics))
    eventId = EventId.UuidV7            // or UuidV4, or your own generator
    sequence = SequenceMode.PerSession  // or PerDevice / Both / None
}
```

```swift
// iOS — add `.package(url: "https://github.com/uny/autograph.git", from: "1.0.0")` as a SwiftPM
// dependency (AutographSegmentSwift product), then:
let analytics = Analytics(configuration: Configuration(writeKey: "WRITE_KEY"))
let bridge = AutographSegmentBridge(analytics: analytics)
// Pass `bridge` to Kotlin's SegmentTransport(bridge) when constructing your Autograph tracker. If the
// tracker is built in your own Kotlin framework, see "iOS: with your own Kotlin framework" below.
```

```kotlin
// Compose (common code)
AutographProvider(tracker) {
    App()
}

// Screens track themselves. Call it ABOVE the NavHost: the screen a destination declares for
// itself has to be pushed after the route's to refine it.
navController.TrackScreenViews()
NavHost(navController, startDestination = "recipes") {
    composable("recipes") { RecipeList() }
    // A destination that declares its own screen overrides the route name for events under it
    composable("recipes/{id}") { TrackedScreen("RecipeDetail") { RecipeDetailContent() } }
}

// ...or per screen, with no navigation integration at all
TrackedScreen("RecipeDetail") { RecipeDetailContent() }

// Scope a property onto every event fired below — e.g. the id from an articles/{article_id}
// route. trackClick/trackImpression, screen views, and plain track() calls all pick it up.
AutographScope("article_id" to articleId) { ArticleScreen() }

// Custom events, anywhere in the composition
LocalTracker.current.track("Recipe Saved")

// target identifies which element triggered the event — a stable, library-managed
// properties["target"] key rather than an ad-hoc one every app names differently
LocalTracker.current.track("Recipe Saved", target = "share_button")

// Impressions and clicks — screen/section from the ambient ScreenContext (TrackedScreen)
// are attached automatically
Text("Save", Modifier.trackClick("Recipe Saved") { save() })
Card(Modifier.trackImpression("Recipe Viewed", target = "recipe_card")) { RecipeCard() }

// In a lazy list, pass the item's key: an item scrolled out of view and back reports once per
// visit of the enclosing TrackedScreen, not every time the list re-composes it. Without a
// TrackedScreen around the list, wrap it in ImpressionScope { ... }.
LazyColumn {
    items(recipes, key = { it.id }) { recipe ->
        RecipeRow(recipe, Modifier.trackImpression("Recipe Viewed", key = recipe.id))
    }
}

// Opt-in: report every tap without instrumenting each element — pass AutocaptureConfig to
// AutographProvider. An element is identified by its own testTag, and a tap on one without a testTag
// is not reported; displayed text, accessibility labels and roles are never collected. Exclude a
// subtree with Modifier.autographIgnore().
AutographProvider(tracker, autocapture = Autocapture()) {
    App()
}
```

## Samples

`sample-shared`'s demo composables exercise the snippets above for real — `AutographProvider`,
`Modifier.trackClick`/`trackImpression`, and opt-in `AutocaptureConfig` autocapture — against a
`LoggingTracker` that prints each event so you can watch them fire as you tap. The keyed
`trackImpression` in a lazy list is the exception: `autograph-compose`'s own tests cover it.

- **Android**: `sample-android`. Run `./gradlew :sample-android:installDebug` and launch it, or
  open the project in Android Studio.
- **iOS**: `sample-ios/iosApp.xcodeproj` — a thin SwiftUI shell hosting `sample-shared`'s
  `ComposeUIViewController`. Open it in Xcode and run, or
  `xcodebuild build -project sample-ios/iosApp.xcodeproj -scheme iosApp -destination "platform=iOS Simulator,name=<device>"`.
  Its Run Script build phase calls `./gradlew :sample-shared:embedAndSignAppleFrameworkForXcode`
  automatically, so no separate Gradle step is needed first. Its native and SwiftUI screens are reached
  by launch argument rather than in-app navigation (see `ContentView.swift`), so each is independent of
  taps on the others.

  Some of those screens additionally link the shipped `AutographUI` product, and therefore
  `Autograph.xcframework`, alongside `sample_shared`. The SwiftUI navigation and opt-out screens use it
  with `sample_shared`'s own captures, which is the setup [described below](#ios-with-your-own-kotlin-framework).
  Building the sample therefore needs `./gradlew :autograph-apple:assembleAutographReleaseXCFramework` first.

### Scoped context

Scope is one of several places a field can live, and the right one depends on what the field
describes. The table covers the events Autograph emits; an event a transport SDK generates on its
own, such as Segment's lifecycle events, carries at most the envelope and none of
the rest:

| Kind of field | Where it belongs |
|:--|:--|
| Instrumentation — event id, session, sequence numbers, event time, SDK and schema version | The envelope. Autograph stamps it; the sequence numbers follow your `SequenceMode`, and the schema version appears only once you set `schemaVersion`. Don't send it yourself |
| Who the user is — a user id, profile traits | `tracker.identify(userId, traits)` when the user signs in and again whenever the traits change; `tracker.reset()` on sign-out, which the Segment transport forwards to Segment's own reset. Not a per-event property: Autograph never merges traits into events. An anonymous id is the transport SDK's own |
| A constant the ingest side can derive — which app or source, the endpoint | Stamped at ingest rather than sent as an event property, when it really is derivable there (the write key the client already sends identifies the source) |
| App-wide context, or a key a tracking plan requires on every event — a tenant, an install id, an experiment assignment | A [default property](#default-properties) |
| One screen's context — a route argument | `AutographScope` around the screen, below. Screen and section come from `TrackedScreen`, which hands them to `trackClick` / `trackImpression` and autocaptured taps but not to a plain `track` call |
| One native screen's context on Android — a detail Fragment's item id | `Fragment.autographScope` / `ComponentActivity.autographScope`, in [Native surfaces](#android-scope-for-one-native-surface) — autocaptured taps and the surface's `Screen Viewed` only |
| One element's context among simultaneously-mounted siblings — a list row's id | `AutographElementScope`, below — autocaptured taps only; `trackClick` / `trackImpression` / `track` inside it need `AutographScope` or their own `properties` |
| One event's own detail | The call site's `properties` |

`AutographScope` attaches a property to **every** event emitted from its content — the canonical
case being a route parameter like the `article_id` on `articles/{article_id}` that you want on all
of that screen's events without threading it through each call:

```kotlin
composable("articles/{article_id}") { entry ->
    val id = entry.arguments!!.getString("article_id")!!
    AutographScope("article_id" to id) {
        ArticleScreen()   // every event below carries article_id
    }
}
```

It works by wrapping the ambient `LocalTracker` in a decorator that merges the property into each
event, so it reaches everything nested inside that reads the tracker — `Modifier.trackClick` /
`trackImpression`, `TrackScreenView` / `TrackedScreen`, and plain `LocalTracker.current.track(...)`.
There's a `JsonObject` overload for non-string values. Notes:

- **Scopes nest and compose.** An inner scope adds to the enclosing one; on a key clash the inner
  scope wins, and a property the call site passes explicitly always wins over the scope (the scope
  is a default a specific event can still refine). Screen/section from `TrackedScreen` compose
  independently.
- **`identify` traits are not scoped** — they describe the user, not the screen the event fired on.
- **Autocapture carries the scope, but attributes it by lineage.** Autocaptured taps fire from
  the root tracker above your screens, so they can't read this `CompositionLocal`; they read an
  ambient stack (`autograph-context`) that `AutographScope`, `TrackedScreen`, `TrackScreenView` and
  `NavController.TrackScreenViews` mirror into instead,
  and so do carry the scope, the screen, and the section you passed to `TrackedScreen`. (The section
  is a screen-wide sub-label — a tab or layout variant, e.g. `TrackedScreen(name, section = "For You")`
  — not a region within the screen; every tap under the screen carries it. Set it through
  `TrackedScreen`, not by providing a `ScreenContext` through `LocalScreenContext` yourself, which is
  still not mirrored. `trackClick` / `trackImpression` read screen and section from
  `LocalScreenContext` either way.) The stack resolves scope along the scope **lineage**: nested
  scopes (a screen/route and the scopes inside it — the intended unit) lie on a single chain and
  merge exactly, inner winning a key clash. When sibling scopes are mounted **simultaneously** —
  rows in a list each wrapped in their own scope, split-pane content, a bottom sheet or dialog over
  the screen beneath it — neither encloses the other, and the stack cannot tell from mount order
  alone which subtree a tap landed in. Rather than attribute the tap to an arbitrary sibling, it
  drops **those** scopes: a wrong scope is worse than none and irreversible in analytics. What
  **encloses** them all still attributes, since the tap is under it whichever sibling it hit — so a
  route scope wrapping a list of per-row scopes keeps carrying the route, and only the ambiguous
  row-level keys go missing. Screen and section are unaffected (one screen is active at a time), and
  so is explicit instrumentation — `trackClick` / `trackImpression` and manual `track` calls keep
  their exact lexical scope. To scope siblings *exactly* rather than have them drop, use
  `AutographElementScope` below.
- **`AutographElementScope { … }` scopes one element's subtree exactly.** It is the per-element
  counterpart of `AutographScope`, for the case that composable cannot serve — simultaneously-mounted
  siblings, above all a list's rows:

  ```kotlin
  LazyColumn {
      items(articles) { article ->
          AutographElementScope("article_id" to article.id) {
              Row(Modifier.testTag("article_row").clickable { open(article) }) { ArticleRow(article) }
          }
      }
  }
  ```

  It **wraps** the element rather than modifying it, and that shape is load-bearing rather than
  stylistic: on iOS the scope travels in the element's accessibility identifier, the same slot the
  tap's `target` comes from, and Compose collapses two `testTag`s on one layout node to the first —
  so the scope needs a layout node of its own. It replaced `Modifier.autocaptureScope`, which was
  removed before 1.0; on Android it applies the very same node, so taps keep the same scope
  properties there.

  The wrapper is a `Box` that propagates its constraints and clips nothing, so it is layout-neutral
  with two exceptions worth knowing when you migrate, both of which follow from it being a real layout
  node. **Modifiers that are parent data for the *enclosing* layout don't cross it:** `Modifier.weight`
  in a `Row`/`Column` and `alignByBaseline` stop compiling once their element moves inside, while
  `align` and `matchParentSize` are `BoxScope` members and quietly rebind to the wrapper instead. And
  **wrap one element, not a run of siblings** — the content is a `BoxScope`, so two children stack
  rather than being laid out by your `Row`.

  Attribution reads the marker back off the **tapped element's own ancestry** in the semantics tree
  — the same chain the tap's `target` is picked from, so the scope always describes the element that
  was actually hit rather than a neighbour. Mount order never enters it. Nesting composes exactly
  (inner wins a key clash), enclosing `AutographScope` frames still contribute underneath, and
  screen/section still win over both wherever they are actually set — with no screen resolved at
  all, a scope key you named `screen` stands (and likewise `section` where no section is set),
  exactly as it would on an explicit `track` call, so don't name a key either of those. A `clickable`
  drawn *outside* the wrapper's own bounds — an overhanging badge, an `offset` decoration — is scoped
  too. Three things to know, all deliberate:
  - **Autocapture only.** `trackClick` / `trackImpression` / manual `track` calls inside the subtree
    do *not* pick these properties up. Pass them explicitly there, or wrap the content in
    `AutographScope` too. It is a companion to `AutographScope`, not a replacement — and folding the
    two together would push one ambient frame per list row, every one of which `ScopeStack` drops as
    ambiguous, so the cost would land exactly where the benefit does not.
  - **On iOS it changes your app's accessibility structure, slightly.** The scope reaches the tap
    through the UIKit accessibility tree, the only route to a tapped element Compose Multiplatform
    offers there, so the wrapper is published as a semantic-group container and the scope's keys and
    values sit in its `accessibilityIdentifier` verbatim. VoiceOver's reading order, stop count and
    spoken labels come out unchanged in four controlled A/Bs against identical unwrapped content —
    but those read the *bridged hierarchy*, not a running VoiceOver, so treat them as strong evidence
    rather than as a screen-reader pass. What is measured outright is the rotor: the wrapper publishes
    a container type where the unwrapped control publishes none, so with the rotor set to Containers
    the scoped element becomes one more navigation target. Whether VoiceOver announces the group's
    boundary on entry or exit has not been checked on a device.
    The identifier is also readable by any accessibility client (Accessibility Inspector,
    Appium, Maestro), so don't put anything in a scope you wouldn't put in a `testTag`. On Android
    none of this applies: the scope is a private semantics property no assistive technology can see.
  - **The iOS half needs Compose Multiplatform 1.11 or newer.** Older versions don't publish a
    traversal group as its own accessibility element, so the wrapper is bridged as a flat sibling
    rather than an ancestor and the scope is silently absent — a missing property rather than a wrong
    one, which is the trade this library takes on purpose, but silent. Pin your Compose version if
    you rely on iOS scopes. On an older Compose, instrument the element explicitly instead:
    `Modifier.trackClick("Article Opened", properties) { open(article) }` in place of its
    `clickable` carries the properties on both platforms, reporting the element under that name
    rather than autocapturing it.
- **ViewModels / non-Compose emitters** don't see the scope (a `CompositionLocal` covers the
  composition subtree only). Since the scoped value is usually the route argument the ViewModel
  already receives, include it there explicitly.
- **App-wide context is a [default property](#default-properties), not an outermost
  `AutographScope`.** A tenant, an install id, an experiment assignment — a field every event should
  carry — cannot be expressed by wrapping the Compose root in `AutographScope`, for two reasons that
  are each deliberate. Its frame lives only as long as its composition (a native screen on top of a
  paused or destroyed Compose screen has no frame to read), and it is never app-wide on another
  surface: on Android the frame sits under the hosting Activity/Fragment's boundary, so a tap or
  screen view on a sibling surface never sees it — that is what keeps one screen's scope off a
  sibling's taps — while on iOS, where the native screen frames are roots and nothing is a boundary,
  it reaches a native tap on another surface only while the composition stays resumed, which is
  leakage, not a declaration. Nor does a plain `push(scope = …)` with no parent mean app-wide:
  beside a screen's `AutographScope` it is an ambiguous sibling and both are dropped. Put the field
  on the tracker instead — a `DefaultProperties` handed to `Autograph { defaultProperties = … }`,
  then `defaults.set("tenant", JsonPrimitive(tenantId))`; the
  [Default properties](#default-properties) section has the full recipe and the rules. It reaches
  every `track` and `screen` event the tracker emits — autocaptured taps and `Screen Viewed`s on
  every surface, and the explicit `trackClick` / `trackImpression` / `tracker.track(...)` calls —
  and it merges lowest, so a screen's `AutographScope` still wins a key clash and an explicit
  call-site property wins over both. `ScopeStack.pushGlobal`, the 0.10.0 way to declare this, has
  been removed: a global frame never reached an explicit call, so a tracking plan could not require
  the key it added.

### Autocapture

`AutocaptureConfig` passed to `AutographProvider` observes taps app-wide and reports the tapped
element's identifier as `target` on a configurable event name (`"Element Clicked"` by default) —
without needing `Modifier.trackClick` on every element. It's opt-in: observing every tap is a
meaningfully different privacy posture than explicit instrumentation, so it's off unless you ask
for it. Elements already instrumented with `trackClick` are not double-reported — with one iOS
multi-touch exception, described below — `Modifier.autographIgnore()` excludes a subtree entirely,
and [`AutographElementScope { … }`](#scoped-context) attaches per-element properties to the taps
under it.

**Dialogs, popups and bottom sheets are separate roots.** Their content composes into a window of its
own, outside the observer `AutographProvider` installs, so a tap inside one is delivered and consumed
but never seen — no event and no warning
([#210](https://github.com/uny/autograph/issues/210)). Put `Modifier.autographAutocaptureRoot()` on
the outermost node of the content, on Android and iOS:

```kotlin
ModalBottomSheet(onDismissRequest = onDismiss) {
    Column(Modifier.autographAutocaptureRoot()) { FilterChips(...) }
}
```

It attaches the provider's observer to that node and nothing else, so the sheet keeps its own size
(a second `AutographProvider` there would stretch it to the window), and its taps carry the screen,
section and scope declared around the sheet. It warns once and does nothing outside a provider with
autocapture, in the provider's own window (which is already observed), and on the JVM. On iOS a tap
inside the root resolves through Compose Multiplatform's accessibility tree, like every Compose tap
there, so it needs no accessibility client (see *What is and isn't captured* below). Taps inside a
`Dialog` and a `ModalBottomSheet` were reported in a cold process on a fresh iOS 26.4 simulator
(CMP 1.12.1); that has not yet been checked on a physical device.

`trackImpression` deliberately does **not** suppress autocapture: it reports a visibility event and
never a click, so a tap on the element it marks is one autocapture owns. Use `autographIgnore()` for
an element that should report neither.

`Modifier.autographIgnore()` means the same on both platforms: a tap on an element inside the subtree is not
captured. On iOS it is worked out from positions, because the accessibility bridge does not say which subtree an
element belongs to. A tap is left out when it lands in the ignored bounds, or when the frame of the element it
reached may be the touch target of a small ignored clickable, which Compose grows to 48dp by default. When the
frame cannot tell, the tap is left out rather than recorded. That is sometimes wrong, and a later 1.x release may
correct the cases below, so do not rely on them.

Left out, although the element is not ignored:

- A clickable around or over ignored content, when the tap lands on that content.
- The same clickable when tapped beside that content, if it reaches past the content only on a side where it is
  no larger than about 48dp, and its centre on that side is in the content. A 48dp icon button around an ignored
  icon is one. So are a 48dp high row whose ignored text fills its width, and a 48dp button floating over an
  ignored row.
- A clickable of any size over the edge where ignored content is cut off, such as a toolbar button over an ignored
  list scrolled under it, if it overlaps the visible part and reaches less than 48dp past it.
- In rows or icons smaller than 48dp and packed closely, part of the one before an ignored one. For 20dp rows
  without spacing it is the last 14dp.

If you need those events, put `autographIgnore()` on a clickable of its own and not on content inside a small one,
or instrument the element with `trackClick`, which `autographIgnore()` does not affect.

Recorded, although the element is ignored:

- A child drawn outside the ignored bounds. They are those at the modifier's place in the chain, so put
  `autographIgnore()` before `clickable` and `padding`: after a `padding`, a tap on the padding can be recorded.
- A tap in the grown touch target of an ignored clickable smaller than 48dp, outside its bounds, if something drawn
  later covers its top or start. A list with `reverseLayout` may do this. Give such an element 48dp.
- A tap just outside the edge behind which an ignored clickable is completely hidden, for example by scrolling:
  its touch target can still reach past that edge.

Android reads the marker from the tapped element's ancestry and has none of these limits.

The two platforms establish "already instrumented" differently, and it costs iOS one edge case.
Android reads the marker off the tapped element's semantics ancestry. iOS cannot — Compose
Multiplatform's UIKit accessibility bridge carries only the fixed `UIAccessibility` properties, not
arbitrary semantics keys — so it observes instead whether a `trackClick` handler *ran* during the
tap being resolved. When a single dispatch consumes more than one pointer, which handler belongs to
which finger is undecidable, and rather than guess, iOS reports the tap: **an instrumented element
tapped as part of a genuine multi-touch gesture emits both its explicit event and an
`Element Clicked`**. A second finger merely resting on the screen does not trigger this. The
alternative — guessing — risks dropping an unrelated element's tap entirely, which is the failure
this design refuses to make ([#179](https://github.com/uny/autograph/issues/179)).

Implemented on Android (hit-testing the semantics tree via the same opt-in `RootForTest` entry
point other autocapture SDKs use) and iOS (walking the native accessibility tree Compose
Multiplatform bridges its semantics into — the walk lives in `autograph-uikit`'s
`AccessibilityTree.kt`, driven by `autograph-compose`'s `ElementResolver.ios.kt`).

On both, an element is identified by its `testTag` alone. **A tap on a clickable without a `testTag`, or
with a blank one, is not reported**, even when a clickable around it has one. Put the tag on the clickable
element itself, for example in the `modifier` you pass to a `Button`: a tag on its parent or on the text
inside it does not count.

#### What is and isn't captured

Autocapture is per **surface**, not per app: a Compose screen and a native screen go through different
pipelines, each opt-in separately. An app migrating to Compose incrementally therefore runs both. This
table is the whole picture, because a gap here produces **no event at all** — which reads downstream as
"users didn't tap this" rather than "this surface isn't instrumented".

| Surface | Taps | Screen views |
|:--|:--|:--|
| Compose — Android | ✅ `AutocaptureConfig` — for clickables carrying a `testTag`; **inside a `Dialog` / `Popup` / `ModalBottomSheet` only with `Modifier.autographAutocaptureRoot()`, see below** | ✅ `TrackedScreen` / navigation-compose |
| Compose — iOS | ✅ `AutocaptureConfig` — for clickables carrying a `testTag`; **inside a `Dialog` / `Popup` / sheet only with `Modifier.autographAutocaptureRoot()`, see below** | ✅ `TrackedScreen` / navigation-compose |
| Compose — JVM/desktop | ❌ not captured | ✅ `TrackedScreen` |
| iOS native — UIKit | ✅ `installAutographNativeTapCapture` — for identified controls; **cell selection is not covered, see below** | ✅ `installAutographNativeScreenCapture` |
| iOS native — SwiftUI | ❌ **not captured — instrument explicitly with [`AutographButton`](#ios-swiftui-clicks-with-autographbutton)** | ✅ [`.autographScreen`](#ios-swiftui-screens-with-autographscreen) |
| Android native — View / XML | ✅ `installAutographNativeTapCapture` — for views carrying a resource id; **dialogs and popups are not covered, see below** | ✅ `installAutographNativeScreenCapture` (Activity / Fragment) |

> [!WARNING]
> **iOS native tap capture does not cover SwiftUI at all** ([#135](https://github.com/uny/autograph/issues/135),
> [#191](https://github.com/uny/autograph/issues/191)). A SwiftUI element has no per-element backing
> view, so a tap on one cannot be named. Measured on a freshly created simulator and again on a physical
> iPad Pro 11" rebooted and launched from the home screen: a whole SwiftUI screen is a handful of plain
> `UIView`s, and a `.accessibilityIdentifier(_:)` set on a SwiftUI button appears on none of them. A
> later sweep over `List`, `Form`, `Picker` and a plain `Button` found the same — no SwiftUI identifier
> anywhere in the view hierarchy.
>
> **Instrument SwiftUI surfaces explicitly**, with `Modifier.trackClick` on Compose content or a
> `track` call in the button's action. There is no partial credit to rely on here and no workaround in
> this library.
>
> Earlier versions did report SwiftUI taps *sometimes*: a second resolver walked the accessibility
> element tree, which UIKit and SwiftUI build only once an accessibility client has run in the process
> (VoiceOver, Voice Control, Switch Control, the Accessibility Inspector, an XCUITest runner). That has
> been **removed**, because "sometimes" meant precisely *for users running assistive technology, and in
> your test runs*. Analytics conditioned on a user's assistive technology is not partial data, it is
> biased data, and downstream its silence is indistinguishable from nobody having tapped. It also made
> a simulator you had run UI tests against look reliable while the same build dropped every SwiftUI tap
> on a user's device.
>
> **UIKit is covered, cold and warm alike** ([#189](https://github.com/uny/autograph/issues/189)). UIKit
> taps resolve through `UIView.hitTest`, which never consults accessibility: in a stone-cold process on
> a physical device, the tap position handed to `hitTest` returned the real `UIButton` carrying its
> `accessibilityIdentifier`. A `UIControl`, or any view with an **enabled single-tap** gesture
> recognizer, is identified in a cold process exactly as in a warm one — **provided it carries an
> `accessibilityIdentifier`**, which is the only thing ever reported as a `target`. An untagged control
> is not reported, and neither is a `UITableViewCell` whose selection is the delegate's (see the gap
> list below). `hitTest` is also *the* answer to which view receives a touch, so it settles the overlap
> and z-order ambiguities an accessibility walk only approximates, and it honours
> `isUserInteractionEnabled`, `isHidden` and `alpha`, which such a walk cannot see at all.
>
> **Compose autocapture on iOS is not affected either** — Compose Multiplatform builds its bridged
> accessibility elements *on demand* too, but its activation path does not require an accessibility
> client: reading the tree is what triggers it, and this library's walk is such a reader. The gates in
> front of that are about which scene is live, not about assistive technology — the
> [design notes](docs/design/135-ios-cold-accessibility.md) name them, per CMP version. So Compose
> taps resolve in a cold process. That is a dependency on CMP's activation rather than a guarantee,
> which is why a CMP bump gets a cold-device check
> ([#154](https://github.com/uny/autograph/issues/154)).

Known gaps *within* iOS **UIKit** tap capture, all tracked on
[#86](https://github.com/uny/autograph/issues/86): a `UITableViewCell` or `UICollectionViewCell` whose
selection is the delegate's rather than a control's — it reaches nothing `hitTest` calls interactive, so
it is not reported. The same applies to a `UITextView`, which is a
`UIScrollView` subclass, and to any control with no `accessibilityIdentifier`. (A scroll view is
deliberately never reported as the tapped element, and also **stops** the search rather than deferring it
to an ancestor: otherwise a container would claim every tap on its own content.) Note the flip side — a
`UIControl` is reported whatever kind it is, so taps that merely focus a `UITextField` become
`Element Clicked` events; reach for
[`registerAutographIgnoredView`](#ios-excluding-native-content-from-tap-capture) on fields you do not
want in the stream. Also unreported: a `UIKitView` hosted inside Compose (excluded by the Compose
boundary, unresolvable by Compose).
`UIControl` target-action taps used to be listed here; they resolve since
[#189](https://github.com/uny/autograph/issues/189), because `hitTest` names the control directly.

Known gaps *within* **Android View** tap capture ([#63](https://github.com/uny/autograph/issues/63)).
A tap is resolved to the **root of the pressed subtree** — the view Android's own touch dispatch marked
pressed — and reported by its resource id, so the gaps follow from that rather than from a heuristic:

- **Clicks that never travel through touch dispatch are invisible.** A view whose `OnTouchListener`
  consumes the gesture and calls `performClick()` itself (the pattern Android lint recommends), a
  `GestureDetector`-driven custom view, and — the one worth stating loudest — a click made with a
  **keyboard, a D-pad, or an accessibility service's `ACTION_CLICK`**. That last one means this
  capture's silence is not evenly spread across users: someone driving the app with TalkBack or a
  hardware keyboard produces no taps at all, which downstream looks the same as not tapping. It is the
  mirror image of why the iOS accessibility-tree resolver was removed, so it is stated here rather than
  discovered later.
- **Dialogs and `PopupWindow`s**, and so a `Spinner`'s dropdown, an overflow menu, and an
  `AutoCompleteTextView`'s suggestions. Each renders in a window this capture is not attached to. This
  is a boundary this library chose, not a platform impossibility: covering them means either reflection
  into framework internals or an explicit per-window registration API, and neither is in this release.
- **Views with no id at all.** A view built in code without an id, an id from `View.generateViewId()`
  (which has no resource entry behind it), and ids owned by the `android` package — the `text1` that
  every `simple_list_item_1` row in the app shares — are all skipped rather than reported under a name
  that means nothing.
- **An id from a library is reported as if you had chosen it.** Only the `android` package is
  excluded, and it is the only one that *can* be: an AAR's resources are merged into your application
  package at build time, so at runtime a Material or AppCompat id is indistinguishable from one of
  yours. A tap on the password-visibility toggle inside a `TextInputLayout` reports
  `text_input_end_icon` — a name shared by every text field in your app, and by every other Material
  app. Read `target` as "the resource entry name of the view that was pressed", not as "an identifier
  the app author chose".
- **Sensitive fields are not inferred — mark them.** An editable `TextView` is clickable, so a tap
  that merely focuses `@+id/password` or `@+id/card_cvv` reports that id. Nothing here guesses which
  fields those are: exclude them, or the region holding them, with
  [`View.isAutographIgnored`](#android-excluding-native-content-from-tap-capture).
- **A `ListView` row reports the list, not the row**: `AbsListView` presses both, and a platform row
  layout's id is the shared `text1`, so the list's own id is the better of the two answers available. A
  `RecyclerView` row is an ordinary pressed view and reports its own id. This is also why marking a
  `ListView` *row* with `View.isAutographIgnored` does nothing — exclude the list itself.
- **Multi-touch on two separate elements** reports at most one of them, and which one is not
  guaranteed. At most one event is sent per gesture, so a press cannot be double-counted because a
  second finger was resting on the screen — but the pressed state is global to the hierarchy rather
  than per pointer, so a lifting finger cannot be attributed to a particular element. Whether the
  surviving element is reported at all depends on whether the framework's posted press-release
  runnable happens to run between the two touch-ups, which is input batching, not something this
  library controls.
- **A long press consumed by an `OnLongClickListener` is reported as a tap** on that element. The
  framework's "this long press was handled" flag is private, and the only public proxy — press duration
  — would drop *real* clicks, because a long press on a view whose listener returns `false` does fire
  one. The element named is right; the gesture kind is not.
- **A tap carries no captured screen until the next resume if the screen capture is installed late**
  ([#332](https://github.com/uny/autograph/issues/332)). When the tap capture is already installed and the
  screen capture is added while an Activity is on screen, that Activity is not known to the screen capture
  until it next resumes. Until then, native taps in it carry only what is declared outside any captured
  surface: a frame the app pushed onto the `ScopeStack`, or a `TrackedScreen` in that Activity. Up to 1.0.0 they could carry the screen, `screen_view_id` and `autographScope` properties of a second
  Activity resumed beside it, as in split screen. Install both captures in `Application.onCreate()`, as shown
  [below](#native-surfaces-installing-the-captures), and neither happens.

Compose content inside a View tree needs no special handling and gets none: Compose routes pointer
input itself and never sets the View pressed state, so a tap on a `ComposeView` resolves to nothing in
this pipeline and is reported exactly once, by `autograph-compose`.

To keep a region out of the stream deliberately, see
[Android: excluding native content from tap capture](#android-excluding-native-content-from-tap-capture).

Every event now carries — this shape is the stable envelope contract described above:

```jsonc
"context": {
  "instrumentation": {
    "event_id": "0197c9a1-…",   // UUIDv7, also used as messageId
    "session_id": "0197c99f-…",
    "session_start": 1783585920000,
    "seq": 42,                   // gap ⇒ an event was lost (see below) — PerSession (the default) or Both
    "global_seq": 1337,          // the same for the device's lifetime — PerDevice or Both, omitted otherwise
    "sdk": "autograph/0.1.0",
    "event_timestamp": "2026-07-11T09:12:03.456Z", // captured at call time, not the transport's own
    "schema_version": "2024-01", // your own tracking-plan version, if set — omitted otherwise
    "kind": "impression",        // what produced the event, for events the library emits — omitted otherwise
    "screen_view_id": "0197c9a0-…", // the screen visit: on its Screen Viewed and the events captured during it — omitted when unknown
    "impression": {              // an impression's thresholds — present only on impressions
      "min_duration_ms": 500,
      "min_fraction_visible": 0.5
    }
  }
}
```

Under the default `SeqPersistence.EveryEvent`, a gap in `seq` or `global_seq` means an event took a
number and did not arrive with it: it was lost, or, rarely, stamping it failed (an id generator of your
own that throws). `SeqPersistence.Chunked(n)` with `n` above 1 also skips up to `n` numbers each time the
app restarts, so there a gap of that size at a restart is not evidence of loss.

`screen_view_id` ties an event to one visit of a screen: a new id for every `Screen Viewed` the
library emits, carried by that screen view and by the events the library records while the screen is
on display — captured taps, `trackClick` and `trackImpression` inside a `TrackedScreen` (not beside
a bare `TrackScreenView`, which gives them no screen either), and SwiftUI's `autograph.track(_:)`,
which takes the visit current when it is called. A plain `Tracker.track` call carries none, and there
is no API yet for keeping a visit and attaching it to an event you send later — content that loads after the user has
moved on, say — so such events cannot be joined to their visit by this id; key them on what they are
about instead. It is also absent whenever the library cannot tie an event to one visit, listed in the
[changelog](CHANGELOG.md).

## Default properties

Context that belongs to the app rather than to a screen or a call site — a tenant, an install id,
an experiment assignment — goes on the tracker, so it reaches **every** `track` and `screen` event:
your own `tracker.track(...)` calls from any code, `trackClick` / `trackImpression`, and every
autocaptured tap and `Screen Viewed`.

```kotlin
val defaults = DefaultProperties()
val tracker = Autograph {
    transport(SegmentTransport(analytics))
    defaultProperties = defaults
}
defaults.set("tenant", JsonPrimitive(tenantId))

// Later, from any thread — an assignment that arrives after startup:
defaults.set("checkout_variant", JsonPrimitive("b"))
// Several keys at once, so no event sees half of the change:
defaults.replaceAll(mapOf("tenant" to JsonPrimitive(newTenant), "region" to JsonPrimitive("eu")))
```

- **Merged before [validation](#validation)**, so a tracking plan may require a key only a default
  supplies. A key merged in a `Transport` wrapper cannot do that — the validator has already run.
- **Lowest precedence.** A scope (`AutographScope`, the resolved stack scope), an explicit call-site
  property and the reserved `target` all win a key clash with a default.
- **Snapshotted when the event is fired**, on the caller's thread: a change made afterwards does not
  reach an event already fired, however long it waits to be delivered.
- **Not merged into `identify` traits** — those describe the user, not the event.
- **`Tracker.reset()` leaves it alone.** On logout, `defaults.clear()` (or remove the keys that
  described the old session) alongside the reset.
- Applied by the tracker `Autograph { }` returns. A `Tracker` you implement yourself — a test fake —
  does not apply it.
- **iOS:** set the values from Kotlin (shared code). Swift can construct `DefaultProperties` and call
  `remove` / `clear`, but cannot build the `JsonElement` values `set` / `replaceAll` take — the same
  limit as `properties` on `track` from Swift.

## Validation

Enforce your own tracking-plan contract — required properties, allowed event names, naming
conventions — by plugging an `EventValidator` into `Autograph { }`. Autograph ships no rules of
its own; you write the check, Autograph enforces where it applies:

```kotlin
val tracker = Autograph {
    transport(SegmentTransport(analytics))
    validator = EventValidator { name, properties ->
        if (name !in knownEventNames) "unknown event name" else null
    }
    strictValidation = !BuildConfig.RELEASE // throw in debug, drop + log in release
}
```

`validate` returns null for a valid event, or a reason otherwise. `strictValidation` decides what
happens next: `true` throws immediately (fail fast during development), `false` drops the event
and logs the reason (never crash in production) — the same validator works in both modes. Applies
to `track`/`screen`; `identify` is unaffected, since it carries no event name to validate.

## Typed event schemas

`autograph-schema` is a compile-time alternative to `EventValidator`: it generates a typed
`Tracker.track<EventName>(...)` extension function per event from a JSON Schema tracking-plan
document, so a missing required property or a wrong type is a compile error instead of a runtime
validator rejection.

```json
{
  "events": [
    {
      "name": "Recipe Saved",
      "properties": {
        "type": "object",
        "properties": { "target": { "type": "string" }, "quantity": { "type": "integer" } },
        "required": ["target"]
      }
    }
  ]
}
```

```kotlin
tracker.trackRecipeSaved(target = "share_button") // quantity is optional, defaults to null
```

**This first slice ships the codegen engine and a plain `GenerateAutographEventsTask` you register
and wire into your source set by hand** — a convenience Gradle plugin that applies and wires it
automatically is a planned follow-up, not yet shipped:

```kotlin
val generateEvents = tasks.register<GenerateAutographEventsTask>("generateAutographEvents") {
    schemaFile.set(layout.projectDirectory.file("tracking-plan.json"))
    packageName.set("com.example.analytics.generated")
    outputDirectory.set(layout.buildDirectory.dir("generated/autographSchema"))
}
kotlin.sourceSets.commonMain {
    kotlin.srcDir(generateEvents.map { it.outputDirectory })
}
```

Only a minimal JSON Schema subset is understood: a top-level `events` array, each with a `name`
and an optional `properties` object schema (`string`/`integer`/`number`/`boolean` properties,
`required`). Nested objects/arrays, `enum`, `$ref`, and `oneOf`/`anyOf`/`allOf` are not supported.
Generated functions don't yet expose `Tracker.track`'s `target` parameter — pass it via a regular
schema property for now. This is additive, not a replacement — `EventValidator` remains useful for
consumers who don't want a codegen step, or for cross-cutting rules a single event's shape doesn't
capture.

## Testing

`autograph-test`'s `InMemoryTestTransport` records every event in memory instead of sending it
anywhere, so your own instrumentation code can be asserted against in a fast unit test — no real
backend, network, or device needed, and unlike `DebugTransport` below (log-only, for eyeballing on
a real build) it's actually assertable:

```kotlin
val transport = InMemoryTestTransport()
val tracker = Autograph {
    transport(transport)
    store = InMemorySeqStore() // don't let seq/session state leak onto disk between test runs
    dispatcher = Dispatchers.Unconfined // stamp synchronously, so assertions run right after the call
}

tracker.track("Recipe Saved", target = "share_button")

transport.assertEventFired("Recipe Saved", properties = mapOf("target" to "share_button"))
```

Also included: `assertScreenFired` / `assertIdentifyFired`, `assertEventNotFired`, `assertOrder`
(delivery ordering), and envelope-aware checks — `assertNoSeqGaps` (a gap means a lost event) and
`assertSingleSession` (no session rotation occurred). `properties`/`traits` match by containment by
default (`exact = true` for an exact match), and accept plain Kotlin values or `JsonElement`
directly.

## Closing a tracker

`tracker.close()` stops accepting events, waits for everything already accepted to reach the transport,
asks the transport to flush, and returns. It blocks, tells you nothing about how that went, and returns
at once on a second call. When you need to know — a CLI or desktop app exiting, a tracker being replaced
on logout — use `closeAndAwait`, which suspends and returns a `CloseResult`:

```kotlin
val result = tracker.closeAndAwait()          // waits until the shutdown finishes, like close()
val result = tracker.closeAndAwait(2_000)     // or give up waiting after 2 s

when {
    result.isUnsupported -> {}                          // not a tracker you can close; nothing was closed
    result.timedOut -> log("some events may not have reached the transport")
    result.failedHandOffs > 0 -> log("${result.failedHandOffs} calls into the transport threw")
}
```

The result separates what a single flag would blur, and promises only what the tracker can see:

| Field | Means |
|:--|:--|
| `cutoffReached` | The tracker stopped accepting work. `isUnsupported` is its negation. |
| `waitCompleted` / `timedOut` | Everything accepted before the cutoff was handed to the transport within the time allowed, or not. |
| `failedHandOffs` | How many calls into the transport (or the stamping in front of it) threw. The tracker swallows and logs these, so `waitCompleted` alone never meant they all succeeded. |
| `flushRequested` / `flushFailed` | Whether the tracker called `Transport.flush()`, and whether that call threw. |

**Network delivery is not covered.** Nothing here says an event reached a server — only that the tracker
handed it over and asked the transport to flush. With a transport that stamps in its own pipeline
(Segment on Android) the wait covers the calls *into* the transport, not the pipeline's own queue.

- **Only the tracker you created can be closed this way.** `closeAndAwait` is a capability
  (`AwaitableCloseTracker`) the tracker from `Autograph { }` has, probed with `is`. A tracker without it,
  such as the scoped view an `AutographScope` provides, gets `isUnsupported` and is **not** closed, so a
  view can never shut down the root. It is a separate interface and not a `Tracker` member because a new
  member would break every Swift class that conforms to `Tracker`.
- **Concurrent and repeated calls wait on the same shutdown**, and a call after it finished returns the
  final result at once. A `close()` already running on another thread is waited for, not repeated.
- **`closeAndAwait()` waits for the final result, like `close()`.** The drain is bounded by
  `closeDrainTimeoutMillis` (default 5 s), but the `Transport.flush()` after it cannot be interrupted, so a
  transport whose flush blocks holds both calls for as long as it blocks.
- **The per-call timeout bounds your wait, not the shutdown.** A caller that times out leaves the shutdown
  running, and a later call reports how it ended. A timeout at or above `closeDrainTimeoutMillis` still
  does not guarantee the final result, since the flush runs after the drain: use the no-argument form for that.
- From Swift: `try await AwaitableCloseKt.closeAndAwait(tracker)` or
  `closeAndAwait(tracker, timeoutMillis: 2000)`, returning `CloseResult`.

## Debugging

`DebugTransport` wraps another transport and logs every outgoing event before delivering it — for
eyeballing events on a real device/build during manual QA, separate from the app's production
transport and from `autograph-test`'s unit-test assertions above:

```kotlin
val tracker = Autograph {
    transport(DebugTransport(SegmentTransport(analytics)))
}
```

The default logger dumps full event properties — don't wrap a production transport with this in a
release build (gate it behind a debug-build check, or supply a logger that redacts what it prints).

## Wrapping a transport

Reach for the tracker's own hooks first. A key every event needs belongs in
[`DefaultProperties`](#default-properties), and a rule about which events are allowed belongs in an
[`EventValidator`](#validation). Both act on the event before the transport sees it.

To redact, enrich or sample what one transport receives, use `intercept` (Kotlin only):

```kotlin
val tracker = Autograph {
    transport(
        SegmentTransport(analytics).intercept { event ->
            when {
                event.type == TransportEventTypes.TRACK && Random.nextDouble() > 0.1 -> null // keep 10% of tracks
                else -> event.withProperties(event.properties - "email")
            }
        },
    )
}
```

Each `track`, `screen` and `identify` call the tracker delivers to the transport reaches the
transform once as a `TransportEvent`, with its `type`, its `name` (the user id, for `identify`) and
its `properties`. An event the validator rejected never reaches it. Return the event with new
properties, or `null` to drop it. The type and name cannot change, and the envelope and the event's
metadata (its `kind`, an impression's thresholds, its `screen_view_id`) pass by untouched. The
returned transport forwards everything else. It keeps the metadata wherever the transport underneath
can take it: on the envelope for a transport the core stamps for, and on both delivery routes for a
pipeline transport that implements `MetadataAwareTransport`. Over a pipeline transport that does not,
the metadata is lost as it is without `intercept`, and the tracker's one warning sees through to name
that transport. A delegate written in Swift gets nested values as JSON text. The transform runs after
validation, on the caller's thread for a pipeline transport and on the tracker's dispatcher
otherwise, so keep it thread-safe and fast. The transport holds the transform, and whatever it
captures, for as long as the transport is held (usually the life of the process), so do not capture
an Activity or a view. A transform that throws drops the event, and the tracker logs it and counts
it in `CloseResult.failedHandOffs`, like a failing transport. Returning `null` is not counted.

To see what the transport is sent, put `DebugTransport` inside: `DebugTransport(transport).intercept(redact)`
logs the properties after the transform. `DebugTransport(transport.intercept(redact))` logs them
before it, unredacted. The event name, the user id and the metadata are logged either way.

Two things it does not do. A wrapper your app wrote is not looked through, so `intercept` over one
that does not implement `MetadataAwareTransport` cannot bring the metadata back. And a `track` event's
properties already hold the reserved `target` key, so a transform that keeps only known keys has to
keep `target` too. A `__autograph` key the transform adds to a `track` or `screen` event is
removed, as the tracker removes it. `identify` traits are passed on as returned, so an identity
transform (`intercept { it }`) changes nothing the transport receives.

`intercept` is hidden from Swift, because a Swift closure would receive the properties as a
`[String: JsonElement]` dictionary and crash on a nested value ([#299](https://github.com/uny/autograph/issues/299)).

### Writing a wrapper by hand

Reach for this only when `intercept` cannot express the wrapper, for example to route events
between transports. A hand-written wrapper has to forward every member itself. These are the
details that fail without a compile error:

- **Forward `stampsInPipeline` and `connect`.** A pipeline transport, such as `SegmentTransport`, gets its `EnvelopeSource` in `connect` and stamps every event in its own pipeline. If
  the wrapper keeps the defaults (`false`, no-op), events go out with no envelope at all: no event
  id, no session, no sequence, and `SegmentTransport.reset()` has no session to rotate (on Android it
  fails on Segment's dispatcher; on iOS it resets only Segment's identity). The tracker cannot detect this.
- **Forward `identify`, `flush` and `reset`** as well.
- **Implement `MetadataAwareTransport` when the delegate stamps in its own pipeline.** For such a
  transport, an event carrying metadata (its `kind`, an impression's thresholds, its
  `screen_view_id`) arrives through `MetadataAwareTransport.track` / `screen`, not through
  `Transport.track` / `screen`. Route both overloads through the same logic exactly once. If the
  wrapper redacts in one overload and passes the other straight through, every click and impression
  goes out unredacted.
- **Pass the envelope through.** On a transport the core stamps for, the metadata is already on `envelope.metadata`.
- **Do not forward nested values to a delegate written in Swift.** A transport or tracker
  implemented in Swift cannot receive a nested object or array value: the call crashes before its
  body runs. Autograph replaces each one with its JSON text before it calls a Swift transport, and
  `DebugTransport` does the same for a Swift delegate, but your own Kotlin wrapper calls its delegate
  directly. If that delegate can be a Swift object, encode nested values as strings in the wrapper.

```kotlin
class RedactingTransport(private val delegate: Transport) : Transport, MetadataAwareTransport {
    override val stampsInPipeline: Boolean get() = delegate.stampsInPipeline
    override fun connect(envelopes: EnvelopeSource) = delegate.connect(envelopes)
    override fun identify(userId: String, traits: Map<String, JsonElement>, envelope: Envelope?) =
        delegate.identify(userId, redact(traits), envelope)
    override fun flush() = delegate.flush()
    override fun reset() = delegate.reset()

    override fun track(name: String, properties: Map<String, JsonElement>, envelope: Envelope?) =
        delegate.track(name, redact(properties), envelope)

    override fun track(name: String, properties: Map<String, JsonElement>, envelope: Envelope?, metadata: EventMetadata) =
        if (delegate is MetadataAwareTransport) {
            delegate.track(name, redact(properties), envelope, metadata)
        } else {
            delegate.track(name, redact(properties), envelope) // the metadata is lost: log that once
        }

    override fun screen(name: String, properties: Map<String, JsonElement>, envelope: Envelope?) =
        delegate.screen(name, redact(properties), envelope)

    override fun screen(name: String, properties: Map<String, JsonElement>, envelope: Envelope?, metadata: EventMetadata) =
        if (delegate is MetadataAwareTransport) {
            delegate.screen(name, redact(properties), envelope, metadata)
        } else {
            delegate.screen(name, redact(properties), envelope) // the metadata is lost: log that once
        }

    private fun redact(properties: Map<String, JsonElement>) = properties - "email"
}
```

A wrapper that does not implement `MetadataAwareTransport` around a pipeline transport still
delivers every event, without its metadata. The tracker logs this once and names the wrapper. A
wrapper that declares the interface is trusted. The tracker cannot see whether the wrapper's
delegate implements it too, so the fallback branch above has to report the loss itself. A transport
cannot reach `AutographConfig.logger`, so give the wrapper a logger of its own, or use `println`.
(`DebugTransport` is the exception, because the tracker knows how it forwards.)

Dropping an event, in `intercept` or in a hand-written wrapper, behaves differently on the two kinds
of delegate. A pipeline transport has not stamped the event yet, so nothing is consumed. A transport
the core stamps for receives an envelope that is already stamped, so a dropped event leaves a gap in
the sequence numbers.

## Native surfaces: installing the captures

Compose content is instrumented by `AutographProvider` and needs nothing here. A **native** surface —
a UIKit `UIViewController`, an Android `Activity` or `Fragment`, View/XML content — is opt-in: install
the captures once at process start, on **one shared `ScopeStack`**. Sharing the stack is what makes a
hybrid app coherent: a native screen becomes the `previous_screen` of the next Compose one, a tap on a
toolbar beside a `ComposeView` carries the screen the composition declared. App-wide context does not go
on the stack: make it a [default property](#default-properties).

```kotlin
// Android — in Application.onCreate()
class SampleApp : Application() {
    lateinit var screenCapture: AutographNativeScreenCapture
    lateinit var tapCapture: AutographNativeTapCapture

    override fun onCreate() {
        super.onCreate()
        val scopeStack = ScopeStack()
        val tracker = Autograph { transport(SegmentTransport(analytics)) }

        screenCapture = installAutographNativeScreenCapture(
            application = this,
            tracker = tracker,
            scopeStack = scopeStack,
            // Return null to opt a surface out. The default is the class's fully-qualified name.
            activityScreenName = { it.javaClass.simpleName },
            fragmentScreenName = { it.javaClass.simpleName },
        )
        tapCapture = installAutographNativeTapCapture(this, tracker, scopeStack)
        // Hand the SAME tracker and scopeStack to AutographProvider for the Compose half.
    }
}
```

```kotlin
// iOS — in your shared module, called once from the app's entry point
class NativeCaptures(tracker: Tracker, scopeStack: ScopeStack) {
    private val screen = installAutographNativeScreenCapture(tracker, scopeStack)  // viewDidAppear: swizzle
    private val tap = installAutographNativeTapCapture(tracker, scopeStack)        // UIView.hitTest

    fun uninstall() {
        screen.uninstall()
        tap.uninstall()
    }
}
```

Both installers return a handle with `uninstall()`. Keep it: the captures hold the tracker and the
stack (the tap captures strongly, iOS's screen capture in a process-global slot), so dropping the
handle releases nothing. On logout, uninstall all of them and re-install with a new tracker **and a
new `ScopeStack`**, handing that same new stack to `AutographProvider` — the stack carries the
previous user's `previous_screen`, and nothing resets it for you (`Tracker.reset()` included). Clear
the [default properties](#default-properties) that described the old session before the new tracker
records anything (or hand it a new `DefaultProperties`), so no event of the new session carries them.

**Install once, and `uninstall()` before installing again.** Three of the four installers *stack*
rather than replace — the Android pair each register another `ActivityLifecycleCallbacks`, and the
iOS tap capture attaches another recognizer to every window — so a second install without an
uninstall reports every tap twice (either tap capture) or every `Screen Viewed` twice (Android's
screen capture). Only the iOS screen capture replaces its predecessor (its sink is
a single process-global slot, and the `viewDidAppear:` swizzle itself installs once and stays). If
the install site can run more than once — a SwiftUI `.onAppear`, an Activity that re-creates — guard
it yourself; the samples do.

### Android: scope for one native surface

`Fragment.autographScope` and `ComponentActivity.autographScope` are the native counterpart of
`AutographScope` ([#239](https://github.com/uny/autograph/issues/239)). Call one from `onCreate`:

```kotlin
class DetailFragment : Fragment() {
    private lateinit var scope: AutographScopeHandle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The same ScopeStack the native captures were installed on.
        scope = autographScope(scopeStack, mapOf("item_id" to requireArguments().getString("id")!!))
    }

    // Later, if a value only arrives with the data:
    private fun onLoaded(item: Item) = scope.update(mapOf("item_id" to item.id, "variant" to item.variant))
}
```

The properties go on the frame the screen capture keeps for that surface, so they reach the taps
captured in it, in the Compose content and child fragments inside it (whose own scope wins a key
clash), and its own `Screen Viewed`. A fragment's scope never reaches a sibling fragment's taps or the
Activity's own views. They rank
above a default property and below everything else, feed autocapture only (an explicit `track` call
does not see them, nor does a hosted composition's `TrackedScreen` or `trackClick`), and are bound to the
surface's lifecycle: they survive a view re-creation and go away when the surface is destroyed. A
second call for the same surface and `ScopeStack` replaces the properties rather than stacking a
second scope. The screen capture must be
installed on the same `ScopeStack`; without it the scope is absent, never app-wide. iOS has no
counterpart yet: UIKit screen frames carry no boundary, so a scope there cannot be kept to one
controller.

What each capture does and does not reach is in
[What is and isn't captured](#what-is-and-isnt-captured); the opt-outs are
[iOS](#ios-excluding-native-content-from-tap-capture) and
[Android](#android-excluding-native-content-from-tap-capture). SwiftUI is not covered by the swizzle —
see [`.autographScreen`](#ios-swiftui-screens-with-autographscreen) and
[`AutographButton`](#ios-swiftui-clicks-with-autographbutton).

## iOS: `AutographSegmentSwift`

`SegmentBridge` (the interface `SegmentTransport` calls on iOS) is exported from Kotlin as an
Objective-C protocol via `Autograph.xcframework`. The `AutographSegmentSwift` product (this repo's
root `Package.swift`) is the reference adapter implementing it against `analytics-swift` —
`analytics-swift`'s event model is pure-Swift structs/generics with no Objective-C-visible surface
for the stamping this library needs, so this adapter exists as plain Swift rather than something
Kotlin/Native could call into directly.

The adapter stamps inside analytics-swift's timeline, as the Android transport does inside
analytics-kotlin's: a `.before` plugin stamps every event that passes through it, so the lifecycle
events analytics-swift generates (`Application Installed`, `Opened`, `Foregrounded`,
`Backgrounded`, …) and any `analytics.track` / `identify` / `group` / `alias` your app sends to Segment
directly carry the envelope and take a `seq` from the same counter as the tracker's events. Things
to know:

- **Build the tracker right after `Analytics`**, before launch finishes. The plugin is added when the
  tracker is built, and an event analytics-swift delivers before that carries no envelope. Events
  its startup queue holds until settings load are stamped when they are replayed, with their
  original time as `event_timestamp`.
- **Stamping runs on the thread that fires the event**, often the main thread, because
  analytics-swift runs its timeline there. Under the default `SeqPersistence.EveryEvent` that
  includes writing the sequence high-water mark. `tracker.reset()` writes the new session on its
  caller's thread too.
- **`tracker.reset()` starts the new session durably before it returns**, and then resets Segment's
  identity: no event stamped after it returns is in the previous session, even if the app is killed
  right after. An event analytics-swift is still *holding* when you reset — its startup queue holds
  events until settings load and while it re-checks them, and an app plugin may buffer them (a
  consent manager) — is stamped when it is replayed, so it lands in the new session even if it was
  fired before the reset. Its `event_timestamp` is then earlier than its `session.start` (or within a
  millisecond of it), which is how to spot one. If the rotation fails (the store throws), nothing is stamped until a retry before
  the next event succeeds; Segment's identity is reset either way.
- **One stamping plugin per `Analytics`.** Building a second tracker over the same `Analytics`
  replaces the first one's plugin.
- **`seq` orders events; arrival order across threads may differ.** Two threads firing at once can
  reach Segment's queue in the opposite order to the `seq` each was stamped with, and an event fired
  on another thread while `tracker.reset()` runs can land in the new session with the old identity.
- **A `.before` plugin your app added earlier runs first.** If it drops an event, that event takes no
  `seq`; one that drops it later leaves a gap, as on Android.

To implement `SegmentBridge` yourself (0.14.0 changed its shape, see the CHANGELOG), keep the
contract in its KDoc: call `SegmentStamper.stamp` once for every event your SDK's pipeline delivers,
set the `messageId` to `SegmentStamp.eventId`, write `instrumentationJson` to
`context.instrumentation`, and merge `metadataJson` into that block. `reset()` only resets your SDK's
identity: `SegmentTransport` has rotated the session before it calls it.

`Autograph.xcframework` is a single umbrella framework carrying the whole Kotlin iOS surface — tracker
core, the ambient scope/screen stack, UIKit capture, and the Segment bridge — emitted by the
`autograph-apple` aggregation module. It has to be one framework: Kotlin/Native gives every framework its
own copy of the Kotlin code and its own Objective-C classes, so splitting it would make a `Tracker` from
one framework a different type from a `Tracker` from another, and an app uses more than one part together.

`Package.swift` lives at the repository root (not a subdirectory) specifically so external apps
can add it the normal way, `.package(url: "https://github.com/uny/autograph.git", from: "…")` —
SwiftPM only resolves a URL-based dependency's manifest from the repo root.

Its `Autograph` binary target picks one of two sources depending on what's on disk:
- **Monorepo/local dev**: if `autograph-apple/build/XCFrameworks/release/Autograph.xcframework`
  exists (built via `./gradlew :autograph-apple:assembleAutographReleaseXCFramework`), it's
  used directly — so this always reflects whatever the Kotlin side currently builds, uncommitted
  changes included.
- **External consumers**: otherwise, falls back to a checksummed download from that version's
  GitHub Release asset (`Autograph.xcframework.zip`).

## iOS: with your own Kotlin framework

A Kotlin Multiplatform app usually builds its own framework (`Shared` here), and its tracker and
`ScopeStack` live there. The Swift products are built against `Autograph.xcframework`, whose classes are
different types, so `Shared`'s objects need a short declaration before the Swift products accept them.

Export the Autograph modules from your framework, so that Swift sees their classes:

```kotlin
// shared/build.gradle.kts — each exported module must also be an `api` dependency of iosMain
it.binaries.framework {
    baseName = "Shared"
    export("dev.ynagai.autograph:autograph-core:<version>")
    export("dev.ynagai.autograph:autograph-context:<version>")
    export("dev.ynagai.autograph:autograph-uikit:<version>")
    export("dev.ynagai.autograph:autograph-segment:<version>") // for the Segment transport
}
```

For `AutographUI`, declare that your captures have the members it needs. The extensions are empty because
they do. Name the module on both sides, as here: without it the compiler warns about the conformance.

```swift
import AutographUI
import Shared

extension Shared.AutographScreenView: AutographUI.AutographScreenViewing {}
extension Shared.AutographScreenCapture: AutographUI.AutographScreenCapturing {}
extension Shared.AutographElementCapture: AutographUI.AutographElementCapturing {}
```

`.autographScreenCapture(_:)` and `.autographElementCapture(_:)` then take your captures, and everything in
the two sections below works as written.

For `AutographSegmentSwift`, write a bridge for your framework's `SegmentBridge` that forwards to
`AutographSegmentBridge`, and pass it to your `SegmentTransport`:

```swift
import AutographSegmentSwift
import Segment
import Shared

extension Shared.SegmentStamp: AutographSegmentSwift.AutographSegmentStamped {}
extension Shared.SegmentStamper: AutographSegmentSwift.AutographSegmentStamping {}

final class AppSegmentBridge: NSObject, Shared.SegmentBridge {
    private let segment: AutographSegmentBridge

    init(analytics: Analytics) { segment = AutographSegmentBridge(analytics: analytics) }

    func connect(stamper: Shared.SegmentStamper) { segment.connect(stamping: stamper) }
    func track(name: String, propertiesJson: String, metadataJson: String) {
        segment.track(name: name, propertiesJson: propertiesJson, metadataJson: metadataJson)
    }
    func screen(name: String, propertiesJson: String, metadataJson: String) {
        segment.screen(name: name, propertiesJson: propertiesJson, metadataJson: metadataJson)
    }
    func identify(userId: String, traitsJson: String) {
        segment.identify(userId: userId, traitsJson: traitsJson)
    }
    func flush() { segment.flush() }
    func reset() { segment.reset() }
}
```

[Opting out of tap capture](#ios-excluding-native-content-from-tap-capture) needs no declaration: an
exclusion made through either framework applies to a tap capture installed from the other.

- **Use the same Autograph version for the Swift package and your Kotlin dependencies.** In particular, up
  to 0.14.0 an exclusion was visible only to its own framework: `.autographIgnore()` compiled and excluded
  nothing. Both sides must be newer than that.
- **Install each capture from your framework only.** Everything except the exclusions is still separate per
  framework, including the tracker, the `ScopeStack` and the tap capture itself.
- The app carries two Kotlin runtimes, its own and the one in `Autograph.xcframework`, and grows
  accordingly.

An app without Kotlin code of its own needs none of this: it uses `Autograph.xcframework`'s types directly.

## iOS: SwiftUI clicks with `AutographButton`

SwiftUI taps are **not** autocaptured and cannot be — see [the warning above](#what-is-and-isnt-captured)
for what was measured and why the partial-credit version was removed. Instrument them explicitly. This
section is for the SwiftUI parts of an app whose screens are mostly Compose: Compose content keeps using
`Modifier.trackClick`, and nothing here changes it.

Two entry points, and one question chooses between them: **can you edit the component's API?**

| Situation | Use |
|:--|:--|
| A `Button` in your own code, or your own design-system button | `AutographButton` |
| A component you cannot edit, or a `Button` initializer `AutographButton` does not mirror (`role:`, `systemImage`) | `autograph.track(…)` inside the action |

```kotlin
// Kotlin, in your shared module: expose a capture built on the SAME ScopeStack you hand
// AutographProvider / the native capture / AutographScreenCapture.
fun makeElementCapture(tracker: Tracker, scopeStack: ScopeStack) =
    AutographElementCapture(tracker, scopeStack)
```

```swift
import AutographUI

// Once, at the root — beside `.autographScreenCapture`:
ContentView().autographElementCapture(capture)

// A button you can edit — the recommended path:
AutographButton("Save", event: "Recipe Saved", target: "save_button") { save() }

// Anything else — record from inside the handler the touch actually reaches:
struct DeleteButton: View {
    @Environment(\.autograph) private var autograph

    var body: some View {
        Button("Delete", role: .destructive) {
            autograph.track("Recipe Deleted", target: "delete_button")  // record FIRST, then act
            delete()
        }
    }
}
```

A missing `.autographElementCapture(_:)` is **loud** — it traps in debug and logs a fault in release,
rather than silently dropping every event. Provide it once above your instrumented views; a view reads
the environment supplied to it, so `.autographElementCapture` applied anywhere at or above an
`AutographButton` reaches it, including on the button itself. (`.autographScreen` is the one that
genuinely needs a *parent* to supply its capture — it is a `ViewModifier`, so it reads the environment
at its own position, above whatever `.autographScreenCapture` it is chained after.)

**Why `AutographButton` first.** Nothing you call by hand can prove its caller was a real interaction:
reached from a timer or a completion block, `track` records a click nobody made — the exact phantom
event two rejected designs produced. Inside `AutographButton` the recording lives in the button's own
action, where no other code can reach it, and "record, then act" is fixed by the type rather than left
to the call site. So a **disabled** `AutographButton` records nothing, because SwiftUI runs no action
for it. Both properties are pinned by UI tests driving real touches (`SwiftUIExplicitUITests`), which is
the only level that can observe them.

**What it deliberately does not mirror.** A free-form label or a title, and that is the whole contract.
`Button`'s other conveniences — `systemImage`, `role:`, `LocalizedStringResource` — each arrived in a
different iOS version, so mirroring them means an availability-gated overload per convenience, growing
with every SDK release, for sugar you can already express. Keeping that line is what leaves this API
with no `@available` annotation of its own. The effective floor is **iOS 15**, set by
`Package.swift`, not by this API — which is why the `role:` example above, an iOS 15 initializer,
needs no gate. Modifiers from outside reach the
underlying `Button` normally (`.disabled`, `.buttonStyle`, `.controlSize`), and it composes inside
`.alert`, `.confirmationDialog`, `Menu`,
`.contextMenu`, `.swipeActions` and `.toolbar` exactly as a literal `Button` does — measured, not
assumed.

A **design-system button of your own** is not an exception: swapping the `Button` inside your component
for this one is appearance-neutral, down to a custom `ButtonStyle`'s `isPressed`. The cost is threading
an event name through your component's API, not restyling anything.

**Scope.** `.autographScope(["row_id": id])` attaches properties to every explicit event recorded inside
that subtree — the SwiftUI counterpart of Compose's `AutographScope`. Nesting merges outer-then-inner,
and a call site's own `properties` win over both. It travels **lexically**, through the environment,
which is what lets sibling subtrees — a list's rows, split panes — each carry their own scope. (The
shared `ScopeStack` deliberately drops sibling scopes it cannot choose between, since an autocaptured
tap carries no evidence of which sibling it hit; an explicit call site knows.) `screen` and `section`
still come from the stack, where there is only ever one current screen to read.

> [!NOTE]
> `.autographScope` affects **explicit** instrumentation only. It does not reach autocapture of UIKit
> hosted below it in a `UIViewRepresentable` — that resolves its scope from the shared `ScopeStack`, and
> nothing is pushed there.

Properties that are not all strings go through `track(_:propertiesJson:target:)` as a JSON object
literal. `Tracker.track` takes a `Map<String, JsonElement>`, and the umbrella does not export
kotlinx-serialization-json, so `JsonElement` reaches Swift as an opaque class with no initializer —
there is nothing for a Swift caller to build. The conversion therefore lives on the Kotlin side, over
values Swift can express.

(That parameter is deliberately the `Map` interface and not `JsonObject`, which is a subtype of it.
Kotlin/Native converts an incoming Swift dictionary for the mapped collection type but hands it to a
Map *subtype* unchecked, and reading it there is a SIGSEGV rather than a catchable error — see
[#193](https://github.com/uny/autograph/issues/193).)

## iOS: SwiftUI screens with `.autographScreen`

> **Consumption model.** iOS instrumentation is **first-class today for hybrid apps** — a Kotlin
> Multiplatform shared module (which builds the `Tracker` and owns the `ScopeStack`) plus a Swift /
> SwiftUI shell. A **pure-Swift** app (no KMP module) can already implement `SegmentBridge`
> (`AutographSegmentSwift`) and use `.autographScreen` (`AutographUI`), but there is not yet a
> Swift-idiomatic way to *construct* a `Tracker` — tracked as its own epic in
> [#94](https://github.com/uny/autograph/issues/94). The snippets below assume the hybrid shape, with
> [the declarations it needs](#ios-with-your-own-kotlin-framework) in place.

Native screen capture auto-emits `Screen Viewed` for UIKit `UIViewController` transitions (an opt-in
`viewDidAppear:` swizzle). It cannot see **SwiftUI** screens: every SwiftUI screen is one
system-bundle `UIHostingController`, and `NavigationStack` swaps its destinations inside that single
host with no per-destination `viewDidAppear:`. So SwiftUI screens name themselves, using the
`AutographUI` product:

```kotlin
// Kotlin, in your shared module: expose a capture built on the SAME ScopeStack you hand
// AutographProvider / the native capture, so a SwiftUI screen becomes the previous_screen of the
// next screen and taps under it carry it.
fun makeScreenCapture(tracker: Tracker, scopeStack: ScopeStack) =
    AutographScreenCapture(tracker, scopeStack)
```

```swift
// Swift: set the capture once at the root, then name each screen.
import AutographUI

ContentView().autographScreenCapture(capture)          // once, at the root

RecipeDetail().autographScreen("RecipeDetail")         // on each screen
```

A missing `.autographScreenCapture(_:)` is **loud** — it traps in debug and logs a fault in release,
rather than silently dropping every screen view.

**Known limits.** `.autographScreen` stands for the screen the user is looking at. Today it learns that from
SwiftUI's `onAppear` and `onDisappear`, which do not always match what is on display
([#358](https://github.com/uny/autograph/issues/358)):

- **A deep link or a restored path** that opens with a screen pushed over others can record the covered
  screens as viewed. Going back to one of them may not be recorded. A later `previous_screen` can then be
  wrong. After a restored path on iOS 16.4, taps on every screen of that path also carried the name of the root
  screen.
- **A back swipe that the user cancels** can record the screen beneath, again for each cancelled swipe, and
  later screen views can lose their `previous_screen`.
- **A screen that gets a new name while a sheet or a full-screen cover is over it** is recorded, and takes over
  the taps made in the sheet or cover. So does a screen that gets a new capture, for example on logout, unless
  the screen in the sheet gets the new capture too. Then both are recorded, and the taps stay right.

A screen view recorded this way looks like any other: it has its own `screen_view_id` and the covered screen's
scope. So do not read a `Screen Viewed` from SwiftUI as proof that the user saw the screen.

Pushing, going back, switching tabs, and opening a sheet or a cover are recorded as you would expect. Closing a
sheet does not record the screen under it again, so the next screen view has the sheet as its
`previous_screen`. All of this was measured on iOS 16.4, 17.5, 18.6 and 26.4 simulators, except the cancelled
swipe on 16.4 and a new capture under a full-screen cover. iOS 15 is supported but was not measured.

A later 1.x release may correct these cases, which changes how many screen views are recorded, when, and in what
order. Do not rely on a screen view being recorded at `onAppear`.

**Hybrid double-emit.** If you host a `.autographScreen` SwiftUI screen inside an *app-bundle*
`UIViewController` (not a plain `UIHostingController`, which the swizzle already skips) while native
screen capture is also installed, both could report that screen. Return `null` from that controller's
`screenName` in `installAutographNativeScreenCapture` to let the explicit path own it.

## iOS: excluding native content from tap capture

The native counterpart of Compose's `Modifier.autographIgnore()` — a **privacy** control for subtrees
that must not be autocaptured (a payment field, anything sensitive). Explicit `trackClick` inside an
excluded subtree still fires; only *ambient* tap autocapture is suppressed.

An exclusion holds for the whole process, so it does not matter which framework installed the tap capture
if your app has [its own Kotlin framework](#ios-with-your-own-kotlin-framework). Both must be newer than
0.14.0.

```swift
import AutographUI

// SwiftUI — excludes this view's on-screen region:
SensitiveCard()
    .autographIgnore()
```

```swift
import Autograph

// UIKit — excludes a view (and its subtree). Keep the returned token; call `unregister()` to stop.
let registration = registerAutographIgnoredView(view: sensitiveView)
```

A `UIView` *is* the thing on the tap's delivery path, so the UIKit form excludes it directly. A
SwiftUI view is not UIView-backed, so `.autographIgnore()` reports the wrapped content's **window
rectangle** and the pipeline vetoes taps that land inside it — tracked every frame, so scrolling or
relayout can't leave a stale region behind. Place `.autographIgnore()` as close to the sensitive
content as possible: the excluded region is the rectangle at the point of insertion, and rotation or
non-rectangular clipping is approximated by the axis-aligned bounding box.

**What the SwiftUI form is for now that SwiftUI taps are not captured.** Ambient capture never names a
SwiftUI element, so wrapping pure SwiftUI content changes nothing on its own. It still matters where a
SwiftUI subtree *hosts UIKit* — a `UIViewRepresentable`, or a `UIViewControllerRepresentable` — since
those controls are captured normally and the region veto is what excludes them without reaching for a
`UIView` reference SwiftUI does not hand you. Keeping it is also the safe direction: it holds the
region whatever a future version learns to resolve there.

## Android: excluding native content from tap capture

The View counterpart of `Modifier.autographIgnore()`, and the same **privacy** control: a subtree that
must not be autocaptured. Explicit tracking inside an excluded subtree still fires — this only stops
`installAutographNativeTapCapture` from reporting taps there on its own.

```kotlin
import dev.ynagai.autograph.android.isAutographIgnored

// Excludes this view and everything under it.
cardNumberField.isAutographIgnored = true
```

Marking a **container** is enough; there is no need to find and mark each clickable inside it. A tap is
always attributed to the root of the pressed subtree, so the exclusion is checked on that view and its
ancestors — which is exactly the set of marks that can apply to it.

The flip side, and it has teeth: a mark **below** the view a tap resolves to is never consulted. That
covers the harmless case — a mark on a non-clickable *child* of a clickable row does nothing, because
a tap there is attributed to the row — and one that is not harmless: **a mark on a `ListView` row is a
no-op**. `AbsListView` presses the list as well as the row, so a row tap resolves to the list, and a
row marked in `getView()` is still reported under the list's own id. Mark the `ListView` itself.
`RecyclerView` is unaffected — a row there is an ordinary pressed view, and is what the tap resolves
to.

It is a settable property rather than a one-way mark because `RecyclerView` recycles views. A holder
binding a mixed list must be able to take the mark back, or the exclusion leaks onto whatever row
inherited the view:

```kotlin
override fun onBindViewHolder(holder: RowHolder, position: Int) {
    val row = items[position]
    holder.itemView.isAutographIgnored = row.isSensitive
}
```

**It does not cross into Compose, in either direction.** A `ComposeView` inside a marked subtree is
served by `autograph-compose`, which resolves taps through the Compose semantics tree and never sees a
View tag — so its taps are still autocaptured. The mirror holds too: an `AndroidView` inside a
`Modifier.autographIgnore()` subtree is an ordinary pressed View to this capture. A region that
straddles the two pipelines has to be marked on **both** sides.

A tap that *resolves* to an excluded view is not counted as a failure to resolve, so it does not
trigger the one-shot "a tap resolved to nothing" diagnostic. A tap inside an excluded region that
presses nothing at all — blank space, a disabled control, Compose content — is indistinguishable from
any other unresolved tap and can still spend it.

The marker is stored as a view tag keyed by a resource id this library declares, so `View.getTag()` and
any other library's tags are untouched. Resource ids merge by name across the whole application,
though, so an app or a dependency that declares its own `autograph_ignore` id shares the key — the
isolation is the name, not a namespace.

## Android: a fragment beside an Activity's content

`installAutographNativeScreenCapture` treats an Activity that holds a view-bearing fragment as a
shell for its fragments, because in a fragment-based app the fragments are the screens. A
mini-player, banner or widget fragment added *beside* an Activity's own content looks the same from
the structure, so the Activity stopped naming itself: its own taps carried no screen and it reported
no `Screen Viewed` ([#281](https://github.com/uny/autograph/issues/281)). Say which shape you built
by marking the slot:

```kotlin
import dev.ynagai.autograph.android.isAutographEmbedded

// In the Activity's onCreate, before the mini-player is added.
findViewById<View>(R.id.mini_player_slot).isAutographEmbedded = true
```

Marking the container covers every fragment added into it later; marking a fragment's root view
works too. The Activity then stays a screen of its own while the fragment is attached, and a Compose
view inside the marked subtree no longer makes it a Compose host. The fragment itself is unaffected:
an excluded one still masks its own taps, and a capturable one still reports itself. Do not mark a
fragment that really is the Activity's content — the Activity would then report its own name over
it.

## Requirements

- Kotlin **2.3** or later — any `2.3.x`, not only the `2.3.21` this library is built with. A klib
  carries the ABI version of the compiler that produced it, and that version tracks the Kotlin
  *minor*, so `2.3.21` output links from a `2.3.20` toolchain (verified) while a `2.4.10` build is
  rejected outright by any 2.3 one. The build version is therefore the floor, and it is kept on the
  oldest line the library's own code and dependencies allow — the same practice `kotlinx` follows
  (coroutines 1.11.0 is built with Kotlin 2.2). Nothing in the code needs a newer line, and
  nothing outside it pins consumers to this one: both claims that once shaped the floor were
  measured false ([#205](https://github.com/uny/autograph/issues/205) — KSP 2.3.x runs under
  Kotlin 2.4, so KSP does not hold anyone on 2.3; and `Uuid.generateV7()` has been in the stdlib
  since 2.3.0, so nothing here ever needed 2.4). Consumers already on 2.4 are unaffected; the
  compatibility runs the other way
- Compose Multiplatform **1.12.0** (`Modifier.trackImpression` uses its stable
  `Modifier.onVisibilityChanged`)
- Android `compileSdk` **37** or later for `autograph-compose`, and **34** or later for the other
  Android artifacts (`autograph-core`, `-context`, `-segment`, `-test`, `-android`). Each is exactly
  what that group's own dependencies declare — androidx Compose 1.12.0 for the first, `androidx.startup`
  / `androidx.fragment` for the second — and moves only when they do
  ([#224](https://github.com/uny/autograph/issues/224)). A Compose consumer is already compiling
  against 37 (androidx Compose 1.12.0 requires it), so the first floor costs nothing beyond what CMP
  itself asks; a UIKit-, Fragment- or Segment-only consumer never sees it. The demo app in
  `sample-android` compiles against 37 for itself; that does not reach consumers
- iOS **15.0** or later, for the Swift package — the floor `Package.swift` declares, and the
  `minos` the `Autograph.xcframework` slices are linked at. The two are held together: the binary's
  deployment target is pinned in the Gradle build (`ios-deploymentTarget` in
  `gradle/libs.versions.toml`) rather than inherited from the Kotlin/Native toolchain, whose default
  moves between Kotlin lines, and CI fails when the built slices and the manifest disagree
  ([#208](https://github.com/uny/autograph/issues/208),
  [#197](https://github.com/uny/autograph/issues/197)). No Swift API here carries an `@available`
  version annotation of its own
- Targets: **Android**, **JVM**, and **iOS** — device `iosArm64` and the Apple-Silicon simulator
  `iosSimulatorArm64`. The Intel-Mac simulator (`iosX64`) is intentionally not shipped: Apple-Silicon
  simulators cover current development, and adding a target costs a Kotlin/Native link on every CI run,
  so it will be added when an Intel-Mac consumer needs it — open an issue if that's you. Compose Web /
  Wasm (`wasmJs`) is out of scope for now, and by design rather than oversight: a browser target has no
  filesystem for the sequence/session store and a different transport story, so it is a deliberate
  design task, not a target flag to flip.

## Roadmap

- [x] `Modifier.trackImpression` / `Modifier.trackClick` built on Compose visibility APIs
- [x] Autocapture on Android (opt-in `AutocaptureConfig` on `AutographProvider`)
- [x] Autocapture on iOS (walks the native accessibility tree Compose Multiplatform bridges its semantics into)
- [x] Native (non-Compose) capture for hybrid apps: iOS UIKit taps, iOS + Android screen views,
  and the tap opt-outs (`registerAutographIgnoredView`, SwiftUI `.autographIgnore()`,
  `View.isAutographIgnored`)
- [x] Native taps on the Android View system ([#63](https://github.com/uny/autograph/issues/63)) —
  `installAutographNativeTapCapture`; see the gaps it does not reach, above
- [x] `sample-android` runnable sample app
- [x] iOS sample app
- [ ] Navigation 3 `NavEntryDecorator` for automatic screen tracking
- [x] `autograph-test`: in-memory transport with assertion helpers
- [x] `autograph-segment-swift` companion package (SPM)
- [ ] More transport adapters (PostHog, Amplitude, Firebase)
- [ ] `autograph-schema`: typed generated event schemas — codegen engine + manual `Task` shipped; a
  convenience Gradle plugin for automatic wiring is not yet

## Releasing

Publishing to Maven Central (group `dev.ynagai.autograph`) is configured via the
[vanniktech maven-publish plugin](https://github.com/vanniktech/gradle-maven-publish-plugin),
mirroring [`firebase-kotlin-sdk`](https://github.com/uny/firebase-kotlin-sdk)'s setup. Pushing a
`vX.Y.Z` tag triggers `.github/workflows/cd.yml`, which runs `publishToMavenCentral` with automatic
release. This requires the `release` GitHub Environment to have `MAVEN_CENTRAL_USERNAME`,
`MAVEN_CENTRAL_PASSWORD`, `GPG_KEY_ID`, `GPG_PRIVATE_KEY`, and `GPG_PASSPHRASE` secrets configured
— a one-time, manual setup outside of what this repo's automation should do on its own.

`AutographSegmentSwift`'s binary target checksum can't be known ahead of time: Kotlin/Native's
build output isn't reproducible across separate builds (confirmed — rebuilding the same source on
the same machine changes the xcframework zip's checksum), so there's no value to pre-compute and
commit before tagging. Instead, `cd.yml` builds the xcframework once, computes its checksum, and
self-corrects: it updates `Package.swift`'s `releaseVersion`/`releaseChecksum` to match, commits
that fix, and moves the release tag to point at the new commit before uploading that same zip to
the GitHub Release — so the committed checksum and the uploaded artifact can never disagree. This
means pushing a `vX.Y.Z` tag almost always results in that tag pointing one commit further than
where it was originally pushed; that's expected, not a sign anything went wrong.

Because that self-correcting commit is pushed to `refs/tags/<tag>` and nowhere else, it used to
land on no branch at all — `main`'s copy of those values stayed at v0.1.0 for three releases. A
final CD step now replays the same rewrite onto `main` — retrying if `main` moves mid-release, and
standing down if `main` names a newer release, since two tags can be in flight at once — so reading
`Package.swift` on `main` describes the most recent release rather than an ancient one. It runs
after the release assets are uploaded, so a failure there can't leave a half-published tag.
Note this does not make `.package(url: …, branch: "main")` a supported way to consume the package:
`Sources/` would be at `main`'s HEAD while the binary target is the last *released* Kotlin build,
so the Swift and Kotlin halves can be out of step. Depend on a version.

## License

```text
Copyright 2026 Yuki Nagai

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
```
