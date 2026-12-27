# EasyVROverlayUIEngine 与 keel-xr-ui 调研及设计方案

> 状态：调研与方案稿（待评审，尚未实施）
> 日期：2026-12-27
> 调研对象：https://github.com/lizhirui/EasyVROverlayUIEngine （`master` @ `8fb3debfadfe3168dd8b92246312b5dc81659cfc`，2026-11-29）
> 关联：`vrc-panel`（OpenVR 悬浮 UI / RmlUi / WebView 镜像 / 轮盘 / 通用 surface）、本仓库 `keel-xr-ui` Kotlin UI 框架
> 仓库定位：`keel-xr` 是公共 declarative UI 与 XR 运行时仓库；SteamVR/OpenVR 只是首个 runtime backend，后续可扩展 OpenXR/其他空间运行时。现有 `keel:keel-ui`（`@UiApi` / RPC 契约运行时）保持坐标与 API 兼容，后续迁入本仓库统一维护。

## 0. 结论摘要

| 问题 | 结论 |
| --- | --- |
| EasyVROverlayUIEngine 有没有可参考的 | 有，且多处直接命中 `vrc-panel` 当前痛点。价值最高的是**按手限制的 SteamVR Action Set 优先级**（`ulRestrictedToDevice` + `nPriority = k_nActionSetOverlayGlobalPriorityMax`），可参考解决「左 X 轮盘与 VRChat 按键冲突、需要用户手动解绑」；其次是 Overlay 纹理 Mipmap 链、命中圆点/激光束/曲面与参考物体系、当前窗口与输入路由状态机、IME/layout 独立 Provider 设计、完整窗口/控件/桌面/文件/屏幕能力清单 |
| 能否在 ABI 上强行兼容/吸收 | **不吸收其 C++ 源码、不写 C++ 窗口系统**。其 SDK 是 MSVC C++20 且无 C ABI，本身就不适合 K/N；整体移植十万行 C++ 控件库/Engine 会让维护、编译、调试、日志堆栈全部失控。改为参考其能力与行为规格，在 Kotlin 侧建 `keel-xr-ui` 声明式 UI 框架（Compose/JVM/JavaFX 风格抽象），C++ 只留渲染/OpenVR/输入/捕获等极薄适配层；EasyVRUI 的按手优先级、Mipmap、激光/命中、参考物、IME 状态机等按概念在 Kotlin 重写 |
| 推荐路线 | **Kotlin-first 自建 `keel-xr-ui` 窗口系统 + 极薄 C++ 适配层**：`keel-xr-ui` 用 Kotlin 实现 Compose 风格窗口/控件/布局/事件/焦点/IME/动画/窗口管理与锚点；`vrcp_engine` 仅扩展 DisplayList（D2D/DirectWrite）渲染、文本测量、OpenVR Overlay 与输入事件转发；按概念补齐 EasyVRUI 已证明的机制与桌面/文件/屏幕/键盘能力；同时提供 Kotlin DSL、XML/MVVM 与可视化设计器三种编写/设计入口；现有 RmlUi/FreeType 在 `keel-xr-ui` 验收后从第三方清单移除 |

---

## 1. 调研方式与约束

- EasyVROverlayUIEngine 仓库已克隆到本机临时目录做源码级阅读（因带 Rime 词典等大体积第三方依赖，使用 blobless + sparse 只检出 `docs/`、`engine/src/`、`engine/actions/`、`sdk/`）。
- EasyVROverlayUIEngine 根目录**没有 `LICENSE` / `COPYING` 文件**：仅 `.gitignore`、`app/`、`build.bat`、`docs/`、`engine/`、`install.bat`、`readme.md`、`sdk/`。在拿到明确授权前，只把它当作**只读参考资料**：不复制源码、不打包二进制、不引入其构建脚本；若未来要链接/分发，再登记根 `THIRD-PARTY-NOTICES.md`。
- 本仓红线不变：不读写 VRChat 进程内存、不注入游戏进程、不读取或解密 VRCX 凭据；第三方依赖按 `tools/thirdparty/manifest.json` 固定版本 + SHA-256 拉取到 `.cache/thirdparty`，不入库。

---

## 2. EasyVROverlayUIEngine 调研

### 2.1 项目是什么

一套面向 SteamVR 的「独立进程公共 VR 界面引擎」：

- **Engine 进程**（`easyvrui_engine.exe`，可由 Windows 服务 `easyvrui_service.exe` 托管）负责 OpenVR 运行时连接、悬浮表面创建、空间定位、激光命中、焦点/当前窗口、键盘与 IME 路由、D3D11 绘图。
- **SDK**（`sdk/engine_interface`，C++20 静态库/DLL；另有 Python 绑定）在应用进程内维护窗口、控件树、布局、命中测试、事件分发与局部绘图指令缓冲。
- 多个应用共用一个 Engine 进程；应用与 Engine 之间通过本机命名管道发现 + TCP/TLS（固定 SPKI 指纹）+ HMAC 挑战鉴权，消息为「8 字节小端长度头 + UTF-8 JSON」。
- 自带 Desktop、屏幕查看器 `EasyVRScreen`、文件管理器、任务管理器、窗体设计器、标准 104 键虚拟键盘、拼音/英文/日文 IME（拼音与日文基于 Rime）。

### 2.2 关键实现（源码级）

