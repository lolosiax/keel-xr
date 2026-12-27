# vrc-panel 现有能力盘点与 keel-xr 预铺设清单

> 目的：在 `keel-vrc/vrc-panel` 保持不动的前提下，先把其中与 VRChat 业务无关、可被多个 XR/UI 项目复用的底层能力铺进 `keel-xr`；后续再从 `vrc-panel` 反向消费，避免仓库拆分时重复造轮子。

## 1. 本次已在 keel-xr 铺设

| 模块 / 文件 | 来源（vrc-panel 现有实现） | 作用 |
| --- | --- | --- |
| `keel-xr-api/src/commonMain/.../OverlaySurfaceDescriptor.kt`、`OverlayTransform.kt`、`OverlayInputMode.kt`、`OverlaySurfaceEvent.kt`、`OverlayTouchState.kt`、`OverlayReference.kt` | `vrcp_engine.h` 的 `vrcp_surface_desc` / `vrcp_surface_event_callback` 与 `VrcPanelOverlaySurface` / `VrcPanelOverlayTransform` / `VrcPanelOverlayEvent` | 把「悬浮窗口描述 / HMD 变换默认值 / 输入模式 / 交互事件」抽成纯 Kotlin 公共契约；`wireName` 与 `cValue` 保持既有 JSON / C ABI 兼容，供后续 `keel-xr-ui` 与各插件共用 |
| `keel-xr-openvr/include/keel_xr_openvr.h` + `src/openvr_loader.{h,cpp}` + `src/session.cpp` | `vrcp_openvr.cpp` 的 `OpenVrLibrary` / `OpenVrDllCandidates` / 会话初始化 / `vrcp_engine_get_native_context` / `vrcp_engine_show_dashboard` / `vrcp_haptic_pulse` | OpenVR 动态加载（不硬链接 Valve 库）、Overlay 会话生命周期、`IVRSystem/IVROverlay/IVRInput` 原生上下文、Generation 失效保护、Dashboard 请求与触觉脉冲；`openvr_dll` 可指向真实 SteamVR 或 `ovr-mock-plugin` mock 运行时 |
| `keel-xr-openvr/src/action_priority.{h,cpp}` | `vrcp_openvr.cpp:1844-1854` 的无限制 action set + EasyVRUI 的按手限制方案 | 通用按手 Action Set 提交：可选 pose set 保持无限制/优先级 0，每只手 action set 以 `ulRestrictedToDevice` 限制设备，仅激活手把 `nPriority` 提到 `k_nActionSetOverlayGlobalPriorityMax`；配套数字动作读取。对应 vrc-panel 待做的「不要求 VRChat 解绑左 X」P0 改造，但先放在 keel-xr 供后续共用 |
| `keel-xr-openvr/tools/keel_xr_openvr_smoke.cpp` | — | 冒烟程序：用 `ovr-mock-plugin` 的 mock `openvr_api.dll` 验证动态加载、会话、原生上下文、`CreateOverlay`/`ShowDashboard`、按手 action 提交/读取、触觉与退出 |
| `ovr-mock-plugin/native/src/mock_openvr.cpp`（小幅增强） | 原 vrc-panel mock 运行时 | `GetActionSetHandle` / `GetActionHandle` / `GetInputSourceHandle` 支持任意动作名与左右手 source handle（保留 `/actions/vrcp`、`OpenWheel` 的旧句柄行为），`GetDigitalActionData` 可读取通用 action，供 keel-xr-openvr 与后续插件测试使用 |

## 2. vrc-panel 功能分类

