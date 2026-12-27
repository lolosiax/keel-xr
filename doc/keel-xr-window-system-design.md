# keel-xr 可操作窗口系统设计（OpenVR Window System）

> 状态：P0 基准实现、P1 轮盘与 X 键接线/二级子菜单/设置对话框/宿主桥接、P2 系统级 3D Surface 与坐标轴 Gizmo 收尾已落地（2026-12-27，布局以 `doc/mockups/window-chrome-mockup.html` 最终确认稿为准）；弧面贴合渲染、自定义边框、D3D 物体网格等留待后续。
> 关联：[keel-xr-ui-design.md](keel-xr-ui-design.md)（视觉、双目/背景采样、响应式）、[ovr-mock-test-engine.md](ovr-mock-test-engine.md)（测试引擎）、[路线图与待办.md](路线图与待办.md)。
> 适用模块：`keel-xr-api`（契约）、`keel-xr-ui`（窗口状态机、基准边框绘制与交互）、`keel-xr-openvr`（多 Overlay 宿主、位姿、射线与键盘路由）、`ovr-mock-plugin`（调试与自动化验证）、`keel-plugin-xr-ui`（示例与回归）。

## 0. 结论摘要

- 可操作 UI 在 OpenVR 中以**窗口**形态存在：每个窗口 = 独立 Overlay 贴图 + 基准边框（Chrome）+ 内容区 + 操作状态。
- 窗口类型向 Windows 语义对齐：透明/不透明、有边框/无边框、以及自绘边框时的**功能区与命中区域声明**；**本阶段仅实现基准边框**（有边框、云母外观、标题居中）。
- 引入**操作模式**：通过轮盘里的 X 键进入（P0 由控制器菜单键/mock `/operate` 接入）；点击空白处（或再次 X）退出。非操作态**只读、冻结**，仅隐藏所有窗口控件，卡片与内容区尺寸保持不变；操作态下允许操作全部窗口，但**激活窗口全局唯一**（用于键盘/IME 输入）。
- 默认逻辑窗口采用标准横屏 **16:9**（`1280×720dp`，可声明 **9:16** 竖屏 `720×1280dp` 或自由比例），不再以 2:1 作为默认。
- 云母窗口卡片（本体）只包含居中标题与内容区；底部居中控制胶囊、右侧纵向 DPI 滑条、右下角正方形缩放按钮均位于**窗口卡片外部**的透明操作区上（胶囊左右无内容区域保持透明）。
- 控制胶囊默认只显示 3 个图标按钮（**锁定位置、位置调整、关闭**）；完整工具栏（**设置、跟随视线/锁定世界坐标、坐标轴**）作为**独立按钮组**在激光悬浮下方操作区约 1 秒后自动出现在默认胶囊左侧（不透明度 100%，**不推动默认操作栏位置**），离开约 1.5 秒后收起，可在设置中开关；按钮默认无文字，指针悬浮约 1 秒显示类似 HTML `title` 的一行提示。
- 缩放按钮与 DPI 竖条默认低透明度（约 0.34），激光悬浮时亮起约 2.6 秒；**锁定位置后 DPI 竖条与缩放按钮不可见且不可操作**，同时禁止移动与坐标轴调整。
- **自动分辨率分档（Window LOD）**：像 LOD 一样提供低/中/高档分辨率与配置公式；按窗口对眼睛的张角（等价于距离 + 物理尺寸）自动升降档，靠近变清晰、远离降档省性能，带迟滞与最短驻留。
- 位置调整（长胶囊按住拖拽）沿用户周围的**极坐标**调整；坐标轴工具为类 Maya 的三维变换手柄（带大小刻度吸附），以**悬浮在窗口前方、正对眼睛的假 3D Surface** 实现（参考 `E:\Godot\openvr-demo` 的三维物体操作与相机跟随面板思路），天然支持激光/射线拖拽与主题/LOD。该 billboard Surface 同时沉淀为**系统级 3D Surface 能力**，后续可用于绘制 D3D 物体；没有 3D 物体/未开启坐标轴时默认关闭以节省性能。
- 轮盘（Radial Menu）上提到 `keel-xr` 系统层：由 `keel-xr-ui` 提供跟随系统主题的默认轮盘，插件以**方向扇区**注册轮盘行为（系统自身在右扇区注册「进入/退出操作模式」，例如 vrc-panel 的静音注册在左扇区，互不冲突），控制显隐，或切换为「外部宿主」自行处理轮盘事件；本期只改本仓库，不改 vrc-panel。
- 窗口位置、放置模式、锁定、尺寸/DPI/LOD 档位、激活态、操作模式等变化，都通过契约事件通知拥有该窗口的插件。

## 1. 术语与范围

- **窗口（Window）**：一个可被指针/射线操作、可变换的 UI Surface；同一拥有者（插件）可创建多个窗口。
- **拥有者（Owner）**：创建窗口的插件（如 `keel-plugin-xr-ui`、`vrc-panel`），声明窗口类型/标题/内容与能力，并接收状态通知。
- **基准边框（Baseline Chrome）**：本阶段唯一实现的边框架构，见第 4 节。
- **功能区 / 命中区域（Chrome Region）**：窗口上具有特殊交互语义的矩形区域（拖拽、缩放、滑条、按钮、内容区等），对应 Windows 的 `WM_NCHITTEST` / 非客户区概念。
- **操作模式（Operate Mode）**：允许操作窗口边框与内容的全局状态；退出后进入**只读态（ReadOnly）**。
- **激活窗口（Active Window）**：操作态下唯一的键盘/IME 接收窗口（Windows 的“活动窗口”语义）。
- **锁定位置（Locked）**：冻结窗口几何（位置、旋转、缩放、DPI）的状态，只允许解锁/内容交互/关闭。
- **胶囊（Capsule）**：窗口底部居中的圆角图标控制栏。
- **坐标轴（Gizmo）**：类 Maya 的三维变换手柄（平移轴/旋转环 + 刻度吸附），以独立 billboard Surface 假 3D 呈现。
- **窗口 LOD**：按窗口对眼睛张角自动切换低/中/高纹理分辨率档位的机制（见 6.3）。
- **轮盘（Wheel / Radial Menu）**：系统级环形菜单，负责捕获轮盘键与 X 键，是进入操作模式的入口；由 `keel-xr` 提供默认实现与插件注册协议（见第 10 节）。

本阶段不做：自定义边框的完整渲染管线（只定义声明模型与契约，渲染留 P3）、多窗口层级管理器 UI、窗口最小化/最大化动画、跨进程独立窗口。

## 2. 窗口类型与声明模型

### 2.1 与 Windows 语义的对应

| Windows 概念 | keel-xr 对应 | 说明 |
| --- | --- | --- |
| 窗口背景透明/不透明 | `WindowBackground.OPAQUE / TRANSPARENT` | 是否透出 3D 场景；透明窗口可叠加 `BackdropBlur`（毛玻璃，见设计文档第 4 节） |
| 窗口边框 有/无 | `WindowFrame.BASELINE / NONE / CUSTOM` | `BASELINE` 为本文基准边框；`NONE` 无边框（内容自绘）；`CUSTOM` 由插件声明功能区 |
| 客户区 / 非客户区 | `ChromeRegion`（`CONTENT` / `CAPTION` / `RESIZE` / ...） | 命中区域表；基准边框内置，`CUSTOM` 由插件提供 |
| `WM_NCHITTEST` | `WindowHitTest` | 指针命中命中区域时返回语义化的 `HitTarget` |
| 活动窗口 | `WindowOperateState.activeKey` | 全局唯一，键盘/IME 只路由到它 |
| 拖动标题栏移动 | 胶囊「位置调整」/ 标题拖拽（扩展） | 本阶段用胶囊长键，不默认启用标题拖拽 |
| 最大化/最小化/关闭 | 关闭（本阶段）；最小化留待后续 | — |

### 2.2 窗口声明（Kotlin 契约草案）

所有窗口由拥有者声明；运行时可修改（标题、能力等），几何/锁定/模式由运行时权威维护（见第 8 节）。

