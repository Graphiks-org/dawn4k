# Dawn4k toolkit

The toolkit adds owned GPU sessions and presentation to the existing Dawn backend.
It lives in this repository; application buffers, textures and pipelines still use
normal WebGPU calls.

| Dependency | Responsibility | Kotlin targets |
| --- | --- | --- |
| `org.graphiks.webgpu:dawn4k-webgpu-toolkit` | Managed GPU sessions, owner thread, progression, retained native targets, frames, desktop windows and main loop | JVM, Android, macOS ARM64, Linux x64, iOS ARM64, iOS ARM64 simulator, iOS x64 simulator, tvOS ARM64, tvOS ARM64 simulator |

JVM native runtimes cover macOS ARM64, Linux x64/ARM64 and Windows x64.

Add `org.graphiks.webgpu:dawn4k-webgpu-toolkit` at the same release version as `dawn4k`.
The unpublished `dawn4k-toolkit-examples` module contains the complete runnable
code. The toolkit has no AWT or Compose dependency; desktop window hosting uses
GLFW on JVM, macOS ARM64 and Linux x64 only.

## Compute without a window

```kotlin
val extension = Dawn4kWebGpuToolkitExtension()
withSession(extension) { session ->
    session.run { runComputeExample(session) } // examples module: [2, 4, 6, 8]
}
```

`session.run` admits the block on the session's GPU owner. Persistent applications
use `openDawnSession(extension)`, call `session.run { ... }` for their resource
lifetime, and invoke `session.shutdown()` after that block ends. `device` and
`queue` are borrowed handles: do not close them independently. The dawn-typed
handles (`context`, `adapter`, `device`, `queue`) come from the extension:
`extension.dawnContext(session)` and friends.

## Offscreen textures and readback

`extension.createRenderTexture(session, width, height, format)` creates an
application-owned texture with render-attachment and copy-source usage. Call it
inside `session.run`.
Use `texture.createView().use { ... }`, render with ordinary WebGPU commands, then
copy into a `CopyDst | MapRead` staging buffer. Texture-to-buffer copies require
aligned rows (256 bytes in the example). Await `mapAsync`, copy mapped bytes into
a Kotlin array, and unmap before closing the staging buffer. No mapped memory
view may escape `unmap`. The examples' pixel test exercises this full path.

Resizing an offscreen image creates a replacement after its current users finish.
Close application resources before leaving the session block. A session does not
track arbitrary resources created through `device`.

## Desktop window

`withDawnWindow { session, window, presentation -> ... }` starts a process-main-thread
GLFW loop, creates a compatible GPU and owns its window. Call it from
`fun main() = runBlocking { ... }`, with `-XstartOnFirstThread` on macOS JVM. Do not wrap it in a dispatcher
that moves process-main-thread work to a worker. JVM requires Java 25 HotSpot and
`--enable-native-access=ALL-UNNAMED`.

`session` is the canonical toolkit `Session`: it publishes `device`, `queue`,
`state`, `manualProgress` and `executionOwner`. The dawn-typed handles come from
the extension that opened the session: pass one to `withDawnWindow` and read
`extension.dawnContext(session)`, `dawnAdapter`, `dawnDevice`, `dawnQueue`, and
`createRenderTexture`. `window` publishes `extent`, `events`,
`nativeHandle`, `resize` and `requestClose`.

The extension drives its own pump, so frames advance without a caller-side driver;
GPU work runs under `session.run`.

```kotlin
withDawnWindow { session, window, presentation ->
    TriangleRenderer(session, presentation.configuration.value!!.format).use { triangle ->
        presentation.withFrame { frame ->
            triangle.render(frame.view, frame.extent)
            frame.present()
        }
        session.queue.onSubmittedWorkDone().getOrThrow()
    }
}
```

### Served host: the window-contract path

`GlfwWindowHost` also satisfies the toolkit-agnostic `WindowHost` contract. Start
it on the process main thread, then open windows from any other thread — `open`
returns a live window, and the canonical `withWindow` composes session, window and
surface:

