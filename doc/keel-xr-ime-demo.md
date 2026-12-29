# keel-xr IME 与虚拟键盘演示（本轮实现记录）

> 日期：2026-12-29
> 状态：已完成（JVM 测试环境可交互演示）
> 关联：[keel-xr-ui-design.md](keel-xr-ui-design.md)、[easyvr-reference.md](easyvr-reference.md)、[路线图与待办.md](路线图与待办.md)

## 1. 本次做了什么

在 **JVM 测试环境**里跑通一条可交互的 IME 输入链路，验证“用系统输入法提供候选、用我们自己的 UI 绘制候选条和虚拟键盘、鼠标模拟 VR 指针点击”的可行性，为后续 `keel-plugin-xr-ime` 与 VR Overlay 接入打底。

具体包含四块：

1. **`keel-xr-ui` 文本编辑与 IME 组合态**
   - `TextField` 支持光标位置、按光标插入/删除、光标移动、组合串（预编辑）显示、下划线/高亮与组合光标，过长时横向滚动保持光标可见。
   - 新增 IME 相关只读状态：`caretIndex`/`compositionText`/`compositionCursor`/`isComposing`，以及 `insertText`/`setImeComposition`/`clearImeComposition`/`commitImeText`/`moveCaretTo`/`onKeyDelete` 等接口。
   - 新增 Windows 11 OSK 风格虚拟键盘与候选条：按微软两张键盘截图重做为 **传统（五排指针/鼠标）与平板（四排触屏）双布局**，支持双标签键帽（符号上档/平板数字角标）、矢量图标、语言/输入法/Shift 模式键、布局切换控件；顶部横向候选条（最多 6 个 + 更多/收起）、展开多行候选面板（8 列 × 最多 4 行、页码与上下页）。测量与设计详见第 8 节。
   - `UiTextMetrics` 新增可选平台宽度回调 `widthProvider`；JVM 演示与预览安装 Java2D `FontMetrics` 精确测量（字体与渲染一致），修复连续 `m` 等宽字符下光标/点击位置累计偏移；未安装回调的原生后端仍回退到启发式宽度。
   - 全部由 Kotlin 生成透明背景 `DisplayList`，后续可直接被 D2D 后端渲染进 Overlay。
2. **Windows 系统 IME 捕获桥（隐藏 Win32 宿主窗口 + IMM32）**
   - 原生 DLL 创建屏幕外隐藏窗口并临时接管 Windows 前台焦点，通过 IMM32（`WM_IME_*`、`ImmGetCompositionStringW`、`ImmGetCandidateListW`）读取系统输入法的预编辑串、候选列表和提交文本。
   - 系统组合窗/候选窗通过 `WM_IME_SETCONTEXT` 清显示位并把 `ImmSetCompositionWindow`/`ImmSetCandidateWindow` 移到屏幕外；候选条和组合串由我们的 UI 绘制。实测当前搜狗拼音输入法会忽略 IMM32 移屏并让候选窗回落到屏幕左上角，宿主在持有焦点期间识别并隐藏搜狗候选窗口类 `SoPY_Comp`（16ms 定时器兜底，聚焦/候选更新时立即隐藏）。
   - 输入法名称通过 TSF 当前活动 profile（`ITfInputProcessorProfileMgr::GetActiveProfile` + `GetLanguageProfileDescription`）识别并随 `STATUS` 事件回传，当前实测返回“搜狗拼音输入法”；TSF 查询失败时回退 IMM32 的 `ImmGetDescriptionW`/`ImmGetIMEFileNameW`。
   - 输入法、词库、用户自造词、中英切换沿用用户本机已安装的系统输入法。
   - 候选选择优先回送系统 IME 的数字选词键（`keel_xr_ime_select_candidate`），让 IME 自己完成提交；当前页超过 9 条或选择失败时取消组合并直接插入候选文本兜底。
   - 更多候选通过 `keel_xr_ime_prefetch_candidates(max_pages)` 按需预取：向 IME 发送 `VK_NEXT` 翻页并收集后续页，再用 `VK_PRIOR` 翻回原页，结果以单条扁平 `CANDIDATES` 事件回传；全局候选序号会按页映射到目标页后发送数字键选词。实测搜狗拼音支持 `VK_NEXT`/`VK_PRIOR` 翻页，最多预取 6 页共 54 条候选。
   - 选词可能出现“整词提交”或“只提交第一个音节后继续组合”（如 `nihao` 的第 2 页选“你”后继续给出 `hao` 的候选），宿主以是否产生 `TEXT` 或候选变化判断已处理成功，不误触发兜底重复上屏。
   - 取消组合先调用 `NI_COMPOSITIONSTR/CPS_CANCEL`，对搜狗这类 TSF 兼容层不响应的情况再注入真实 Esc 作为兜底。
   - 搜狗等 IMM32 兼容层不发送 `GCS_COMPSTR` 时，原生宿主在中文模式下按 A-Z 键本地重建 `local_preedit` 拼音串，并以 `COMPOSITION` 事件回传到输入框内联显示（高亮/下划线）与状态卡；退格同步删减拼音，删空最后一个字母后由搜狗自动结束组合并清除候选（宿主同步清空本地组合与候选缓存）；若输入法本身提供真实组合串则优先使用系统 `GCS_COMPSTR`，不显示本地重建。
   - 原生事件为定长二进制结构体（C ABI），JVM 演示通过 JNA 轮询；不走 JSON。