| 主题 | 实现位置 | 要点 |
| --- | --- | --- |
| 按手动作优先级 | `engine/src/driver/steamvr/steamvr_input.cpp:31-41` | `UpdateActionState` 提交 1 个姿态集 + 左右手各 1 个交互集：`VRActiveActionSet_t{action_set, left/right source, ..., priority}`，该手处于有效命中/捕获时 `nPriority = vr::k_nActionSetOverlayGlobalPriorityMax`，否则为 0；姿态集保持普通优先级、不限制设备。`engine/src/core/engine_host.cpp:586` 每帧调用 `overlay_manager::update_input_priority()` |
| 交互动作集 | `engine/actions/actions.json` | 统一动作 `/actions/easyvrui/in/{trigger,grip,joystick,joystick_pressed,primary,secondary,...}`，覆盖 oculus_touch/quest/pico/vive/knuckles/cosmos/holographic/hpmotion 等 12 类控制器；按钮语义：`primary`=左 X / 右 A，`secondary`=左 Y / 右 B |
| 激光束与命中圆点 | `engine/src/driver/steamvr/overlay_manager.cpp:111-248, 1270-1332` | 每只手独立激光束 Overlay 与命中圆点 Overlay；圆点为程序生成径向贴图；交点沿曲面切平面放置，宽度按头显距离限幅；边缘外扩仅作光束预提示；有独立排序号 `LASER_SORT_ORDER`、`WINDOW_SORT_ORDER` |
| 表面创建与恢复 | `overlay_manager.cpp:297-347, 1400+` | `CreateOverlay`/`SetOverlayFlag(IsPremultiplied)`/`SetOverlayInputMethod`/`SetOverlayTextureBounds`/`SetOverlaySortOrder`/`SetOverlayWidthInMeters`/`SetOverlayCurvature`/`SetOverlayTexelAspect`/`SetOverlayTransformAbsolute`；失败有重试与延迟队列，GPU 设备换代时批量失效重建 |
| 渲染质量与增量重绘 | `engine/src/driver/graphics/graphics_renderer.cpp:679-697, 1181-1189, 1670-1725` | Direct2D 离屏绘制，缩放使用 `D2D1_INTERPOLATION_MODE_HIGH_QUALITY_CUBIC`；纹理带 Mip 链（`TEXTURE_MIP_LEVEL_COUNT`）并在每次提交时 `GenerateMips`；只在窗口 revision/表面变化/激光光标变化时重绘，否则复用上次纹理 |
| 窗口与参考物 | `docs/engine.md`、`docs/api/cpp.md`、`reference_object.h` | 参考物 `world/body/head/left/right`；位置单位米、XYZ 欧拉角（度，Rz×Ry×Rx）；`physical_scale=1` 时每逻辑像素 1mm；默认 `center` 启动定位（优先与来源窗口平行居中、沿法线前移），`none` 保留指定初始位姿 |
| 输入与焦点路由 | `engine/src/core/input_router.cpp` | Engine 维护全局「当前窗口」；激光按下选中窗口，先排空旧输入路径再切焦；任务队列区分 system/control/input/recovery，IME 未就绪时 `input` 任务让行；指针捕获期间坐标可越界并继续投递；同一手动作按命中/捕获窗口路由事件 |
| 文本输入 / IME | `engine/src/core/input_provider_manager.cpp`、`docs/engine.md:723-910` | 虚拟键盘 layout 与 IME 都是**独立应用进程**，以 `role=layout\|ime` 注册到 Engine，创建 `auxiliary=true` 辅助表面；输入条显示语言/IME 名/切换按钮；每种语言记住上次 IME；实体键盘模式拦截实体键先送 IME，IME 提交最终文本；`show_input_ui(window, rect, enable_virtual_keyboard, enable_ime)` 按窗口输入区矩形自动贴附排列 |
| 进程与 IPC | `engine/src/driver/ipc/*`、`engine/src/driver/process/*`、`engine/src/driver/graphics/screen_capture.cpp` | 命名管道 `\\.\pipe\EasyVROverlayUIEngine.Bootstrap` 下发端口/凭据/公钥指纹；TCP+TLS（ECC P-256 自签、SPKI SHA-256 钉扎）+ HMAC-SHA256 挑战应答；服务托管时抓屏与键鼠注入走 Session 0 Helper，共享纹理用 `D3D11_RESOURCE_MISC_SHARED_NTHANDLE` + keyed mutex |
| SDK 协议 | `docs/engine.md:331-544` | `present` 提交窗口增量元数据 + 按节点缓存的绘图命令数组（fill/draw text/image/line/ellipse/path/rounded rect、push/pop clip 等）；后续只提交变化节点或只更新属性/位姿 |

### 2.3 与 vrc-panel 对照