```kotlin
@Serializable
data class WindowDeclaration(
    val key: String,                      // 全局唯一，如 "keel-xr.ui.gallery"
    val title: String = "",
    val background: WindowBackground = WindowBackground.OPAQUE, // OPAQUE / TRANSPARENT
    val frame: WindowFrame = WindowFrame.BASELINE,              // BASELINE / NONE / CUSTOM
    val aspect: WindowAspect = WindowAspect.LANDSCAPE_16_9,      // 默认 16:9；可选 PORTRAIT_9_16 / FREE
    val logicalSizePx: WindowSize = WindowSize(1280, 720),      // dp 逻辑尺寸；默认 16:9（9:16 用 720×1280）
    val dpi: Float = 1.25f,                                     // 逻辑→纹理缩放（界面密度），见 6.2
    val widthMetersAtDpi1: Float = 1.125f,                      // 卡片物理宽度（米）；DPI 不缩放物理尺寸
    val lod: WindowLodConfig = WindowLodConfig(),               // 自动分辨率分档，见 6.3
    val placement: WindowPlacementMode = WindowPlacementMode.WORLD,
    val follow: FollowSettings = FollowSettings(),
    val capabilities: WindowCapabilities = WindowCapabilities(), // 可缩放/可调 DPI/可关闭/可移动/可坐标轴
    val customRegions: List<ChromeRegion> = emptyList(),        // frame=CUSTOM 时生效（P3）
)
```

> 注：当前已落地代码的默认逻辑窗口仍为 2:1（`1200×600`），窗口系统 P0 落地时统一改为 16:9 默认（预览、mock 文档坐标与插件同步，9:16 作为可选预设）。

相关枚举（一个 `.kt` 一个顶层类型）：

| 类型 | 取值 | 说明 |
| --- | --- | --- |
| `WindowBackground` | `OPAQUE`, `TRANSPARENT` | 内容背景是否透明 |
| `WindowFrame` | `BASELINE`, `NONE`, `CUSTOM` | 本阶段只实现 `BASELINE` 渲染；`NONE` 退化为无控件纯表面；`CUSTOM` 只保证契约与命中解析 |
| `WindowPlacementMode` | `WORLD`, `FOLLOW_HEAD` | 锁定世界坐标 / 跟随视线 |
| `WindowAspect` | `LANDSCAPE_16_9`, `PORTRAIT_9_16`, `FREE` | 默认纵横比预设；默认 `LANDSCAPE_16_9`（1280×720），竖版用 `PORTRAIT_9_16`（720×1280） |
| `ChromeRegionKind` | `CONTENT`, `CAPTION`, `RESIZE_BR`, `DPI_SLIDER`, `CAPSULE_BUTTON`, `CUSTOM` | 功能区类型（`CUSTOM` 带 `command` 字符串） |
| `WindowCapabilities` | `resizable`, `dpiAdjustable`, `movable`, `closable`, `gizmoEnabled` | 锁定或插件能力不足时对应交互禁用 |

自定义边框声明（P3 实现渲染，本阶段契约先立）：`ChromeRegion(id, kind, rect(归一化), tooltip, iconId, command)`；运行时按 z 序做命中测试并映射到 `HitTarget`，语义交互（拖拽/缩放/滑条）复用基准边框控制器。

### 2.3 基准边框（本阶段唯一实现）

`WindowFrame.BASELINE` + `WindowBackground.OPAQUE` 为默认组合；`TRANSPARENT` 时内容区背景透明、边框胶囊仍为不透明云母材质。基准边框不随主题改变布局，只随主题取色/圆角（云母色板与圆角来自 `MicaStyle`）。

## 3. 窗口布局（基准边框）

逻辑坐标系左上原点，单位 dp（默认 dpi=1 时 1dp=1px）。**窗口逻辑尺寸 = 云母卡片本体尺寸**（默认 16:9 `1280×720dp`，竖版 `720×1280dp`）；原生表面/纹理在卡片外再留出透明外延操作区：右侧 30dp 的 DPI 列、底部 46dp 的操作条（默认表面为 `1310×766dp`，卡片位于 `(0,0,1280,720)`）。

```
                    ┌──────────────────────────────────────────────┐┌────┐
                    │         页面标题（居中，单行省略）             ││ DPI │  34dp
                    ├──────────────────────────────────────────────┤│ 竖条 │
                    │                                            ││    │
                    │              内容区域（填充）                 ││    │  686dp
                    │                                            ││    │
                    └──────────────────────────────────────────────┘└────┘
                    [ 扩展工具栏（左侧独立组）] [ 锁定 | 长胶囊 | 关闭 ] [缩放]  ← 46dp 透明操作条
```

- **窗口卡片**：圆角云母卡片（surface→surfaceAlt 渐变、边框、投影；激活态强调色描边与细光晕），只包含标题行与内容区。
- **标题行**：卡片顶部整行，文字水平+垂直居中，单行省略；默认高度 34dp。只读态是否显示标题由设置项 `showTitleInReadOnly` 决定（默认显示）；标题隐藏时仍保留占位，内容区尺寸不变。
- **内容区**：卡片内 `(0, 34dp, cardW, cardH-34dp)`；由拥有者提供（`keel-xr-ui` 节点树 / DisplayList）并按 `contentRect` 尺寸布局；边框只负责裁剪、平移与绘制 chrome。
- **仅隐藏控件**：只读态不重排内容、不改变卡片/内容区尺寸；只隐藏胶囊、扩展工具栏、DPI 竖条、缩放按钮、tooltip、坐标轴与激活高亮，并冻结内容交互。操作态进入也不改变内容区尺寸。
- **右侧 DPI 竖条**：卡片右侧外部 30dp 列（`x∈[cardW, cardW+30]`，`y∈[34dp, cardH]` 垂直居中，轨道 22×128dp，随内容高度收缩）；默认低透明度 0.34，悬浮/拖拽时亮起 2.6s，锁定位置后不可见也不可命中。
- **底部操作条**：卡片下方外部 46dp 高透明条（`x∈[0,cardW]`）；默认胶囊（38dp 高、水平居中）由 锁定(30) + 长胶囊移动(118) + 关闭(30) 组成；扩展工具栏（3×30 按钮）出现在默认胶囊左侧 8dp 处，作为独立按钮组；右下角缩放按钮 30×30dp 位于操作条最右（右缘对齐卡片右缘）。
- **尺寸下限**：`320×240dp`；栅格像素上限按单眼不超过 `2560×1600` 等比夹取（与原生 D2D 上下文统一缩放系数一致）。

## 4. 操作模式与只读态

### 4.1 状态流转

```
ReadOnly（默认）
  │  轮盘内按下 X 键（Wheel -> Operate 指令）
  ▼
Operate（激活窗口 = 上次激活窗口；无则为空）
  │  指针点击任意窗口空白处（不命中任何窗口/命中透明区）
  │  再次按 X / 轮盘关闭（可选）
  ▼
ReadOnly（清空激活窗口，收起键盘/IME）
```

- 进入操作模式：所有可见窗口显示基准边框控件；指针命中任意窗口内容或控件均可交互。
- 退出操作模式：
  - **空白处点击**：操作模式期间，指针在窗口外（或窗口透明未命中区）按下并抬起，即退出操作模式并进入只读态；
  - 再次 X 或关闭轮盘也可退出（具体与轮盘协议对齐，见第 10 节）。
- 只读态（操作冻结）：
  - 不响应任何内容区指针事件（点击/拖拽/滚轮/悬停反馈）、不响应键盘输入；
  - 仅隐藏控制胶囊、扩展工具栏、DPI 滑条、缩放按钮、坐标轴、tooltip 及所有 hover/pressed 态，**内容区尺寸与卡片尺寸保持不变**；
  - 标题是否显示按设置；内容以静态方式渲染（内容自身动画如进度条可运行，但不可交互）。
- 操作态激活窗口：
  - 全局唯一；在窗口内（内容或该窗口 chrome）发生 pointer down 时该窗口成为激活窗口（点 chrome 同样激活）；
  - 激活窗口显示激活高亮（边框/标题强调色、细微光晕）；非激活窗口仍可被指针操作（点击即激活）；
  - 键盘/IME 只发送给激活窗口；切换激活窗口时旧窗口 TextField 失焦并收起系统键盘，新窗口按焦点显示；
  - 点击空白退出操作模式时清空激活并收起键盘。

### 4.2 输入路由优先级

1. 全局操作模式拦截：X 键/空白点击等由窗口管理器处理，不再下发给内容。
2. 当前指向窗口的 chrome 功能区（缩放/DPI/胶囊/坐标轴）优先于内容区。
3. 内容区事件（move/down/up/wheel/key）带 `windowKey` 路由到对应窗口的 `UiRuntime`。
4. 只读态：内容区与 chrome 全部丢弃（仅保留窗口管理器的空白点击/X 判定）。

## 5. 控制胶囊（Capsule）

位置：底栏水平居中。默认**无文字、仅图标**，图标为 `keel-xr-ui` 矢量指令绘制（非位图资源）。

### 5.1 按钮定义（完整顺序）

