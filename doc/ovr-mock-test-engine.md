# ovr-mock 测试引擎与 HTTP 调试接口

> 适用：`ovr-mock-plugin`（开发调试用 mock `openvr_api.dll`）。
> 启动：`.\gradlew.bat :keel-plugin-xr-ui:keelRun "-Pkeel.run.serveMs=120000" "-Pkeel.run.port=off"`（默认加载 mock；`KEEL_XR_RUNTIME=vr` 走 SteamVR；`-Pkeel.run.mock=false` 不加载 mock 插件）。

## 1. 能力概览

- 预览窗口默认 2:1（1280×640），是程序化 3D 场景（天空/地板网格/方块/光晕）+ 模拟 HMD 相机：
  - **单目视图**（默认）：整窗一块视角，按左眼内容显示（调试物体天蓝、SBS 贴图取左半）。
  - **双目 SBS 调试视图**：按 `B` 键或 `POST /view {"stereo":true}` 切换。左右半屏各渲染一眼：相机按 IPD（0.064m）水平偏移，场景内“双目调试标记”立方体按眼着色（左眼天蓝、右眼淡紫，等价 shader 用 eye uniform），用于核对左右眼独立渲染、IPD 视差与 SBS overlay 每眼半边采样。画面中缝与左右眼标注只在窗口显示，不写入 `/screenshot`。
- **DPI 与 1:1 像素渲染**：预览窗口线程启用 Per-Monitor V2 DPI 感知，默认逻辑 1280×640 按系统 DPI 换算为物理客户区（150% 缩放时为 1920×960）；输出缓冲、场景缓冲与悬浮窗合成均按物理像素 1:1 生成，`/screenshot` 返回物理像素尺寸，呈现时不再经过 Windows DPI 虚拟化或二次拉伸。场景/输出上限提升到 3840×2400，跨不同 DPI 显示器移动时处理 `WM_DPICHANGED` 重建缓冲；预览提示文字与标注随物理像素密度缩放。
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
| `GET /state` | 当前相机、触觉计数、预览视图模式（`view.stereo`）、所有 Overlay（handle/key/visible/dashboard/flags/transform/尺寸/alpha/sbs/backdrop_blur/transparent）、虚拟键盘状态（open/overlay/text）、轮盘状态（`wheel.visible/key_down/request`）、已注册与注入的 Action | 无 body |
| `GET /screenshot` | 返回最近一帧预览 PNG（场景 + 合成后的 Overlay） | `curl -s -o shot.png http://127.0.0.1:17171/screenshot` |
| `POST /mouse` | 注入 Overlay 鼠标事件（归一化坐标 0..1，左上原点） | `{"type":"click","x":0.5,"y":0.4}`；`type`: `move/down/up/click/scroll`；可选 `overlay`（key 或 handle，默认选中可见普通 Overlay，否则 Dashboard）、`button`（left/right/middle）、`delta`（scroll）、`pointer`（0 默认鼠标 / 1 左手 / 2 右手；也可写 `hand: "left"|"right"`），用于模拟多点触控 |
| `POST /key` | 注入系统虚拟键盘事件（经 `PollNextOverlayEvent` 的 `KeyboardCharInput/KeyboardDone/KeyboardClosed` 送达）；`type=esc` 另行经 mock 导出 `keel_xr_mock_take_key_esc_request` 触发 `KEY_ESC` | `{"text":"你好VR"}`；或 `{"type":"backspace"}` / `{"type":"enter"}` / `{"type":"close"}` / `{"type":"esc"}`；可选 `overlay`（默认当前打开键盘的 Overlay）。`text` 按 UTF-8 码点切分，模拟 SteamVR 每段 ≤7 字节的输入片段；模拟键盘的 `GetKeyboardText` 同步累积文本 |
| `POST /overlay` | 调整 Overlay | `{"key":"keel-xr.ui.gallery","visible":true,"alpha":0.8,"width":1.2,"sort_order":10,"input":"mouse","transform_kind":"hmd","x":0,"y":1.6,"z":-1.2,"yaw":0,"pitch":0,"roll":0,"premultiplied":true,"backdrop_blur":16}`（字段都可选） |
| `POST /view` | 切换预览渲染模式（单目 ↔ 双目 SBS 调试视图），窗口快捷键 `B` 等价 | `{"stereo":true}` 或 `{"toggle":true}` |
| `POST /camera` | 移动/旋转 HMD 相机 | `{"x":0,"y":1.6,"z":0,"yaw":15,"pitch":-5}`（yaw/pitch 单位为度，pitch 正向上） |
| `POST /pose` | 注入手柄绝对位姿（覆盖默认虚拟手柄）或 HMD 相机 | `{"device":"right","x":0.3,"y":1.2,"z":-0.5,"yaw":20,"pitch":0,"roll":0}`；`device`: `left/right/hmd`；`{"device":"right","reset":true}` 清除覆盖 |
| `POST /input/digital` | 注入 OpenVR 数字 Action 状态（供测试 `IVRInput::GetDigitalActionData`）；固定句柄：`keelxr/in/Wheel`→2、`keelxr/in/Confirm`→3、`keelxr/in/Modifier`→4（右手 grip，按住临时关闭坐标轴吸附） | `{"action":"/actions/test/in/Trigger","state":true}`；`action` 可为路径或数值 handle；`{"action":"keelxr/in/Modifier","state":true}` |
| `POST /input/analog` | 注入 OpenVR 模拟 Action（`GetAnalogActionData`） | `{"action":"/actions/test/in/Stick","x":0.25,"y":-0.5}` |
| `POST /operate` | 向窗口宿主注入操作模式切换请求（mock 导出 `keel_xr_mock_take_operate_request`，引擎轮询后发 `KEEL_XR_UI_EVENT_OPERATE`） | `{"mode":"toggle"}`（默认）/ `enter` / `exit` |
| `POST /wheel` | 轮盘输入注入（mock 导出 `keel_xr_mock_take_wheel_request`，引擎轮询后发 `WHEEL_KEY`/`WHEEL_X`/`WHEEL_CANCEL`/`WHEEL_SELECT`）；`open/close/toggle` 模拟按住轮盘键，`confirm`/`x` 模拟 X 确认，`cancel` 取消，`select` 按 `sector` 直接触发槽位 | `{"action":"open"}` / `close` / `toggle` / `confirm` / `x` / `cancel` / `back`（`cancel`/`back` 在子菜单内先返回上一级，根菜单才取消）；`{"action":"select","sector":"right"}`（`right/down_right/down/down_left/left/up_left/up/up_right`）；选择含 `children` 的槽位进入二级子菜单（轮盘保持展开，可继续 `select` 子项） |
| `POST /reset` | 复位相机、预览视图（回单目）、手柄覆盖、注入的 Action、待处理操作模式请求与轮盘请求/按键状态 | 无 body |