| 能力 | EasyVROverlayUIEngine | 当前 vrc-panel |
| --- | --- | --- |
| 进程模型 | 独立 Engine 进程 + 多应用会话，Windows 服务托管 | Keel 单宿主进程内 `vrcp_engine.dll`；轮盘/表面与插件同进程 |
| 主 UI | 自研控件树 + 命令列表 + Direct2D 离屏渲染 | 默认镜像同进程 `keel-webview` 实时画面；回退 RmlUi(DX11 离屏)；插件面板 Compose wasmJs |
| 渲染细节 | 高质量三次插值缩放 + Mip 链 + `GenerateMips`；仅变化时重绘 | RmlUi DX11 离屏，按模型变化重绘；未建纹理 Mip 链 |
| 手柄冲突 | 按手限制 action set，命中/捕获时把该手优先级提到 Overlay 全局最大 | `vrcp_openvr.cpp:1846-1850` 用单个无限制 action set、优先级 0；因此要求用户先在 VRChat 解绑左 X |
| 指针交互 | 双手激光束 + 命中圆点 + 指针捕获 + 摇杆滚动 + 侧握六自由度移动/旋转 + 控制环 | Dashboard 镜像页接收鼠标事件；轮盘用左手柄位移/朝向；无激光束/命中圆点/世界内移动 |
| 文本输入 | 独立虚拟键盘 layout 与拼音/英文/日文 IME 进程 | 依赖桌面 WebView/系统输入法；VR 内无独立键盘与 IME |
| 屏幕/桌面 | 内置 Desktop Duplication 屏幕查看器（服务抓屏，可弯曲缩放） | 无（只有 WebView 页面镜像） |
| 多应用隔离/远程 | TLS 远程接入、鉴权、会话与应用管理、任务管理器 | Keel 自身插件体系与 `@PublicApi`，无远程 UI 协议 |

### 2.4 参考内容与实施优先级

按「短期快改 → Kotlin 体系补齐」排列：

**P0：按手 action 优先级，消除「必须解绑 VRChat 左 X」的约束**

- 参考 `steamvr_input.cpp:31-41`。把我们的 `UpdateActionState` 从「单个无限制 action set」改为：
  - 姿态/普通动作集保持无限制、优先级 0；
  - 交互动作集按 `ulRestrictedToDevice = left_source`（`GetInputSourceHandle("/user/hand/left")`）提交，手上正在使用轮盘/指向表面时把 `nPriority` 设为 `vr::k_nActionSetOverlayGlobalPriorityMax`，否则 0；
  - 读取动作时传对应 `ulRestrictedToDevice` 的 source handle。
- 注意与 EasyVRUI 的差异：它是在「已悬停/捕获窗口」之后才提优先级，因为其交互由扳机/侧握发起、悬停来自激光；我们的轮盘由左 X 自身发起，按下前不存在「悬停」。因此优先做真机验证两种策略：
  1. 轮盘开启/启用期间左手交互集常驻最高优先级，由轮盘自己接管静音动作（VRChat 不再收到 X）；
  2. 仅在轮盘已展开（X 按住后）提高优先级，用于阻止松开/后续按键漏给 VRChat。
- 风险：SteamVR 行动作路由对优先级生效时机需要真机确认；若常驻最高优先级会吞掉 VRChat 其它左 X 用途，需要提供设置开关或按需绑定。
- 验证点：SteamVR 真机开启 VRChat 时按/松左 X 只触发轮盘，VRChat 不切静音；同时检查 `openvr.log` 与触觉是否正常。

**P1：Overlay 纹理质量**

- 为轮盘、通用 surface、WebView 镜像纹理建立 Mip 链（`D3D11_RESOURCE_MISC_GENERATE_MIPS` 或手动 `GenerateMips`），减少 VR 内缩小显示时的闪烁/锯齿；需要对比显卡/SteamVR 采样设置，避免错误 `SetOverlayTexture` 后的 mip 首次未生成。
- 参考 `graphics_renderer.cpp:679-697, 1707-1708` 的「绘制到内部纹理 → 拷到提交纹理 → GenerateMips → 提交 Overlay」流程；RmlUi 后端若不可直接出 mip，可在提交前对 D3D11 纹理做一次 `CopySubresourceRegion` + `GenerateMips`。

**P1：世界内交互与表面定位**

- 若后续要支持非 HMD 锁定面板（如掌心/世界锚定字幕、翻译 surface 自由摆放），参考其参考物模型（`world/body/head/left/right`）、`center` 自动定位、`physical_scale` 与曲面参数（`SetOverlayCurvature`/`SetOverlayTexelAspect`）。
- 激光束 + 命中圆点 + 指针捕获可直接用于以后在 VR 内操作通用 surface/WebView 页；当前 Dashboard 镜像已有鼠标转发，可先不做。
- `input_router` 的「全局当前窗口」「切窗前排空旧输入路径」「输入区与 IME 就绪前让行」状态机，可参考整理我们轮盘/表面/Dashboard 的事件优先级与互斥关系。

**P1：Overlay 创建/恢复健壮性**

- 参考 `overlay_manager.cpp` 的失败重试、延迟队列、GPU 设备换代时批量失效重建纹理、排序号分离（窗口/激光/后板）。如 `vrcp_openvr.cpp` 目前已有重新初始化逻辑，可对照补齐「纹理提交失败后延迟重试」「SteamVR 重启后恢复表面」的边界。

**P2：IME/虚拟键盘与屏幕查看**

- 虚拟键盘 layout/候选/组合态、IME 会话状态机、焦点与输入路由都要建在我们的 Kotlin UI 系统里；Native 只做按键/触控转发、可选的系统 IME/TSF 适配与屏幕捕获（DXGI Desktop Duplication 共享纹理）等底层适配。

**战略结论更新（按用户维护性要求修正）**：