| 序号 | 图标语义 | 提示文案（tooltip） | 功能 |
| --- | --- | --- | --- |
| 1 | 齿轮 | 设置 | 打开设置小对话框（第 6.7 节） |
| 2 | 眼睛 / 地球 | 跟随视线 / 锁定世界坐标 | 切换 `FOLLOW_HEAD` 与 `WORLD`；切换时保持当前世界位姿不跳变 |
| 3 | 坐标轴 | 坐标轴 | 显示 3D 变换手柄（第 6.6 节）；若当前为跟随视线，先切到世界锁定再进入 |
| 4 | 锁 / 解锁 | 锁定位置 / 解除锁定 | 切换锁定；锁定后禁用移动、缩放、DPI、坐标轴（第 5.2 节） |
| 5 | 抓手图标（长胶囊） | 按住拖动位置 | 按住拖拽沿极坐标移动窗口；宽度约占胶囊一半以上，是主要拖拽热区 |
| 6 | 叉号 | 关闭 | 请求关闭窗口（通知拥有者；默认直接关闭，拥有者可拦截，见第 8 节） |

- **默认紧凑模式只显示 3 个**：锁定位置、位置调整（长胶囊）、关闭；其余 3 个（设置、跟随/世界、坐标轴）位于扩展工具栏。
- 展开方式（已确认）：激光悬浮在下方操作区（底部操作条）约 **1 秒**后，扩展工具栏作为**独立按钮组**自动出现在默认胶囊左侧 8dp（不透明度 100%，定位为绝对左置，**绝不推动默认胶囊**）；指针离开操作区约 1.5 秒后收起；设置对话框中提供“悬浮操作区自动展开完整工具栏”开关；锁定位置后坐标轴禁用、移动禁用。
- 按钮默认无文字、仅矢量图标；指针悬浮约 1000ms 后显示一行 tooltip（位于按钮上方 8dp）；指针移开/按下/拖拽期间隐藏并重置计时。
- 按钮状态：normal / hover / pressed / disabled（能力关闭或锁定时）/ active（如坐标轴开启、锁定生效）；统一取自主题色板，不硬编码颜色。
- **Tooltip**：指针悬浮在按钮上约 **1000ms** 后显示一行短提示（同 HTML `title`），位于按钮上方 8dp、半透明深色气泡、无箭头或小尖角；指针移开立即隐藏；拖拽/按下期间不显示；同一时刻仅一个 tooltip；计时器在指针离开或按钮状态变化时重置。

### 5.2 锁定位置语义

锁定后冻结：
- 位置与旋转（位置调整长胶囊禁用、坐标轴禁用、标题/空白处拖拽禁用）；
- 窗口大小（右下缩放按钮禁用）；
- DPI（纵向滑条禁用）；
- 设置对话框中几何/DPI/跟随字段置为只读（其他展示型开关仍可改）。

锁定后仍允许：
- 内容区交互（操作态下）与激活切换；
- 解锁、关闭、设置中的非几何项。

解锁后恢复所有几何交互，并发送 `LockChanged` 事件。

## 6. 基准边框交互

### 6.1 缩放按钮（右下角正方形）
- 位于卡片外部底部操作条最右（右缘对齐卡片右缘），默认低透明度（约 0.34），悬浮/拖拽时亮起约 2.6 秒；只读态或锁定位置后不可见。
- 按住拖拽：按指针位移换算逻辑尺寸 `logicalSizePx`（换算系数 = 1 / 当前投影下的每 dp 屏幕像素），右下角跟随指针；
- 最小 `320×240dp`，最大受纹理像素上限约束；
- 默认从声明纵横比预设（16:9 横屏 / 9:16 竖屏 / FREE）开始；自由缩放允许改变比例，按住握持键可锁定当前纵横比（可选增强）；
- 拖拽中实时预览（重排内容 + 重绘边框）并对尺寸取整（4dp 对齐），释放时提交最终尺寸并发送 `SizeChanged`；
- 只读态不显示、不可见。

### 6.2 纵向 DPI 滑条
- 位于卡片右侧外部 30dp 列（缩放按钮上方），竖向轨道 + 圆形滑块 + 数值标签；滑动方向：上增下减；默认低透明度（约 0.34），悬浮/拖拽时亮起约 2.6 秒，拖拽时显示数值气泡；只读态或锁定位置后不可见；
- 取值范围 `0.5 ~ 2.0`（建议步进 0.05，拖动时显示数值 tooltip）；默认 1.25；
- DPI 语义（Android 最小宽度式）：**卡片物理宽度 `widthMetersAtDpi1` 不随 DPI 改变**；DPI 只改变界面密度与栅格分辨率，`逻辑尺寸 dp = 物理宽度 × dpPerMeter / dpi`，DPI 升高则逻辑 dp 变小、界面元素相对变大；`基础纹理像素 = round(dp × dpi)`；跨过阈值时重建纹理并重排；
- 拖动中限频（≤30Hz）重绘与事件通知，释放时提交最终值；锁定后禁用（显示禁用态）；
- DPI 是人工缩放/密度设置，与自动分辨率分档（6.3，LOD）解耦：最终渲染倍率 = `dpi × LOD 档位倍率 × 基础渲染增益(2.0) × 分辨率倍率(0.5~2.0，设置面板可调)`。

### 6.3 自动分辨率分档（Window LOD）

目标：仿 LOD 思路，窗口**靠近时自动换高清档、离远时自动降档**，看不清就靠近，同时避免多个窗口常驻高分辨率纹理占用 GPU/显存与重绘带宽。

**度量公式（张角模型）**：设窗口物理宽度 `W = widthMetersAtDpi1`（米，DPI 不缩放物理尺寸），窗口中心到眼睛距离 `d`（米）：

- 屏幕张角（度）：`θ = 2 · atan(W / (2d)) · 180 / π`
- 无 LOD 基础栅格宽：`W_base = logicalWidthPx · dpi`
- 1:1 采样所需宽（HMD 参考角分辨率 `PPD_ref`，px/度，默认 16，可配置或从 HMD 参数读取）：`W_need = θ · PPD_ref`
- 理想倍率：`s_ideal = clamp(W_need / W_base, s_min, s_max)`

**档位表（默认三档，可配置倍率与阈值）**：

| 档位 | 默认倍率 | 默认角度阈值（张角 θ） | 0.9m 宽窗口参考距离 |
| --- | --- | --- | --- |
| `LOW` | 0.5 | θ < 24° | d > 约 2.1m |
| `MEDIUM` | 0.75 | 24° ≤ θ < 48° | 约 1.0m ~ 2.1m |
| `HIGH` | 1.0 | θ ≥ 48° | d ≤ 约 1.0m |

- 角度阈值与距离阈值等价，配置可二选一；需要“贴近超清”时可把 `HIGH` 倍率提到 1.25 或配合手动 DPI 上调。
- 最终纹理尺寸：`texW = clamp(round(logicalW × dpi × tierScale), minTexW, maxTexW)`，`texH` 按逻辑比例同理；双目 SBS 时宽再 ×2。**布局始终按 dp 计算，不随档位重排**，只是栅格分辨率与重绘精度变化。
- 配置草案：

```kotlin
@Serializable
data class WindowLodConfig(
    val enabled: Boolean = true,
    val tiers: List<LodTier> = listOf(LodTier(LOW, 0.5f), LodTier(MEDIUM, 0.75f), LodTier(HIGH, 1.0f)),
    val angularThresholdsDeg: List<Float> = listOf(24f, 48f), // MEDIUM / HIGH 的进入阈值
    val referencePpd: Float = 16f,        // 仅用于按公式推导/校验可选档位
    val hysteresis: Float = 0.15f,        // 升/降档回差 ±15%，防止边界抖动
    val promoteDelayMs: Int = 120,        // 靠近升档快速响应
    val demoteHoldMs: Int = 600,          // 远离降档需持续驻留，避免来回跳
    val evalIntervalMs: Int = 100,        // 至多 10Hz 评估距离/张角
    val forceTier: LodTier? = null,       // 调试或设置里强制档位
)
```

