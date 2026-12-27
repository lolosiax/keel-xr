# 第三方组件说明（THIRD-PARTY-NOTICES）

本仓库不提交第三方源码、单头文件或预编译二进制；所有第三方依赖都在构建期按固定版本 URL + SHA-256 下载校验到 `.gitignore` 的 `.cache/thirdparty/<lib>/<version>/`，许可证文本随仓库保存在 `tools/thirdparty/licenses/` 并随产物分发。

| 项目 | 用途 | 许可证 | 固定版本与来源 | 校验 / 接入方式 |
| --- | --- | --- | --- | --- |
| OpenVR SDK 头文件 | `ovr-mock-plugin/native` 的 `openvr.h`（不链接 Valve 运行库，运行期动态解析） | BSD-3-Clause | **2.18.4**：https://raw.githubusercontent.com/ValveSoftware/openvr/v2.18.4/headers/openvr.h | SHA-256 `8a60c7fca0541b5819da9b0ecdbaec9cb99a471887b652b62f034b96746b5fa9`；落到 `.cache/thirdparty/openvr/2.18.4/openvr.h`；许可文本 `tools/thirdparty/licenses/openvr/LICENSE` |
| Microsoft WebView2 SDK | `keel-plugin-webview/native` 的 WebView2 外壳 DLL（仅用头文件与 x64 Loader；WebView2 Runtime 由系统提供） | BSD-3-Clause | **1.0.3179.45**：https://api.nuget.org/v3-flatcontainer/microsoft.web.webview2/1.0.3179.45/microsoft.web.webview2.1.0.3179.45.nupkg | SHA-256 `70bd381c5d67f97a6a80294001cde125ab5b24b6d36098ad901d8e15efd752d0`；解出 `WebView2.h`/`WebView2EnvironmentOptions.h`/`WebView2Loader.dll`/`WebView2Loader.dll.lib` 到 `.cache/thirdparty/webview2/1.0.3179.45/`；许可文本 `tools/thirdparty/licenses/webview2/LICENSE` |
| Keel Image（Maven 工件 `moe.lolosia.keel:keel-image`） | `keel-xr-ui` 图片节点解码（PNG/JPEG/WebP/GIF、EXIF、降采样）；JVM 侧附带 `webp-imageio` | 上游 keel 清单登记：libpng（Libpng）、libjpeg-turbo（IJG OR BSD-3 OR Zlib）、libwebp（BSD-3-Clause）、zlib（Zlib） | 随上游 keel 版本发布到 Maven Local，静态链接进 klib | 本仓库不复制源码或二进制；许可证与来源见 `keel/keel-thirdparty/manifest.json` 与 `keel/doc/thirdparty-licensing.md` |

- 拉取：`powershell -NoProfile -ExecutionPolicy Bypass -File tools/thirdparty/fetch.ps1 -Name all`（支持 `HTTPS_PROXY` / `-Proxy`）；Gradle `nativeConfigure` 会自动调用。
- 防回归：`powershell -NoProfile -ExecutionPolicy Bypass -File tools/check-thirdparty.ps1`。
- 后续迁入的 UI/XR 原生依赖按同样方式在 `tools/thirdparty/manifest.json` 与 `tools/thirdparty/licenses/` 登记。
