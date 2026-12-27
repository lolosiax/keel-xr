# ovr-mock 测试引擎与 HTTP 调试接口

> 适用：`ovr-mock-plugin`（开发调试用 mock `openvr_api.dll`）。
> 启动：`.\gradlew.bat :keel-plugin-xr-ui:keelRun "-Pkeel.run.serveMs=120000" "-Pkeel.run.port=off"`（默认加载 mock；`KEEL_XR_RUNTIME=vr` 走 SteamVR；`-Pkeel.run.mock=false` 不加载 mock 插件）。

## 1. 能力概览

- 预览窗口默认 2:1（1280×640），是程序化 3D 场景（天空/地板网格/方块/光晕）+ 模拟 HMD 相机：
  - **单目视图**（默认）：整窗一块视角，按左眼内容显示（调试物体天蓝、SBS 贴图取左半）。
  - **双目 SBS 调试视图**：按 `B` 键或 `POST /view {"stereo":true}` 切换。左右半屏各渲染一眼：相机按 IPD（0.064m）水平偏移，场景内“双目调试标记”立方体按眼着色（左眼天蓝、右眼淡紫，等价 shader 用 eye uniform），用于核对左右眼独立渲染、IPD 视差与 SBS overlay 每眼半边采样。画面中缝与左右眼标注只在窗口显示，不写入 `/screenshot`。
- Overlay 贴图按三维四边形投影合成，支持遮挡、alpha 混合与每眼投影；`SideBySide_Parallel/Crossed` 贴图在双目下按对应眼取左右半边（`Crossed` 交换），单目视图取左半；SBS 的物理宽高比按单眼逻辑尺寸计算。
- **毛玻璃模拟**：合成时对 overlay 未完全覆盖处的背景先做背景模糊（可分离盒式模糊两遍，近似高斯）。overlay 默认 `backdrop_blur=16`（输出像素），仅在贴图存在透明/半透明像素时启用；`/overlay {"backdrop_blur":0}` 可关闭做对照。它模拟平台合成期可按背景模糊的效果（对应设计文档第 4 节真机 `CompositorMirror` 采样），每眼视图各自模糊本眼背景。
- 合成遵守 `VROverlayFlags_IsPremultiplied`：D2D 预乘 alpha 纹理不再二次乘 alpha。
- 本地 HTTP 测试接口（无第三方依赖，Winsock 实现）：
  - 默认 `http://127.0.0.1:17171`；`OVR_MOCK_HTTP_PORT=<port>` 可改，`0` 关闭；占用时顺延 +1..+9，实际地址写入 `%TEMP%\keel-xr-ovr-mock-http.txt`。
  - `GET /` 返回端点清单；所有 POST body 为扁平 JSON。
- 仅监听 `127.0.0.1`，随 `VR_ShutdownInternal` 停止。

## 2. HTTP 端点

| 方法与路径 | 作用 | 示例 body / 说明 |
| --- | --- | --- |
| `GET /state` | 当前相机、触觉计数、预览视图模式（`view.stereo`）、所有 Overlay（handle/key/visible/dashboard/flags/transform/尺寸/alpha/sbs/backdrop_blur/transparent）、虚拟键盘状态（open/overlay/text）、已注册与注入的 Action | 无 body |
| `GET /screenshot` | 返回最近一帧预览 PNG（场景 + 合成后的 Overlay） | `curl -s -o shot.png http://127.0.0.1:17171/screenshot` |
| `POST /mouse` | 注入 Overlay 鼠标事件（归一化坐标 0..1，左上原点） | `{"type":"click","x":0.5,"y":0.4}`；`type`: `move/down/up/click/scroll`；可选 `overlay`（key 或 handle，默认选中可见普通 Overlay，否则 Dashboard）、`button`（left/right/middle）、`delta`（scroll） |
| `POST /key` | 注入系统虚拟键盘事件（经 `PollNextOverlayEvent` 的 `KeyboardCharInput/KeyboardDone/KeyboardClosed` 送达） | `{"text":"你好VR"}`；或 `{"type":"backspace"}` / `{"type":"enter"}` / `{"type":"close"}`；可选 `overlay`（默认当前打开键盘的 Overlay）。`text` 按 UTF-8 码点切分，模拟 SteamVR 每段 ≤7 字节的输入片段；模拟键盘的 `GetKeyboardText` 同步累积文本 |
| `POST /overlay` | 调整 Overlay | `{"key":"keel-xr.ui.gallery","visible":true,"alpha":0.8,"width":1.2,"sort_order":10,"input":"mouse","transform_kind":"hmd","x":0,"y":1.6,"z":-1.2,"yaw":0,"pitch":0,"roll":0,"premultiplied":true,"backdrop_blur":16}`（字段都可选） |
| `POST /view` | 切换预览渲染模式（单目 ↔ 双目 SBS 调试视图），窗口快捷键 `B` 等价 | `{"stereo":true}` 或 `{"toggle":true}` |
| `POST /camera` | 移动/旋转 HMD 相机 | `{"x":0,"y":1.6,"z":0,"yaw":15,"pitch":-5}`（yaw/pitch 单位为度，pitch 正向上） |
| `POST /pose` | 注入手柄绝对位姿（覆盖默认虚拟手柄）或 HMD 相机 | `{"device":"right","x":0.3,"y":1.2,"z":-0.5,"yaw":20,"pitch":0,"roll":0}`；`device`: `left/right/hmd`；`{"device":"right","reset":true}` 清除覆盖 |
| `POST /input/digital` | 注入 OpenVR 数字 Action 状态（供测试 `IVRInput::GetDigitalActionData`） | `{"action":"/actions/test/in/Trigger","state":true}`；`action` 可为路径或数值 handle |
| `POST /input/analog` | 注入 OpenVR 模拟 Action（`GetAnalogActionData`） | `{"action":"/actions/test/in/Stick","x":0.25,"y":-0.5}` |
| `POST /reset` | 复位相机、预览视图（回单目）、手柄覆盖与注入的 Action | 无 body |