- 迟滞与驻留：升档需 `θ ≥ 阈值 × (1 + h)` 且持续 `promoteDelayMs`；降档需 `θ ≤ 阈值 × (1 - h)` 且持续 `demoteHoldMs`；手势拖拽/缩放/DPI 调整进行中暂缓降档，松手后统一评估。
- 评估与重建：引擎线程 ≤10Hz 取 HMD（或最近眼）到窗口中心距离；只有档位或像素尺寸真正变化时才重建离屏纹理与 Mip 链，其余帧复用；窗口隐藏/只读且不可见时不做评估。
- 与锁定关系：锁定位置只禁人工几何操作（移动/缩放/DPI/坐标轴）；**LOD 仍保持自动**（属于性能策略），设置里可切自动/强制低中高。
- 通知与可观测：档位变化发送 `LodChanged` 事件（含档位、纹理尺寸、张角）；mock `/state` 暴露 `lod_tier` 与纹理尺寸；单测覆盖阈值、迟滞回差与夹取。
- 全局预算（可选 P2）：多窗口总纹理字节超预算时，按距离/激活态优先降低远处窗口档位；单窗口纹理上限仍沿用 `kMaxOutputWidth/Height`。

### 6.4 位置调整（长胶囊，极坐标）
- 按住长胶囊拖动时进入移动状态：以**开始拖拽时用户头显的水平位置**为极点（如有站立空间原点可切换为原点，见设置）；
- 默认映射：
  - 水平移动 → **方位角 θ**（围绕用户转动，步进 1°/像素系数）；
  - 垂直移动 → **半径 r**（推近/拉远，范围 0.5~5.0m）；
  - 按住握持键时垂直移动改为**高度 y**（离地 0.3~3.0m）；
- 窗口朝向：移动过程中始终让窗口正面朝向用户位置（保持水平、不倾斜），保持跟随模式时仍读取 `FollowSettings`；
- 拖动期间显示简短数值 tooltip（θ / r / y），每跨过一定步进给一次轻触觉；释放后提交世界位姿并发送 `PositionChanged`；
- 世界锁定模式的窗口直接更新绝对变换；跟随视线模式按住长胶囊时先自动切换为世界锁定（并通知模式变化），避免松手后回弹。

### 6.5 跟随视线 / 锁定世界坐标
- `FOLLOW_HEAD`：窗口相对头显的位姿由 `FollowSettings` 计算（距离、俯仰偏移、是否保持水平 `keepHorizon`、是否贴合视角球弧面 `curvedSurface` 及半径），每帧跟随并做平滑（延迟 ≤80ms，避免眩晕）；因为距离随头显变化，LOD 会自动跟随距离换档；
- `WORLD`：固定在 Standing 空间绝对位姿，不随头显移动/转向；
- 两模式互切时以“当前实际世界位姿”为新模式的初始值，保证画面不跳变：
  - FOLLOW → WORLD：把当前跟随计算结果固化为绝对变换；
  - WORLD → FOLLOW：保留当前朝向/距离，换算为相对头显的偏移量（若 `keepHorizon` 开启则仅保留水平方位）；
- 模式变化发送 `PlacementModeChanged`。

### 6.6 坐标轴（3D 变换手柄）

**方案比较**：

1. **真 3D 场景几何**：参考 `E:\Godot\openvr-demo` 的三维物体操作（`misc/SmallCube.gd` 的物体变换/物理、`player/HandInteraction.gd` 的手部碰撞与触觉、`stereo_overlay/dashboard.gd` 让面板跟随相机的换算）。它需要应用拥有完整 3D 渲染与深度通道；`keel-xr-openvr` 是 SteamVR Overlay 插件，OpenVR 只能提交 2D 纹理四边形，无法向合成器注入任意 3D 网格，因此把该思路用于 **mock 3D 预览中的真 3D 演示**，不作为真机默认实现。
2. **假 3D billboard Surface（采用）**：为坐标轴创建独立 Overlay（key 如 `<windowKey>.gizmo`），悬浮在目标窗口前方、**始终正对眼睛（billboard）**，在手柄纹理内部用 3D 投影数学绘制类 Maya 的三轴/圆环/刻度；因为本质是平面 DisplayList，天然复用主题、DPI、LOD、双目 SBS 与射线拾取，不需要额外 3D 渲染通道。

**实现要点（假 3D Surface）**：

- 位置与尺寸：锚定在窗口中心（或当前变换原点）并沿视线方向前移一小段（避免与窗口平面 z-fighting），物理尺寸约 0.35m×0.35m（360×360dp，默认最高档 LOD 保证刻度清晰）；每帧按 HMD 位姿 billboard；不参与“空白点击退出操作模式”判定，也不抢键盘焦点。
- 绘制：基于当前眼睛/相机位姿把手柄的三维几何投影到平面纹理上——平移 X（红）/Y（绿）/Z（蓝）三轴箭头、绕三轴的椭圆旋转环、中心屏幕平行方块；轴与环旁绘制**刻度**：平移大刻度 `0.10m` / 小刻度 `0.01m`，旋转大刻度 `15°` / 小刻度 `5°`；操作中显示数值 HUD（位置/角度）。
- 命中与拖动：控制器射线先命中 gizmo 表面得到 2D 坐标；按与轴段/椭圆环/中心方块的屏幕距离阈值（约 12dp）选择手柄，优先级：中心方块 > 轴/环。扳机拖拽时：
  - 平移轴：指针 2D 位移投影到该轴在当前视角的 2D 投影方向，按投影长度换算回世界米（透视修正）；中心方块映射表面平面 Δxy；
  - 旋转环：以环中心为圆心取指针角度变化（atan2 差）映射到对应轴角度；
  - 接近刻度时自动吸附并触觉 tick；按住握持键临时关闭吸附；
- 提交：松开扳机提交窗口世界位姿并分别发送 `PositionChanged` / `RotationChanged`；锁定位置或非操作模式时禁用/隐藏；关闭坐标轴或切换激活窗口时销毁/隐藏 gizmo Overlay。
- mock：预览窗口可按真 3D 方式画出同一手柄（利用已有深度/遮挡），用于核对投影与吸附数值；真机只走 billboard Surface。

**6.6.1 系统级 3D Surface（记录：操作方式与默认关闭策略）**

这套 billboard Surface 不只服务坐标轴：后续计划用它来**绘制 D3D 物体**（3D 预览、模型、立体控件等），因此记录为系统的一项默认能力，操作方式统一如下：

1. **声明**：任何 3D 内容以 `Scene3dSurface` 声明（key、物理/逻辑尺寸、`billboard` 策略：正对眼睛 / 仅水平对齐 / 固定朝向、锚点：窗口中心 / 世界点、LOD 默认强制 `HIGH`、是否接收指针事件）；坐标轴 gizmo 就是系统内置的一个 `Scene3dSurface`。
2. **位姿更新**：每帧（或头显变化超过阈值时）取 HMD/眼睛位姿，位置 = 锚点 + 沿视线前移偏移，朝向由相机反向构造（仅 yaw/pitch 或完全对齐），写入 Overlay 绝对变换；不跟随头显的锚点保持世界固定。
3. **投影绘制**：使用与 HMD 一致的 FOV/纵横比做透视投影（可复用 `ui_engine` 的相机参数），把 3D 内容绘制到平面纹理：当前坐标轴用 DisplayList 画投影后的轴/环/刻度；后续 D3D 物体可由 D3D11 离屏渲染到同一张 Overlay 纹理（或先入 DisplayList 的纹理指令）。双目时按眼投影或 SBS 输出。
4. **拾取与交互**：控制器射线先与 Surface 平面求交得到 uv，再查 Surface 内维护的投影后命中图（轴段/环/物体轮廓，带深度排序）；拖拽按屏幕投影/反投影换算成 3D 位移或旋转；事件注入沿用窗口指针队列；不抢键盘焦点，默认不参与「空白点击退出操作模式」判定。
5. **默认关闭与按需启用**（性能约束）：系统设置 `scene3d.mode = AUTO | NEVER | ALWAYS`，默认 `AUTO`：
   - 当当前 overlay 场景**没有任何 3D 物体 / 3D Surface 声明**（未开启坐标轴、插件未注册 D3D 物体）时，**不创建 Overlay、不评估位姿、不渲染、不参与拾取**；
   - 仅当坐标轴开启或插件声明了 3D 物体时才创建/启用；移除后隐藏并可回收缓存；
   - 使用 LOD/尺寸上限与窗口一致，拖动期间只提交该小 Surface 的 revision，不牵连普通窗口。
   - 记录用途：以后画 D3D 物体时直接复用此生命周期与默认关闭策略，避免「没 3D 内容也常驻一个 3D Surface 开销」。

