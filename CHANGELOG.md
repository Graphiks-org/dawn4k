# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

---

## [Unreleased]

### Added
- `DawnFeatureName`: the typed vocabulary of the shipped Dawn build's `0x50000+` feature names. `DawnAdapter.dawnFeatures`/`DawnDevice.dawnFeatures` report them unfiltered by the standard set, and `DawnAdapter.requestDevice(descriptor, dawnFeatures, deviceToggles)` negotiates them at device creation — failing cleanly, with a naming error, on features the adapter cannot provide. The vocabulary test anchors each code against the generated `webgpu.h` constants.
- `DawnToggles` and `DawnConfig.toggles`: Dawn toggle chains on the instance, adapter and device descriptors (`WGPUDawnTogglesDescriptor`), plus per-request `deviceToggles` on `DawnAdapter.requestDevice`. With `allow_unsafe_apis` the adapter now reports `DualSourceBlending`, `FramebufferFetch`, `DawnLoadResolveTexture`, `TransientAttachments`, `DawnAllowUndefinedLoadStoreOp` and `Unorm16TextureFormats` on Metal.
- `Dawn4kWebGpuToolkitExtension.dawnFeatures(session)`: the session device's negotiated Dawn-extended features, next to the existing dawn accessors.

### Removed
- The dawn4k-shaped compatibility surface of `dawn4k-webgpu-toolkit` is gone: `DawnToolkitInterop`, `DawnToolkitInteropJvm`, `ToolkitSessionView`, `ToolkitWindowView`, `ToolkitPresentationView` and `DawnSessionState` are deleted. The facade had no production callers and its window path was broken upstream. The canonical toolkit contract (`org.graphiks.webgpu:toolkit-*`) is the public API.

### Changed
- Published modules use the Kotlin archive publication format (`KotlinPublicationFormat.KOTLIN_ARCHIVE`): native platforms ship as one `.kar.xz` in each module's root publication instead of one klib per target (194 → 48 files, 204 → 87 MB for the three modules). JVM and Android artifacts are unchanged. Multiplatform consumers need Kotlin 2.5.0 or later to resolve them. `verifyToolkitPublication` requires the archives.
- `gradle-maven-publish-plugin` `0.36.0` → `0.37.0`: redundant checksum files (of `.asc` signatures, SHA-256 and SHA-512) are no longer published to Maven Central.
- CI runs the headless Wayland scene probe (`runComposeSceneWaylandProbe`) on Linux.
- Kotlin `2.4.20` → `2.5.0`, with the toolchain that goes with it: Compose Multiplatform `1.11.1` → `1.13.0`, Android Gradle Plugin `9.0.0` → `9.4.1` (`compileSdk` 37.1), Dokka `2.2.0` → `2.3.0`. Published artifacts now need Kotlin 2.5.0 or later for native (klib) consumers, and Kotlin 2.4 or later for JVM and Android consumers.
- `:dawn4k-demo`: the windowless Compose raster scene of the Wayland qualification probe follows Compose UI 1.13.0: recomposition is driven by a host-owned frame recomposer pumped from the scene's owner thread, and a frame is performed before measure and draw. Rendering, input and focus behavior are unchanged (`ParticleComposeSceneTest`).
- WebGPU dependencies `0.1.0-SNAPSHOT` → `0.1.0`, the first Maven Central release of the `org.graphiks.webgpu` contract artifacts (`api`, `descriptors`, `suite-*`, `toolkit-*`); the Graphiks snapshot repository is dropped from the settings.
- `withDawnWindow`/`withDawnSurface` blocks now receive the canonical toolkit `Session`, admitted on the session's GPU owner; the dawn-typed handles come from per-session accessors on `Dawn4kWebGpuToolkitExtension` (`dawnContext`, `dawnAdapter`, `dawnDevice`, `dawnQueue`, `createRenderTexture`), bound at startup and detached at shutdown. Keep one startup style per extension: interleaving raw `openSession` startups with `openDawnSession` is not supported.
- The toolkit contract artifacts (`toolkit-core`, `toolkit-surface`) are now `api` dependencies of the toolkit module: public signatures name `Session` and `SurfaceTarget`.

