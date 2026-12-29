<div align="center">

<img src="assets/icons/keel-xr.svg" width="112" alt="keel-xr" />

# keel-xr

**Keel 的声明式 UI 与 XR 运行时**

一套 Kotlin Multiplatform 声明式 UI 模型 / 布局 / 主题 / DisplayList（KXDL）与多后端 XR 运行时：OpenVR / SteamVR 悬浮窗口、系统轮盘、3D 虚拟键盘与系统输入法、桌面主面板宿主，以及开发用 mock 运行时与桌面预览器。

中文 · [English](README.md)

[界面预览](#界面预览) · [模块](#模块) · [核心能力](#核心能力) · [构建与测试](#构建与测试) · [上游协议](#上游协议) · [第三方与许可](#第三方与许可) · [文档](#文档)

[![Kotlin](https://img.shields.io/badge/Kotlin-2.4.20-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Kotlin/Native](https://img.shields.io/badge/Kotlin%2FNative-mingwX64-7F52FF)](https://kotlinlang.org/docs/native-overview.html)
[![OpenVR](https://img.shields.io/badge/OpenVR-2.18.4-1B4F8A)](https://github.com/ValveSoftware/openvr)
[![License](https://img.shields.io/badge/License-MIT-3DA639)](LICENSE)

</div>

## 定位

`keel-xr` 是 [keel](https://gitee.com/lolosia/keel) 在 VR / XR 方向的公共运行时仓库，被 [keel-vrc](https://gitee.com/lolosia/keel-vrc) 的插件组复用：

- **UI 核心与桌面预览**：声明式节点树、约束布局、云母样式、主题预设、DisplayList 编码（KXDL），可在 JVM 桌面窗口、OpenVR 悬浮窗口与 Android 风格预览器中一致渲染。
- **VR 宿主**：`keel-plugin-xr-ui` 以 Keel 插件形式承载外部窗口、系统轮盘、窗口控件、主题与虚拟键盘 IME。
- **桌面宿主**：`keel-plugin-xr-desktop` 在桌面主面板中承载各业务插件提交的 KXDL 页面帧，并转发键鼠 / 方向键 / 文本输入。
- **OpenVR 原生层**：`keel-xr-openvr` 封装 OpenVR 会话、overlay、轮盘与输入事件；开发用 `ovr-mock-plugin` 提供无头 mock 运行时。

## 界面预览

> 以下图片由 `keel-xr-ui-preview` 的 JVM 预览器直接执行 DisplayList 生成，与 VR / 桌面后端渲染同源。

| 声明式 UI 画廊 | 组件库 × 尺寸 × 主题 |
| --- | --- |
| ![声明式 UI 画廊](assets/screenshots/ui-gallery.png) | ![组件库 × 尺寸 × 主题](assets/screenshots/components-themes.png) |
| 约束布局、云母卡片、按钮 / 输入 / 进度等基础控件 | 同一组件库在紧凑 / 宽屏、浅色云母 / VRC 暗色下的一致渲染 |

| 窗口外壳与设置 | 系统轮盘 |
| --- | --- |
| ![窗口外壳与设置](assets/screenshots/window-settings.png) | ![系统轮盘](assets/screenshots/system-wheel.png) |
| 标题栏、胶囊工具栏、DPI 与窗口设置弹窗 | 槽位扇区、中心提示与悬停高亮 |

| 虚拟键盘与 IME | 整屏候选词面板 |
| --- | --- |
| ![虚拟键盘与 IME](assets/screenshots/keyboard-ime.png) | ![整屏候选词面板](assets/screenshots/keyboard-candidates.png) |
| 传统五排布局、组合预编辑气泡与候选条 | 展开整屏候选面板，支持翻页与选词 |

## 模块

| 图标 | 模块 | 职责 |
| --- | --- | --- |
| <img src="assets/icons/keel-xr-ui.svg" width="28" alt="keel-xr-ui" /> | `keel-xr-ui` | KMP 声明式 UI 核心：`UiNode` / `UiScope` / `LayoutEngine` / `UiPainter` / `UiRuntime` / 主题预设 / 窗口管理（`WindowManager`、`WindowCompositor`、`WindowSettingsLayout`）/ 虚拟键盘弹窗 / DisplayList 编码；纯 Kotlin，无 Keel/OpenVR 依赖 |
| <img src="assets/icons/keel-xr.svg" width="28" alt="keel-xr-api" /> | `keel-xr-api` | 跨插件公共契约（KMP commonMain）：窗口声明与状态、轮盘声明、`DesktopHostProtocol`、`XrHostProtocol`、输入/焦点事件 |
| <img src="assets/icons/keel-xr-openvr.svg" width="28" alt="keel-xr-openvr" /> | `keel-xr-openvr` | C++17 + C ABI 的 OpenVR 原生引擎（`keel_xr_openvr.dll`）：overlay 会话、输入/指针、窗口合成与 3D surface |
| <img src="assets/icons/keel-xr.svg" width="28" alt="keel-plugin-xr-ui" /> | `keel-plugin-xr-ui` | VR 宿主插件：外部窗口注册与合成、系统轮盘、窗口设置与主题、虚拟键盘 Overlay、`keel_xr_ime_host.dll` 系统输入法宿主 |
| <img src="assets/icons/keel-xr-desktop.svg" width="28" alt="keel-plugin-xr-desktop" /> | `keel-plugin-xr-desktop` | 桌面主面板宿主插件：承载插件 `registerDesktopPage` 的 KXDL 页面，回传输入/键盘事件 |
| | `keel-plugin-xr-ui-api` | xr-ui 宿主插件对外 `@PublicApi` 契约（发布到 mavenLocal，供业务插件消费） |
| | `keel-xr-ui-preview` | JVM 桌面预览器：组件画廊、IME 演示与交互回归；同时构建系统输入法隐藏宿主 `keel_xr_ime_host.dll` |
| <img src="assets/icons/ovr-mock.svg" width="28" alt="ovr-mock" /> | `ovr-mock-plugin` | 开发调试用 OpenVR 模拟器（mock `openvr_api.dll` + 桌面预览窗口 + 键鼠虚拟手柄），仅开发启动加载，不进入发行产物 |
| | `keel-ui` / `keel-ui-ksp` | 自 keel 迁入的旧 `@UiApi` 运行时与 KSP 处理器（保持坐标兼容） |
| | `keel-plugin-webview` | 自 keel 迁入的 WebView2 面板壳，已标记 legacy，仅作旧 Compose wasmJs 画面过渡宿主，不再扩展新页面 |

## 核心能力

### 声明式 UI（keel-xr-ui）

- **基础与控件**：`Text` / `Row` / `Column` / `Box` / `Scroll` / `Button` / `TextField`（单行/多行、光标与选区、密码掩码）/ `Dropdown`（可滚动浮层）/ `Table`（表头、列权重、空态）/ `DatePicker`（日历浮层）/ `NavigationRail` / `Tabs` / `SegmentedControl` / `Spinner` / `AlertDialog` / `Snackbar` / `Progress` 等。
- **布局与文本**：约束布局、权重、对齐、裁剪、`UiTextMetrics` 宽度估算与视觉行切片（多行输入框换行/折行光标一致）。
- **主题**：`VrcColorSchemePresets`（蓝白云母、紫白云母、橙白云母、红白云母、黑白云母、VRC 暗色等），全局系统主题与单窗口主题均可在窗口设置中切换并持久化。
- **窗口系统**：`WindowManager` 提供窗口声明、世界/跟随姿态、DPI、逻辑尺寸、物理宽度、不透明度、曲面、LOD/分辨率、锁定与设置弹窗；`WindowCompositor` 合成标题栏、胶囊工具栏、DPI 竖条、缩放按钮与设置面板；`WindowStatePersistence` 按稳定 key 持久化。
- **虚拟键盘与 IME**：传统五排 / Android 风格布局、候选条与候选面板、符号/数字页、窗口控件模式（可拖动、缩放、DPI、移动/锁定）；`KeyboardImeBridge` 对接系统输入法隐藏宿主，支持中文组合、候选选词、翻页、提交与 Shift 中英切换。

### VR 与桌面集成

- **VR 悬浮窗口**：外部插件通过声明协议注册窗口并提交 KXDL 帧；宿主负责轮盘、窗口控件、焦点、拖动/缩放/DPI 与持久化。
- **系统输入法**：宿主自动物化并加载 `keel_xr_ime_host.dll`，在活动窗口输入框聚焦时接管系统 IME 焦点，把预编辑 / 候选 / 提交 / 按键事件路由回拥有者插件；失焦或关闭时取消组合并归还焦点。
- **系统轮盘**：各插件按槽位注册扇区（父项 + 子项），宿主统一渲染与分发 `WheelEvent`。
- **桌面主面板**：业务插件经 `KeelXrDesktopPlugin` 注册桌面页面帧；宿主侧原生窗口负责键鼠、方向键与字符输入转发。

## 构建与测试

需要 JDK 21、Visual Studio（C++ 桌面负载）+ CMake；Kotlin / Compose / keel 版本见 `gradle/libs.versions.toml`。Keel 工件需先从 sibling `../keel` 发布到 mavenLocal。

```powershell
# 运行 keel-xr-ui 单元测试（含控件、窗口设置、IME 键盘与主题测试）
.\gradlew.bat :keel-xr-ui:jvmTest

# 编译与发布 API / UI / 宿主插件到 mavenLocal
.\gradlew.bat :keel-xr-api:publishToMavenLocal :keel-xr-ui:publishToMavenLocal
.\gradlew.bat :keel-plugin-xr-ui:publishToMavenLocal :keel-plugin-xr-desktop:publishToMavenLocal

# OpenVR 原生引擎与开发用 mock 模拟器
.\gradlew.bat :keel-xr-openvr:nativeBuild :ovr-mock-plugin:native:nativeBuild
.\gradlew.bat :ovr-mock-plugin:keel-plugin-ovr-mock:keelPackage

# 系统输入法隐藏宿主（预览器与 VR 宿主共用）
.\gradlew.bat :keel-xr-ui-preview:imeNativeBuild

# 桌面预览器（组件画廊 / IME 演示）
.\gradlew.bat :keel-xr-ui-preview:run
```

`keel-plugin-xr-ui` 的 `copyNative` 会同时把 `keel_xr_openvr.dll` 与 `keel_xr_ime_host.dll` 复制进插件资源 `native/`，随 `.keel` 包下发并在运行时物化。

## 上游协议

- 插件间只依赖 `keel-xr-api` 与宿主 `@PublicApi` 契约；宿主与业务插件通过 Messenger 频道通信：
  - `keel-xr/window-frame`：拥有者提交 KXDL 窗口帧
  - `keel-xr/window-event`：宿主下发窗口生命周期/尺寸/关闭事件
  - `keel-xr/window-input`：宿主转发指针、字符、光标、组合/提交文本等输入事件
  - `keel-xr/window-text-input`：外部窗口拥有者上报文本输入焦点状态
  - `keel-xr/wheel-event`：系统轮盘槽位选中事件
- 原生边界（OpenVR / IME）通过 C ABI + 定长二进制结构传递，热路径不走 JSON；凭据与敏感内容不进入日志和仓库。

## 第三方与许可

- 第三方上游（如 OpenVR 头文件）统一通过 [tools/thirdparty/manifest.json](tools/thirdparty/manifest.json) 按固定版本 + SHA-256 拉取到 `.cache/thirdparty/`，不提交源码或预编译二进制；完整清单与许可证见 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)。
- `keel_xr_ime_host.dll` 为本仓库自有原生代码（IMM32 隐藏宿主），在构建期由 `keel-xr-ui-preview:imeNativeBuild` 编译。

## 文档

- [AGENTS.md](AGENTS.md)：仓库结构与硬约束
- [doc/keel-xr-ui-design.md](doc/keel-xr-ui-design.md)：声明式 UI 设计
- [doc/keel-xr-window-system-design.md](doc/keel-xr-window-system-design.md)：窗口系统与轮盘
- [doc/keel-xr-xr-keyboard-design.md](doc/keel-xr-xr-keyboard-design.md)：虚拟键盘设计
- [doc/keel-xr-ime-demo.md](doc/keel-xr-ime-demo.md)：IME 演示与原生输入法宿主
- [doc/路线图与待办.md](doc/路线图与待办.md)：路线图与待办

## License

[MIT](LICENSE) © 2026 洛洛希雅Lolosia