### 6.7 设置对话框
- 点击胶囊设置图标打开，小尺寸居中卡片（默认 380×440dp，可随内容），带基准边框但无胶囊底栏（仅标题 + 关闭）；模态：打开期间阻挡下层窗口内容输入，Esc/关闭图标退出；
- 字段（精确输入用 TextField + 步进按钮，改动即时生效，拖动/输入节流后提交）：
  - 显示：只读态显示标题、展开完整工具栏、窗口不透明度；
  - 跟随：模式（跟随视线/锁定世界）、保持与地面水平（`keepHorizon`）、贴合视角球弧面（开关 + 曲率半径）、跟随距离；
  - 变换：位置 X/Y/Z（米）、旋转 Yaw/Pitch/Roll（度）、物理宽度、逻辑尺寸 宽/高（dp）；
  - 显示与密度：DPI（0.5~2.0）、分辨率分档（自动 / 强制低中高，展示当前档位与张角）；
  - 操作：重置为默认值、关闭；
- 锁定位置时所有变换/尺寸/DPI/跟随字段禁用；字段变化同步更新窗口并发送对应事件（带 `source = settings`）。

### 6.8 弧面贴合（贴合视角球弧面）
- 设计上支持把窗口内容按透视投影贴合到一个以用户为球心的球面（减少边缘拉伸/发虚，提升大字可读性）；
- 本阶段只落设置项与渲染预留：DP 布局不变，纹理仍按平面生成，后续在 OpenVR 端用分段网格/UV 弯曲实现（见 `keel-xr-ui-design.md` 第 4 节双目/投影扩展）；模拟/预览端先以几何标记占位。

## 7. 拥有者通知（Window Events）

当窗口**位置、放置模式、尺寸/DPI、LOD 档位、锁定、操作模式/激活**变化时，运行时向拥有该窗口的插件发送事件。

### 7.1 事件类型

| `WindowEventType` | 触发时机 |
| --- | --- |
| `OperateModeChanged` | 进入/退出操作模式 |
| `ActiveChanged` | 激活窗口变更（含清空） |
| `PlacementModeChanged` | 跟随视线 ↔ 锁定世界 |
| `PositionChanged` | 位置/旋转变化（拖动、极坐标、坐标轴、设置输入） |
| `SizeChanged` | 逻辑尺寸变化（缩放按钮、设置输入） |
| `DpiChanged` | DPI 变化 |
| `LodChanged` | 自动分辨率档位变化（含档位、纹理像素尺寸、当前张角） |
| `LockChanged` | 锁定状态变化 |
| `FollowSettingsChanged` | 弧面/保持水平/距离等跟随设置变化 |
| `Closed` | 用户要求关闭（拥有者可拦截一次，或直接同意） |

### 7.2 载荷（完整快照，幂等）

每个事件携带窗口的**完整状态快照**，订阅者不需要自己重放历史：

```kotlin
@Serializable
data class WindowEvent(
    val type: WindowEventType,
    val key: String,
    val seq: Long,                      // 单调递增，用于去重
    val source: WindowEventSource,      // USER / SETTINGS / PLUGIN / SYSTEM
    val state: WindowStateSnapshot,
)
```

`WindowStateSnapshot` 包含：`operateMode`、`activeKey`、`locked`、`placementMode`、`worldTransform(x,y,z,yaw,pitch,roll)`、`logicalSize`、`dpi`、`widthMeters`、`lod(tier, texWidth, texHeight, angularDeg, auto)`、`follow(keepHorizon, curved, curveRadius, distance)`、`capabilities`、`visible`。序列化走 CBOR（热路径二进制，不用 JSON，符合仓库约定）；公开调试接口（mock HTTP）可转 JSON 展示。

### 7.3 传输与顺序
- 插件（Keel Kotlin）通过 `keel-xr-api` 的 `WindowManagerClient` 收到事件回调/流；运行时（`keel-xr-ui` 状态机）产生事件，`keel-xr-openvr` 提供跨 C ABI 的桥接（建议新增 `keel_xr_window_poll_event` 或在 `keel_xr_ui_event` 上扩展窗口类事件，P0 定稿）；
- 拖拽/滑条等高频变化合并节流（≤30Hz），且**最后一次必然送达**；事件顺序按 `seq`；
- 插件可回推 `updateWindowDeclaration(key, ...)` 修改标题/内容/能力；运行时权威字段（几何/DPI/锁定/模式/激活）以运行时为准，插件声明变更回显时 `source=PLUGIN`，不触发重复事件风暴；
- `Closed`：运行时先发 `Closed` 事件，插件在约定超时内可返回拒绝（如存在未保存输入）；默认同意则销毁 Overlay 并广播 `ActiveChanged`（若关闭的是激活窗口）。

**已落地的跨插件宿主桥接（2026-12-27，C ABI 4）**

- `keel-xr-api` 新增 `ownerPluginId`（`WindowDeclaration`）、`WindowInputType`/`WindowInputEvent`、`WindowFramePayload` 与 `XrHostProtocol`（协议常量 + CBOR 编解码 + 窗口帧二进制头），并单测 `XrHostProtocolTest`；
- `keel-plugin-xr-ui` 通过 `@PublicApi` 暴露宿主单例 `KeelXrUiPlugin`（生成的契约工件 `moe.lolosia.keel:keel-plugin-xr-ui-api:0.3.0-SNAPSHOT`，访问器 `ctx.keelXrUiPluginOrNull`）：`updateWheelDeclaration` / `removeWheelDeclaration` / `setWheelVisible` / `setSystemOperateSlotEnabled` / `registerWindow` / `updateWindow` / `unregisterWindow` / `setWindowVisible`，调用排队到事件循环线程串行执行，3s 超时；
- 外部窗口由宿主管理基准边框/操作/捕获/设置/LOD，拥有者经 Messenger `keel-xr/window-frame` 提交原始 KXDL（`u8 version | u8 flags | u32 revision LE | u16 keyLen LE | key UTF-8 | KXDL`，大字节不进 CBOR）；宿主以 `DisplayListCodec.decode` 解码并合成；
- 事件经 Messenger 投递：`keel-xr/window-event`（CBOR `WindowEvent`，按 `ownerPluginId`）、`keel-xr/window-input`（CBOR `WindowInputEvent`：POINTER_MOVE/DOWN/UP、WHEEL、KEY_CHAR/BACKSPACE/ENTER/CLOSE）、`keel-xr/wheel-event`（CBOR `WheelEvent`，按插件/外部 id）；宿主自身窗口与 `keel-xr.system` 不回投。

## 8. 分层与模块职责

| 模块 | 职责 |
| --- | --- |
| `keel-xr-api` | 上述契约类型（`WindowDeclaration`、`WindowEvent`、`WindowStateSnapshot`、`WindowLodConfig`、`Scene3dSurface` 声明、枚举、`ChromeRegion`）及轮盘协议（`WheelDeclaration`、`WheelSlot`、`WheelSector`、`WheelEvent`、`WheelHostMode`），纯 Kotlin commonMain，一文件一顶层类型，`@Serializable` 兼容 CBOR；`WindowManagerClient`/`WindowManagerHost` 接口；单测 |
| `keel-xr-ui` | 窗口管理器状态机（操作模式/激活/锁定/几何/DPI/跟随计算）；LOD 档位计算器（张角、迟滞、驻留）；基准边框布局与绘制（DisplayList；图标矢量；tooltip 计时器）；交互控制器（缩放/DPI/极坐标/坐标轴/设置对话框）；命中测试表；每个窗口输出独立 DisplayList；**默认轮盘组件**（浅色云母主题、方向扇区渲染、系统内置右扇区 `wheel.operate`、hover/选择/触觉反馈） |
| `keel-xr-openvr` | 多 Overlay 宿主：每个窗口一个 Overlay（独立纹理 + 位姿），系统级 3D Surface（默认 AUTO 无 3D 物体不启用，坐标轴/后续 D3D 物体共用）独立 billboard Overlay；全窗口控制器射线拾取（按距离/z 序排序，透明区穿透）；LOD 距离评估与纹理按档重建；X 键/轮盘指令接入（轮盘 Overlay 输入与 `action_priority`）；键盘/IME 路由到激活窗口，触觉；`SetOverlayTransformAbsolute/TrackedDeviceRelative` 按放置模式切换；弧面网格（P2） |
| `ovr-mock-plugin` | 多窗口绘制与拾取（已支持多 Overlay）；X 键、轮盘、操作模式与 LOD 档位模拟；3D gizmo 真 3D 调试演示；HTTP 自动化接口（窗口列表/操作模式/轮盘槽位/LOD/命中注入）；测试 |
| `keel-plugin-xr-ui` | 画廊接入窗口声明；注册示例轮盘槽位；接收窗口事件并写日志/状态；示例设置与内容 |
| `vrc-panel`（后续，本轮不改） | 按新 API 注册轮盘槽位（静音/好友等）或切 `EXTERNAL` 自行处理轮盘协议；现有 surface 迁到窗口声明与事件 |