```kotlin
fun main() = runBlocking {
    val extension = Dawn4kWebGpuToolkitExtension()
    val host = GlfwWindowHost()
    launch(Dispatchers.Default) {
        withWindow(extension, host, WindowConfig(logicalWidth = 64, logicalHeight = 64)) { session, window, surface ->
            // frames: surface.acquireFrame()/withFrame
        }
        host.close()
    }
    host.serve()
}
```

`host.close()` stops the serve; the served thread shuts every remaining window
down before serving returns. A window's extent is zero until the platform lays it
out — await the first layout before measuring.

The full launcher repeats frames and observes `DawnWindowEvent.CloseRequested`.
A frame owns its view and acquired texture reference. Present at most once; do
not cache or close that view yourself. Failure or cancellation abandons the frame
and releases it. A zero-sized or unavailable target suspends presentation; a
surface timeout skips the frame. `window.resize(w, h)` requests logical content
coordinates, whereas `window.extent` and frame extents are physical pixels.

`withFrame` closes the frame when the block returns. A renderer that encodes
across several passes first calls `presentation.acquireFrame()`, which keeps the
frame open, then `presentation.present(frame)` and `presentation.releaseFrame(frame)`:

```kotlin
val frame = presentation.acquireFrame()
try {
    triangle.encodeShadowPass(frame.view)
    triangle.encodeMainPass(frame.view, frame.extent)
    presentation.present(frame)
} finally {
    presentation.releaseFrame(frame)
}
```

`releaseFrame` is idempotent, and a frame released without being presented is not
shown. A frame that is never released holds the surface, so the failure path must
release it too.

The persistent form is `DawnMainThreadLoop.run { main ->
openDawnWindow(mainThread = main) }`. Keep that loop alive until window shutdown
finishes. All concurrent toolkit windows must use the same `Owned` or `Borrowed`
GLFW runtime mode. Borrowed mode never terminates the caller's runtime.

## Existing native window or view

Use `DawnSurfaceTargets.metalLayer`, `.win32`, `.x11` or `.wayland`, supplying its
UI/platform owner, `StateFlow<DawnTargetState>` and native retention hooks. Typed
platform overloads are available where the platform types exist. The retention
hooks must retain real handles and acknowledge release; returning from `retire`
means Dawn no longer references that target. Make custom retirement hooks safe
to retry after an interrupted attempt.

`withDawnSurface(target) { gpu, presentation -> ... }` selects an adapter compatible
with that exact retained surface. The toolkit owns its Dawn surface and retained
lease, while the application owns the external host. `replaceTarget` keeps the
GPU when compatible. Its optional new presentation policy can require the
existing pipeline format. A failed replacement preserves the previous policy.
`detachTarget(generation)` ignores obsolete generation requests.

`presentationOptions` is the negotiation policy of `withDawnWindow`, and of
`replaceTarget(target, options)`: required formats, alpha modes and present modes
must be advertised by the target or configuration fails, otherwise the first
supported preferred entry wins. The toolkit translates it into its own
`PresentationPolicy`, negotiates once, and pins the result, so
`presentation.configuration` reports the format, alpha mode and present mode the
swap chain is actually configured with. The device descriptor and timeouts of
`sessionOptions` reach the presentation's own device as well. Without an
`extension` argument, the session opens on the extension its `sessionOptions`
describe: `config`, `execution` and `progressInterval` build it. With one, that
extension is the context the session runs on and its own configuration applies,
while the per-session options — timeouts, device descriptor and `adapterOptions`
— still apply to every session.

The full target protocol — generations, retention, acquisition suspension and
retirement — is listed in the lifecycle section. Native UI calls stay on the
supplied UI owner; GPU encoding stays in `session.run`. A session kept alive
through `openDawnSurface` (or `openDawnWindow`) rather than a scoped block runs
no admission of its own: every call that touches its device, queue or surface
belongs on `session.executionOwner`, the thread the toolkit pumps and encodes on.
Issued from another thread, such a call races Dawn's own work — on Metal it
aborts the process. `session.executionOwner` is otherwise borrowed, for advanced
platform integrations with their own admission protocol.

## Android, iOS and tvOS

