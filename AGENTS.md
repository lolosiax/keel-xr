# AGENTS.md —— keel-xr 仓库约定

> 本仓库是 Keel 公共的声明式 UI 与 XR 运行时。写代码、改结构、加依赖之前先读本文件，再读参考工程 `E:\Dev\Kotlin\keel` 的 `AGENTS.md` 与 `doc/thirdparty-licensing.md`。
> 当前进度与设计见 [doc/keel-xr-ui-design.md](doc/keel-xr-ui-design.md)。

## 0. 仓库定位与边界

- 产品定位：**一套 UI 模型，多种运行时后端**。
  - 统一的 UI 运行时/编写方式放在 `keel-xr-ui`（Kotlin commonMain，纯 Kotlin，不依赖 Keel、OpenVR、Compose）。
  - OpenVR/SteamVR 只是首个 runtime backend（`keel-xr-openvr`）；后续 OpenXR/PICO/JVM 预览/mock 只新增「显示列表 + 输入事件」后端，不再造 RmlUi/Win32/Compose Desktop/WebView2 等第二套 UI 写法。
  - `keel-xr-openvr` 只做底层适配：OpenVR Overlay/位姿/输入事件/action 优先级、D3D11 + Direct2D/DirectWrite 执行 DisplayList、Mipmap、屏幕捕获/系统输入适配；**不写控件树/布局/焦点/滚动/IME 状态机**。
- 与 `keel` 关系：
  - 既有 `keel-ui`（`@UiApi`/`UiPage`/CBOR RPC/`KeelUiClient`/`UiRpcRouter`）、`keel-ui-ksp` 与通用 `keel-plugin-webview`（WebView2 壳插件）已从 `keel` 迁入本仓库；**保持 artifact 坐标（`moe.lolosia.keel:keel-ui`、`moe.lolosia.keel.toolchain:keel-ui-ksp`、`moe.lolosia.keel.plugins:keel-plugin-webview`）、包名、版本与 API 兼容**，不做顺带重命名；`keel` 侧改为从 Maven/Maven Local 消费这些工件。
  - 新 UI 核心使用独立名称 `keel-xr-ui`，避免与既有 `keel-ui`（RPC/契约运行时）冲突；两者长期保持兼容，页面/ViewModel 不重复实现两套。
  - `keel-template-ui` 等插件模板留在 `keel` 仓库；它消费本仓库发布的 `keel-ui` / `keel-ui-ksp` / `keel-plugin-webview` 工件，不把模板迁入本仓库。
- 与 `keel-vrc` 关系：`vrc-panel` / `vrc-translate` 等插件通过 `*-api`/Maven 工件消费本仓库；`vrc-panel` 负责业务面板与行为，通用窗口/渲染能力逐步迁到 `keel-xr-openvr`，同一进程只能有一个 OpenVR 初始化者。开发调试用 `ovr-mock-plugin` 也归属本仓库；`keel-vrc` 的 `keelPrepareRun` 通过 sibling `../keel-xr` 构建并加载它，不进入发行包。

## 1. 模块与命名