## 3. 典型验证流程

### 3.1 半透明 / 透明背板 / 毛玻璃材质

1. 启动插件（mock）：默认声明两个窗口并世界固定摆放在用户前方——主画廊 `keel-xr.ui.gallery`（16:9，1280×720dp 卡片 + 外延 DPI/底栏）与通知 `keel-xr.ui.notes`（9:16，720×1280dp）；每个窗口是独立 Overlay（纹理像素随 DPI/LOD 变化，默认 LOD `MEDIUM` 时主窗口 983×575）。默认处于操作模式（`KEEL_XR_OPERATE=0` 可改只读启动）。
2. 注入点击画廊“透明背板”chip（窗口表面归一化坐标按 `surfaceWidthDp × surfaceHeightDp`，可先截图定位；主窗口含右侧 30dp DPI 列与底部 46dp 操作条）：
   ```bash
   curl -s -X POST http://127.0.0.1:17171/mouse -d '{"overlay":"keel-xr.ui.gallery","type":"click","x":0.075,"y":0.36}'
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

- Overlay 鼠标：用 `/mouse` 注入移动/按下/抬起/滚轮/点击，验证窗口事件泵（插件 16ms 轮询 → `WindowManager` 边框命中或内容区转发 `UiRuntime` → 合成重绘 → 提交）。多窗口时必须用 `overlay` 指定窗口 key/handle；坐标是相对该窗口表面的归一化坐标（左上原点，含透明外延操作区：底部控制胶囊/扩展工具栏、右侧 DPI 竖条、右下缩放按钮）。预览窗口直接点选在单目与双目调试视图下均可用（双目时按光标所在半边选择对应眼相机）。
- **多点触控（键盘 Shift+A 场景）**：`/mouse` 的 `pointer`/`hand` 字段为 0/1/2 独立指针，C ABI 事件 `keel_xr_window_event.pointer` 透传，原生激光泵双手各自维护悬停/按下状态，键盘弹窗按指针隔离按下状态并支持 Shift 握持上档。示例（先点语言键切英文、再用左右手分别按住 Shift 与 A）：
  ```bash
  # 1) 鼠标默认指针点击语言键切英文
  curl -s -X POST http://127.0.0.1:17171/mouse -d '{"overlay":"keel-xr.ui.keyboard","type":"click","x":0.9,"y":0.96}'
  # 2) 左手(1)按住 Shift，不抬起；右手(2)点 A 后抬起；最后左手松开
  curl -s -X POST http://127.0.0.1:17171/mouse -d '{"overlay":"keel-xr.ui.keyboard","type":"down","x":0.1,"y":0.86,"pointer":1}'
  curl -s -X POST http://127.0.0.1:17171/mouse -d '{"overlay":"keel-xr.ui.keyboard","type":"click","x":0.3,"y":0.68,"pointer":2}'
  curl -s -X POST http://127.0.0.1:17171/mouse -d '{"overlay":"keel-xr.ui.keyboard","type":"up","x":0.1,"y":0.86,"pointer":1}'
  ```
  预期目标输入框插入大写 `A`，松开 Shift 后状态复位为小写；坐标以实际键盘 Overlay 截图/布局为准。
- 窗口操作模式：默认操作态显示基准边框控件；点击卡片底部透明空白、或 `POST /operate {"mode":"exit"}` 退出为只读（仅隐藏控件，内容区尺寸不变并冻结）；`POST /operate {"mode":"enter"}` 恢复操作态并恢复上次激活窗口。
  ```bash
  # 主窗口（默认 1280×720dp 卡片 → 表面 1310×766dp）锁定按钮中心约 (0.430, 0.965)
  curl -s -X POST http://127.0.0.1:17171/mouse -d '{"overlay":"keel-xr.ui.gallery","type":"click","x":0.43,"y":0.965}'
  # 悬浮底部操作条 1 秒后完整工具栏在默认胶囊左侧独立展开；离开 1.5 秒收起
  curl -s -X POST http://127.0.0.1:17171/mouse -d '{"overlay":"keel-xr.ui.gallery","type":"move","x":0.015,"y":0.965}'
  # 退出操作模式（点击操作条透明空白）
  curl -s -X POST http://127.0.0.1:17171/operate -d '{"mode":"exit"}'
  ```
- 键盘/IME（宿主窗口现使用 `keel-xr.ui.keyboard` 3D 悬浮弹窗，传统五排键盘；旧系统键盘路径仅保留给外部窗口/兼容测试）：
  - 先 `POST /operate {"mode":"enter"}`（当前默认只读启动），再点击通知窗口 `keel-xr.ui.notes` 快捷输入框（约表面归一化 `x=0.47, y=0.365`）→ 该窗口激活并聚焦，`/state.overlays` 出现 `keel-xr.ui.keyboard`（1120×450dp，宽 0.82m，正前下方），预览截图可见传统五排虚拟键盘；通过 `POST /mouse {"overlay":"keel-xr.ui.keyboard","type":"click","x":...,"y":...}` 点击键帽直接写入激活输入框，按 Esc/回车/点击外部失焦后弹窗自动注销。
  - 旧 SteamVR 系统键盘路径：点击某窗口内容区输入框 → 插件调用 `keel_xr_window_show_keyboard`（`ShowKeyboardForOverlay`），`/state.keyboard.open` 变 `true` 且 `overlay` 为该窗口 handle；随后注入文本与退格/回车：
  ```bash
  curl -s -X POST http://127.0.0.1:17171/key --data-binary $'{"text":"\xe4\xbd\xa0\xe5\xa5\xbdVR"}'   # 你好VR
  curl -s -X POST http://127.0.0.1:17171/key -d '{"type":"backspace"}'
  curl -s -X POST http://127.0.0.1:17171/key -d '{"type":"enter"}'     # Enter 提交并释放焦点 → /state.keyboard.open=false
  curl -s -X POST http://127.0.0.1:17171/key -d '{"type":"close"}'     # 系统键盘被关闭 → 焦点释放但文本保留
  ```
  点击另一窗口激活后旧窗口焦点清空、系统键盘收起（键盘/IME 只路由给唯一激活窗口）。注意在 Windows Git Bash 里直接 `-d '{"text":"你好"}'` 可能按本地代码页发送字节；中文请用显式 UTF-8（如上 `\x` 转义或 `--data-binary @文件`）。
- 窗口缩放 / DPI / LOD / 极坐标移动：
  - 右下角正方形缩放按钮位于主窗口表面约归一化 `(0.966, 0.970)`（初始 1280×720 时）；按下拖拽（可在面板内向左上拖小，真机射线按下后允许越界坐标拖大）→ 收到 `SIZE_CHANGED`，`/state` 的 `pixel_width/height` 随逻辑尺寸×DPI×LOD 变化。
  - 右侧纵向 DPI 竖条位于主窗口表面右缘 `x≈0.986`、`y∈[0.41,0.60]`；点击/拖动 → `DPI_CHANGED` 与 `width_meters`、`pixel_width/height` 同步变化（锁定位置后 DPI 竖条与缩放按钮隐藏且不可操作）。
  - 移动长胶囊（底栏中间宽按钮，约 `(0.486, 0.965)`）按住拖动 → 释放时 `POSITION_CHANGED` 且 `/state` transform 按极坐标更新；跟随视线模式下拖动会先切回世界锁定（`PLACEMENT_MODE_CHANGED`）。
  - 完整工具栏展开后按钮组在默认胶囊左侧：设置/跟随视线↔世界坐标/坐标轴；跟随视线切换后 `/state` 对应窗口 `transform_kind=2`（HMD 相对），切回世界 `transform_kind=1`。
  - LOD：`POST /pose {"device":"hmd","z":-0.8}` 靠近后约 120ms 升档（`LOD_CHANGED`、`pixel_width/height` 变大）；移远且持续约 600ms 降档（带 ±15% 回差）。
- 插件环境变量：`KEEL_XR_RUNTIME=vr|mock`（显式指定 OpenVR 运行时，优先于插件配置 `xrUi.runtime`；`vr`/`steamvr` 只用 SteamVR 不回退 mock，`mock` 只用 ovr-mock，留空/`auto` 优先 mock 再 SteamVR）、`KEEL_XR_DEMO_WHEEL=1`（注册演示轮盘槽位；默认关闭，生产不占扇区）、`KEEL_XR_OVERLAY_MODE=world|hmd`（默认 `world`；`hmd` 为跟随视线）、`KEEL_XR_OPERATE=0|1`（默认 1 操作态；0 为只读启动）、`KEEL_XR_SECOND_WINDOW=0|1`（默认 1 显示 9:16 通知窗口）、`KEEL_XR_THEME=<preset id>`、`KEEL_XR_STEREO=1`（各窗口双目 SBS 平行渲染：纹理宽为单眼两倍并置 `SideBySide_Parallel`）、`KEEL_XR_OVERLAY_WIDTH`、`KEEL_XR_ANCHOR_DISTANCE/LATERAL/HEIGHT`、`KEEL_XR_SHOW_TITLE_READONLY=0|1`、`KEEL_XR_AUTO_EXPAND=0|1`、`KEEL_XR_WHEEL_MODE=external|slots`、`KEEL_XR_AXES=1`、`KEEL_XR_GIZMO_SNAP=0|1`、`KEEL_XR_DUMP_FRAME=<path>`。下游联调时 `vrc-panel` 的 `runtimeMode` 需与 `keel-xr-ui` 的运行时一致（都用 mock：`runtimeMode=desktop` + `KEEL_XR_RUNTIME=mock` 或留 auto；都用 SteamVR：`runtimeMode=vr` + `KEEL_XR_RUNTIME=vr` 或配置 `xrUi.runtime: vr`），单一 OpenVR 初始化者切换完成前不能一个 vr 一个 mock。`/state` 的 overlay `transform_kind`（1=世界固定、2=HMD 相对）、`width_meters`（含外延操作区的整表面物理宽度）、`pixel_width/height`（LOD/DPI 后的单眼纹理像素，SBS 时宽为 2 倍）与 `sbs` 字段可用于自动化断言；预览不按眼显示整张 SBS 贴图，而是按当前视图选半边（单目取左半，双目各取对应半边）。
- Action 输入：
  ```bash
  curl -s -X POST http://127.0.0.1:17171/input/digital -d '{"action":"/actions/test/in/Trigger","state":true}'
  curl -s -X POST http://127.0.0.1:17171/input/analog  -d '{"action":"/actions/test/in/Stick","x":0.25,"y":-0.5}'
  curl -s http://127.0.0.1:17171/state   # 查看 actions 路径→handle 映射与注入状态
  ```
- 位姿与触觉：`/pose` 修改左右手位姿；调用 `TriggerHapticPulse` / `TriggerHapticVibrationAction` 后 `/state.haptic_count` 递增，预览窗口顶部显示触觉条。

### 3.4 轮盘（P1）与坐标轴 Gizmo / 3D Surface（P2）

- **轮盘**（`keel-xr.system.wheel`，480×480dp/0.62m，跟随头显 0.62m；展开时才注册并显示，收起即注销）：
  - 生产默认不注册示例槽位（避免占用左/上/下扇区挤掉下游 `vrc-panel`/`vrc-vrcft` 等插件槽位）；系统内置右扇区=操作模式（`window.operate.toggle`）始终可用。演示/联调需显式设置 `KEEL_XR_DEMO_WHEEL=1`，此时注册示例槽位：左=静音（`demo.toggleMute`）、上=「更多」子菜单（重置视图/截图）、下=禁用麦克风。
  - 只读态下展开/悬停/确认：
    ```bash
    KEEL_XR_OPERATE=0 ./gradlew.bat --no-daemon --console=plain :keel-plugin-xr-ui:keelRun "-Pkeel.run.serveMs=120000" "-Pkeel.run.port=off"
    curl -s -X POST http://127.0.0.1:17171/wheel -d '{"action":"open"}'
    # 左卡片中心归一化约 (0.175, 0.5)；悬停后 /wheel confirm（或 /wheel {"action":"x"}）
    curl -s -X POST http://127.0.0.1:17171/mouse -d '{"overlay":"keel-xr.system.wheel","x":0.175,"y":0.5,"type":"move"}'
    curl -s -X POST http://127.0.0.1:17171/wheel -d '{"action":"confirm"}'
    # 按方向扇区直接选择：右扇区 → 进入操作模式；操作模式内按 X（/wheel {"action":"x"}）退出
    curl -s -X POST http://127.0.0.1:17171/wheel -d '{"action":"select","sector":"right"}'
    curl -s -X POST http://127.0.0.1:17171/wheel -d '{"action":"x"}'
    ```
  - 按住/松开语义也可用 OpenVR Input 动作验证（模拟 R/Alt 或手柄左 X）：`POST /input/digital {"action":"OpenWheel"}`（等价 `/actions/keelxr/in/Wheel`）按住展开、松开时已悬停则触发否则取消；`POST /input/digital {"action":"Confirm","state":true}`（`/actions/keelxr/in/Confirm`）作 X 确认。插件日志应出现「轮盘展开 / 悬停 / 选择 / 收起」与 `窗口事件 OPERATE_MODE_CHANGED`。
  - `KEEL_XR_WHEEL_MODE=external`：系统隐藏默认轮盘 UI（不创建 `keel-xr.system.wheel`），但仍推送 `Opened/Hover/SlotSelected/Closed/OperateToggle` 事件序列（插件日志可见）。
  - **二级子菜单（需 `KEEL_XR_DEMO_WHEEL=1`）**：示例 UP 槽位为「更多」（子项：重置视图/截图）。`/wheel open` → `/wheel select {"sector":"up"}` 进入子菜单（日志「轮盘进入子菜单」），再 `/wheel select {"sector":"left"}` 触发 `demo.resetView` 并收起；子菜单内 `/wheel back` 或 `cancel` 返回上一级。
  - **设置对话框**：操作态下点击主窗口设置按钮（默认 1280×720 时表面归一化约 `(0.344, 0.970)`；悬浮操作区约 1s 自动展开工具栏）打开；`/key {"type":"esc"}` 或对话框 ×/关闭按钮退出（日志「设置对话框已关闭（Esc）」）。
  - **握持键关吸附**：`/input/digital {"action":"keelxr/in/Modifier","state":true/false}` 切换 `GizmoModifier` 事件（日志「坐标轴握持修饰键 held=… snap=…」）。
- **坐标轴 Gizmo**（`keel-xr.gizmo.<windowKey>`，360×360dp/0.35m，贴目标窗口中心并沿视线朝眼睛前移 0.055m，每帧按 HMD 位姿 billboard）：
  - 启动时即开启坐标轴：`KEEL_XR_AXES=1`（默认操作态；也可在操作态展开扩展工具栏点击坐标轴按钮）；锁定位置、退出操作模式或关闭坐标轴会注销 Gizmo Overlay（`/state` 不再出现 `keel-xr.gizmo.*`）。`KEEL_XR_GIZMO_SNAP=0` 可关闭吸附。
  - `/mouse` 对 `keel-xr.gizmo.keel-xr.ui.gallery` 注入：X 轴中点归一化约 `(0.635, 0.532)`（可先截图或按投影计算），拖向 `(0.76, 0.57)` → 窗口 `POSITION_CHANGED` 且 `/state` 的 `keel-xr.ui.gallery` 与 gizmo transform 的 x 同步平移（实测 0→0.09），日志出现「坐标轴触觉 tick」；Y 旋转环（XZ 平面 225° 处约 `(0.458, 0.431)`）拖到 `(0.498, 0.419)` → `ROTATION_CHANGED` + `POSITION_CHANGED`，`WindowStateSnapshot.worldTransform.yawDeg` 变化。
  - 3D Surface 默认策略 `AUTO`：无 `keel-xr.scene3d_register` 声明时不创建 Overlay、不评估位姿、不渲染、不拾取；`keel_xr_scene3d_set_mode` 可切 `NEVER/ALWAYS`。mock 预览以真实世界位姿与 billboard 朝向合成该 Overlay（截图可见悬浮在窗口前方的圆形坐标轴）。

## 4. 已知边界

- `/screenshot` 是预览窗口最近一帧（客户端输出分辨率，不含窗口上的 GDI 标注与底部提示文字），窗口最小化或隐藏时会停留在最后一帧；需要稳定输出时可先 `/camera` 或重新触发一次交互。
- 方向约定：相机 yaw 0 看向 -Z，pitch 正向上；手柄 `/pose` 使用同一约定。
- mock 的双目调试视图是两眼并排的软件模拟（IPD 平移、无畸变），不等价 SteamVR 真机的每眼渲染/合成行为；真机仍需核对 SBS 对齐与 `CompositorMirror` 背景采样。
- 背景模糊是 mock 合成期的模拟效果（对半透明像素透出的背景做模糊）；真机 `keel-xr-openvr` 需要接入 `BackdropProvider`/`GetMirrorTextureD3D11` 才能实现真实毛玻璃。
- 窗口 Overlay 纹理像素随 DPI 与 LOD 档位变化（`pixel_width/height` 不再恒等于逻辑 dp 尺寸）；mock `/mouse` 按归一化坐标映射到当前单眼纹理像素，引擎再按同一单眼像素尺寸还原归一化坐标，因此坐标不受 LOD/DPI 影响。mock `/mouse` 坐标被夹在 `0..1`，拖拽放大（越界坐标）在 mock 中只能用缩小方向验证，真机由控制器射线在按下锁定时支持越界。
