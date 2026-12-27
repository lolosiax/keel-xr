# keel-xr

Keel 公共的声明式 UI 与 XR 运行时仓库：一套 Kotlin UI 模型/节点树/主题/DisplayList，多个运行时后端（OpenVR/SteamVR 只是首个后端，后续可接 OpenXR、mock/JVM 预览等）。

## 当前状态

- 调研与方案阶段，仓库承载设计文档：[doc/keel-xr-ui-design.md](doc/keel-xr-ui-design.md)。
- 开发调试用 `ovr-mock-plugin/` 已从 `keel-vrc` 迁入本仓库：mock `openvr_api.dll` + 桌面预览窗口 + 键鼠虚拟手柄，仅通过开发启动的 `runPlugin` 加载，不进入任何发行包。
- Gradle 骨架与 `tools/thirdparty`（当前登记 OpenVR 2.18.4 头文件）已建立，用于构建 `ovr-mock-plugin`；后续 UI/XR 模块按同一规范接入。
- 现有 `keel:keel-ui`（`@UiApi` / `UiPage` / CBOR RPC 运行时）与 `keel:keel-ui-ksp` 拟迁入本仓库，保持 artifact 坐标、包名和 API 兼容；搬迁与 Gradle 接线随后进行。

```powershell
# 构建开发调试模拟器（仅开发 runPlugin 使用，不进入发行产物）
.\gradlew.bat :ovr-mock-plugin:native:nativeBuild
.\gradlew.bat :ovr-mock-plugin:keel-plugin-ovr-mock:keelPackage
```

## 模块边界

| 模块 | 职责 |
| --- | --- |
| `ovr-mock-plugin/` | 开发调试用 OpenVR 运行时模拟器（mock `openvr_api.dll` + 键鼠虚拟手柄），不进入发行包 |
| `keel-ui`（拟自 keel 迁入） | 既有 UI 契约/RPC/传输运行时，保持兼容 |
| `keel-ui-ksp`（拟自 keel 迁入） | 既有 `@UiApi` KSP 处理器 |
| `keel-xr-ui` | 新的 Kotlin-first 声明式 UI 核心：Runtime/Layout/Widgets/Theme/Input/DisplayList/XML+MVVM IR；不依赖 Keel/OpenVR/Compose |
| `keel-xr-ui-designer` | JVM 可视化设计器（后续） |
| `keel-xr-api` | 空间窗口/容器/事件/运行时契约 |
| `keel-xr-openvr` | OpenVR + D3D11/D2D/DirectWrite 渲染与输入适配（C++ 薄适配层） |

规划中的其他 runtime（OpenXR、mock 等）只作为新的渲染/输入后端，不另造 UI 模型。`keel-vrc` 的开发启动通过 `../keel-xr` 路径加载并打包本仓库的 `ovr-mock-plugin`。

## 规范

见 [AGENTS.md](AGENTS.md)；第三方依赖与许可遵循 `keel/AGENTS.md` 与 `keel/doc/thirdparty-licensing.md`，不 vendor 上游源码/二进制。
