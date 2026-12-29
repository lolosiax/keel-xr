<div align="center">

<img src="assets/icons/keel-xr.svg" width="112" alt="keel-xr" />

# keel-xr

**Declarative UI and XR runtime for Keel**

A Kotlin Multiplatform suite of declarative UI model / layout / theme / DisplayList (KXDL) plus a multi-backend XR runtime: OpenVR / SteamVR overlay windows, system wheel menus, 3D virtual keyboard with system IME, desktop main-panel host, and a development mock runtime and desktop previewer.

[中文](README.zh.md) · English

[Modules](#modules) · [Core Capabilities](#core-capabilities) · [Build & Test](#build--test) · [Host Protocol](#host-protocol) · [Third-party & License](#third-party--license) · [Documentation](#documentation)

[![Kotlin](https://img.shields.io/badge/Kotlin-2.4.20-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Kotlin/Native](https://img.shields.io/badge/Kotlin%2FNative-mingwX64-7F52FF)](https://kotlinlang.org/docs/native-overview.html)
[![OpenVR](https://img.shields.io/badge/OpenVR-2.18.4-1B4F8A)](https://github.com/ValveSoftware/openvr)
[![License](https://img.shields.io/badge/License-MIT-3DA639)](LICENSE)

</div>

## Positioning

`keel-xr` is the shared runtime repository of [keel](https://gitee.com/lolosia/keel) for the VR / XR direction, reused by the [keel-vrc](https://gitee.com/lolosia/keel-vrc) plugin suite:

- **UI core and desktop preview**: declarative node tree, constraint layout, Mica-style surfaces, theme presets and DisplayList encoding (KXDL), rendered consistently across JVM desktop windows, OpenVR overlay windows and an Android-style previewer.
- **VR host**: `keel-plugin-xr-ui` ships as a Keel plugin hosting external windows, the system wheel, window chrome, themes and the virtual keyboard IME.
- **Desktop host**: `keel-plugin-xr-desktop` hosts KXDL page frames submitted by business plugins in the desktop main panel, and forwards keyboard / mouse, arrow keys and text input.
- **OpenVR native layer**: `keel-xr-openvr` wraps the OpenVR session, overlays, wheel and input events; the development `ovr-mock-plugin` provides a headless mock runtime.

## Modules

| Icon | Module | Responsibility |
| --- | --- | --- |
| <img src="assets/icons/keel-xr-ui.svg" width="28" alt="keel-xr-ui" /> | `keel-xr-ui` | KMP declarative UI core: `UiNode` / `UiScope` / `LayoutEngine` / `UiPainter` / `UiRuntime` / theme presets / window management (`WindowManager`, `WindowCompositor`, `WindowSettingsLayout`) / virtual keyboard popup / DisplayList encoding; pure Kotlin, no Keel or OpenVR dependency |
| <img src="assets/icons/keel-xr.svg" width="28" alt="keel-xr-api" /> | `keel-xr-api` | Cross-plugin contracts (KMP commonMain): window declaration and state, wheel declaration, `DesktopHostProtocol`, `XrHostProtocol`, input and focus events |
| <img src="assets/icons/keel-xr-openvr.svg" width="28" alt="keel-xr-openvr" /> | `keel-xr-openvr` | C++17 + C ABI OpenVR native engine (`keel_xr_openvr.dll`): overlay session, input / pointers, window compositing and 3D surfaces |
| <img src="assets/icons/keel-xr.svg" width="28" alt="keel-plugin-xr-ui" /> | `keel-plugin-xr-ui` | VR host plugin: external window registration and compositing, system wheel, window settings and themes, virtual keyboard overlay, `keel_xr_ime_host.dll` system IME host |
| <img src="assets/icons/keel-xr-desktop.svg" width="28" alt="keel-plugin-xr-desktop" /> | `keel-plugin-xr-desktop` | Desktop main-panel host plugin: hosts KXDL page frames registered via `registerDesktopPage` and sends back input / keyboard events |
| | `keel-plugin-xr-ui-api` | Public `@PublicApi` contracts of the xr-ui host plugin (published to mavenLocal for business plugins) |
| | `keel-xr-ui-preview` | JVM desktop previewer: widget gallery, IME demo and interaction regression; also builds the system IME hidden host `keel_xr_ime_host.dll` |
| <img src="assets/icons/ovr-mock.svg" width="28" alt="ovr-mock" /> | `ovr-mock-plugin` | Development OpenVR simulator (mock `openvr_api.dll` + desktop preview window + keyboard/mouse virtual controllers); loaded only during development runs, never shipped in release artifacts |
| | `keel-ui` / `keel-ui-ksp` | Legacy `@UiApi` runtime and KSP processor migrated from keel (coordinates kept compatible) |
| | `keel-plugin-webview` | WebView2 panel shell migrated from keel, marked legacy; only a transitional host for the old Compose wasmJs UI, no new pages |

## Core Capabilities

### Declarative UI (keel-xr-ui)

- **Primitives and controls**: `Text` / `Row` / `Column` / `Box` / `Scroll` / `Button` / `TextField` (single-line and multi-line, caret and selection, password masking) / `Dropdown` (scrollable popup) / `Table` (header, column weights, empty state) / `DatePicker` (calendar popup) / `NavigationRail` / `Tabs` / `SegmentedControl` / `Spinner` / `AlertDialog` / `Snackbar` / `Progress`, etc.
- **Layout and text**: constraint layout, weights, alignment, clipping, `UiTextMetrics` width estimation and visual line slicing (consistent wrapping and caret behavior in multi-line inputs).
- **Themes**: `VrcColorSchemePresets` (blue, purple, orange, red, black Mica and VRC dark, etc.); both the global system theme and per-window themes can be switched and persisted in window settings.
- **Window system**: `WindowManager` manages window declaration, world / follow poses, DPI, logical size, physical width, opacity, curvature, LOD / resolution, lock and the settings popup; `WindowCompositor` composes title bar, capsule toolbar, DPI slider, resize handle and settings panel; `WindowStatePersistence` persists state by stable key.
- **Virtual keyboard and IME**: traditional five-row / Android-style layouts, candidate strip and candidate panel, symbol and number pages, window-chrome mode (drag, resize, DPI, move / lock); `KeyboardImeBridge` connects to the hidden system IME host, supporting Chinese composition, candidate selection, paging, commit and Shift toggling between Chinese and English.

### VR and desktop integration

- **VR overlay windows**: external plugins register windows via the declaration protocol and submit KXDL frames; the host owns the wheel, window chrome, focus, drag / resize / DPI and persistence.
- **System IME**: the host materializes and loads `keel_xr_ime_host.dll`, takes over system IME focus when an input in an active window is focused, and routes preedit / candidates / commits / key events back to the owning plugin; composition is cancelled and focus returned on blur or close.
- **System wheel**: plugins register sectors (parent and children) by slot; the host renders and dispatches `WheelEvent`.
- **Desktop main panel**: business plugins register desktop page frames via `KeelXrDesktopPlugin`; the host's native window forwards keyboard / mouse, arrow keys and character input.

## Build & Test

Requires JDK 21, Visual Studio (C++ desktop workload) and CMake; Kotlin / Compose / keel versions live in `gradle/libs.versions.toml`. Keel artifacts must first be published to mavenLocal from the sibling `../keel` repository.

```powershell
# Run keel-xr-ui unit tests (controls, window settings, IME keyboard and themes)
.\gradlew.bat :keel-xr-ui:jvmTest

# Compile and publish API / UI / host plugins to mavenLocal
.\gradlew.bat :keel-xr-api:publishToMavenLocal :keel-xr-ui:publishToMavenLocal
.\gradlew.bat :keel-plugin-xr-ui:publishToMavenLocal :keel-plugin-xr-desktop:publishToMavenLocal

# OpenVR native engine and development mock simulator
.\gradlew.bat :keel-xr-openvr:nativeBuild :ovr-mock-plugin:native:nativeBuild
.\gradlew.bat :ovr-mock-plugin:keel-plugin-ovr-mock:keelPackage

# System IME hidden host (shared by the previewer and the VR host)
.\gradlew.bat :keel-xr-ui-preview:imeNativeBuild

# Desktop previewer (widget gallery / IME demo)
.\gradlew.bat :keel-xr-ui-preview:run
```

`copyNative` in `keel-plugin-xr-ui` copies both `keel_xr_openvr.dll` and `keel_xr_ime_host.dll` into the plugin resource `native/` directory, so they are shipped inside the `.keel` package and materialized at runtime.

## Host Protocol

- Plugins only depend on `keel-xr-api` and host `@PublicApi` contracts; the host and business plugins communicate over Messenger channels:
  - `keel-xr/window-frame`: owners submit KXDL window frames
  - `keel-xr/window-event`: the host delivers window lifecycle / size / close events
  - `keel-xr/window-input`: the host forwards pointer, character, caret, composition and commit text input events
  - `keel-xr/window-text-input`: external window owners report text input focus state
  - `keel-xr/wheel-event`: system wheel slot selection events
- Native boundaries (OpenVR / IME) use C ABI with fixed-size binary structures; hot paths never use JSON; credentials and sensitive content never enter logs or the repository.

## Third-party & License

- Third-party upstreams (such as OpenVR headers) are fetched at a pinned version with SHA-256 into `.cache/thirdparty/` via [tools/thirdparty/manifest.json](tools/thirdparty/manifest.json); no source or prebuilt binaries are committed. See [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) for the full list and licenses.
- `keel_xr_ime_host.dll` is our own native code (IMM32 hidden host), compiled at build time by `keel-xr-ui-preview:imeNativeBuild`.

## Documentation

- [AGENTS.md](AGENTS.md): repository layout and hard constraints
- [doc/keel-xr-ui-design.md](doc/keel-xr-ui-design.md): declarative UI design
- [doc/keel-xr-window-system-design.md](doc/keel-xr-window-system-design.md): window system and wheel
- [doc/keel-xr-xr-keyboard-design.md](doc/keel-xr-xr-keyboard-design.md): virtual keyboard design
- [doc/keel-xr-ime-demo.md](doc/keel-xr-ime-demo.md): IME demo and native IME host
- [doc/路线图与待办.md](doc/路线图与待办.md): roadmap and TODOs

## License

[MIT](LICENSE) © 2026 洛洛希雅Lolosia
