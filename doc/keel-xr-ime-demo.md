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
   - 新增 Windows 11 OSK 风格虚拟键盘与候选条：Android 式 QWERTY（字母/数字符号两页、Shift、退格、回车、空格、收起键盘）、顶部横向候选条（最多 6 个 + 更多/收起）、展开多行候选面板（8 列 × 最多 4 行、页码与上下页）。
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
   - 原生事件为定长二进制结构体（C ABI），JVM 演示通过 JNA 轮询；不走 JSON。
3. **虚拟键盘与候选条交互**
   - 点击输入框唤起键盘并让隐藏宿主接管焦点；输入框失焦、收起键盘、回车提交或按 Esc 时收起键盘并归还焦点。
   - 鼠标左键点击按键/候选/展开按钮即模拟 VR 指针；有悬停、按下反馈。
   - 虚拟键盘字母键在中文模式下通过原生 `SendInput` 注入当前隐藏宿主，与实体键盘走同一套系统 IME 组合。
4. **JVM 交互式演示入口**
   - `keel-xr-ui-preview` 新增 `imeDemo` 任务与 JNA 依赖，启动 1280×800 的逻辑窗口，用现有 `Java2dRenderer` 执行 `DisplayList`。
   - 预览生成新增 `ime-keyboard.png`、`ime-keyboard-expanded.png`、`ime-keyboard-dark.png` 三张快照并接入 `UiLint`。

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
- 用鼠标点击虚拟键盘字母、功能键、候选条和“更多”：鼠标即测试环境里的指针。
- 候选多于 6 个时点“更多”：先按需发送翻页键预取多页候选，再展开多行候选面板（8 列 × 最多 4 行，按 32 条/页分页）；实测搜狗下可预取 6 个 IME 页共约 54 条候选，展开面板显示页码（如 `1 / 2`）和上/下一页按钮。再点“收起”回到单行。点击候选后由系统 IME 自己选词提交（可能整词提交，也可能先提交一个音节继续组合）并保留键盘。
- Esc：组合态下取消组合；非组合态收起键盘并归还焦点。回车：单行输入框提交并收起键盘（组合态下先提交当前候选）。
- 点击输入框外区域、“收起键盘”或关闭窗口：收起键盘并尝试恢复先前前台窗口。
- 页面状态里的“系统 IME 未暴露预编辑串”说明当前搜狗输入法只通过 IMM32 暴露了候选列表；候选条与选词仍正常。搜狗系统候选窗不再出现在屏幕左上角，候选内容只由演示窗口绘制。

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
- `keel-xr-ui/src/commonMain/.../ime/`：`VirtualKeyboardPage`、`VirtualKeyboardAction`、`VirtualKey`、`VirtualKeyboardState`、`VirtualKeyboardLayout`、`VirtualKeyboardMetrics`、`VirtualKeyboardGeometry`、`KeyboardControl`、`VirtualKeyboardHit`、`VirtualKeyboardCompositor`。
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

- **搜狗拼音的 TSF/IMM32 兼容层不发送 `WM_IME_COMPOSITION` / 不暴露 `GCS_COMPSTR`**，只通过 `IMN_CHANGECANDIDATE`/`ImmGetCandidateListW` 暴露当前页候选（9 条）。因此演示里组合态没有内联拼音预编辑（状态显示“系统 IME 未暴露预编辑串”）；提供组合串的旧式 IMM32 IME 会正常显示预编辑与下划线。
- IMM32 只暴露当前页候选；更多候选依赖发送 `VK_NEXT`/`VK_PRIOR` 预取（已实测搜狗可用，最多 6 页 54 条）。若其他输入法不响应翻页键或当前页超过 9 条，展开面板只显示当前页或走兜底取消组合后直接插入候选文本。
- 搜狗系统候选/组合窗口类 `SoPY_Comp` 在隐藏宿主屏幕外时仍会回落到屏幕左上角，当前用焦点期间定时隐藏该窗口类解决；其他输入法若也强制显示自身候选窗，需要后续 TSF UI-less 适配器或无窗口 UI 模式处理。
- 搜狗后续页单字候选可能是逐字组合模式：选中只提交第一个音节并继续组合剩余拼音，属于输入法正常行为，不是重复上屏；当前交互已按事件流处理。
- 未验证真机 VR 游戏内抢焦点/归还焦点对双 CCD 的性能影响；当前演示已经保证所有收起路径同步归还焦点，便于后续直接复用到 VR 宿主。
- 演示使用 `setFocusableWindowState(false)` 依赖 Windows 对非激活窗口的鼠标事件投递；已在本机验证。

## 8. 交付后同步

已在 [路线图与待办.md](路线图与待办.md) 记录本轮改动、验证命令与后续待办。
