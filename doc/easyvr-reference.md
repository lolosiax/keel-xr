# EasyVROverlayUIEngine 参考清单（能拿什么、怎么拿）

> 调研对象：`C:\Users\20988\AppData\Local\Temp\kv-research\EasyVROverlayUIEngine`（`master` @ `8fb3debfadfe3168dd8b92246312b5dc81659cfc`，本地为稀疏检出：`docs/`、`engine/`、`sdk/` 部分文件）
> 日期：2026-12-27；用途：`keel-xr-ui` / `keel-xr-openvr` 实现时的行为规格与算法参考。

## 0. 结论与许可证红线

- **根目录没有 `LICENSE` / `COPYING` / `NOTICE`**（仅 `.gitignore`、`build.bat`、`install.bat`、`readme.md`）。只有其内部第三方目录（asio、uni_algo、pybind11、Rime 等）各有自己的许可证。
- 因此：**不能直接拷贝它的源码/头文件/文档文本入库或再分发**；可借鉴的是**思想、协议结构、数学公式、数值常量、命令枚举语义**，落到本仓必须自己重写并补测试。
- 它的第三方依赖一律不得入库；本仓需要的只走 `tools/thirdparty/manifest.json` 拉取与许可登记。
- 不要整体移植它的 C++ SDK/Engine：无许可证 + 强耦合 C++ 继承/绝对坐标 + 完整 IPC 服务架构，和 Kotlin-first 方向冲突。

## 1. 仓库清单与规模

| 目录 | 文件数 | 说明 |
| --- | --- | --- |
| `engine/` | 842（自研 `src` 163 个约 29,133 行；`actions` 13 个 JSON 约 3,004 行；`third_party` 660 个） | 独立 Engine 进程：OpenVR、输入路由、D3D11/D2D 渲染、IME Provider 管理、屏幕捕获、服务托管、TLS IPC |
| `sdk/engine_interface/` | 341（本地可读 `src` 106 个约 13,233 行；`third_party/uni_algo` 70 个） | 控件库 + 窗口/布局/命中/事件 + 绘制命令缓冲 + 文本/IME 接口（绝对坐标模型） |
| `sdk/api/` | 312（C++ 80、Python 232） | C++/Python SDK 绑定与示例 |
| `docs/` | 4 个共约 7,565 行 | `engine.md`（协议/状态机/绘制命令字段）、`cpp.md`、`python.md`、`application_manifest.md` |
| `app/` | 3,681（`ime` 3,385 多为 Rime/词典/第三方） | Desktop、FileManager、TaskManager、EasyVRScreen、Form Designer、虚拟键盘、IME |

## 2. 模块要点（文件均相对其仓库根）

### 2.1 OpenVR 驱动（`engine/src/driver/steamvr/`）

- `overlay_manager.h:21-83` / `.cpp:295-361,432-449`：`CreateOverlay`、`SetOverlayInputMethod(None)`、`SetOverlayFlag(IsPremultiplied,true)`、`Texture_t{ptr, TextureType_DirectX, ColorSpace_Gamma}`，仅 generation 变化时重提交；背面用 `VRTextureBounds{1,0,0,1}`。
- `overlay_manager.cpp:707-738,826-1025`：曲面（Curvature）换算、正/背面/分段创建；`overlay_sort_order.h:5-10`：窗口/激光/圆点排序号 0/1000/1001。
- `overlay_manager.cpp:111-248,1270-1332`：双手激光束 + 命中圆点 Overlay（程序生成径向贴图、沿切平面放置、宽度按头显距离限幅）。
- `steamvr_input.cpp:31-41,57-74,121-149,183-207` + `engine/actions/*.json`：pose set + 左右手 interaction set（按手 `ulRestrictedToDevice`，激活手 `k_nActionSetOverlayGlobalPriorityMax`）；`GetPoseActionDataForNextFrame` 及 80ms 指针姿态回退混合；12 类手柄绑定 JSON。
- `geometry/curve_segment.cpp:11-72`：按 1mm 矢高分段背面曲线。

### 2.2 输入路由与指针（`engine/src/core/`、`engine/src/driver/input/`）

- `input_router.h:58-150` / `.cpp:468-540,700-862,1118-1178,1242-1285`：全局当前窗口、切窗排空（`DRAIN_TIMEOUT`）、任务队列（system/control/input/recovery）、快捷键、IME/layout provider 注册、指针事件合并、键路由。
- `laser_pointer_filter.cpp:35-153`：激光平滑/点击/双点/捏合/滚轮量化参数。
- `input_provider_manager.h:17-150`：IME/layout 作为独立进程按 role 注册、超时回退。
- `ui_runtime_input.cpp:209-370,1171-1339,1400-1600`（SDK）：窗口/手柄/控件命中、按下/抬起/捕获、窗口移动/旋转/缩放/曲率、双臂冲突检测。