## 3. 典型验证流程

### 3.1 半透明 / 透明背板 / 毛玻璃材质

1. 启动插件（mock）：默认画面是完整不透明画廊（1200×600，2:1），叠在 3D 场景右侧（Dashboard 隐式摆放，按当前视图水平可视半宽收敛偏移）。
2. 注入点击“透明背板”chip（1200×600 页面内约归一化 `x=0.075, y=0.36`）：
   ```bash
   curl -s -X POST http://127.0.0.1:17171/mouse -d '{"type":"click","x":0.075,"y":0.36}'
   curl -s -o shot.png http://127.0.0.1:17171/screenshot
   ```
   预期：页面底色变透明，白色云母卡片（80–92% alpha）、玻璃/轻纱示例块（55%/25%）和文字透出后方 3D 场景；卡片与文字清晰，无发黑/发亮（预乘 alpha 处理正确）。
3. **毛玻璃（模拟背景模糊）**：overlay 默认 `backdrop_blur=16`；透明背板开启后，卡片等半透明区域透出的背景先做模糊（每眼视图各自模糊本眼背景）。对照实验：
   ```bash
   # 关闭背景模糊：卡片下方背景恢复清晰，可与上一步截图对比
   curl -s -X POST http://127.0.0.1:17171/overlay -d '{"key":"keel-xr.ui.gallery","backdrop_blur":0}'
   # 也可把面板直接摆到调试物体前观察模糊色块透出
   curl -s -X POST http://127.0.0.1:17171/overlay -d '{"key":"keel-xr.ui.gallery","transform_kind":"absolute","x":0,"y":1.6,"z":-2.2,"yaw":0,"pitch":0,"roll":0}'
   ```
   说明：这是 mock 合成期的背景模糊模拟，对应设计文档第 4 节真机 `BackdropProvider`/`CompositorMirror` 的视觉效果；`keel-xr-openvr` 真机的背景采样尚未接入，当前 D2D 渲染器是半透明填充 + 描边 + 高斯投影的云母玻璃回退。
4. 验证材质可调：`POST /overlay {"key":"keel-xr.ui.gallery","alpha":0.6}` 后再截图；或 `POST /camera` 改变视角看透视遮挡关系。

### 3.2 双目渲染调试（画面并排）

1. 启动（可选 `KEEL_XR_STEREO=1` 让 overlay 走双目 SBS 2W×H 纹理；`KEEL_XR_OVERLAY_MODE=hmd` 走 HMD 跟随普通 overlay）。
2. 预览窗口按 `B`（或 `curl -s -X POST http://127.0.0.1:17171/view -d '{"stereo":true}'`）切到双目调试视图，窗口默认 2:1（1280×640）：左半为左眼、右半为右眼，各自独立相机（IPD 0.064m）与场景缓冲。
3. 场景中央有一个“双目调试标记”立方体：左眼天蓝（`#84D6FF` 系）、右眼淡紫（`#D8B8FF` 系）——等价 shader 里读 eye uniform 着色；左右并排即可核对两眼确实独立渲染，且物体相对背景有 IPD 视差。
4. overlay 合成：SBS 贴图在左眼取左半、右眼取右半（`Crossed` 交换）；普通单目贴图两眼共用整张。透明背板 + `backdrop_blur` 时每眼各自模糊本眼背景。`/state` 的 `view.stereo`、overlay 的 `sbs`/`pixel_width`（SBS 时为 2×逻辑宽）可用于自动化断言。
5. 再按 `B` 切回单目视图（显示左眼内容），`/reset` 也会回到单目。