- `keel-xr-api/`：公共悬浮窗口/变换/输入模式/事件/参考物契约（KMP commonMain，纯 Kotlin，不依赖 OpenVR/Compose/Keel）；由 vrc-panel 通用 surface 描述与事件抽象而来，`wireName`/`cValue` 保持兼容；后续含双目渲染策略（Mono/Stereo）与背景采样 Provider 契约（`BackdropCapabilities`/`BackdropFrame`/状态事件）。
- `keel-xr-openvr/`：OpenVR 底层适配基础（C++17 + C ABI）：动态加载 `openvr_api.dll`、Overlay 会话/原生上下文、`ShowDashboard`、触觉、按手受限 Action Set 优先级（`action_priority.h`）；不包含 RmlUi/业务面板/控件逻辑，渲染器与输入泵后续在此之上铺设（渲染须从第一版预留双目 SBS 与背景采样适配，默认单目关闭）。
- `ovr-mock-plugin/`：开发调试用 OpenVR 运行时模拟器与测试引擎（mock `openvr_api.dll` + 3D 代理场景预览 + 键鼠虚拟手柄 + 本地 HTTP 调试接口），仅开发启动加载，不进入发行产物；`native/` 为 MSVC C++17 mock DLL，`keel-plugin-ovr-mock/` 为 Keel 调试插件；HTTP 接口支持截图、Overlay 鼠标注入、相机/Overlay/手柄位姿、Action 注入，详见 [doc/ovr-mock-test-engine.md](doc/ovr-mock-test-engine.md)。
- `keel-ui/`：从 `keel` 迁入的既有 UI 运行时（协议/RPC/WebView 桥，纯 Kotlin，不依赖 Compose），坐标与包名不变。
- `keel-ui-ksp/`：从 `keel` 迁入的既有 `@UiApi` KSP 生成器（JVM 工具链 21）。
- `keel-plugin-webview/`：从 `keel` 迁入的通用 WebView2 壳插件（mingwX64 插件 + `native/` C++ WebView2 外壳）；WebView2 SDK 通过 `tools/thirdparty/manifest.json` 的 `webview2` 条目拉取，不 vendor 头文件/二进制入库。
- `keel-xr-ui/`：新的声明式 UI 核心（纯 Kotlin commonMain：Theme 预设与种子派生、约束布局/对齐/Arrangement/weight、基础控件与增强控件 `Image`/`Icon`/`Tabs`/`SegmentedControl`/`NavigationRail`/`Rating`/`Spinner`/`Snackbar`/`AlertDialog`、`Modifier.clickable`、交互状态机与 `UiNavigator`、`DisplayList` 指令集与 `KXDL` 二进制编码（v1 兼容，v2 图片资源表与 op 8 图片指令，op 7 等宽文本）、`UiLint`、`window/` 窗口管理/持久化与 `wheel/`/`gizmo/`、示例 `gallery/WidgetGalleryScreen` 与 `gallery/ComponentGalleryScreen`）。图片节点统一复用上游 `moe.lolosia.keel:keel-image` 解码（PNG/JPEG/WebP/GIF、EXIF/缩放），结果按 RGBA8 进入 DisplayList 资源表。
- `keel-xr-ui-preview/`：JVM 预览/校验工具（Java2D 执行 DisplayList，导出多尺寸×多主题接触表、交互态图、控件示例与 lint；不进插件发行包）。
- `keel-xr-openvr/`：OpenVR 适配层与 C ABI（多窗口 Overlay、轮盘/3D Surface、`ui_engine.cpp` D3D11 + Direct2D/DirectWrite 执行 KXDL，含 op 7 等宽文本）。
- `keel-plugin-xr-ui/`：Keel 宿主插件（mingwX64）：动态加载 `keel_xr_openvr.dll`、显式 `KEEL_XR_RUNTIME=vr|mock`、轮询输入事件驱动页面并按 revision 提交 DisplayList；提供 `@PublicApi` 宿主桥接（外部窗口/轮盘/场景/设置/查询与控制），外部窗口用 `keel-xr-ui/window/` 的 `WindowPersistedState`/`WindowStatePersistence` 恢复与保存。
- `keel-xr-desktop/`（原生 DLL 位于 `keel-plugin-xr-desktop/native/`）：桌面运行时后端（Win32 + D2D1 `HwndRenderTarget` + DirectWrite 执行 KXDL，C ABI `keel_xr_desktop.h` 含剪贴板/打开链接/文件拖放/基本键盘输入）。
- `keel-plugin-xr-desktop/`：桌面主面板 Keel 宿主插件（mingwX64，manifest id `keel-xr-desktop`，发布坐标 `moe.lolosia.keel.plugins:keel-plugin-xr-desktop:0.3.0-SNAPSHOT@keel`）：左侧导航 + 内容区裁剪平移合成，插件通过 `DesktopHostProtocol`（`keel-xr/desktop-frame|desktop-input|desktop-page-event`）提交页面帧/接收输入，经 `@PublicApi` 注册/切换页面与调用桌面剪贴板/打开链接；原生 DLL 以资源 `resources/native/keel_xr_desktop.dll` 物化。
- `keel-xr-api/`：窗口/容器/事件/轮盘/3D Surface/桌面宿主协议（`DesktopPageDeclaration`/`DesktopInputEvent`/`DesktopPageEvent`/`DesktopHostProtocol`）/运行时契约。
- `keel-xr-ui-designer/`：独立 JVM 设计器（后续；不进插件发行包）。
- 未来后端：`keel-xr-openxr/`、`keel-xr-mock/` 等，只能实现 DisplayList/输入后端接口，不复制 UI 控件/布局逻辑。
- 下游 `@UiApi` 服务与 `keel-xr-ui` 页面同一插件内可直接作为 ViewModel 调用（同进程、无强制 RPC 桥），页面只负责把 ViewModel 状态映射为节点树/DisplayList。