### Fixed
- Toggle chains no longer crash Dawn with two or more toggles per descriptor level: the native toggles field is `const char* const*` (a C array of 8-byte string pointers), but it was filled with 16-byte `WGPUStringView` structs, so Dawn read the first slot's `length` field as the second pointer and died in `strlen` (`ToggleNameToEnum`, SIGSEGV on adapter enumeration). The mapper now builds a pointer array over arena-allocated NUL-terminated strings (`allocateFrom` + `bufferOfAddresses`); `DawnTogglesGpuTest.multipleTogglesPerLevelReachTheDescriptors` covers two toggles at instance, adapter and device level.

### Added
- `openDawnSession(extension, ...)` opens a session with the dawn binding that the accessors resolve, and `GlfwWindowHost.serve()` implements the toolkit-agnostic `WindowHost` contract on the process main thread: `open` returns a live window and the canonical `withWindow(extension, host, ...)` works on desktop.

### Fixed
- `GlfwWindowHost.open` no longer destroys the window it just opened: the served loop keeps registered windows alive until an explicit stop, so opening through the host and presenting afterwards works (the upstream break behind `GLFW main loop is stopped`).

### Fixed
- `Dawn4kToolkitInstance.close()` now marshals its teardown onto the execution owner instead of assuming the caller already did: a close from any other thread could race the event-loop pump's `processEvents()` iteration and fail with `cannot close during processEvents()` (seen on loaded CI runners). A second `close()` is now a no-op rather than racing the first.