## 9. 性能与状态预算

- 只读态不绘制任何 chrome/图标/tooltip，纹理只在内容 revision 变化时重绘；进入操作模式一次性重绘全部窗口边框。
- Hover 变化只重绘受影响窗口的 chrome 区（或整窗，但仅指针移动时触发且节流 30Hz）；tooltip 1s 计时只做一次定时器。
- 缩放/DPI 拖拽期间允许降分辨率重绘（先按旧纹理拉伸，停手 100ms 后重建），避免每帧重建纹理；纹理尺寸变化走 `ID3D11Texture2D` 重建 + Mip 链重建。
- LOD：距离/张角评估 ≤10Hz（只在引擎循环里取 HMD 位姿与窗口中心，几行数学）；只有档位或像素尺寸变化才重建纹理与 Mip，平移/转头等常见帧零成本；远离窗口降到 LOW（0.5×面积 = 0.25×像素数）显著省显存/填充与上传带宽。
- 坐标轴 gizmo 使用独立小 Overlay（360×360dp），仅操作模式且开启时渲染；拖动期间只提交 gizmo 与受影响窗口的 revision，不重绘无关窗口。
- 多窗口上限建议 8 个（OpenVR overlay 数量与显存预算）；每窗口纹理上限沿用 `kMaxOutputWidth/Height`；LOD 与全局预算兜底控制总显存。
- 指针拾取只在操作模式或需要悬停高亮时启用；控制器射线与窗口求交按窗口数线性（≤8），无每帧分配。
- 图标全部用 DisplayList 几何指令（圆/线/路径近似），不引入位图资源与第三方图标字体。
- 轮盘仅在按住/展开期间渲染与提权，关闭即释放输入与纹理更新；渲染帧率与内容 revision 驱动，无常驻动画。

## 10. 轮盘系统归属与操作模式接线

**结论**：把轮盘从 vrc-panel 上提一层，成为 `keel-xr` 的系统级组件；视觉跟随系统主题（`keel-xr-ui` 的 `VrcTheme`/云母样式与主题 token）。**轮盘行为按方向扇区注册**：系统自身在「右」扇区注册「进入/退出操作模式」，下游插件（如 vrc-panel）的静音等行为注册到其它方向（如「左」），从布局上避免冲突；插件只做行为注册与显隐，或按协议整体接管。**本轮只改本仓库，不改 vrc-panel**；vrc-panel 后续按此 API 对接。

### 10.1 职责划分

- `keel-xr-api`：轮盘声明与事件协议（`WheelHostMode`、`WheelDeclaration`、`WheelSlot`/方向扇区、`WheelEvent`）。
- `keel-xr-ui`：默认轮盘组件（环形扇区、图标/文字/角标、hover/高亮/触觉、二级菜单、边界坡）；跟随主题配色与字体；系统内置行为注册（`wheel.operate` 固定右扇区）。
- `keel-xr-openvr`：轮盘键（左/右手，沿用 vrc-panel 轮盘的按 X 唤起习惯与 `action_priority` 优先级策略）、摇杆/位移/朝向输入、轮盘 Overlay 位姿与输入路由、X 键事件捕获；**不使用** `VROverlayFlags_MakeOverlaysInteractiveIfVisible` 全局 laser mouse（会抢占全部手柄输入；射线由引擎自绘）。
- `ovr-mock-plugin`：R/Alt 轮盘模拟沿用并扩展为可注入行为槽位与选择事件，用于自动化。
- `keel-plugin-xr-ui`：示例插件；演示槽位默认关闭（`KEEL_XR_DEMO_WHEEL=1` 才注册），避免占用扇区影响下游插件；`EXTERNAL` 模式仍可经 `KEEL_XR_WHEEL_MODE=external` 演示。
- `vrc-panel`（后续迁移）：将现有静音、好友/快捷按钮注册为轮盘行为（静音放左扇区），控制显隐；或切到 `EXTERNAL` 按协议自行渲染并处理轮盘事件。

### 10.2 两种接入模式

| `WheelHostMode` | 行为 | 适用 |
| --- | --- | --- |
| `SYSTEM_SLOTS`（默认） | `keel-xr` 渲染并管理默认轮盘与主题；系统自身也作为 `pluginId = "keel-xr.system"` 注册内置行为（右扇区 = `wheel.operate`）；插件注册 `WheelSlot` 列表（指定方向扇区/顺序），控制 `visible/enabled`，选择时收到 `WheelEvent.SlotSelected(slotId, action, payload)` | 绝大多数插件（vrc-panel 后续默认路线） |
| `EXTERNAL` | 插件关闭 `keel-xr` 默认轮盘 UI；`keel-xr` 仍负责轮盘键/X 键捕获与操作模式仲裁，按协议向插件发送结构化 `WheelEvent`（开/关/悬停/选择/取消/操作模式切换），插件可自行注册行为数据并自绘轮盘，或完全自行处理 | 有自定义轮盘外观/复杂子菜单的插件，或过渡期 vrc-panel |

### 10.3 方向扇区与行为注册

- 轮盘按方向划分扇区（`WheelSector`：`RIGHT` / `LEFT` / `UP` / `DOWN` / `UP_RIGHT` / `DOWN_RIGHT` / `DOWN_LEFT` / `UP_LEFT`，或显式 `angleDeg`）；每个扇区同一时刻只绑定一个可触发行为，默认布局约定：

| 扇区 | 默认归属 | 行为 |
| --- | --- | --- |
| 右（RIGHT） | 系统内置（`keel-xr.system`） | `wheel.operate`：进入/退出操作模式并收起轮盘 |
| 左（LEFT） | 空 / 留给下游插件（如 vrc-panel 静音） | 由插件注册（如 `vrcp.mute`） |
| 上 / 下 / 斜向 | 按需注册 | 插件行为、子菜单或系统其它默认项 |

- 冲突规则：注册同一扇区时先到先得，后到者被拒绝并返回错误/自动分配下一个空扇区（可配置）；系统内置右扇区为默认保留，插件可在系统设置中禁用该内置行为或显式改写以接管。
- 方向触发：轮盘展开后，用户朝某方向推/指向或按 X 选中对应扇区即触发该扇区注册的行为；例如右扇区触发操作模式切换，左扇区触发静音。注册与触发走同一套协议，不硬编码某个键位对应某个业务。

协议草案：

```kotlin
@Serializable
enum class WheelSector { RIGHT, LEFT, UP, DOWN, UP_RIGHT, DOWN_RIGHT, DOWN_LEFT, UP_LEFT }

@Serializable
data class WheelSlot(
    val id: String,              // 插件内唯一，如 "vrcp.mute" / "keel-xr.system.operate"
    val pluginId: String,
    val title: String,
    val sector: WheelSector? = null, // 指定方向；为空由系统分配空扇区
    val angleDeg: Float? = null,     // 或显式角度，与 sector 二选一
    val iconId: String? = null,      // 系统矢量图标 id；为空由插件提供 DisplayList/字形
    val colorToken: String? = null,
    val order: Int = 0,
    val visible: Boolean = true,
    val enabled: Boolean = true,
    val action: String = "",     // 如 "toggleMute" / "window.operate.toggle"
    val payload: String = "",    // CBOR/二进制或短字符串
    val children: List<WheelSlot> = emptyList(), // 二级及更深子菜单；非空时选中进入子菜单而非触发 action
)

@Serializable
data class WheelDeclaration(
    val pluginId: String,
    val mode: WheelHostMode = WheelHostMode.SYSTEM_SLOTS,
    val slots: List<WheelSlot> = emptyList(),
    val themeOverrideToken: String? = null,
)
```

- `WheelEvent` 为密封接口：`Opened`, `Closed`, `Hover(slotId)`, `SlotSelected(slotId, action, payload)`, `Cancel`, `OperateToggle`, `DeclarationUpdated`, `SubmenuEntered(slotId, path)`, `SubmenuExited(path)` 等；带 `seq` 与 `pluginId`，CBOR 热路径传输。
- **二级/多级子菜单（已落地）**：子菜单用 `WheelSlot.children` 递归声明，每个父槽位内部独立分配空扇区（不占根菜单扇区）；选中含子项槽位进入子菜单（卡片右上角显示 `›` 标记，中心显示父标题与“子菜单 · X 返回”，底部提示返回上一级）；子菜单内空区/无悬停按 X 或松开轮盘键 → 返回上一级（`cancel` 先 `back`，根菜单再次取消才关闭）；悬停子项确认/松开 → 触发子项 `SlotSelected` 并收起；`WheelManager.currentSlots()/submenuPath()/parentTitle()/back()` 暴露层级状态，`visualSignature` 含路径；注册声明更新/移除时自动校验并退回根菜单。
- 主题：默认轮盘使用全局系统主题（浅色云母，取 `VrcColorScheme` token）；插件不可硬编码颜色，只能选择语义 token 或自定义图标数据。
- 显隐控制：插件可随时推送 `updateWheelSlots` 局部更新（如切换页面时隐藏好友按钮），系统合并并按扇区/`order` 排布，隐藏槽位不占位（或按策略保留空位，默认不占位）。