## 2. 版本与依赖

- 版本来源与 `keel` 对齐；迁入的 `keel-ui` / `keel-ui-ksp` 继续跟随 `keelVersion`，其它模块可独立版本但需在 catalog 统一登记。
- 禁止在子模块写死依赖版本；新增依赖先改 catalog。`keel-xr-ui` 的图片解码依赖 catalog 的 `keel-image`（`moe.lolosia.keel:keel-image`，由上游 keel 发布，自带静态链接的 PNG/JPEG/WebP 编解码与纯 Kotlin GIF，不把第三方源码/二进制复制进本仓库）。
- **第三方依赖遵循 keel 规范**：上游源码、单头文件、预编译二进制一律不入库；统一登记到 `tools/thirdparty/manifest.json`（version/url/sha256/size/license/licenseFiles），由 `tools/thirdparty/fetch.ps1` 拉到 `.gitignore` 的 `.cache/thirdparty/<lib>/<version>/`，许可证文本放 `tools/thirdparty/licenses/`，根 `THIRD-PARTY-NOTICES.md` 逐项登记；CMake/Gradle 只读缓存。
- 许可门禁：MIT/BSD/ISC/Zlib/BSL/Apache-2.0/Public Domain/FTL 允许；LGPL 仅动态并附源码地址与可替换说明；GPL/AGPL/未知/无许可默认拒绝；最终产物带 `licenses/` 与通知。
- 参考工程 `keel` 的 `AGENTS.md`、`doc/abi-design.md`、`doc/thirdparty-licensing.md`；项目级/模块级 AGENTS 只能收紧，不能放宽 keel 规则（尤其禁止「随包第三方源码」「从别的工程拷贝头文件」）。

## 3. 安全与代码风格

- 不读写 VRChat 进程内存、不注入游戏进程、不读取/解密 VRCX 凭据。
- 凭据、cookie、token、真实 API key、内网地址不入库（包括代码默认值与配置示例）；示例用占位符。
- 热路径跨边界载荷用 Protobuf/CBOR 或原始字节，不用 JSON；大 `ByteArray` 不塞进 CBOR。
- 代码用 Kotlin 官方风格、4 空格缩进、中文注释与用户文案、不加 emoji；C/C++ 只做底层适配。
- 注释只解释为什么/约束/不变量；`@PublicApi` 生成物不入库、不手改；一个 `.kt` 一个顶层类型。
- 不调用 `ExitProcess`；`onDisable` 停止后台任务/原生引擎并有界退出；Kotlin 注释里不要出现 `/*`。

## 4. 文档

- 设计文档放 `doc/`，当前 UI 设计见 [doc/keel-xr-ui-design.md](doc/keel-xr-ui-design.md)（视觉语言“浅色云母”与体量预算见第 3 节，双目与背景采样见第 4 节，设计 Skill/JVM 预览/响应式见第 5 节），vrc-panel 能力盘点与预铺设记录见 [doc/vrc-panel-foundations.md](doc/vrc-panel-foundations.md)，路线图与交接待办见 [doc/路线图与待办.md](doc/路线图与待办.md)。
- 新页面/控件先过 JVM 接触表与 lint，再进 K/N 与真机；设计配方（`doc/keel-xr-ui-cookbook.md`）先于控件编写并持续更新。
- 项目记忆与已知坑后续建 `doc/项目记忆.md`；设计/实现变更同步更新。
