# 第三方组件说明（THIRD-PARTY-NOTICES）

本仓库不提交第三方源码、单头文件或预编译二进制；所有第三方依赖都在构建期按固定版本 URL + SHA-256 下载校验到 `.gitignore` 的 `.cache/thirdparty/<lib>/<version>/`，许可证文本随仓库保存在 `tools/thirdparty/licenses/` 并随产物分发。

| 项目 | 用途 | 许可证 | 固定版本与来源 | 校验 / 接入方式 |
| --- | --- | --- | --- | --- |
| OpenVR SDK 头文件 | `ovr-mock-plugin/native` 的 `openvr.h`（不链接 Valve 运行库，运行期动态解析） | BSD-3-Clause | **2.18.4**：https://raw.githubusercontent.com/ValveSoftware/openvr/v2.18.4/headers/openvr.h | SHA-256 `8a60c7fca0541b5819da9b0ecdbaec9cb99a471887b652b62f034b96746b5fa9`；落到 `.cache/thirdparty/openvr/2.18.4/openvr.h`；许可文本 `tools/thirdparty/licenses/openvr/LICENSE` |

- 拉取：`powershell -NoProfile -ExecutionPolicy Bypass -File tools/thirdparty/fetch.ps1 -Name all`（支持 `HTTPS_PROXY` / `-Proxy`）；Gradle `nativeConfigure` 会自动调用。
- 防回归：`powershell -NoProfile -ExecutionPolicy Bypass -File tools/check-thirdparty.ps1`。
- 后续迁入的 UI/XR 原生依赖按同样方式在 `tools/thirdparty/manifest.json` 与 `tools/thirdparty/licenses/` 登记。