### 3.3 OpenVR 输入系统

- Overlay 鼠标：用 `/mouse` 注入移动/按下/抬起/滚轮/点击，验证 UI 事件泵（插件 16ms 轮询 → `UiRuntime` → 重绘 → 提交）。预览窗口直接点选在单目与双目调试视图下均可用（双目时按光标所在半边选择对应眼相机）。
- 键盘/IME（模拟 SteamVR 系统键盘）：点击画廊输入框（1200×600 下约归一化 `x=0.256, y=0.843`）→ 插件因输入框获得焦点调用 `ShowKeyboardForOverlay`，`/state.keyboard.open` 变 `true`；随后注入文本与退格/回车：
  ```bash
  curl -s -X POST http://127.0.0.1:17171/key --data-binary $'{"text":"\xe4\xbd\xa0\xe5\xa5\xbdVR"}'   # 你好VR
  curl -s -X POST http://127.0.0.1:17171/key -d '{"type":"backspace"}'
  curl -s -X POST http://127.0.0.1:17171/key -d '{"type":"enter"}'     # Enter 提交并释放焦点 → /state.keyboard.open=false
  curl -s -X POST http://127.0.0.1:17171/key -d '{"type":"close"}'     # 系统键盘被关闭 → 焦点释放但文本保留
  ```
  注意在 Windows Git Bash 里直接 `-d '{"text":"你好"}'` 可能按本地代码页发送字节；中文请用显式 UTF-8（如上 `\x` 转义或 `--data-binary @文件`）。
- Overlay 模式与双目：插件支持环境变量 `KEEL_XR_OVERLAY_MODE=dashboard|hmd`（默认 dashboard；`hmd` 为 HMD 跟随普通 overlay，距离用 `KEEL_XR_OVERLAY_DISTANCE`，物理宽度用 `KEEL_XR_OVERLAY_WIDTH`）、`KEEL_XR_STEREO=1`（双目 SBS 平行渲染：纹理宽为逻辑宽两倍并置 `SideBySide_Parallel`）。`/state` 中对应 `dashboard`、`transform_kind`（2=HMD 相对）、`pixel_width`（双目时为 2×逻辑宽）与 `sbs` 字段；预览不按眼显示整张 SBS 贴图，而是按当前视图选半边（单目取左半，双目各取对应半边）。
- Action 输入：
  ```bash
  curl -s -X POST http://127.0.0.1:17171/input/digital -d '{"action":"/actions/test/in/Trigger","state":true}'
  curl -s -X POST http://127.0.0.1:17171/input/analog  -d '{"action":"/actions/test/in/Stick","x":0.25,"y":-0.5}'
  curl -s http://127.0.0.1:17171/state   # 查看 actions 路径→handle 映射与注入状态
  ```
- 位姿与触觉：`/pose` 修改左右手位姿；调用 `TriggerHapticPulse` / `TriggerHapticVibrationAction` 后 `/state.haptic_count` 递增，预览窗口顶部显示触觉条。

## 4. 已知边界

- `/screenshot` 是预览窗口最近一帧（客户端输出分辨率，不含窗口上的 GDI 标注与底部提示文字），窗口最小化或隐藏时会停留在最后一帧；需要稳定输出时可先 `/camera` 或重新触发一次交互。
- 方向约定：相机 yaw 0 看向 -Z，pitch 正向上；手柄 `/pose` 使用同一约定。
- mock 的双目调试视图是两眼并排的软件模拟（IPD 平移、无畸变），不等价 SteamVR 真机的每眼渲染/合成行为；真机仍需核对 SBS 对齐与 `CompositorMirror` 背景采样。
- 背景模糊是 mock 合成期的模拟效果（对半透明像素透出的背景做模糊）；真机 `keel-xr-openvr` 需要接入 `BackdropProvider`/`GetMirrorTextureD3D11` 才能实现真实毛玻璃。