### Changed
- dawn4k itself joins the `org.graphiks.webgpu` Maven group: the published coordinates are now `org.graphiks.webgpu:dawn4k`, `:dawn4k-native` and `:dawn4k-webgpu-toolkit`. Artifact ids keep their `dawn4k-` prefix (unlike WebGPU's own stripped names) so the Dawn-backed modules stay identifiable inside the WebGPU family; consumer dependency strings must add the `webgpu` segment.
- CI: the Apple toolkit GPU suites share one macOS runner with the device-compile and publication checks staggered behind it, staying within the runner pool's variable capacity; Android qualification no longer waits for them, native-heavy macOS jobs cache `~/.konan`, and superseded pull-request runs are cancelled.
- WebGPU dependencies moved to the current `org.graphiks.webgpu` Maven group (`api`, `descriptors`, `toolkit-*`, `suite-*`), matching WebGPU #152; the legacy `org.graphiks` group coordinates are gone, which also removes the duplicate webgpu-api klib/AAR on native and Android classpaths.
- kffi `1.0.0-SNAPSHOT` → `0.1.0`, the first Maven Central release: the artifacts now live under the `org.graphiks.kffi` group (`kffi`, `objc-jvm`, `win32-jvm`, `x11-jvm`), so the kffi filters are dropped from the snapshot repository.
- Dawn prebuilt archives re-pinned `v8077.0.0` → `v8077.0.1` (same `chromium/8077` revision `5310283…`): the patched Metal backend only calls `setDepthClipMode` when a pipeline requires clamping, so Metal API Validation no longer aborts iOS/tvOS simulator launches (dawn-packer patch mirroring upstream google/dawn#66; verified by launching the sample app with the validation layer forced).
- Published acid-suite dependencies and execution moved out of the binding into a dedicated desktop validation module; binding-specific tests remain in `:dawn4k`.
- The Linux demo uses published `kffi-x11` bindings and generated X11 event/window layouts instead of handwritten Xlib downcalls and ABI offsets.
- Kotlin 2.4.0 → 2.4.10
- Gradle 9.5.0 → 9.6.1 → 9.8.0
- Added blocking pull request policy checks aligned with `CONTRIBUTING.md`.
- The template `shared` module is replaced by `:dawn4k-native`.
- Renamed the generated bindings package from `org.graphiks.dawn4k.raw` to `org.graphiks.dawn4k.native`.

### Added
- Optional `dawn4k-webgpu-toolkit` module (`org.graphiks.webgpu:dawn4k-webgpu-toolkit`): Dawn (WebGPU) extension providing managed GPU sessions, native surface presentation and desktop GLFW window hosting for the Graphiks toolkit, with contract coverage from the toolkit TCK.
- Strict toolkit publication/coverage checks and platform CI for JVM macOS/Windows/Linux x64/ARM64, Native macOS/Linux X11 and Wayland, Android Vulkan, and ARM64/Intel Apple simulators. Physical iOS/tvOS device compilation is reported separately from GPU execution.
- Unpublished `:dawn4k-acid-tests` module running the complete Graphiks foundation registry on JVM, macOS ARM64 and Linux x64, with isolated GPU cases, per-case JSON reports and CI integration. Usage and result interpretation are documented in `docs/docs/acid-tests-verification.md` and its French translation.
- Android Vulkan and iOS Metal demo applications sharing the adaptive Compose UI, native surface ownership, lifecycle controls and mobile tests.
- Compose controls above the Metal particle demo: pause/resume, reset and GPU-limited particle counts, with a draggable title strip and close button for the transparent undecorated window.
- `:dawn4k-demo`: macOS desktop demo (Compose Desktop) rendering the `suite-demos` `ParticleScene` through the `:dawn4k` backend — a real window over a Dawn Metal surface, with the surface living inside the demo module and `:dawn4k` exposing only minimal platform-integrator accessors (`DawnContext.nativeBridge()`, `DawnDevice.nativeHandle()`, `DawnAdapter.nativeHandle()`).
- `dawn4k-native`: Dawn (WebGPU) desktop, Android, iOS and tvOS bindings generated by kextract (JVM, Android arm64-v8a/x86_64, iOS/tvOS arm64/simulator, macOS ARM64, Linux x64).
- `:dawn4k`: WebGPU backend implementing the published Graphiks contract over generated Dawn bindings, with caller-owned threading, explicit `DawnContext.processEvents()` progression, `hasPendingOperations()`, and resource-owning wrappers with registry-backed teardown. The contract includes typed usage masks, partial required limits, stable nullable descriptor slots and shared cancellable `GPUDevice.awaitLost()` observation. Context closure requires settled operations and closed children; device teardown is explicitly progressed. Shared-device concurrency opts into `DawnConfig.implicitDeviceSynchronization` (default `false`), requesting Dawn's native synchronization feature. Independent-encoder/readback and OS-thread-local error-scope witnesses execute on JVM and Kotlin/Native; no speedup is claimed. Covers the full `:dawn4k-native` Kotlin target matrix: JVM/macOS ARM64 Metal and Android Vulkan tested; Linux x64, iOS and tvOS compiled, with runtime validation requiring appropriate hosts/devices. Borrowed mapped ranges use the upstream `ArrayBuffer.wrap(address, size)` of `webgpu-api` (Graphiks-org/WebGPU#135); JVM/Android share monitor actuals.
- KMP project template (Android, iOS, Desktop)
- Clean Architecture / DDD
- Maven Central publishing via Vanniktech
- Multilingual docs (EN/FR) MkDocs + Dokka
- GitHub templates (issues, PR)
- Code of Conduct, CONTRIBUTING, SECURITY, SUPPORT, CHANGELOG

### Removed
- Legacy `dawn4k-toolkit-core`, `dawn4k-toolkit-surface` and `dawn4k-toolkit-glfw` modules, folded into `dawn4k-webgpu-toolkit`.
- Template `shared` module (sample Android/iOS/desktop layers).
- `:native-smoke` module; functional validation is delegated to the shared acid test suite.
- Standalone Maven coordinate consumer verification: `scripts/verify-toolkit-consumers.py`, `scripts/run-toolkit-consumer-artifacts.py`, the `toolkit-published-consumers` CI artifact and the `published-linux` job. Publication keeps `verifyToolkitPublication` and the platform GPU coverage.

### Changed
- Replaced the Dokka GFM and Python post-processing pipeline with Dokka for Material for MkDocs.

### Fixed
- Windows CI no longer rejects the Linux Dawn carrier bundle: the generator identity is now computed over line-ending-normalized script bytes (a Windows `autocrlf` checkout hashed differently than the Linux-built bundle), and `.gitattributes` pins `*.py`/`*.sh`/`gradlew` to LF so every host checks out identical bytes.
- Gradle and IDE imports no longer fail on hosts that cannot produce the Linux Dawn carrier and GLFW archives: the `linuxX64` target is now declared only on Linux x86_64 hosts or when both verified `dawn.nativeBundle.linuxX64` and `glfw.nativeBundle.linuxX64` bundles are supplied, mirroring the CI flow and `wayland.targets`. Unchanged elsewhere: Linux hosts and bundle-provided builds keep the full target.
- Native publication embeds Dawn and GLFW archives with relocatable linker metadata; Linux packages the verified Dawn shared runtime through a typed, thread-safe carrier instead of checkout-specific runtime paths. JVM resources include the Windows Dawn runtime, and Android surface JNI ships consumer keep rules for minified apps.
- Buffer mapped views use absolute offsets, default to the remaining buffer size and reject overlapping views synchronously; timestamp query sets require the feature to be enabled on the device without producing a validation-scope error.
- Blank Compose/Metal demo window, fixed-size surface rendering and animation stalls during mouse dragging; native UI work now runs on AppKit in common run-loop modes with explicit resource cleanup.
- Default snapshot publication version when no workflow version is provided.
- Maven Central publication: `:dawn4k` and `:dawn4k-native` now apply the publication convention with `org.graphiks` coordinates and Graphiks POM metadata, the workflow publishes from a macOS runner so Apple variants are built (they cannot be cross-compiled on Linux), and the Gradle task selector matches the publishing subprojects instead of the root project.
- A borrowed `DawnExecutionOwner` survives its instances. `Dawn4kToolkitInstance.close()` marked it closed together with a dedicated one, so a retried startup or a second session on the same borrowed owner failed with `execution owner is closed` — in the kool integration the fallback device request that follows a rejected one could never open. Only a dedicated owner is retired with its instance now.
- `DawnSessionOptions` reach the session. `config`, `execution` and `progressInterval` build the extension that `openDawnSurface`, `withDawnSurface`, `openDawnWindow` and `withDawnWindow` open when the caller supplies none: `config` was ignored everywhere and `execution` only by `openDawnSurface`, so a requested backend, toggle chain or `implicitDeviceSynchronization` silently stayed at the default. `adapterOptions` reach the adapter request ahead of the toolkit's hints, which cannot choose a feature level; `openDawnSession` rejects hints and adapter options together instead of dropping the hints. `Dawn4kWebGpuToolkitExtension` gains `progressInterval` — source-compatible, binary-incompatible for compiled consumers, which recompile.
- The particle demo's session controller rendered from `Dispatchers.Default`: its admitted loop and its target retirement issued Dawn calls from worker threads while the execution owner pumped and encoded on the same device — an unsynchronized race inside Dawn. On Metal it aborted the process roughly one run in three (`Buffer::Initialize` locally, the `encodeSignalEvent:value: with uncommitted encoder` assertion on CI, in the demo's own JVM suite; master was red on it). Both now run on the session's execution owner, as a `withDawnSurface` block does.

### Changed
- A `Manual` progression session pumps Dawn events only while work is in flight — startup requests, any wait on a native callback, teardown — and sleeps otherwise, so nothing wakes the owner thread at rest; `Managed` keeps its continuous pump. A device lost at rest is observed by the application's next `processEvents()` or its next request. Before, the `Manual` instance ran the same continuous pump as `Managed` for the whole life of the session (PR #18 kept it to let bootstrap and teardown settle), so the mode brought no rest and the application's `processEvents()` was superfluous.

### Added
- `DawnContext.setPendingWorkListener(listener)`: the context reports work that only `processEvents()` can settle — a request awaiting its native callback, a device teardown, a rejected device — which is how the toolkit pumps `Manual` sessions on demand.

### Removed
- `DawnManualProgress`, a public class the toolkit never constructed: the Manual handle is the toolkit contract's `Session.manualProgress`.

### Built with
- Kotlin 2.4.10, Gradle 9.8.0, AGP 9.0.0
- Koin 4.0.0, Ktor 3.0.3, Compose Multiplatform 1.11.1
