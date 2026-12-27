# keel-xr

Keel 公共的声明式 UI 与 XR 运行时仓库：一套 Kotlin UI 模型/节点树/主题/DisplayList，多个运行时后端（OpenVR/SteamVR 只是首个后端，后续可接 OpenXR、mock/JVM 预览等）。

## 当前状态

- 调研与方案阶段，仓库先承载设计文档：[doc/keel-xr-ui-design.md](doc/keel-xr-ui-design.md)。
- 现有 `keel:keel-ui`（`@UiApi` / `UiPage` / CBOR RPC 运行时）与 `keel:keel-ui-ksp` 拟迁入本仓库，保持 artifact 坐标、包名和 API 兼容；搬迁与 Gradle 接线随后进行。

## 规划中的模块边界

| 模块 | 职责 |
| --- | --- |
| `keel-ui`（拟自 keel 迁入） | 既有 UI 契约/RPC/传输运行时，保持兼容 |
| `keel-ui-ksp`（拟自 keel 迁入） | 既有 `@UiApi` KSP 处理器 |
| `keel-xr-ui` | 新的 Kotlin-first 声明式 UI 核心：Runtime/Layout/Widgets/Theme/Input/DisplayList/XML+MVVM IR；不依赖 Keel/OpenVR/Compose |
| `keel-xr-ui-designer` | JVM 可视化设计器（后续） |
| `keel-xr-api` | 空间窗口/容器/事件/运行时契约 |
| `keel-xr-openvr` | OpenVR + D3D11/D2D/DirectWrite 渲染与输入适配（C++ 薄适配层） |

规划中的其他 runtime（OpenXR、mock 等）只作为新的渲染/输入后端，不另造 UI 模型。

## 规范

见 [AGENTS.md](AGENTS.md)；第三方依赖与许可遵循 `keel/AGENTS.md` 与 `keel/doc/thirdparty-licensing.md`，不 vendor 上游源码/二进制。