### 2.3 渲染（`engine/src/driver/graphics/graphics_renderer.cpp`）

- `:94-151` 颜色 `0xRRGGBBAA`、纹理格式/缓存上限。
- `:649-800` DirectWrite 文本格式/布局缓存（两代缓存、LRU）；`:802-1038` `DrawTextLayout`、富文本、圆角矩形/椭圆。
- `:1044-1068` RGBA→BGRA 预乘；`:1112-1190` 屏幕旋转矩阵、等尺寸线性/否则 `HIGH_QUALITY_CUBIC`。
- `:1528-1551` D3D11 + D2D1 + DirectWrite 创建、灰度抗锯齿；`:1574-1736` 设备丢失恢复、`get_surface`（尺寸/`revision`/screen/laser 变化才重绘；`CopySubresourceRegion`→`GenerateMips`→提交，双缓冲提交纹理）。
- **注意：原引擎没有 blur、shadow、渐变、动画、透明度图层**；只可参考 D2D/DirectWrite 执行与 mip 提交流程。

### 2.4 屏幕捕获（`engine/src/driver/graphics/screen_capture.*` 等）

- Desktop Duplication、staging 复制、`SHARED_NTHANDLE|SHARED_KEYEDMUTEX` 共享纹理与 keyed mutex、光标合成、FPS 统计（1s 窗口/500ms 上报/0.1 阈值）。

### 2.5 SDK（`sdk/engine_interface/src/`）

- 窗口模型 `easyvrui/control/window.h:36-240`：标题栏/边框/8 个旋转手柄/参考对象、`physical_scale`、`curvature`、启动定位 `none/center`。
- 运行时 `easyvrui/core/ui_runtime.h:44-154`：`interaction_target_t`、`ray_hit_t`、`capture_state_t`、`pointer_state_t`、光标闪烁 500ms、摇杆滚动参数。
- 控件 102 文件（绝对 `rect`，容器管理布局，无流式布局）：label/rich_label/button/checkbox/radiobutton/textbox/text_editor/combobox/datetime_selector/file_address_bar/listbox/grid/listview/treeview/numericupdown/slider/progressbar/panel/scrollpanel/splitter/image/screen/tabcontrol/tabpage/menu_container/menubar/menuitem/toolbar/toolbar_button/blank/container_control 等 + `dialog/*`。
- 绘制命令：`engine/src/render/drawing_context.h:18-36`（15 个命令）、`drawing_reader.h:12-29`（枚举）、`render/command/*.h`（字段）、`docs/engine.md:2211-2417`（字段语义）；`sdk/engine_interface/src/drawing_buffer.cpp:26-260` JSON 编码。
- 样式 `easyvrui/render/render_style.h:11-82`：全部颜色/字号/边距/滚动条/标题栏/输入条/弹窗度量、`get_disabled_color` = alpha/2。
- 文本 `driver/text/text_engine.h:23-30` / `.cpp:172-419`：measure/hit/caret/selection/DirectWrite；`input/input_provider.h:17-123`：layout/ime 角色与 `commit_text`。
- 增量更新 `ui_runtime_session.cpp:1508-1769`：metadata delta、按节点缓存命令、仅 `order` 变化；`command_renderer.h/.cpp` 每对象 4 个 node（主体/overlay/后段/提示）。

### 2.6 应用（`app/`）

- Desktop（`.easyvruifrm` 生成 UI、应用清单启动）；FileManager（listview + 自定义 icon grid + 文件监视）；TaskManager（tab + listview，100ms 刷新）；EasyVRScreen（多屏显示、配置持久化 1000ms 轮询）；Form Designer（控件注册表/属性面板/画布/导出 C++/Python）；虚拟键盘 `standard_104` + Rime 中文/日文 IME。

### 2.7 协议（仅结构参考，不要照搬）

- `docs/engine.md:100-130`：8 字节小端长度头 + UTF-8 JSON；TLS + 公钥指纹 + HMAC 挑战（`:134-213`）；`present` 增量节点命令（`:329-592`）；输入 provider/键路由（`:849-1247`）；推送事件（`:1527-2154`）。

## 3. 建议“拿”的清单（按优先级，全部重写）