### 10.4 X 键与操作模式接线

- 轮盘展开期间，X 键用于确认/触发当前指向扇区；系统在右扇区注册了 `wheel.operate`，因此「在轮盘里选右 → 进入/退出操作模式」是**注册的轮盘行为**，不再硬编码 X 键与操作模式的绑定；下游 vrc-panel 把静音注册到左扇区即可与操作模式并存不冲突。
- 操作模式内再次按 X 或点击空白处 → 退出回只读态；退出后轮盘恢复原按键行为；
- `action_priority` 仅用于轮盘/X 的按手冲突（沿用既有设计文档 2.2.2 的两种策略验证：轮盘期间常驻最高优先级 vs 展开后提权）；
- 操作模式下指针射线拾取与普通游戏输入并存，不消费手柄事件；轮盘与窗口操作互斥（操作模式期间默认不展开轮盘，避免两套指针/焦点并存）。

### 10.5 mock 与验证

- mock 预览沿用 R/Alt 轮盘 Overlay 模拟；HTTP 增加轮盘槽位/选择注入与 `/wheel` 状态查询，验证 `SYSTEM_SLOTS` 槽位显隐与 `EXTERNAL` 事件序列；
- 单测覆盖槽位排序/角度分配、显隐、`X -> OperateToggle` 流转、`EXTERNAL` 事件协议与超时。

## 11. 实施计划

- **P0（默认 16:9 + 基准边框 + 操作模式骨架 + LOD 基础）** — 已落地（2026-12-27）：
  - 默认逻辑窗口切到 16:9（`1280×720dp`）并提供 9:16 预设（`720×1280dp`），同步更新插件、JVM 预览与 mock 文档；插件默认演示 2 个窗口（16:9 主画廊 + 9:16 通知）；
  - `keel-xr-api` 窗口契约与事件类型（`WindowDeclaration`/`WindowLodConfig`/`WindowStateSnapshot`/`WindowEvent` 等，一文件一顶层类型）；
  - `keel-xr-ui` 窗口状态机与基准边框：操作/只读态（只藏控件不改内容尺寸）、唯一激活窗口、空白点击退出、胶囊默认 3 按钮（锁定/长胶囊移动/关闭）、悬浮操作条 1s 自动展开独立扩展工具栏（不推动默认栏）、右下缩放、纵向 DPI（0.5~2.0 步进 0.05，默认 0.34 半透明、悬浮亮起 2.6s）、锁定隐藏 DPI/缩放并禁移动/坐标轴、tooltip 1s、极坐标移动（方位角/半径）、`WindowLodEvaluator`（张角公式、±15% 回差、120ms/600ms 驻留、10Hz 节流）；
  - `keel-xr-openvr` 多 Overlay 窗口宿主（每窗口独立纹理/位姿/键盘、世界极坐标与跟随视线切换、射线拾取按近优先、按下锁定允许越界拖拽、`keel_xr_window_measure` 张角测量、LOD/DPI 纹理重建、事件带窗口 key）；
  - `ovr-mock-plugin` 新增 `/operate` 注入与 `keel_xr_mock_take_operate_request`；插件事件日志；JVM 单测覆盖状态机/锁定门控/尺寸与 DPI 夹取/LOD 阈值与迟滞/极坐标/tooltip 计时/合成裁剪；JVM 预览新增 `window-states.png`（操作/活跃/tooltip/展开/锁定/只读/竖屏/暗色）；
  - 已在 mock 端到端验证：双窗口渲染、锁定/解锁、空白点击退出、`/operate` 进入、展开工具栏、tooltip、缩放、DPI、极坐标移动、放置模式切换、双窗口激活切换与仅激活窗口键盘输入、LOD 升/降档。
- **P1**：**设置对话框 UI**——已落地（2026-12-27）：`WindowSettingsId`/`WindowSettingsStyle`/`WindowSettingsItem`/`WindowSettingsLayout`（380dp 居中两列卡片，显示/跟随/变换/尺寸与密度/分辨率分档 + 重置/关闭）、`WindowSettingsCompositor`（云母卡片、开关/步进器/循环切换/动作按钮、悬停高亮）、`WindowManager` 设置模态（打开期间阻挡其他窗口内容、键盘与空白退出；锁定或能力关闭时几何/DPI/跟随/重置字段禁用，展示型开关仍可改）、`setWidthMetersAtDpi1`/`setLodOverride`/`PositionChanged`+`RotationChanged` 精确步进与 `resetToDefaults`；`WindowSettingsTest` 与预览 `window-settings.png`/`window-settings-open.png`；其余 P1 项（平滑跟随、完整工具栏展开自动逻辑、激活高亮、键盘/IME 只给激活窗口、只读态标题/自动展开/轮盘显隐设置入口、设置持久化）继续；**轮盘系统 P1 闭环**——已落地（2026-12-27）：
  - `keel-xr-api`：`WheelHostMode`/`WheelSector`/`WheelSlot`/`WheelDeclaration`/`WheelEvent`（Opened/Closed/Hover/SlotSelected/Cancel/OperateToggle/DeclarationUpdated，CBOR）与 `WheelContractTest`；
  - `keel-xr-ui`：`wheel/` 包 `WheelDefaults`/`WheelGeometry`/`WheelRegistry`（系统内置右扇区 `wheel.operate`、扇区冲突拒绝与自动分配、隐藏不占位/禁用不可触发）/`WheelManager`（轮盘键按住展开/松开触发、X 键确认与操作模式退出、指针悬停与点击、按扇区注入选择、EXTERNAL 事件流与默认 UI 隐藏、触觉 tick）/`WheelIcons`/`WheelCompositor`（浅色云母主题圆盘与方向卡片、悬停高亮与操作提示）；`WheelSystemTest` 覆盖排序/冲突/显隐/选择/外置事件/合成；JVM 预览新增 `wheel-states.png`、`wheel-open.png`；
  - `keel-xr-openvr`：C ABI 3 新增 `KEEL_XR_UI_EVENT_WHEEL_KEY(11)/WHEEL_X(12)/WHEEL_CANCEL(13)/WHEEL_SELECT(14)` 与 `keel_xr_ui_set_wheel_active`；`action_priority` 按手提权（`/actions/keelxr/in/Wheel` 左 X、`/actions/keelxr/in/Confirm` 右 A，自动生成临时 action 清单；旧运行时回退菜单键/A 键）；轮盘复用多窗口宿主作为跟随头显的独立 Overlay，关闭即注销；
  - `ovr-mock-plugin`：`POST /wheel`（open/close/toggle/confirm/x/cancel/select+sector）与 `keel_xr_mock_take_wheel_request`，`/state.wheel`；`OpenWheel`/`keelxr/in/Wheel`/`Confirm` 动作句柄固定，支持 R/Alt 与 `/input/digital` 注入；
  - `keel-plugin-xr-ui`：示例槽位改为开发开关 `KEEL_XR_DEMO_WHEEL=1` 控制（左=静音、上=更多子菜单、下=禁用麦克风），默认不占扇区；右扇区触发操作模式；`KEEL_XR_WHEEL_MODE=external` 演示 EXTERNAL；mock 已端到端验证展开/悬停/确认/取消/右扇区进入操作模式/X 退出/动作注入。
  - 运行时显式配置：`KEEL_XR_RUNTIME=vr|mock` 或插件配置 `xrUi.runtime`（`vr` 只用 SteamVR、`mock` 只用 ovr-mock、`auto` 优先 mock）；下游 `vrc-panel` 的 `runtimeMode` 需与之匹配；单一 OpenVR 初始化者切换后再共用 SteamVR。