Android provides `DawnSurfaceView`; iOS and tvOS provide `DawnMetalView`. Their
`target` publishes attachment generations, availability and physical dimensions.
`view.asToolkitTarget()` exposes it as a toolkit `SurfaceTarget`, so
`withSurface(view.asToolkitTarget()) { _, surface -> ... }` presents into the view
exactly like a desktop window: a size change or a destroyed surface publishes a
new generation and the toolkit follows it. The returned target only forwards the
view's state and never closes it.

Attach it with the same surface factory. Keep the rendering job and its resource
cleanup inside the GPU scope. When the view disappears, cancel/join rendering
asynchronously and `awaitRetirement()` before completing host destruction.
Never block the UI thread waiting for a GPU owner that needs that UI thread for
native release. Apple layer retention uses actual Core Foundation references;
Android retention uses a native-window reference independent of the Java wrapper.
The sample hosts demonstrate asynchronous view teardown.

## Lifecycle

`session.state` publishes a `StateFlow<SessionState>`; the states are distinct
values, so an observer always knows which phase a session is in.

| State | Meaning | Usable in this state |
| --- | --- | --- |
| `Ready` | Startup succeeded | `session.run`, presentation, shutdown |
| `ShuttingDown` | A shutdown attempt is in flight | Nothing new; admitted work finishes first |
| `ShutdownTimedOut` | The attempt exceeded `shutdownTimeout`; handles stay alive | `shutdown()` retry; cleanup continues |
| `Lost` | The device reported loss | Cleanup only; create a new session to restart |
| `Failed` | A fatal error or a failed shutdown attempt stopped the session | Cleanup only; create a new session to restart |
| `Closed` | Every native handle is closed | Nothing; final and idempotent |

Transitions: a shutdown attempt moves `Ready` → `ShuttingDown`, and a successful
attempt ends in `Closed`. A timed-out or failed attempt publishes
`ShutdownTimedOut` or `Failed` with the not-yet-closed handles still alive; the
application may
call `shutdown()` again, and background cleanup keeps retrying as well. Device
loss and fatal errors interrupt only a `Ready` session, cancel its admitted work
and never return it to `Ready`.

An external surface target follows its own protocol, and the toolkit touches its
native handles only inside it:

1. the target publishes `DawnTargetState(generation, extent, available)` with
   dimensions in physical pixels, using a fresh generation whenever the native
   handle changes identity;
2. `retain()` pins the handle into a lease; the toolkit re-checks the
   generation after the suspending `retain` and rolls the acquisition back on a
   mismatch;
3. capabilities are negotiated and the surface configured; zero extents or
   `available = false` suspend frame acquisition instead of failing it;
4. each `withFrame` acquires a texture, presents at most once and releases it;
5. `replaceTarget` swaps targets between frames, keeping the GPU when the
   replacement is compatible; `detachTarget(generation)` ignores stale
   generations;
6. `retire()` acknowledges that Dawn no longer references the handle; destroy the
   caller-owned host only after that acknowledgment.

## Progress, loss and shutdown

Managed execution owns one OS-thread-pinned dispatcher and event progression.
A caller-owned pinned dispatcher can be borrowed with `DawnExecutionOwner.borrow`.
`limitedParallelism(1)` alone does not pin an OS thread. Borrowed owners remain
caller-owned and must outlive native cleanup. Shutting a session down never
retires a borrowed owner: a retried startup or a reopened window opens its next
session on the same owner, which only its own `close()` retires.

For manual progression, supply `DawnExecutionMode.Manual(owner)`. The toolkit pumps
only while Dawn work is in flight — startup requests, any wait on a native callback,
teardown — and sleeps otherwise: nothing wakes the owner at rest. The application
drives the rest through `session.manualProgress`. Call `processEvents()` only on
that same owner, from exactly one driver, yielding between bounded iterations. A
device lost at rest is observed by the application's next `processEvents()` or its
next request.
Run that driver alongside suspended GPU work. Cancel/join the driver, call
`manualProgress.stop()`, then invoke shutdown outside `session.run`. A persistent
shutdown rejects an active manual driver; scoped helpers revoke it on scope exit.

Observe `session.state` (the lifecycle section lists every state) or `awaitLost()`.
Device loss and out-of-memory stop new
admissions and trigger cleanup; buffers and pipelines are not replayed. Cancel
and join application producers and close their resources inside the admitted GPU
scope, then create a new session deliberately if the application wants to restart.