| 优先级 | 可拿内容 | 参考位置 | 落到我们哪里 |
| --- | --- | --- | --- |
| P0 | 绘制命令枚举与语义（15 条、`0xRRGGBBAA`、逻辑像素、clip 栈、文本/富文本规则） | `drawing_reader.h:12-29`、`drawing_context.h:18-36`、`docs/engine.md:2211-2417` | `keel-xr-ui` 的 `DisplayList` 命令集（首版取子集，按需增补） |
| P0 | Overlay 封装：`IsPremultiplied`、`InputMethod`、DirectX 纹理、key 命名、sort order、背面/曲面、handle 失效重建、generation 变化重提交、`WaitFrameSync` | `overlay_manager.cpp:295-449,707-1025`、`overlay_sort_order.h` | `keel-xr-openvr` overlay 管理器 |
| P0 | D3D11/D2D/DirectWrite 执行：BGRA8 预乘、双纹理、`GenerateMips` 后提交、D2D 路径/圆角/椭圆、DirectWrite 文本与布局缓存、灰度抗锯齿 | `graphics_renderer.cpp:649-1068,1528-1736` | `keel-xr-openvr` DisplayList 渲染器（另补 blur/shadow/gradient） |
| P0 | 空间/命中数学：`1000 px/m × physical_scale`、左上锚点→overlay 中心、曲率圆柱求交、左右手参考物、遮挡判断、`BEAM_MARGIN 64px` | `service_runtime.cpp:87-116,255-380,1372-1445,1591-1681`、`curve_segment.cpp` | 后续 `keel-xr-ui` 空间窗口/激光指针 |
| P1 | SteamVR action set：`/actions/easyvrui` + pose set、按手优先级、pose 回退、指针姿态混合、12 类手柄绑定 | `steamvr_input.cpp`、`engine/actions/` | `keel-xr-openvr/action_priority` 扩展与输入泵 |
| P1 | 指针体验参数：平滑系数、拖拽 12px、双点 36px/500ms、预捏合、滚轮死区/量化 | `laser_pointer_filter.cpp:35-153` | 输入泵/手势层 |
| P1 | 样式/度量默认值：字号、行高、滚动条、标题栏、弹窗、提示框参数（配色需按“浅色云母”重定） | `render_style.h:11-82`、`hover_tip.cpp:107-156` | `keel-xr-ui` 主题/默认度量 |
| P1 | 增量/缓存模型：节点命令缓存、`order`、metadata delta、window revision、仅在变化时重绘/提交 | `ui_runtime_session.cpp:1508-1769`、`graphics_renderer.cpp:1449-1478,1661-1736` | `keel-xr-ui` 脏标记；热路径按 keel 约定走二进制而非 JSON |
| P2 | 文本测量/编辑语义：measure/hit/caret/selection/grapheme、换行/选区/撤销重做/滚动条几何 | `text_engine.h`、`text_editor.h:18-174` | `keel-xr-ui` 文本基础设施与 DirectWrite 桥 |
| P2 | 桌面/屏幕捕获：Desktop Duplication、NTHANDLE+KeyedMutex、光标合成、帧率统计 | `screen_capture.*`、`screen_helper_server.cpp:1182-1268` | `keel-xr-openvr` 的 `BackdropProvider`（桌面源） |
| P2 | 输入法/虚拟键盘架构：provider 角色、语言选择、排空切窗、输入条与辅助表面定位 | `input_router.cpp`、`input_provider.h`、`docs/engine.md:1044-1247` | 后续 IME/虚拟键盘设计 |
| P2 | 设计器/控件语义清单：`.easyvruifrm` 类型化属性/集合、属性面板与代码导出思路 | `app/form_designer/` | 未来 `keel-xr-ui-designer` 功能清单 |

## 4. 明确不要照搬

- 整套 C++ SDK 控件树 / `ui_runtime` / 事件 / 序列化 / `ui_runtime_input`（257 文件，绝对坐标 + C++ 继承，与 Kotlin-first 冲突，且无许可证）。
- Engine 的 IPC/TLS/服务托管/多进程 provider 管理（`process_watch`、`desktop_application`、`keyboard_broker`）：面向独立 Engine 进程 + 多客户端 + Session 0 服务，Keel 插件是单进程 K/N，不需要。
- JSON 热路径协议与 base64 图片（`draw_image.pixel_data` 内嵌）：违反 keel「热路径用 CBOR/Protobuf/原始字节、大 ByteArray 不进 CBOR」，应改二进制 DisplayList + 共享纹理/blob。
- 整窗全量重绘策略：`get_surface` 任一 revision 变化即整窗 D2D 重录，无脏矩形/tile；只取其节点缓存思想。
- Rime/IME 应用、词典/文法模型、Python 绑定、Form Designer 实现、服务脚本、安装器：许可证复杂且与本仓无关。

## 5. 落地提醒

- 本轮（首版）实际借鉴：Overlay 创建/提交参数与 mip 流程（`IsPremultiplied`、`InputMethod_Mouse`、`SetOverlayMouseScale`、`TextureType_DirectX`、`GenerateMips`）；DirectWrite 字体/布局缓存思路；`0xRRGGBBAA` 颜色与逻辑像素约定；`revision` 变化才重绘/提交；绘制命令按扁平列表语义建模。
- 与我们设计的差异：`keel-xr-ui` 增加流式/约束布局、多种主题与材质（白玻璃/云母）、DisplayList 的圆角渐变/阴影/模糊/裁剪/图层命令；不要把它的绝对坐标控件模型带进来。
- 修改/实现相关代码时，同步更新本清单。