3. **虚拟键盘与候选条交互**
   - 点击输入框唤起键盘并让隐藏宿主接管焦点；输入框失焦、收起键盘、回车提交或按 Esc 时收起键盘并归还焦点。
   - 鼠标左键点击按键/候选/展开按钮即模拟 VR 指针；有悬停、按下反馈。
   - 虚拟键盘字母键在中文模式下通过原生 `SendInput` 注入当前隐藏宿主，与实体键盘走同一套系统 IME 组合。
4. **JVM 交互式演示入口**
   - `keel-xr-ui-preview` 新增 `imeDemo` 任务与 JNA 依赖，启动 1280×800 的逻辑窗口，用现有 `Java2dRenderer` 执行 `DisplayList`。
   - 预览生成新增 `ime-keyboard.png`（传统）、`ime-keyboard-tablet.png`（平板）、`ime-keyboard-expanded.png`、`ime-keyboard-dark.png`、`ime-keyboard-tablet-dark.png` 快照并接入 `UiLint`。

## 2. 本次没做什么

- 不接 `keel-xr-openvr` Overlay、不接 SteamVR/`keel-plugin-xr-ime` 插件打包，不在真机 VR 内运行。
- 未实现 TSF UI-less（`ITfUIElementSink`/`ITfCandidateListUIElement`）；本轮用 IMM32 兼容层验证。若输入法强制显示自身候选窗或候选列表为空，需要后续 TSF 适配器兜底；目前只针对搜狗 `SoPY_Comp` 做了隐藏处理。
- 未实现真实 VR 场景“把焦点还给游戏窗口”的链路与双 CCD 失焦性能测量；本轮保留了完整的焦点接管/归还生命周期，窗口关闭/收起键盘时会恢复先前前台窗口。
- 未接入 Rime/自建词库、日文/多语言、选区、复制粘贴、多行输入内部滚动。
- 候选翻页预取依赖输入法响应 `VK_NEXT`/`VK_PRIOR`；已实测搜狗拼音可用，其他输入法未测，不支持时展开面板只显示当前页候选。
- 搜狗拼音后续页会出现单字候选，选中后可能只提交第一个音节并继续组合剩余拼音；这是系统 IME 行为，演示会按 `TEXT`/新 `CANDIDATES` 事件继续展示剩余候选。

## 3. 演示怎么用

```powershell
# 构建原生隐藏宿主并启动交互演示（Windows；首次会编译 keel_xr_ime_host.dll）
.\gradlew.bat :keel-xr-ui-preview:imeDemo
```