- **P2**：系统级 3D Surface 与坐标轴 Gizmo——已落地（2026-12-27）：
  - `keel-xr-api`：`Scene3dSurface`/`Scene3dBillboard`/`Scene3dAnchor`/`Scene3dMode`；`WindowEventType` 新增 `ROTATION_CHANGED`；
  - `keel-xr-ui`：`gizmo/` 包 `GizmoHandle`/`GizmoMetrics`/`GizmoProjection`（假 3D 透视相机与 FOV）/`GizmoController`（中心方块优先的 12dp 命中、轴段/椭圆环折线命中、平移 0.01m 吸附与 0.10m 大刻度、旋转 5° 吸附与 15° 大刻度、触觉 tick、位置折算回极坐标并写入局部 yaw/pitch/roll）/`GizmoCompositor`（三轴红绿蓝、三环高亮刻度、中心方块、数值 HUD、主题玻璃底盘）；`WindowPose` 增加局部旋转字段，`WindowManager.setPose` 发 `POSITION_CHANGED` + `ROTATION_CHANGED`；`GizmoTest` 与预览 `gizmo-states.png`/`gizmo.png`；
  - `keel-xr-openvr`：C ABI 新增 `keel_xr_scene3d_register/unregister/submit/set_anchor/set_visible/set_mode` 与 `keel_xr_window_set_rotation`；`ui_engine.cpp` 新增系统级 3D Surface 宿主（AUTO 默认：无声明不创建；每帧按 HMD 位姿更新 billboard 变换，锚定窗口中心并沿视线前移；强制 HIGH LOD；不接收指针的 Surface 不参与拾取；窗口局部旋转作用于朝向用户的基础姿态）；
  - `keel-plugin-xr-ui`：坐标轴按钮开启时注册 `keel-xr.gizmo.<windowKey>` Scene3dSurface（窗口中心前移 0.055m、0.35m/360dp），拖拽实时提交位姿/旋转，关闭坐标轴/锁定/退出操作模式/窗口关闭即注销；`KEEL_XR_AXES=1` 启动即开启坐标轴，`KEEL_XR_GIZMO_SNAP=0` 关闭吸附；
  - mock 3D 场景按世界位姿与 billboard 朝向合成坐标轴 Overlay（`/state` 可见 `keel-xr.gizmo.*` 世界位姿）；已端到端验证 X 轴拖拽（窗口 x 0→0.09、`POSITION_CHANGED`）、Y 环拖拽（`ROTATION_CHANGED`）与退出操作模式注销；
  - 剩余 P2 项：极坐标移动增强（握持切高度）、弧面贴合渲染、`WindowBackground.TRANSPARENT` 与毛玻璃联动、轮盘 EXTERNAL 的插件自绘渲染回调边界、D3D 物体写入 3D Surface（网格/轮廓拾取）。
- **2026-12-27 第二批收尾（已落地）**：
  - **宿主桥接**：见 §7.3；发布 `moe.lolosia.keel.xr:keel-xr-api:0.3.0-SNAPSHOT`、`keel-xr-ui`、`moe.lolosia.keel:keel-plugin-xr-ui-api:0.3.0-SNAPSHOT` 到 Maven Local；`keel-plugin-xr-ui` 新增持久化配置（`ctx.config` 节 `xrUi`：全局开关 + 宿主窗口位姿/旋转/尺寸/DPI/物理宽/不透明度/放置/跟随/LOD 覆盖，停用时保存、启用时恢复；外部窗口由拥有者自行持久化）；
  - **轮盘**：二级/多级子菜单、`wheelVisible` 与 `systemOperateEnabled` 运行期开关（均经宿主 API/配置持久化），示例 UP 槽位改为「更多」子菜单（重置视图/截图）；
  - **Gizmo/3D 收尾**：C ABI 4 新增 `KEEL_XR_UI_EVENT_GIZMO_MODIFIER(15)`（`/actions/keelxr/in/Modifier` 绑定右手 grip，按住临时关吸附，拖拽中实时切换）、`KEEL_XR_UI_EVENT_KEY_ESC(16)`；轮盘/坐标轴触觉 tick 调用 `keel_xr_haptic_pulse`；`scene3d_set_mode(NEVER)` 立即销毁已有 3D Surface；插件注册后调用 `scene3d_set_anchor`（支持 `KEEL_XR_GIZMO_OFFSET`）；
  - **设置补齐**：设置对话框新增「不透明度」步进器与 `WindowEffect.Opacity`/`keel_xr_window_set_opacity`；`WindowManager.setOpacity/setVisible/closeSettings`；Esc 关闭设置模态；`DisplayListCodec.decode`；预览新增 `wheel-submenu.png`；
  - mock 端到端验证：`/wheel select up → select left` 进入「更多」子菜单并触发 `demo.resetView`；`/input/digital keelxr/in/Modifier` 切换握持关吸附；点击设置按钮打开对话框、`/key {"type":"esc"}` 关闭并记录日志；`/state.haptic_count` 增长；宿主加载日志注册 `KeelXrUiPlugin` 单例。
- **P3**：`WindowFrame.NONE/CUSTOM` 自绘边框声明与命中解析、多窗口 z 序与重叠处理、vrc-panel 按新 API 迁移轮盘/表面；真机长时间稳定性与 `openvr.log` 检查。

## 12. 验证方案

- **JVM 预览/单测**：`keel-xr-ui-preview` 增加窗口状态图（只读/操作/激活/锁定/展开/设置对话框/坐标轴/16:9 与 9:16 默认布局）与 lint；`keel-xr-ui` 单测覆盖：状态流转、空白点击退出、激活唯一性、锁定禁止 resize/DPI/move/gizmo、DPI 与尺寸夹取、LOD 张角/档位/迟滞/驻留夹取、极坐标到世界位姿换算、坐标轴投影与刻度吸附、tooltip 计时重置、轮盘槽位排序与显隐。
- **mock 自动化**：新增 `POST /operate {"mode":"toggle"|"enter"|"exit"}`、`POST /window`（枚举/设置/查询含 LOD 档位与纹理尺寸）、`POST /wheel`（槽位注册/查询/选择/外置事件）、`POST /mouse` 与 `/key` 操作边框区域与空白区；`/screenshot` 核对 chrome 显隐、tooltip 出现时间（约 1s）、缩放/DPI/LOD 档位变化后的画面与 `/state` 位姿；多窗口激活切换；gizmo 投影与吸附数值。
- **真机人工清单**：轮盘 X 进入/退出操作模式；轮盘主题跟随与槽位显隐（示例插件）；空白点击退出；只读态无控件且内容冻结；点任意窗口使其激活并可键盘输入；锁定后无法缩放/DPI/移动；靠近窗口自动升高 LOD 档、远离降档且布局不跳；极坐标拖动跟手且窗口始终朝人；坐标轴刻度吸附与触觉；设置输入框精确生效；插件日志收到对应事件；其它应用手柄输入不被抢占。

## 13. 待评审 / 待确认

> 已确认并落地：1（悬浮底部操作区 1s 自动展开独立完整工具栏、不推动默认栏，设置可开关）、4（只读默认显示标题，可设置隐藏）、5（纹理像素 = dp×dpi×LOD 倍率，物理宽 = widthMetersAtDpi1×dpi，锁定隐藏 DPI 竖条与缩放按钮）、9（默认 0.5/0.75/1.0 与 24°/48°、±15% 回差、120ms/600ms 驻留保持）；其余留待后续阶段。

1. 完整工具栏（设置/跟随/坐标轴）的展开入口：设置对话框开关 + 长按胶囊空白 0.5s 是否足够，还是需要独立菜单键。
2. 极坐标移动的垂直映射默认是半径 r 还是高度 y；极点用头显位置还是 Standing 原点。
3. 锁定位置是否同时禁用“激活窗口”的键盘输入（当前设计：不影响内容交互，只禁几何/DPI/坐标轴）。
4. 只读态标题默认显示还是隐藏（当前默认显示，设置可改）。
5. DPI 语义是否按“纹理像素 = dp×dpi、物理宽度 = 基准宽×dpi”实现（见 6.2）。
6. 功能区和自定义边框的坐标规范（归一化 0~1 还是 dp 像素），以及是否允许标题栏拖拽作为位置调整的补充。
7. 多窗口重叠时的 z 序规则（最近命中优先 / 最近激活置顶）与同时显示数量上限。
8. 弧面贴合的实现方式（分段网格 UV 弯曲 vs 着色器）与性能预算。
9. LOD 默认档位倍率（0.5/0.75/1.0）与角度阈值（24°/48°）是否合适；是否需要给单个窗口提供 `forceTier` 调试入口（当前设计已有）。
10. 轮盘 `EXTERNAL` 模式的协议边界：只提供事件流 + 槽位注册数据，还是允许插件提供完整轮盘渲染回调/Overlay 声明。
11. 坐标轴假 3D Surface 的物理尺寸（约 0.35m）与摆放（窗口中心前移距离），以及是否允许与窗口内容重叠显示。
