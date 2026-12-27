# AGENTS.md —— keel-xr 仓库约定

> 本仓库是 Keel 公共的声明式 UI 与 XR 运行时。写代码、改结构、加依赖之前先读本文件，再读参考工程 `E:\Dev\Kotlin\keel` 的 `AGENTS.md` 与 `doc/thirdparty-licensing.md`。
> 当前进度与设计见 [doc/keel-xr-ui-design.md](doc/keel-xr-ui-design.md)。

## 0. 仓库定位与边界

- 产品定位：**一套 UI 模型，多种运行时后端**。
  - 统一的 UI 运行时/编写方式放在 `keel-xr-ui`（Kotlin commonMain，纯 Kotlin，不依赖 Keel、OpenVR、Compose）。
  - OpenVR/SteamVR 只是首个 runtime backend（`keel-xr-openvr`）；后续 OpenXR/PICO/JVM 预览/mock 只新增「显示列表 + 输入事件」后端，不再造 RmlUi/Win32/Compose Desktop/WebView2 等第二套 UI 写法。
  - `keel-xr-openvr` 只做底层适配：OpenVR Overlay/位姿/输入事件/action 优先级、D3D11 + Direct2D/DirectWrite 执行 DisplayList、Mipmap、屏幕捕获/系统输入适配；**不写控件树/布局/焦点/滚动/IME 状态机**。
- 与 `keel` 关系：
  - 现有 `keel:keel-ui`（`@UiApi`/`UiPage`/CBOR RPC/`KeelUiClient`/`UiRpcRouter`）与 `keel-ui-ksp` 是既有 UI 契约/传输运行时，拟迁入本仓库；迁入时**保持 artifact 坐标（`moe.lolosia.keel:keel-ui`、`keel-ui-ksp`）、包名、版本与 API 兼容**，不做顺带重命名。
  - 新 UI 核心使用独立名称 `keel-xr-ui`，避免与既有 `keel-ui`（RPC/契约运行时）冲突；两者长期保持兼容，页面/ViewModel 不重复实现两套。
  - `keel-plugin-webview`、`keel-template-ui` 等宿主/插件模板留在 `keel` 仓库；它们消费 `keel-ui` 工件，不把宿主逻辑搬进本仓库。
- 与 `keel-vrc` 关系：`vrc-panel` / `vrc-translate` 等插件通过 `*-api`/Maven 工件消费本仓库；`vrc-panel` 负责业务面板与行为，通用窗口/渲染能力逐步迁到 `keel-xr-openvr`，同一进程只能有一个 OpenVR 初始化者。开发调试用 `ovr-mock-plugin` 也归属本仓库；`keel-vrc` 的 `keelPrepareRun` 通过 sibling `../keel-xr` 构建并加载它，不进入发行包。

## 1. 模块与命名

- `ovr-mock-plugin/`：开发调试用 OpenVR 运行时模拟器（mock `openvr_api.dll` + 键鼠虚拟手柄），仅开发启动加载，不进入发行产物；`native/` 为 MSVC C++17 mock DLL，`keel-plugin-ovr-mock/` 为 Keel 调试插件。
- `keel-ui/`：从 `keel` 迁入的既有 UI 运行时，坐标与包名不变。
- `keel-ui-ksp/`：从 `keel` 迁入的既有 `@UiApi` KSP。
- `keel-xr-ui/`：新的声明式 UI 核心（Runtime/Layout/Widgets/Theme/Input/DisplayList/XML+MVVM IR/环境槽位）。
- `keel-xr-ui-designer/`：独立 JVM 设计器（后续；不进插件发行包）。
- `keel-xr-api/`：窗口/容器/事件/运行时契约。
- `keel-xr-openvr/`：OpenVR/D3D11/D2D 适配层与 C ABI。
- 未来后端：`keel-xr-openxr/`、`keel-xr-mock/` 等，只能实现 DisplayList/输入后端接口，不复制 UI 控件/布局逻辑。

## 2. 版本与依赖

- 版本来源与 `keel` 对齐；迁入的 `keel-ui` / `keel-ui-ksp` 继续跟随 `keelVersion`，其它模块可独立版本但需在 catalog 统一登记。
- 禁止在子模块写死依赖版本；新增依赖先改 catalog。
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

- 设计文档放 `doc/`，当前 UI 设计见 [doc/keel-xr-ui-design.md](doc/keel-xr-ui-design.md)。
- 项目记忆与已知坑后续建 `doc/项目记忆.md`；设计/实现变更同步更新。