- 启动后点击页面输入框（或“打开键盘”）：底部弹出虚拟键盘，隐藏宿主窗口接管系统键盘焦点；“输入链路状态”会显示识别到的输入法名称（如“输入法：搜狗拼音输入法”）、模式（中文/English）、原生宿主/焦点/候选数。
- 直接用实体键盘打字：系统输入法为中文时，候选横向出现在键盘顶部；英文/数字/符号直接上屏。
- 用鼠标点击虚拟键盘字母、功能键、候选条、“传统布局/平板布局”切换钮和“更多”：鼠标即测试环境里的指针。
- 键盘新增三个语义按钮：语言键（传统右下角、平板底排的“中/EN”/“EN/中”）、输入法键（显示当前输入法简称，如“搜狗”，提示“输入法”）、Shift 键（提示“中/英”）。中文语言下点击 Shift 由原生宿主发送一次带 70ms 按压时长的 Shift 轻敲，让搜狗切换中文/英文字母输入模式；English 布局或无原生 IME 时 Shift 切换大写。语言与输入法按钮不合并：桌面 Windows 用 `Win+Space` 合并是因为只有一个组合手势，VR/指针点击没有这个成本，分开更易发现，也为后续多输入法 profile 与东亚布局保留独立语义。
- 候选多于 6 个时点“更多”：先按需发送翻页键预取多页候选，再展开多行候选面板（8 列 × 最多 4 行，按 32 条/页分页）；实测搜狗下可预取 6 个 IME 页共约 54 条候选，展开面板显示页码（如 `1 / 2`）和上/下一页按钮。再点“收起”回到单行。点击候选后由系统 IME 自己选词提交（可能整词提交，也可能先提交一个音节继续组合）并保留键盘。
- Esc：组合态下取消组合；非组合态收起键盘并归还焦点。回车：单行输入框提交并收起键盘（组合态下先提交当前候选）。
- 点击输入框外区域、“收起键盘”或关闭窗口：收起键盘并尝试恢复先前前台窗口。
- 输入框内会内联显示当前拼音串（搜狗不暴露系统预编辑时由宿主本地重建），状态卡“预编辑”同步显示；每按一次退格会删掉一个拼音字母，删空后系统输入法组合自动结束，不再担心不知道删多少个字符才能关闭输入法。
- 语言键与 Shift 模式键：切到 English 后按键直接输入 ASCII；切回中文时会自动确保隐藏宿主焦点与系统输入法中文模式（若之前被 Shift 切到英文会自动用 Shift 轻敲恢复）；也可随时点击 Shift 在中文/英文字母输入模式间切换。
- 焦点恢复：隐藏宿主因切到其他窗口/系统抢焦点丢失焦点后，再次点击当前输入框或虚拟键盘会自动重新接管隐藏宿主焦点；中文布局下同时确认系统输入法处于中文模式（必要时补发 Shift 轻敲），避免失焦后一直只能直输英文字母。该问题不是测试环境独有，任何窗口/Overlay 失焦再回归都会遇到，正式插件宿主也需要在面板重新激活时执行同样的重接管。
- 搜狗系统候选窗不再出现在屏幕左上角，候选内容只由演示窗口绘制。

## 4. 架构与代码落点

```
实体键盘 ─┐
虚拟键盘 ─┴─> 隐藏 Win32 宿主窗口（IMM32，系统 IME/词库）
                    │ 二进制事件：TEXT / COMPOSITION / CANDIDATES / KEY / STATUS
                    ▼
               JVM 演示控制器 ──> keel-xr-ui（TextField 光标/组合态 + 虚拟键盘/候选条）
                    │
                    ▼
               DisplayList ──> Java2dRenderer（JVM 测试环境）
```

- `keel-xr-ui/src/commonMain/.../runtime/UiRuntime.kt`：光标/组合态状态与输入编辑接口。
- `keel-xr-ui/src/commonMain/.../runtime/UiPainter.kt`：按光标绘制文本、组合串高亮/下划线/组合光标、横向滚动。
- `keel-xr-ui/src/commonMain/.../ime/`：`VirtualKeyboardPage`、`VirtualKeyboardVariant`、`VirtualKeyboardLanguage`、`VirtualKeyboardRow`、`VirtualKeyboardAction`、`VirtualKeyIcon`、`VirtualKey`、`VirtualKeyboardState`、`VirtualKeyboardLayout`、`VirtualKeyboardMetrics`、`VirtualKeyboardGeometry`、`KeyboardControl`、`VirtualKeyboardHit`、`VirtualKeyboardCompositor`。
- `keel-xr-ui-preview/native/src/keel_xr_ime_tsf_host.cpp`：TSF 实验后端（与 IMM32 宿主同 ABI，可选 `KEEL_XR_IME_BACKEND=tsf` 构建/runs；实测候选/提交可用，搜狗内联预编辑受进程兼容名单限制）。
- `keel-xr-ui-preview/native/`：`keel_xr_ime_host.cpp` / `keel_xr_ime_host.h` / `CMakeLists.txt`，构建 `keel_xr_ime_host.dll`。
- `keel-xr-ui-preview/src/main/kotlin/.../preview/ime/`：`ImeHostLibrary`、`ImeHostNative`、`NativeImeEvent`、`ImeDemoScreen`、`ImeDemoController`、`ImeDemoMain`、`ImeDemoPanel`。
- `keel-xr-ui-preview/build.gradle.kts`：`imeNativeConfigure`/`imeNativeBuild` 与 `imeDemo` 任务；JNA 通过 catalog 依赖引入。
- `keel-xr-ui-preview/src/main/kotlin/.../preview/PreviewMain.kt`：新增 IME 键盘/展开/暗色快照与 lint。
- `keel-xr-ui/src/commonTest/.../ImeDemoTest.kt`：光标编辑、组合态提交、键盘几何与命中、展开候选面板、合成器测试。

