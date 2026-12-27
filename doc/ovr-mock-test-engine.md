# ovr-mock 测试引擎与 HTTP 调试接口

> 适用：`ovr-mock-plugin`（开发调试用 mock `openvr_api.dll`）。
> 启动：`.\gradlew.bat :keel-plugin-xr-ui:keelRun "-Pkeel.run.serveMs=120000" "-Pkeel.run.port=off"`（默认加载 mock；`KEEL_XR_RUNTIME=vr` 走 SteamVR；`-Pkeel.run.mock=false` 不加载 mock 插件）。

## 1. 能力概览

- 预览窗口是程序化 3D 场景（天空/地板网格/方块/光晕）+ 单目模拟 HMD 相机，Overlay 贴图按三维四边形投影合成，支持遮挡与 alpha 混合。
- 合成遵守 `VROverlayFlags_IsPremultiplied`：D2D 预乘 alpha 纹理不再二次乘 alpha。
- 本地 HTTP 测试接口（无第三方依赖，Winsock 实现）：
  - 默认 `http://127.0.0.1:17171`；`OVR_MOCK_HTTP_PORT=<port>` 可改，`0` 关闭；占用时顺延 +1..+9，实际地址写入 `%TEMP%\keel-xr-ovr-mock-http.txt`。
  - `GET /` 返回端点清单；所有 POST body 为扁平 JSON。
- 仅监听 `127.0.0.1`，随 `VR_ShutdownInternal` 停止。

## 2. HTTP 端点

| 方法与路径 | 作用 | 示例 body / 说明 |
| --- | --- | --- |
| `GET /state` | 当前相机、触觉计数、所有 Overlay（handle/key/visible/dashboard/flags/transform/尺寸/alpha）、已注册与注入的 Action | 无 body |
| `GET /screenshot` | 返回最近一帧预览 PNG（场景 + 合成后的 Overlay） | `curl -s -o shot.png http://127.0.0.1:17171/screenshot` |
| `POST /mouse` | 注入 Overlay 鼠标事件（归一化坐标 0..1，左上原点） | `{"type":"click","x":0.5,"y":0.4}`；`type`: `move/down/up/click/scroll`；可选 `overlay`（key 或 handle，默认选中可见普通 Overlay，否则 Dashboard）、`button`（left/right/middle）、`delta`（scroll） |
| `POST /overlay` | 调整 Overlay | `{"key":"keel-xr.ui.gallery","visible":true,"alpha":0.8,"width":1.2,"sort_order":10,"input":"mouse","transform_kind":"hmd","x":0,"y":1.6,"z":-1.2,"yaw":0,"pitch":0,"roll":0,"premultiplied":true}`（字段都可选） |
| `POST /camera` | 移动/旋转 HMD 相机 | `{"x":0,"y":1.6,"z":0,"yaw":15,"pitch":-5}`（yaw/pitch 单位为度，pitch 正向上） |
| `POST /pose` | 注入手柄绝对位姿（覆盖默认虚拟手柄）或 HMD 相机 | `{"device":"right","x":0.3,"y":1.2,"z":-0.5,"yaw":20,"pitch":0,"roll":0}`；`device`: `left/right/hmd`；`{"device":"right","reset":true}` 清除覆盖 |
| `POST /input/digital` | 注入 OpenVR 数字 Action 状态（供测试 `IVRInput::GetDigitalActionData`） | `{"action":"/actions/test/in/Trigger","state":true}`；`action` 可为路径或数值 handle |
| `POST /input/analog` | 注入 OpenVR 模拟 Action（`GetAnalogActionData`） | `{"action":"/actions/test/in/Stick","x":0.25,"y":-0.5}` |
| `POST /reset` | 复位相机、手柄覆盖与注入的 Action | 无 body |

## 3. 典型验证流程

### 3.1 半透明 / 透明背板 / 玻璃材质

1. 启动插件（mock）：默认画面是完整不透明画廊，叠在 3D 场景右侧（Dashboard 隐式摆放）。
2. 注入点击“透明背板”chip（760×960 页面内约归一化 `x=0.105, y=0.227`）：
   ```bash
   curl -s -X POST http://127.0.0.1:17171/mouse -d '{"type":"click","x":0.105,"y":0.227}'
   curl -s -o shot.png http://127.0.0.1:17171/screenshot
   ```
   预期：页面底色变透明，白色云母卡片（80–92% alpha）、玻璃/轻纱示例块（55%/25%）和文字透出后方 3D 场景，边缘与文字仍清晰；无发黑/发亮（预乘 alpha 处理正确）。
3. 验证材质可调：`POST /overlay {"key":"keel-xr.ui.gallery","alpha":0.6}` 后再截图；或 `POST /camera` 改变视角看透视遮挡关系。
4. **毛玻璃（真实背景模糊）**：当前 `keel-xr-openvr` 的 D2D 渲染器只实现半透明填充 + 高光描边 + 阴影的“云母玻璃”回退效果，尚未接 `BackdropBlur`/`BackdropProvider`（见设计文档第 4 节）。等实现后，本测试引擎可继续用 `/screenshot`、相机与 Overlay 位姿验证每眼/每视角背景采样与模糊；mock 侧后续可补“背景场景纹理读取”的演示源。

### 3.2 OpenVR 输入系统

- Overlay 鼠标：用 `/mouse` 注入移动/按下/抬起/滚轮/点击，验证 UI 事件泵（插件 16ms 轮询 → `UiRuntime` → 重绘 → 提交）。
- Action 输入：
  ```bash
  curl -s -X POST http://127.0.0.1:17171/input/digital -d '{"action":"/actions/test/in/Trigger","state":true}'
  curl -s -X POST http://127.0.0.1:17171/input/analog  -d '{"action":"/actions/test/in/Stick","x":0.25,"y":-0.5}'
  curl -s http://127.0.0.1:17171/state   # 查看 actions 路径→handle 映射与注入状态
  ```
- 位姿与触觉：`/pose` 修改左右手位姿；调用 `TriggerHapticPulse` / `TriggerHapticVibrationAction` 后 `/state.haptic_count` 递增，预览窗口顶部显示触觉条。

## 4. 已知边界

- `/screenshot` 是预览窗口最近一帧（客户端输出分辨率），窗口最小化或隐藏时会停留在最后一帧；需要稳定输出时可先 `/camera` 或重新触发一次交互。
- 方向约定：相机 yaw 0 看向 -Z，pitch 正向上；手柄 `/pose` 使用同一约定。
- mock 仍是单目预览，双目 SBS 与真实 SteamVR 合成行为需在真机验证。