- **不整体吸收/移植 EasyVRUI 的 C++ 源码，也不在 C++ 里继续堆窗口系统**。C/C++ 在本仓只承担底层适配（OpenVR、D3D11/D2D 渲染、DirectWrite 字体、键鼠/音频/捕获等边界）；窗口、控件、布局、事件、焦点、滚动、IME 组合、动画、窗口管理与应用逻辑全部用 Kotlin 实现。
- 参考对象调整为：**Kotlin 自建 Compose/JVM/JavaFX 风格 UI 抽象层**，EasyVRUI 作为行为规格与机制参考（按手 action 优先级、激光命中/指针捕获、参考物与自动定位、Overlay Mipmap、当前窗口与输入路由状态机、虚拟键盘/IME Provider、Desktop/FileManager/Screen 的交互体验）。可以对照其源码理解语义，但不把其 C++ 控件库/Engine 纳入构建。
- `P0/P1` 的 OpenVR 按手优先级与 Mipmap 是 native 适配层内的短期小改，可立即做。
- 之前入库的 RmlUi/FreeType/OpenVR 头文件/nlohmann/json/whisper 二进制已按 keel 规范迁出仓库改为 `tools/thirdparty` 清单拉取（详见 `doc/项目记忆.md` 0.10 与 2.5.6）；`keel-xr-ui` 替代 RmlUi 后只需从第三方清单移除 RmlUi/FreeType 条目，不再下载，而不是在仓库里删 68 万行。

### 2.5 实现选型：Kotlin-first UI 框架 + 极薄 C++ 适配层

**目标**：以 Kotlin 为唯一业务/UI 逻辑语言，做出类似 Compose 的声明式窗口与控件抽象；可在 JVM/wasm 上跑 Mock 测试，K/N 插件与 VR 原生通过薄桥接；日志/异常/堆栈全部走 Keel 的 Kotlin 侧体系。

#### 2.5.1 分层

```text
插件层（Kotlin/Native，复用 keel-xr-ui DSL / XML）
  vrc-panel / vrc-translate / vrc-vrcft / 未来窗口型插件
        │  Kotlin 调用（@PublicApi / 共享模块）
keel-xr-ui Kotlin 框架（commonMain，纯 Kotlin，可在 JVM 单测）
  Runtime: UiApp / UiWindow / UiNode / Modifier / State / recomposition
  Layout: Column/Row/Box/Stack/Grid/Constraints/measure/place
  Widgets: Text/Button/TextField/Checkbox/Switch/Slider/ComboBox/Scroll/
           LazyColumn/Grid/Tabs/Menu/Dialog/Toast/Progress/Image/ScreenView
  Input: pointer/scroll/drag/gesture/focus/Tab/键盘/文本编辑与选区/IME 组合态
  Window: WindowManager、World/Head/Body/Left/Right 锚点、6DOF 移动旋转、
          z-order/模态/可见性/过渡动画、物理缩放与曲面参数
  Authoring: Kotlin DSL / XML + MVVM / 可视化设计器 IR
  Theme/Animation/FrameClock/Logger
        │  DisplayList（扁平绘制指令）+ 输入事件（C ABI / 序列化）
vrc-panel/native（C++，仅底层适配，保持小体量）
  OpenVR: 初始化/Overlay 创建与提交/位姿/可见性/输入事件/触觉/action 优先级
  Renderer: D3D11 + Direct2D + DirectWrite 执行 DisplayList、文本测量、Mipmap
  InputAdapter: 键鼠/手柄/Overlay 鼠标事件、可选 TSF/IME、屏幕捕获适配
```

- **`keel-xr-ui` 共享 Kotlin 模块（建议新建，登记到根 AGENTS）**：`commonMain` 纯 Kotlin（不依赖 Compose 运行时，因为 Compose 运行时在 K/N mingwX64 并不可靠；自建轻量 Compose 风格 DSL/保留树/状态失效重绘）。`nativeMain` 只负责把 DisplayList/事件与 Keel 宿主连接；`jvmTest` 用 `MockUiBackend` 记录绘制指令、注入指针/键盘事件做布局与交互单测。
- **显示列表而不是 C++ 控件树**：Kotlin 完成测量、布局、命中、焦点、滚动、文本编辑、IME 组合、动画插值，最终生成一帧 `DisplayList`（圆角矩形/边框/文本 run/图片/裁剪/线条/路径等）交给 native；native 不保存任何控件状态，只负责把指令画进 D3D11 纹理并提交 Overlay。可等价参考 EasyVRUI `present` 的“增量/命令列表”思想，但命令由 Kotlin 产生、Native 只执行。
- **文本与输入**：文本测量/字体回退/绘制通过少量 C ABI（`measureText` / `drawText`）调用 DirectWrite/Direct2D；文本编辑、选区、光标、剪贴板、Tab 焦点、虚拟键盘布局与候选/组合状态在 Kotlin。系统 IME 如需 TSF/Rime，只作为可替换的底层适配器（给 Kotlin 返回预编辑/候选事件），不在 C++ 实现 UI。屏幕查看器的 DXGI 桌面捕获作为一个小的 C++ 适配器提供共享纹理，窗口与工具栏仍由 Kotlin UI 画。
- **接入方式**：`vrc-panel` 继续持有 `vrcp_engine.dll` 与 OpenVR；在 `vrcp_engine.h` 新增/扩展窗口型 C ABI（例如 `vrcp_ui_window_create/update/submit_display_list/...`、`vrcp_ui_event_callback`、`vrcp_surface_set_display_list`）；`keel-xr-ui` 作为 Kotlin 共享模块被插件依赖，底层通过 `vrc-panel-api` 或 cinterop 调 `vrcp_engine`。建议所有需要 VR 窗口的插件都只写 Kotlin DSL/XML，不直接写 C++。
- **WebView/Compose 的关系**：桌面配置面板继续 Compose wasmJs + `keel-plugin-webview`；VR 内默认镜像保留。Compose 页面不迁入 C++，需要进 VR 的高频页面用 `keel-xr-ui` 重写；未来可以在 Kotlin 侧把 WebView 帧当图片绘制到 `keel-xr-ui` 窗口里（类似软件光标/图片节点），而不是去改 EasyVRUI。
- **现有 RmlUi 的处置**：第三方依赖已按规范迁出仓库改为构建期下载缓存（见 2.5.6 与 `doc/项目记忆.md` 0.10）；轮盘与现有 surface 过渡期继续从 `.cache/thirdparty` 构建。`keel-xr-ui` 验收后把翻译字幕、通用 surface、回退面板迁走，最后从第三方清单中移除 RmlUi/FreeType 条目，不再下载；OpenVR 头文件同样改为清单拉取，仓库只留薄渲染适配层。