## 5. 原生宿主事件协议（v1）

C ABI（`keel_xr_ime_host.h`）：

- `keel_xr_ime_abi_version()`（当前 1）
- `keel_xr_ime_start()` / `keel_xr_ime_stop()`
- `keel_xr_ime_focus()` / `keel_xr_ime_blur()`
- `keel_xr_ime_cancel_composition()`
- `keel_xr_ime_select_candidate(int32_t index)`（未预取时 0..8 为当前页内序号；预取后 0..255 为跨页扁平序号，原生按页导航后回送数字键）
- `keel_xr_ime_prefetch_candidates(int32_t max_pages)`（1..8，按需发送 PageDown/PageUp 收集多页候选并翻回原页）
- `keel_xr_ime_inject_key(uint32_t vk)`
- `keel_xr_ime_poll_event(keel_xr_ime_event* out)`
- `keel_xr_ime_is_chinese_mode()` / `keel_xr_ime_is_focused()` / `keel_xr_ime_last_error()`

事件类型：

| 类型 | 含义 | 字段 |
| --- | --- | --- |
| `TEXT` | 系统 IME 提交的文本（或非组合态直输字符） | `text`（UTF-8） |
| `COMPOSITION` | 预编辑更新/清空（仅对提供组合串的 IME 有效） | `text`、`index`=组合内光标（UTF-16 code unit）、`composing` |
| `CANDIDATES` | 候选列表更新/清空；预取时包含多页扁平候选 | `text` 为 NUL 分隔候选、`count`、`index`=系统默认选中项、`composing` |
| `KEY` | 宿主拦截的关键键（组合态数字/空格/回车/方向/Esc；非组合态方向/Home/End/Delete/Esc、反删） | `index`=虚拟键码、`composing` |
| `STATUS` | 焦点与输入法模式变化 | `index` 位标记：bit0 中文模式、bit1 组合中、bit2 已接管焦点；`text`=输入法名称（UTF-8，如“搜狗拼音输入法”） |

实现要点：

- IME 接管键盘后 `WM_KEYDOWN` 的 `wParam` 是 `VK_PROCESSKEY`，用 `ImmGetVirtualKey`/扫描码还原真实虚拟键后，组合态下拦截 1~9、空格、回车、Esc、方向键交给 Kotlin UI，退格与字母继续交还 IME。
- `WM_IME_CHAR` 与 `WM_CHAR` 统一处理；`GCS_RESULTSTR` 提交后短时间抑制重复字符。
- 预取期间内部翻页标记 `internal_paging`，中间候选更新只刷新原生缓存不推事件、不重置页缓存；真实输入产生的新候选会重置为单页。翻回原页失败时丢弃缓存，避免全局序号错位。
- 焦点期间每 16ms 枚举顶层窗口隐藏搜狗候选窗 `SoPY_Comp`；失焦/取消组合后由搜狗自行关闭，不干扰其他输入法窗口。

## 6. 焦点生命周期（已按演示验证）

1. 输入框获得焦点：记录当前前台窗口，隐藏宿主窗口用 `AttachThreadInput` + `SetForegroundWindow`/`SetFocus` 接管前台与系统 IME 焦点；清空组合与候选。
2. 输入期间：隐藏宿主窗口保持前台；演示窗口设为不可聚焦（`setFocusableWindowState(false)`）且置顶，鼠标点击不会抢走 Win32 焦点，只作为指针事件进入我们的 UI。
3. 提交/失焦/收起键盘/退出：先取消未完成组合，再 `SetForegroundWindow(previous)` 归还先前前台窗口；若宿主收到 `WM_KILLFOCUS` 也会清空本地组合状态并通知 UI。
4. 演示窗口关闭或 `shutdown()`：幂等停止宿主、销毁隐藏窗口，保证焦点归还。

## 7. 实测结果

环境：Windows 11，系统输入法为**搜狗拼音输入法**，设备显示缩放 150%。

已验证：