Startup and shutdown attempt timeouts default to ten seconds. Startup covers
retention and capability negotiation, with rollback ownership retained even if
the caller cancels. A failed startup may additionally wait up to `shutdownTimeout`
for rollback. Native calls cannot be forcibly preempted. A shutdown timeout never
authorizes freeing handles that remain referenced: cleanup retries in the
background on the retained owner, and the application may retry `shutdown()`.
Primary errors keep cleanup errors as suppressed exceptions. Successful shutdown
is idempotent; an admitted block keeps running through its own shutdown call.

Each persistent window shutdown attempt is finite while its main loop runs. A
scoped GLFW main loop stays runnable until every full or partial window lease
retires, so its enclosing call can outlast an individual attempt's deadline.

## Run the examples

Desktop launchers allow 60 seconds for GPU startup, including software adapters.

```bash
./gradlew :dawn4k-toolkit-examples:runCompute
./gradlew :dawn4k-toolkit-examples:runTriangle
# Finite smoke run for an actual graphical host:
./gradlew :dawn4k-toolkit-examples:runTriangle -Ptoolkit.example.frames=60
./gradlew :dawn4k-toolkit-examples:runComputeDebugExecutableMacosArm64
./gradlew :dawn4k-toolkit-examples:runTriangleDebugExecutableMacosArm64
./gradlew :dawn4k-toolkit-examples-androidApp:installDebug
```

Native Linux uses the corresponding `LinuxX64` executable tasks. Android's sample
runs compute and displays the triangle. Open the examples' Apple Xcode project
and select the `ToolkitIOS` or `ToolkitTVOS` scheme; the shared Kotlin framework
is built by its build phase. The examples use public toolkit/backend APIs.

The core/surface libraries and Android sample require API 28 or newer, matching
the descriptor dependency.

## Publication checks

`./gradlew verifyToolkitPublication` publishes the five library modules locally
and checks that core/surface expose exactly nine Kotlin targets and GLFW three.

Native Apple variants embed static Dawn. Native Linux embeds the verified Dawn
ELF in its cinterop carrier, checks loading before bootstrap, and extracts it to
an anonymous memory file (or a temporary file when unavailable). The pinned
Linux runtime requires glibc 2.38 and libstdc++ with `GLIBCXX_3.4.32`; embedding
does not lower those runtime requirements. No repository path is needed at run
time. A macOS publication host must receive source-identified, checksum-verified
Linux Dawn/GLFW bundles; the publication workflow builds them on Ubuntu first.
Because those Linux archives can only be produced on (or supplied for) a Linux
x86_64 host, the `linuxX64` target is declared only there or when both
`dawn.nativeBundle.linuxX64` and `glfw.nativeBundle.linuxX64` point at verified
bundles. Gradle and IDE imports on any other host stay green without them; set
both properties (as CI does) to cross-build Linux variants locally.

`./gradlew verifyToolkitCoverage` checks the complete execution matrix from
portable `build/toolkit-coverage/**/summary.json` reports and their JUnit/log
evidence. `-Ptoolkit.coverage.dir=...` selects downloaded reports. A local subset
can be stated explicitly with `-Ptoolkit.coverage.require=module:target:presentation:gpu`;
the default and CI aggregation always require the full matrix. Missing adapters,
missing test cases, failed/skipped tests or absent execution markers fail the
check. The existing protected `build-and-test` job also requires this workflow.

## Validation coverage

Supported variants and executed GPU validation are different claims. Local proof
for this change (2026-10-15) includes macOS ARM64/JVM Metal, Linux x64 under
emulation with Vulkan llvmpipe and real X11/Wayland presentation, Android API 35
ARM64 instrumentation, and booted ARM64 iOS/tvOS simulators with Metal. The
particle demo also passed actual Android/iOS app control and restart scenarios.
Apple ARM64 device variants and the Intel iOS simulator were compiled locally;
that is not physical-device or Intel-simulator GPU execution. Windows JVM,
Linux ARM64 JVM and hardware-only device execution need their matching host
reports. Required GPU jobs must fail on missing adapters or skipped acceptance
suites; compilation never substitutes for execution.