#### 2.5.2 为什么这样比「吸收 C++ 引擎」更适合本仓

- **可维护/可调试**：UI 状态、布局、焦点、输入、IME、窗口管理全部在 Kotlin，能打日志、用断点、看堆栈、写单测；C++ 只剩几百到几千行适配代码，不需要任何人去读 3 万行 Engine 或 341 文件 SDK。
- **编译速度/依赖**：不引入 EasyVRUI 的 asio/openvr/json/magic_enum/Rime 等 C++ 构建与 3~5k 文件资源；第三方一律走清单下载缓存（不入库），`keel-xr-ui` 成熟后 RmlUi/FreeType 直接从清单移除，native 编译进一步缩小。
- **API 稳定可控**：`keel-xr-ui` 的 Kotlin DSL/状态模型归我们所有，Keel 插件 API 不稳定也没关系；不需要追上游 20 个 commit 的 C++ 变化。
- **测试与迭代**：UI 框架在 JVM 跑 Mock，无 VR 即可做布局/交互/golden 测试；真机只验证渲染/输入适配；现有 `ovr-mock-plugin` 与 `VRCP_OVERLAY_DUMP` 继续用于预览。
- **能力不缩水**：EasyVRUI 的关键能力和机制（控件种类、激光/命中/滚动、6DOF 窗口移动旋转、参考物、虚拟键盘/IME、屏幕查看器、Desktop/文件/任务管理器）按清单在 Kotlin 框架 + 少量适配器逐个补齐，列表见 2.4 与后续阶段计划。

#### 2.5.3 最小 PoC 与阶段

1. **PoC（先验证抽象成立）**：`keel-xr-ui` commonMain 实现基础 Runtime/Layout + `Text/Button/TextField/LazyColumn` + 一扇窗口；`vrcp_engine` 加 `DisplayList` 渲染（D2D/DirectWrite + Mipmap）与 Overlay 输入事件回传；用 `keel-xr-ui` 重写「翻译字幕 surface」一个窗口，JVM 单测 + `keelRun`/mock 预览 + SteamVR 真机验证中文输入与激光点击。
2. **Stage B**：补齐表单控件（Checkbox/Switch/Slider/ComboBox/Tabs/Dialog/Toast/Image/ScreenView）、窗口管理器（Head/World/Hand/Body 锚点、移动/旋转/缩放/模态/焦点/虚拟键盘），接入 Desktop（Ctrl+Pause 启动器）、文件管理、任务管理、EasyVRScreen 等价窗口；按 PICO Spatial UI 参考补 `SideNavigation/TitleBar/ToolBar/Snack/ExpandableView/Subwindow/Augment` 等高优先级组件与容器层。
3. **Stage C**：迁移剩余 RmlUi surface/回退面板与轮盘（或保留轮盘为旧实现），从 `tools/thirdparty` 清单移除 RmlUi/FreeType 依赖；统一插件窗口注册 API 与主题。
4. **可选参考**：仅在时间压力下，可把 EasyVRUI 现有程序作为用户可选的外部工具运行，作为体验参照/过渡，不进入我们的构建与核心架构。

#### 2.5.4 多前端编写方式：Kotlin DSL + XML/MVVM + 可视化设计器

**结论：可以做，而且应该作为 `keel-xr-ui` 的一等能力**；不是再写一套运行时，而是同一套 IR/节点树/主题/DisplayList 之上提供多种编写前端，让会 Compose/DSL 的人写 Kotlin、会 MVVM/WPF/JavaFX/Avalonia/Android XML 的人写 XML。

1. **唯一核心：`keel-xr-ui` 的 `UiNode`/`Modifier`/`State`/`Theme`/`DisplayList`**
   - Kotlin DSL（Compose 风格）：`Window { Column { Text(...); Button(...) } }`，直接构造节点树，适合开发者与复杂动态页面。
   - XML + MVVM：`layout.xml` 声明式描述节点树、布局、样式和绑定；编译/加载后生成同一棵 `UiNode` 树，走同一套测量布局、输入、焦点、动画与 DisplayList。
   - 不引入 Android/Jetpack Compose 依赖；XML 是自己的方言，避免把 Android 的反射/资源系统带进 K/N。
2. **XML 方言草案**
   - 标签对应窗口/容器/控件/模板/主题，例如 `<window id="...">`、`<column>`、`<row>`、`<text>`、`<button>`、`<list>`；支持 `<style>`、`<template>`、`<import>`。
   - 属性分三类：布局/外观（`width`、`height`、`padding`、`spacing`、`align`、`theme`）、行为（`id`、`onClick`、`enabled`、`visible`）、数据绑定（`vm:model`、`text="${viewModel.status}"`、`toggle="${viewModel.enabled}"` 双向）；`tools:*` 仅设计器使用。
   - 绑定表达式在构建期由 KSP 编译成类型安全的 Kotlin builder + binding adapter（K/N 不走运行时反射）；XML 解析器、IR 与设计器共用同一份校验规则。