- `.\gradlew.bat :keel-xr-ui:jvmTest`：包含 `ImeDemoTest` 全部通过。
- `.\gradlew.bat :keel-xr-ui-preview:run`：生成 `ime-keyboard.png`、`ime-keyboard-expanded.png`、`ime-keyboard-dark.png`，`lint.txt` 的 IME 条目为 OK。
- `.\gradlew.bat :keel-xr-ui-preview:imeNativeBuild`：MSVC x64 编译通过，无警告。
- 交互演示（鼠标 + 实体键盘 + 虚拟键盘点击）：
  - 点击输入框：键盘弹出、“已聚焦”、输入法名称显示“搜狗拼音输入法”、模式“中文”。
  - 实体键盘输入 `nihao`：候选条出现 9 个候选（如“拟号/你好/你号/emoticons/拟好/泥嚎/倪好/倪浩/泥蒿”，顺序可能随搜狗词频浮动），`组合中` 为真；系统候选窗不再出现在屏幕左上角。
  - 点击第一个候选：字段写入“你好”，候选清空，键盘与焦点保持。
  - 点击虚拟键盘字母 `j`：通过 `SendInput` 注入系统 IME，候选变为“就/加/将/叫/+”等，验证虚拟键盘与实体键盘共用系统 IME。
  - 点击“更多”：向搜狗发送 `VK_NEXT` 连续翻页并收集到 6 页共 54 条候选（第 1 页短语、后续页含单字），再发 `VK_PRIOR` 翻回原页；展开面板显示页码 `1 / 2`，点击“下一页”可翻到第 2 页并选中候选。选中后若为单字部分提交，候选会刷新为剩余拼音的候选（例如先“你”后继续 `hao` 的候选），再次选择即可提交完整“你好”。
  - 原生快速验证：向搜狗注入 `nihao` 后调用 `keel_xr_ime_prefetch_candidates(6)` 返回 54 条候选；`keel_xr_ime_select_candidate(10)` 选中第 2 页候选后返回成功，再选 `0` 得到 `TEXT=你好` 并清空组合。
  - 组合态按 Esc：取消组合并清空候选；再按 Esc：收起键盘、归还焦点。点击“打开键盘”：重新聚焦输入框、弹出键盘并再次接管焦点。

已知限制/风险（后续处理）：

- **搜狗拼音的 TSF/IMM32 兼容层不发送 `WM_IME_COMPOSITION` / 不暴露 `GCS_COMPSTR`**，只通过 `IMN_CHANGECANDIDATE`/`ImmGetCandidateListW` 暴露当前页候选（9 条）。演示通过宿主本地按键重建 `local_preedit` 显示拼音与退格计数；它不是系统输入法的权威组合串，若发生跨页单字部分提交等复杂编辑，剩余拼音可能与输入法内部状态不完全一致（提供真实 `GCS_COMPSTR` 的输入法不受影响）。
- IMM32 只暴露当前页候选；更多候选依赖发送 `VK_NEXT`/`VK_PRIOR` 预取（已实测搜狗可用，最多 6 页 54 条）。若其他输入法不响应翻页键或当前页超过 9 条，展开面板只显示当前页或走兜底取消组合后直接插入候选文本。
- 搜狗系统候选/组合窗口类 `SoPY_Comp` 在隐藏宿主屏幕外时仍会回落到屏幕左上角，当前用焦点期间定时隐藏该窗口类解决；其他输入法若也强制显示自身候选窗，需要后续 TSF UI-less 适配器或无窗口 UI 模式处理。
- 搜狗后续页单字候选可能是逐字组合模式：选中只提交第一个音节并继续组合剩余拼音，属于输入法正常行为，不是重复上屏；当前交互已按事件流处理。
- 输入法按钮当前仅切换演示标签，真正枚举并激活系统输入法 profile 的宿主接口待接入；日/韩/繁体中文键盘布局按用户要求先记录为低优先级待办。
- 虚拟 Shift 的搜狗中文/英文模式切换使用可感知按压时长（70ms）的轻敲，已实测可往返切换；其他输入法对合成 Shift 的响应未测。
- 未验证真机 VR 游戏内抢焦点/归还焦点对双 CCD 的性能影响；当前演示已经保证所有收起路径同步归还焦点，便于后续直接复用到 VR 宿主。
- 演示使用 `setFocusableWindowState(false)` 依赖 Windows 对非激活窗口的鼠标事件投递；已在本机验证。

## 8. 现代化键盘重设计（微软 OSK 截图测量）

### 8.1 OpenCV 测量结果

使用 OpenCV 对用户提供的两张微软 Windows 11 OSK 截图做连通域/透视校正测量：