| vrc-panel 现有功能 | 性质 | 处理 |
| --- | --- | --- |
| OpenVR `openvr_api.dll` 动态查找/加载、`VR_InitInternal2`、接口获取、native context、`ShowDashboard`、触觉 | 通用 XR 底层 | **已预铺设** 到 `keel-xr-openvr`；后续 vrc-panel 可改为消费（保持单一 OpenVR 初始化者） |
| 左 X 动作清单/绑定生成、按手 Action Set 优先级 | 通用输入路由（动作名/默认绑定是产品配置） | 优先级/提交逻辑**已预铺设**；manifest 生成后续通用化为 `keel-xr-openvr` 的输入配置模块，业务动作名仍由插件声明 |
| 通用 overlay surface 的 `desc` / transform / input mode / event / touch 状态 | 通用窗口契约 | **已预铺设** 到 `keel-xr-api`；RML/RCSS 的 `rows`/`scalars`/ViewModel 绑定属旧渲染实现，不再迁移，后续由 `keel-xr-ui` 节点树/DisplayList 承载 |
| D3D11 离屏纹理（`DXGI_FORMAT_R8G8B8A8_UNORM`）与 Overlay 提交、Mipmap 链（P1） | 通用渲染后端 | 待铺设：`keel-xr-openvr` 的 DisplayList 渲染器 + 支持 Mip 链的纹理/提交辅助 |
| Dashboard/HMD/轮盘创建、排序号、曲面/texelAspect/位姿 | 通用 Overlay 管理 | 待铺设：`keel-xr-openvr` overlay 注册表与窗口生命周期；先以本次 session/native context 为底座 |
| WebView 镜像（动态解析 `keel_webview.dll`、取帧上传纹理、鼠标事件转发） | 通用 WebView 表面适配 | 后续作为 `keel-xr-web`（或 `keel-xr-openvr` 的 webview mirror 适配器）铺设；当前先留作参考，不复制 12fps 拉帧逻辑进本仓 |
| 轮盘：8 扇区、外层子菜单、边界坡光标场、粘滞/多点击、槽位注册表 | 通用 RadialMenu 控件（条目/动作/图标注册表是产品配置） | 后续在 `keel-xr-ui` 做通用 RadialMenu 控件与输入状态机；vrc-panel 的槽位注册、业务动作、VRChat 静音/路由/面捕/翻译入口继续留在 vrc-panel |
| RmlUi 面板/模板绑定/离屏渲染 | 旧 UI 实现 | **不迁移**；由 `keel-xr-ui` + DisplayList 替代，成熟后从第三方清单移除 RmlUi/FreeType |
| VRChat API / Pipeline WebSocket / OSC / OSCQuery / 好友位置 / 换装预设 / 登录 2FA / DPAPI / VRCX 缓存 / WinHTTP 传输 / Compose wasmJs 配置面板 | VRChat 业务与配置 UI | 留在 `keel-vrc`（vrc-panel/vrc-vrcft/vrc-translate），不进 `keel-xr` |
| `ovr-mock-plugin` | 开发调试运行时 | 已在 `keel-xr`；不属于发行产物 |

## 3. 建议的下一步铺设顺序

1. `keel-xr-ui` 最小核心：`UiNode` / `Modifier` / `State` / 基础布局 / `DisplayList` 模型 + JVM Mock 测试。
2. `keel-xr-openvr` 渲染适配：D3D11 + Direct2D/DirectWrite 执行 `DisplayList`、Mipmap 纹理链、按窗口注册 overlay（复用本次 session/loader 与 `keel-xr-api` 描述）。
3. `keel-xr-openvr` 输入泵：将 Overlay/手柄/鼠标事件归一化为 `keel-xr-api` 的 `OverlaySurfaceEvent`/空间指针事件；按手 action 优先级接入本轮 `action_priority`。
4. 迁移 `keel-ui`/`keel-ui-ksp`（保持 artifact 坐标与 API），再用 `keel-xr-ui` 重写一个 vrc-translate 字幕 surface 做端到端验证。
5. 视需要抽 Generic RadialMenu、WebView 镜像适配与桌面/文件/屏幕查看器组件。

## 4. 验证命令（keel-xr）

```powershell
# API 契约单测 + Native 编译校验
.\gradlew.bat :keel-xr-api:jvmTest :keel-xr-api:compileKotlinMingwX64

# 原生适配库与冒烟程序；先构建 mock 运行时
.\gradlew.bat :ovr-mock-plugin:native:nativeBuild :keel-xr-openvr:nativeBuild
.\keel-xr-openvr\build\cmake\Release\keel_xr_openvr_smoke.exe --openvr-dll "$PWD\ovr-mock-plugin\native\build\cmake\Release\openvr_api.dll"
```