3. **MVVM 支持**
   - `ViewModel` 是普通 Kotlin 类/接口（`StateFlow`/`State` + 命令函数 + 校验器/转换器），不强制继承任何基类；支持单向与双向绑定、命令参数、错误/加载状态、生命周期/协程 scope。
   - `viewModel` 通过组合根注入（构造参数/作用域）；XML 只绑定公开的不可变状态与命令，保证页面逻辑可单测。
   - 设计器内置 MockViewModel/样例数据，切主题/语言/尺寸即可预览，不启动 VR。
4. **XML 可视化设计器（独立 JVM 工具，不进插件包）**
   - 复用 `keel-xr-ui` commonMain 的布局/主题/交互，在 JVM 用 Skiko/Compose Desktop 或自绘后端渲染同一份 IR；也可输出帧给现有 WebView 做 Web 预览。
   - 分阶段：P1 树视图 + 属性面板 + XML 编辑/格式化/校验 + 实时预览 + 主题/字号/语言切换；P2 拖拽画布、吸附对齐/约束、组件库与模板、绑定检查/Mock 数据；P3 多尺寸/VR 物理尺寸预览、从设计稿导出 Kotlin DSL（可选）、与开发运行中的插件热重载联动。
   - 输出只有可读 `.xml` 与样式/资源引用，不产生黑盒二进制；3D 场景编辑（类似 PICO Spatial Editor）不混入 UI 表单设计器，后续独立做。
   - 桌面配置面板继续使用现有 Compose wasmJs + WebView；VR 内 `keel-xr-ui` 页面同时支持 Kotlin DSL 与 XML/MVVM 两种写法，共享主题与控件库。

#### 2.5.5 PICO OS 6 / PICO Spatial UI 调研与可借鉴设计

调研对象：PICO OS 6 的 **PICO Spatial SDK / PICO Spatial UI**（SDK 6.3.x 官方文档，基于 Android + Kotlin + Jetpack Compose；另有独立的 Spatial Editor 3D 场景工具与 Emulator，不是开放源码）。它和我们的共同点是「Kotlin 声明式 UI + 空间窗口」，不同点是我们跑在 SteamVR/OpenVR Overlay + K/N + 自渲染，不依赖 Android 系统合成器与 Compose 运行时。

**可借鉴的设计：**

1. **容器/窗口模型**：`SpatialAppScope.mainApp` 内声明 `WindowContainer`/`Stage`；`WindowContainer(id)` 管理生命周期/状态/呈现/交互，2D UI 直接放 Compose，3D 内容通过 `SpatialView` 挂在容器内；窗口弹层有 `Subwindow`（贴主窗口左右、高度对齐、固定宽度）、`Augment`（主窗口外锚点，anchor 为相对窗口左上角的归一化 `(x,y,z)`，0~1）、`ToolBar`（底部居中）、`AlertDialog`/`Sheet`/`Menu`/`Snack`、`ExpandableView`（展开时调整物理窗口宽度并显示右侧面板）。→ `keel-xr-ui` 应按同样思路在 Kotlin 窗口管理器内建 `Window/Stage/Subwindow/Augment/ToolBar/Snack/Dialog/Sheet/Menu` 层；物理尺寸变化映射为 Overlay 尺寸与布局重排，不需要 OS 多窗口。
2. **主题/材质/排版系统**：`PicoTheme` 把颜色分为 semantic/accent/background/forecolor/sub（角色 Accent/On Accent 联动 Button/Cursor/Snack 等），Typography 分 Display/Headline/Title/Label/Body 三档，General 交互状态为 Hover/Pressed/Enabled/Disabled，系统材质分 MaterialRegular（底盘容器）/MaterialThick（大浮层 Dialog/Sheet/Menu）/MaterialThickest（小型浮动工具条/选区栏）；Theme 经 CompositionLocal 下发，组件默认消费，禁用态用统一 `LocalDisableAlpha`，`LocalIndication` 统一状态反馈。→ `keel-xr-ui` 建 `VrcTheme`（ColorScheme/Typography/Materials/Shapes/DisableAlpha）与 `LocalTheme/LocalInteraction/LocalIndication` 类似的环境槽；所有控件统一状态层，便于做 PICO 风格 Cloud Crystal 明暗材质适配。
3. **统一交互状态与输入归一化**：PICO OS 6 支持射线（ray）、眼手协同（eye-hand）、近场戳刺（Poke）三种方式，`SpatialTapGesture`/`SpatialRotateGesture`/`SpatialTransformGesture` 都接受目标 entity 参数，同时保留 Compose 的 2D pointer input（`detectTapGestures`）与 3D 检测（`detectSpatialTapGesture`）分层；`SpatialTransformGesture` 可双手同时平移/旋转/缩放并约束旋转轴。→ keel-xr-ui 输入适配层把 OpenVR 激光/手柄/鼠标/虚拟键盘（以及未来手部追踪）归一化为带 targetId、射线/命中点、press/move/scroll 的 `SpatialPointerEvent`；Kotlin 侧提供 `detectTapGesture`、`detectDragGesture`、`detectTransformGesture`、`detectRotateGesture` 等分层手势检测器，控件只消费统一的 Hover/Pressed/Focused/Disabled 状态；6DOF 窗口移动/旋转/缩放复用 transform gesture 语义。
4. **控件库清单反哺**：官方组件包括 Button/IconButton/ToggleButton/ToggleIconButton/Link/Chip/Badge/CheckBox(含三态)/Switch/Option/Slider(含 SegmentSlider/SymbolSlider)/ListItem/TitleBar/ProgressIndicator/PageControl/SegmentControl/SideNavigation/TextField/SearchField/NumberField/ScrollIndicator/Coachmark/DatePicker/TimePicker/ToolBar/AlertDialog/Sheet/Augment/Subwindow/Snack/Menu/StereoImage/TabBar/ExpandableView。→ `keel-xr-ui` Stage B/C 的控件清单直接按其覆盖面对齐（至少先把 SideNavigation/TitleBar/ToolBar/ListItem/SearchField/NumberField/SegmentControl/Snack/ExpandableView/Subwindow 列为高优先级），不用重新发明组件名和交互语义。
5. **空间/窗口动效与修饰符**：PICO 将动效分「空间动效」（3D 位移/旋转/缩放/透明度/颜色/3D 路径，用于建立空间层级与深度）与「窗口动效」（2D 平面内变换，与传统 UI 一致）；修饰符支持悬停旋转、Z 轴 float、press 缩放等。→ `keel-xr-ui` 的 `Modifier` 增加 `floatingZ/rotation/scale/hoverEffect/pressEffect` 等可编译成 DisplayList 变换矩阵的属性，把空间动效参数与 2D 动效分开建模；保留 `State` 驱动的帧时钟与缓动。
6. **3D 内容挂载边界**：PICO 用 `SpatialView`/`SpatialViewContent`/`AttachmentPanelBuilder` 把 3D 模型和 2.5D 附件挂在容器内。→ 我们在 `keel-xr-ui` 预留 `Ui3DView(provider)`/附件槽，首版不实现 3D 渲染，只定义 Kotlin 接口与 DisplayList 占位指令，未来接 SteamVR/OpenXR 或移植 PICO/mock 时不需要重写页面结构。
7. **工具链边界**：PICO 是代码优先的 Compose + 独立 Spatial Editor（3D 场景）+ Emulator（无设备预览）；调研未见官方的 XML 表单设计器/MVVM 数据绑定文档。→ 我们的差异化是补上 **XML/MVVM + 2D 可视化设计器**（2.5.4）以及 JVM Mock/Emulator 预览；3D 场景编辑不混入 UI 设计器。