- **传统布局（第一张，1974×748 px）**
  - 共 68 个键，五排键数分别为 15 / 15 / 13 / 13 / 12；每排宽度权重和均为 **15.5**。
  - 标准键 **107×106 px（方形）**，水平/垂直键间隙 **16 px（0.15 键宽）**；宽键公式 `width(w) = w × (107 + 16) − 16`：Tab/Backspace≈1.5、Caps≈2.0、Shift≈2.5/2.0、Enter≈2.5、Space≈4.5。
  - 数字行高 **73 px = 主键的 0.70**；其余行 106 px。
  - 采样配色：键帽灰约 `#3B3C3E`，面板/缝隙约 `#1D1E20`；演示保留 keel-xr 主题色而不是照搬深色。
  - 布局：Esc + 数字/符号行 + Backspace；Tab + QWERTY + `[ {`/`] }`/`\ |` + Del；Caps + 字母 + `; :`/`' "` + 回车；Shift + 字母 + `, <`/`. >`/`/ ?` + 上方向键 + Shift；Ctrl/Fn/输入法/Alt/麦克风/空格/Alt/Ctrl/←/↓/→/语言。
  - 对截图做了两处适配：原 `Win` 键位置改为**输入法键**，右下角 `简体` 键改为**语言键**（`中/EN`），Fn 键改为符号页入口（提示“符号”）；其余几何严格按测量比例实现。
- **平板布局（第二张照片，4096×3458 px，键盘区近似透视校正到 1800×545）**
  - 四排触屏布局，行权重和约 **11.6**；键间隙约 **0.08 键宽**，键高约 **0.88 键宽**（比传统更宽更扁），圆角约 13 px（传统 7 px）。
  - 布局：`qwertyuiop`（角标数字 1~0）+ 退格；缩进 0.5 键宽的 `asdfghjkl` + 引号 + 回车；Shift（空心箭头）+ `zxcvbnm` + `, <`/`. >`/`? /` + Shift；底排 `&123`/Ctrl/麦克风/语言/输入法/宽空格/←/→。
  - 平板键宽约是传统键宽的 1.4 倍、键高约 1.27 倍，适合触摸目标；候选条保持在上方。
  - 照片透视和反光使像素测量为近似值，代码中以行权重和比例实现，后续真机可按实际 DPI 微调。

### 8.2 按钮与模式设计

- **语言键**：`VirtualKeyboardAction.SWITCH_LANGUAGE`，循环中文/English 布局；English 布局下屏幕键盘直接输出 ASCII，不经中文输入法。
- **输入法键**：`VirtualKeyboardAction.SWITCH_INPUT_METHOD`，显示当前系统输入法简称（来自 `STATUS` 的 `imeName`，如“搜狗”）；本轮演示仅做标签切换占位，系统 TSF/IMM32 profile 枚举与激活留待后续宿主接口。
- **Shift 模式键**：`VirtualKeyboardAction.SHIFT`，键帽提示“中/英”；中文语言且原生 IME 聚焦时调用 `keel_xr_ime_inject_key(VK_SHIFT)`，原生宿主对 Shift 使用按下 70ms 再抬起的轻敲时序（搜狗需要可感知按压时长才切换中文/英文模式），English 布局下则切换大写。已实测搜狗中文→英文→中文可往返切换并恢复候选。
- **布局切换控件**：该入口已由第 10 节取代——当前固定使用传统布局，不再显示切换布局按钮与单独的“更多/收起键盘”按钮。
- **不合并语言和输入法**：保留独立按钮，原因见 3 节说明；Windows 上的 `Win+Space` 仍可作为未来实体快捷键映射，不阻塞当前按钮语义。

### 8.3 低优先级记录

- 日文、韩文、繁体中文地区键盘布局尚未设计/实现（用户明确先记住、不作为本轮高优先级）；`VirtualKeyboardLanguage` 已预留扩展点，后续需要各自的行列骨架、候选页与输入法组合行为。
- 搜狗内联预编辑仍未在任意进程拿到：DLL 字符串/对照实验发现搜狗按进程可执行名启用 `chromium_preedit` 兼容（`Chrome.exe`/`Code.exe`/`Trae.exe`/`QQ.exe` 等有效，`java.exe` 无效）；TSF 实验后端（`keel_xr_ime_tsf_host.dll`）已能获取候选与提交，但预编辑受搜狗进程名单限制。后续可考虑本地按键回显拼音，或继续做 TSF 适配与输入法 profile 切换。

## 9. 交互重整（预编辑气泡、Shift、符号大全、单按钮全屏候选、亲和性）

本轮按用户反馈对演示交互做整体重整（以传统布局为准）：

- **预编辑气泡**：候选条上方、键盘面板左上角绘制悬浮气泡显示当前预编辑串（搜狗等不提供 `GCS_COMPSTR` 时由原生宿主本地重建 `local_preedit` 并回传 `COMPOSITION`），输入框内联高亮同步保留。
- **折叠候选条动态布局**：不再固定槽位数量；几何层按每个候选词的实际测量宽度（`UiTextMetrics.lineWidth`，最小 60、最大 240、含 32px 内边距、间隔 6px）从左到右装入直到宽度用尽，显示数量由布局宽度动态决定（不设固定上限；数字键 1–9 仍可直接选择前 9 个，其余可点击或展开整屏候选）。候选数字键选词、方向键选择与点击命中共用同一几何计算结果。
- **候选自动续页与终止**：当已加载候选全部显示后候选条仍有剩余空间（`collapsedHasRoom`），控制器自动调用一次多页预取加载后续页；候选变化时重置尝试标记。预取过程带 `prefetchInProgress` 防重入，宿主新增 `prefetch_exhausted` 记录当前候选已确认无下一页，避免无下一页时反复发送 `VK_NEXT` 超时空等或陷入循环；展开整屏候选时复用同一预取路径。
- **Shift 语义**：
  - 单次按下并松开 Shift（期间无其他按键）自动切换中英文：中文布局下由原生宿主发送 70ms Shift 轻敲切换系统输入法中/英模式；English 布局下按 Shift 切回中文布局并确保系统输入法中文模式，修复连续 Shift 卡在英文的问题。
  - **回车与空格语义**：组合态按空格提交当前选中的第一个候选；按回车则取消系统组合并把当前预编辑拼音原文直接键入输入框，不会误选第一个候选。
- 按住 Shift 再点击任意输入键（指针按下 Shift 拖到目标键松开）一次性输入上档/大写，随后自动松开，不进入自锁。
  - CapsLock 使用独立 `capsLocked` 状态，与 Shift 一次性上档不同：锁定后跨字符、跨符号/页面切换保持，不随普通输入、退格或空格解除；仅在切换中英文（语言键/Shift 模式切换）或切换输入法时自动解除，键帽 high亮表示锁定中。
- **Unicode 符号大全**：原 Fn 键改为“符号”键（固定左下角第一位），点击进入符号页：
  - 顶部候选条替换为分类标签：常用、表情、标点、数学、箭头、货币、图形、其他；默认第 1 页“常用”。
  - 键区为 8 列 × 4 行符号网格（每分类最多 32 个符号，见 `SymbolCategory`），底部仍保留“符号”键（提示“返回”）方便返回。
  - “锁定/解锁”键（`TOGGLE_SYMBOL_LOCK`）**只在符号页出现**，位于符号键右侧（符号左、锁定右）：解锁（默认）时输入一个符号后自动返回中英文页；锁定后输入符号停留在当前分类；普通输入页不显示该键，空出的 1 位由空格键补足。
  - 语音/麦克风键已移除，语言键放到原语音键位置（左 Alt 与空格之间），输入法切换键移到右方向键右侧补足 1 位，使方向键与上行对齐；底部顺序为：符号（符号页再加锁定）、Alt、语言、空格、Alt、←、↓、→、输入法。
- **右上角单按钮与整屏候选**：移除布局切换和“更多/收起键盘”按钮，仅保留一个图标按钮，右侧与候选条边缘保留统一 8px 内边距：只在当前页确实存在候选词时显示朝右书名号（向下展开）；已展开、无候选词、符号页或数字页均显示朝下书名号（展开时收起面板，否则收起键盘并归还焦点）。展开面板从候选条下方一直铺到键盘区域底部（8 列 × 6 行、48 条/页），不再向键盘外/上方悬浮；覆盖区域内命中不再穿透到底层按键。
- **Tab 与输入框亲和性**：
  - `VirtualKeyboardAction.TAB` 与实体 Tab 不再插入 Tab/空格，而是调用 `UiRuntime.focusNextTextField()` 按布局顺序循环切换下一个（Shift+Tab 反向为运行时预留）输入框。
  - 新增 `InputAffinity`（由 `UiRuntime.currentInputAffinity()` 从焦点输入框的 `keyboardType`/`password`/`numericOnly` 等推导）；演示页提供普通文本、数字、密码、邮箱四个输入框。
  - 数字亲和自动切到 4×4 数字页（数字/小数/负号/Tab/退格/回车/Del）并直输；密码/邮箱亲和自动切到 English 字母键盘、隐藏宿主失焦、跳过系统中文输入法；密码框使用核心已有掩码显示；切回文本输入框时恢复用户语言并重新接管隐藏宿主焦点。状态卡显示当前亲和性与键盘页。
  - 数字输入的合法性采用**输入前校验**（`UiRuntime.acceptsText` 检查插入后的草稿）：只允许最多一个小数点与开头单个负号，允许多字符粘贴整体校验；非法插入直接拒绝并保持原值/光标不变，不做输入后重格式化。