**不照搬**：Android/Jetpack Compose 运行时、系统 Compose 合成器、Android 资源系统、PICO 私有 SDK 依赖与源码；只借鉴容器语义、主题 token、组件清单、交互/手势 API 形状与动效分层，全部在 `keel-xr-ui` Kotlin 层重写并由自研渲染后端执行。

#### 2.5.6 现有 RmlUi 与第三方依赖的衔接（已完成整改）

- 仓库已按 `keel/AGENTS.md` 与 `keel/doc/thirdparty-licensing.md` 完成第三方依赖整改：RmlUi 6.3、FreeType 2.15.0、OpenVR 2.18.4 头文件、nlohmann/json 3.11.3、whisper.cpp b5907 Windows 运行时不再入库，统一由 `tools/thirdparty/manifest.json` + `fetch.ps1` 校验下载到 `.cache/thirdparty`；历史中的 vendored 文件已用 `git filter-repo` 清除。
- 详细清单、拉取脚本、许可证文本与验证记录见根 `THIRD-PARTY-NOTICES.md`、`tools/thirdparty/` 与 `doc/项目记忆.md` 0.10。
- 现阶段 `vrc-panel/native` 仍从 `.cache/thirdparty` 编译 RmlUi/FreeType；`keel-xr-ui` 验收并迁走翻译字幕、通用 surface、回退面板/轮盘后，直接从 `tools/thirdparty/manifest.json` 删除 RmlUi/FreeType 条目（不再下载/编译），OpenVR 头文件仍保留清单拉取。

### 2.6 代码量与提交数对比

「只有 20 个 commit」不代表代码量小，这个项目是典型的大批量提交，且仓库里带了大量第三方资源。实测（本机稀疏检出 + `git ls-tree`）：

| 项目 | 规模 | 说明 |
| --- | --- | --- |
| EasyVROverlayUIEngine 仓库 | 5184 个文件 | 其中 `app/ime` 3385 个（含 Rime 及其词库/模型等第三方资源）、`engine/third_party` 660 个；真正自研源码约 1100 个文件 |
| EasyVROverlayUIEngine `engine/src` | 163 文件 / **29133 行** C++ | 仅 Engine 核心已超过整个 `keel-vrc` 的自研量；含服务托管、输入路由、IME Provider 管理、Overlay/激光、D3D11/D2D 渲染、TLS IPC 等 |
| EasyVROverlayUIEngine SDK / App | `sdk/engine_interface` 341 文件、`sdk/api` 312 文件、`app` 非 IME 自研源码约 200+ 文件 | SDK 是完整控件库（label/button/listbox/listview/grid/treeview/tab/menu/toolbar/slider/screen/splitter…），App 含 Desktop、文件管理器、任务管理器、窗体设计器、屏幕查看器、虚拟键盘与 3 套 IME；按文件规模估算自研总量在**十万行量级**，与 `keel + keel-vrc` 同量级甚至偏大 |
| 本仓 `keel-vrc` 自研 | 约 **2.35 万行**（约 120 个源码文件） | 不含已迁出为构建期缓存的第三方（RmlUi/FreeType/OpenVR 头文件/whisper 运行时等现均由 `tools/thirdparty` 拉取，不入库） |
| `keel` 宿主/框架 | 约 **8.3 万行**（约 1100 个源码文件） | 不含 `keel-thirdparty`、WebView2 SDK 头文件（约 6.1 万行） |