- 预览快照更新为：`ime-keyboard.png`、`ime-keyboard-expanded.png`、`ime-keyboard-symbols.png`、`ime-keyboard-symbols-dark.png`、`ime-keyboard-number.png`。

## 10. 交付后同步

已在 [路线图与待办.md](路线图与待办.md) 记录本轮改动、验证命令与后续待办。

## 11. Android 风格普通 UI 版本与 XR 3D 方案

- 在 `VirtualKeyboardVariant` 新增 `ANDROID`：四排 10 列 QWERTY（无独立数字行），第二排左右缩进半键，第三排 Shift/7 字母/退格，底排 `符 / 123 / ， / 空格 / 。 / 中/EN / 回车`（符号页增加锁定/解锁，数字页通过 `ABC` 返回）。
- 新增 `VirtualKeyboardAction.NUMBER_PAGE` 与控制器数字页切换；Android 样式使用浅灰面板、白色圆角键帽、细描边、蓝色强调回车，浅色/暗色主题均由现有 `VrcTheme` 派生；传统/平板布局与预览不受影响。
- 新增交互任务 `:keel-xr-ui-preview:androidImeDemo`（可通过 `KEEL_XR_IME_VARIANT=android` 复用 `ImeDemoController` 全部 IME/候选/亲和性能力），预览快照为 `ime-android.png`、`ime-android-symbols.png`、`ime-android-dark.png`。
- XR 3D 键盘规划独立成文：[keel-xr-xr-keyboard-design.md](keel-xr-xr-keyboard-design.md)，覆盖长键程按压状态机、浮空防误触与 activeKey 锁定、曲率/人体工学布局、视觉/触觉反馈、2.5D→3D 渲染分层与分期实施；本轮不实现 3D 代码。

## 12. XR 空间悬浮键盘弹窗（ovr-mock 实测）

- 新增 `keel-xr-ui/ime/XrKeyboardPopup.kt`：把传统五排虚拟键盘（候选条、数字行、QWERTY、底部功能排、符号分类页、数字页）直接复用到 XR 宿主；负责指针悬停/按下/抬起命中、键位动作转发到目标 `UiRuntime`，以及输出 `DisplayList`。
- `keel-plugin-xr-ui` 中宿主窗口输入框聚焦时不再调用 SteamVR 系统键盘，而是注册独立 Overlay `keel-xr.ui.keyboard`（1120×450dp，物理宽 0.82m）：
  - 弹窗固定在用户正前下方（极坐标方位 0°、半径 1.20m、高度 0.95m），位于窗口前下方；相比系统键盘更符合 VR 内悬浮弹出的交互。
  - 通过 `VirtualKeyboardCompositor` 渲染传统五排键盘；点选字符/退格/空格/回车/Tab/方向键/删除/Esc/Shift/Caps/语言/符号分类/符号锁定都会作用于当前聚焦窗口的 `UiRuntime`。
  - 输入框失焦、Esc、回车提交或切换激活窗口后自动注销弹窗 Overlay；指针事件通过 Overlay key 路由到弹窗控制器，不进入窗口边框逻辑。
- 使用 `ovr-mock-plugin` 实测：
  - 启动：`KEEL_XR_DEMO_WINDOWS=1 KEEL_XR_RUNTIME=mock .\gradlew.bat :keel-plugin-xr-ui:keelRun "-Pkeel.run.serveMs=180000" "-Pkeel.run.port=off"`（默认只读，需先注入 `POST /operate {"mode":"enter"}`）。
  - 点击通知窗口输入框后 `/state.overlays` 出现 `keel-xr.ui.keyboard`，预览截图可见键盘位于窗口前下方；点击键盘 `i` 后通知窗口输入框写入 `i`，点击 `Esc` 后弹窗注销且输入框失焦。
  - 说明：当前 XR 弹窗走本地按键直插 `UiRuntime`（不依赖 Windows 隐藏 IME 宿主），用于验证 3D 弹出方式与按键命中；真正 VR 内系统输入法/CJK 组合链路后续再接。