结论：EasyVROverlayUIEngine 的自研代码量**比 `keel-vrc` 大不少，和 `keel + keel-vrc` 加起来大致同一量级**，全部是 C++。它的价值在于把「窗口系统需要哪些能力/行为」完整验证了一遍，供我们按 Kotlin-first 方案逐项参考实现；我们不再移植其 C++ 控件库与 Engine。Gitee 统计的 C++ 占比此前偏高，是因为本仓曾把 RmlUi/FreeType、nlohmann、OpenVR 头文件和 whisper 预编译文件提交进 Git；按 keel 规范迁出为构建期下载后，C++ 占比已回到以第一方约 8k 行适配代码为主的状态，再配合 `keel-xr-ui` 替代 RmlUi 可进一步瘦身。

### 2.7 任务清单（建议顺序）

0. **[keel-xr-ui] Kotlin UI 框架 MVP**：新建 `keel-xr-ui` 共享模块（KMP commonMain，不引 C++/Compose 运行时），先实现 Runtime（UiNode/Modifier/State 失效重绘）、基础布局（Column/Row/Box/Constraints）、基础控件（Text/Button/TextField/LazyColumn）、DisplayList 模型、MockUiBackend 与 JVM 单测；DSL 采用 Compose 风格（`Window { Column { ... } }`），并定义 XML schema/IR 与 MVVM 绑定层（与 Kotlin DSL 共用节点树）；主题/交互状态/空间修饰符按 2.5.5 的 PICO Spatial UI 语义先建最小集（Theme、Hover/Pressed/Disabled、floating/rotation/scale）。
1. **[vrc-panel/native] 极薄 DisplayList 渲染适配 PoC**：在 `vrcp_engine` 增加窗口型 C ABI（`vrcp_ui_window_*`、提交 DisplayList、`measureText`、输入事件回调）；用 D3D11 + Direct2D/DirectWrite 执行矩形/圆角/文本/图片/裁剪与 Mipmap，接 OpenVR Overlay 与激光/鼠标/键盘事件；不写任何控件/布局逻辑。
2. **[keel-xr-ui + vrc-panel] 端到端替换一个窗口**：用 Kotlin `keel-xr-ui` 重写「翻译字幕 surface」窗口（文本/滚动/复制），走 JVM Mock 单测 + `ovr-mock-plugin`/`keelRun` 预览 + SteamVR 真机中文输入与点击验证；证明新体系可行后再扩控件。
3. **[vrc-panel] 短期可并行的小改动**：按手 action 优先级（`vrcp_openvr.cpp:1844-1854` 附近，改为 `VRActiveSet` 左右手限制 + `k_nActionSetOverlayGlobalPriorityMax`，真机验证左 X 无需在 VRChat 解绑）；Overlay 纹理 Mipmap 作为渲染适配一部分顺手做。
4. **[keel-xr-ui] XML/MVVM 与 JVM 设计器 PoC**：在节点树稳定后加 XML 解析/校验/绑定（KSP 或运行期 IR）与 ViewModel/Mock 数据，做完 P1 设计器（树/属性/XML 编辑/实时预览/主题切换），验证不写 Kotlin 也能做出「翻译字幕 + 设置表单」页面。
5. **[参考归档] 在 `vrc-panel/doc/项目记忆.md` 记录**：`keel-xr-ui` 抽象/DisplayList C ABI/构建约定，以及 EasyVRUI 行为参考清单、PICO Spatial UI 设计参考与相关决策。

### 2.8 待评审/待确认

1. `keel-xr-ui` 首版控件优先级：先做 `Text/Button/TextField/Checkbox/Switch/Slider/ComboBox/Scroll/LazyColumn/Dialog` 这些高频表单与列表，还是先按窗口型应用（字幕/任务/文件/桌面）反推？建议按「字幕 → 设置表单 → 文件/任务/桌面」顺序。
2. `keel-xr-ui` 与现有 `vrc-panel-api` 的关系：窗口创建/DisplayList 提交是否统一放进 `vrc-panel` 的 `@PublicApi`（各插件用 Kotlin DSL 后只发数据），还是独立 `keel-xr-ui` 契约工件/插件？需确保其他插件无需自己写 C++/cinterop。
3. 文本输入与 IME 首版范围：先做内置英文+拼音虚拟键盘（Kotlin 词库/候选），还是直接适配 Windows TSF 实体键盘？日文/多语言输入后置。
4. 是否保留「把 EasyVRUI 安装为可选外部工具」作为过渡体验（不进入构建/核心依赖）？建议不作为默认依赖。
5. XML 前端首版边界：只支持内置控件 + 单向/双向绑定 + 命令，还是要同时支持自定义 Kotlin 组件与模板/样式继承？设计器是否作为独立 JVM 桌面工具（推荐，复用 `keel-xr-ui` commonMain + Skiko/Compose Desktop 预览）还是嵌入现有 WebView 管理页？
6. PICO Spatial UI 参考的实现深度：首版只借主题/状态/手势语义，还是把 `Subwindow/Augment/ExpandableView` 这类空间窗口层也纳入 Stage B？建议至少把 `SideNavigation/TitleBar/ToolBar/Snack/ExpandableView/Subwindow` 放进 Stage B 清单。
