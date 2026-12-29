#ifndef WIN32_LEAN_AND_MEAN
#  define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#  define NOMINMAX
#endif
#ifndef UNICODE
#  define UNICODE
#endif
#ifndef _UNICODE
#  define _UNICODE
#endif

#include <windows.h>
#include <imm.h>
#include <msctf.h>
#include <oleauto.h>

#include <algorithm>
#include <atomic>
#include <condition_variable>
#include <cstring>
#include <deque>
#include <mutex>
#include <string>
#include <thread>
#include <vector>
#include <wchar.h>

#include "keel_xr_ime_host.h"

namespace {

constexpr wchar_t kWindowClass[] = L"KeelXrImeHostWindow";
constexpr wchar_t kWindowTitle[] = L"KeelXrImeHost";
constexpr int kOffscreen = -30000;
constexpr UINT kMsgFocus = WM_APP + 11;
constexpr UINT kMsgBlur = WM_APP + 12;
constexpr UINT kMsgCancelComposition = WM_APP + 13;
constexpr UINT kMsgStop = WM_APP + 14;
constexpr UINT kMsgSelectCandidate = WM_APP + 15;
constexpr UINT kMsgPrefetchCandidates = WM_APP + 16;

constexpr DWORD kIscShowCompositionWindow = 0x80000000u;
constexpr DWORD kIscShowAllCandidateWindow = 0x0000000Fu;

struct HostState {
    std::thread thread;
    std::mutex start_mutex;
    std::condition_variable start_cv;
    bool thread_ready = false;
    int32_t start_result = KEEL_XR_IME_E_FAILED;

    std::atomic<bool> running{false};
    std::atomic<bool> focused{false};
    std::atomic<bool> chinese_mode{false};
    HWND hwnd = nullptr;
    HWND prev_foreground = nullptr;

    std::mutex queue_mutex;
    std::deque<keel_xr_ime_event> queue;

    // 以下仅宿主线程访问
    bool composing = false;
    std::wstring composition;
    int composition_cursor = 0;
    // 部分输入法（如搜狗 IMM32 兼容层）不提供 GCS_COMPSTR；此时按注入字母本地重建拼音串，供 UI 显示与删除计数。
    std::wstring local_preedit;
    std::vector<std::wstring> candidates;
    int candidate_selection = 0;
    bool suppress_result = false;
    bool suppress_events = false;
    DWORD suppress_chars_until = 0;
    uint32_t pending_high_surrogate = 0;
    bool bypass_escape_once = false;
    bool suppress_escape_key_event = false;
    int bypass_select_vk = 0;
    // 候选翻页预取缓存：ime_pages[ime_page_index] 对应当前 IME 候选页；全局候选序号按页依次展开。
    bool internal_paging = false;
    bool prefetched = false;
    // 已确认当前候选没有下一页时置位，避免自动预取对同一页反复发送 VK_NEXT 等待超时。
    bool prefetch_exhausted = false;
    std::vector<std::vector<std::wstring>> ime_pages;
    int ime_page_index = 0;
    uint64_t text_event_counter = 0;
    std::string ime_description;

    std::mutex error_mutex;
    std::string last_error;
};

HostState g;

std::string WideToUtf8(const std::wstring& wide) {
    if (wide.empty()) return {};
    const int length = WideCharToMultiByte(CP_UTF8, 0, wide.data(), static_cast<int>(wide.size()), nullptr, 0, nullptr,
                                           nullptr);
    if (length <= 0) return {};
    std::string result(static_cast<size_t>(length), '\0');
    WideCharToMultiByte(CP_UTF8, 0, wide.data(), static_cast<int>(wide.size()), result.data(), length, nullptr,
                        nullptr);
    return result;
}

void SetLastError(const std::string& text) {
    std::lock_guard<std::mutex> lock(g.error_mutex);
    g.last_error = text;
}

void PushEvent(uint32_t type, const std::string& text = {}, int32_t index = 0, int32_t count = 0,
               int32_t composing = 0) {
    keel_xr_ime_event event = {};
    event.type = type;
    event.index = index;
    event.count = count;
    event.composing = composing;
    if (type == KEEL_XR_IME_EVENT_TEXT) {
        ++g.text_event_counter;
    }
    if (!text.empty()) {
        const size_t size = std::min(text.size(), sizeof(event.text_utf8) - 1);
        std::memcpy(event.text_utf8, text.data(), size);
        event.text_utf8[size] = '\0';
    }
    std::lock_guard<std::mutex> lock(g.queue_mutex);
    g.queue.push_back(event);
}

void PushComposition(const std::wstring& text, int cursor) {
    if (text.empty()) {
        PushEvent(KEEL_XR_IME_EVENT_COMPOSITION, {}, 0, 0, 0);
    } else {
        PushEvent(KEEL_XR_IME_EVENT_COMPOSITION, WideToUtf8(text), cursor, 0, 1);
    }
}

void PushCandidates(const std::vector<std::wstring>& list, int selection) {
    keel_xr_ime_event event = {};
    event.type = KEEL_XR_IME_EVENT_CANDIDATES;
    event.index = selection;
    event.composing = (g.composing || !list.empty()) ? 1 : 0;
    size_t offset = 0;
    int32_t count = 0;
    for (const auto& item : list) {
        const std::string utf8 = WideToUtf8(item);
        if (offset + utf8.size() + 1 >= sizeof(event.text_utf8)) break;
        std::memcpy(event.text_utf8 + offset, utf8.data(), utf8.size());
        offset += utf8.size();
        event.text_utf8[offset++] = '\0';
        ++count;
    }
    event.count = count;
    std::lock_guard<std::mutex> lock(g.queue_mutex);
    g.queue.push_back(event);
}

HIMC GetImeContext() {
    if (g.hwnd == nullptr) return nullptr;
    return ImmGetContext(g.hwnd);
}

std::string QueryLegacyImeDescription() {
    const HKL layout = GetKeyboardLayout(g.hwnd != nullptr ? GetWindowThreadProcessId(g.hwnd, nullptr) : 0);
    wchar_t buffer[256] = {};
    UINT length = ImmGetDescriptionW(layout, buffer, 255);
    if (length == 0) {
        wchar_t file_name[260] = {};
        length = ImmGetIMEFileNameW(layout, file_name, 259);
        if (length == 0) return {};
        return WideToUtf8(std::wstring(file_name, std::min<UINT>(length, 259)));
    }
    return WideToUtf8(std::wstring(buffer, std::min<UINT>(length, 255)));
}

// 搜狗等 TSF 输入法不是键盘布局，ImmGetDescription 只能拿到系统 US 布局；通过 TSF 当前活动 profile 取输入法名。
std::string QueryActiveTsfImeName() {
    ITfInputProcessorProfiles* profiles = nullptr;
    HRESULT hr = CoCreateInstance(CLSID_TF_InputProcessorProfiles, nullptr, CLSCTX_INPROC_SERVER,
                                  IID_ITfInputProcessorProfiles, reinterpret_cast<void**>(&profiles));
    if (FAILED(hr) || profiles == nullptr) return {};
    std::string result;
    ITfInputProcessorProfileMgr* manager = nullptr;
    if (SUCCEEDED(profiles->QueryInterface(IID_ITfInputProcessorProfileMgr, reinterpret_cast<void**>(&manager))) &&
        manager != nullptr) {
        TF_INPUTPROCESSORPROFILE profile = {};
        if (SUCCEEDED(manager->GetActiveProfile(GUID_TFCAT_TIP_KEYBOARD, &profile))) {
            BSTR description = nullptr;
            if (SUCCEEDED(profiles->GetLanguageProfileDescription(profile.clsid, profile.langid, profile.guidProfile,
                                                                 &description)) &&
                description != nullptr) {
                result = WideToUtf8(std::wstring(description, SysStringLen(description)));
                SysFreeString(description);
            }
        }
        manager->Release();
    }
    profiles->Release();
    return result;
}

void PushStatus();

void RefreshImeName() {
    std::string name = QueryActiveTsfImeName();
    if (name.empty()) name = QueryLegacyImeDescription();
    if (!name.empty() && name != g.ime_description) {
        g.ime_description = std::move(name);
        PushStatus();
    }
}

void PushStatus() {
    int32_t flags = 0;
    const bool composing = g.composing || !g.local_preedit.empty();
    if (g.chinese_mode.load()) flags |= static_cast<int32_t>(KEEL_XR_IME_STATUS_CHINESE);
    if (composing) flags |= static_cast<int32_t>(KEEL_XR_IME_STATUS_COMPOSING);
    if (g.focused.load()) flags |= static_cast<int32_t>(KEEL_XR_IME_STATUS_FOCUSED);
    PushEvent(KEEL_XR_IME_EVENT_STATUS, g.ime_description, flags, 0, composing ? 1 : 0);
}

void HideSystemImeWindows() {
    HIMC himc = GetImeContext();
    if (himc == nullptr) return;
    COMPOSITIONFORM composition_form = {};
    composition_form.dwStyle = CFS_POINT;
    composition_form.ptCurrentPos.x = kOffscreen;
    composition_form.ptCurrentPos.y = kOffscreen;
    ImmSetCompositionWindow(himc, &composition_form);
    for (DWORD index = 0; index < 4; ++index) {
        CANDIDATEFORM candidate_form = {};
        candidate_form.dwIndex = index;
        candidate_form.dwStyle = CFS_CANDIDATEPOS;
        candidate_form.ptCurrentPos.x = kOffscreen;
        candidate_form.ptCurrentPos.y = kOffscreen;
        ImmSetCandidateWindow(himc, &candidate_form);
    }
    ImmReleaseContext(g.hwnd, himc);
}

constexpr wchar_t kSogouCandidateClass[] = L"SoPY_Comp";
constexpr UINT_PTR kTimerHideSogouWindows = 1;

BOOL CALLBACK CollectThirdPartyImeWindowProc(HWND hwnd, LPARAM lParam) {
    auto* windows = reinterpret_cast<std::vector<HWND>*>(lParam);
    wchar_t class_name[128] = {};
    if (GetClassNameW(hwnd, class_name, 127) > 0 && wcscmp(class_name, kSogouCandidateClass) == 0) {
        windows->push_back(hwnd);
    }
    return TRUE;
}

// 搜狗 TSF 兼容层的候选/组合窗口 SoPY_Comp 会忽略 IMM32 移屏请求并回落到屏幕左上角；
// 候选内容已经绘制到我们自己的 UI，这里在持有焦点期间隐藏它的顶层窗口。
void HideThirdPartyImeWindows() {
    if (!g.focused.load() || g.hwnd == nullptr) return;
    std::vector<HWND> windows;
    EnumWindows(CollectThirdPartyImeWindowProc, reinterpret_cast<LPARAM>(&windows));
    for (HWND window : windows) {
        if (IsWindowVisible(window)) ShowWindow(window, SW_HIDE);
    }
}

void RefreshMode() {
    if (g.hwnd == nullptr) return;
    HIMC himc = GetImeContext();
    if (himc == nullptr) return;
    DWORD conversion = 0;
    DWORD sentence = 0;
    if (ImmGetConversionStatus(himc, &conversion, &sentence)) {
        const bool chinese = (conversion & IME_CMODE_NATIVE) != 0;
        if (chinese != g.chinese_mode.load()) {
            g.chinese_mode.store(chinese);
            PushStatus();
        }
    }
    ImmReleaseContext(g.hwnd, himc);
    RefreshImeName();
}

bool ReadCandidateList(int index, std::vector<std::wstring>& out, int& selection) {
    out.clear();
    selection = 0;
    HIMC himc = GetImeContext();
    if (himc == nullptr) return false;
    const DWORD needed = ImmGetCandidateListW(himc, static_cast<DWORD>(index), nullptr, 0);
    if (needed == 0 || needed == 0xFFFFFFFFu || needed < sizeof(CANDIDATELIST)) {
        ImmReleaseContext(g.hwnd, himc);
        return false;
    }
    std::vector<uint8_t> buffer(needed);
    auto* list = reinterpret_cast<CANDIDATELIST*>(buffer.data());
    const DWORD copied = ImmGetCandidateListW(himc, static_cast<DWORD>(index), list, needed);
    ImmReleaseContext(g.hwnd, himc);
    if (copied == 0) return false;
    selection = static_cast<int>(list->dwSelection);
    const DWORD count = list->dwCount;
    for (DWORD i = 0; i < count; ++i) {
        const DWORD offset = list->dwOffset[i];
        if (offset >= needed) break;
        const auto* text = reinterpret_cast<const wchar_t*>(buffer.data() + offset);
        const size_t max_chars = (needed - offset) / sizeof(wchar_t);
        const size_t length = wcsnlen(text, max_chars);
        if (length > 0) out.emplace_back(text, length);
    }
    return !out.empty();
}

void PushFlattenedCandidates(int selection) {
    if (g.ime_pages.empty()) {
        PushCandidates(g.candidates, selection);
        return;
    }
    std::vector<std::wstring> flattened;
    for (const auto& page : g.ime_pages) {
        flattened.insert(flattened.end(), page.begin(), page.end());
    }
    PushCandidates(flattened, selection);
}

void UpdateCandidates(std::vector<std::wstring> list, int selection) {
    if (list == g.candidates && selection == g.candidate_selection) return;
    g.candidates = std::move(list);
    g.candidate_selection = selection;
    if (g.internal_paging) return;
    if (g.candidates.empty()) {
        g.ime_pages.clear();
    } else {
        g.ime_pages.assign(1, g.candidates);
    }
    g.ime_page_index = 0;
    g.prefetched = false;
    g.prefetch_exhausted = false;
    if (!g.suppress_events) PushCandidates(g.candidates, g.candidate_selection);
}

void RefreshCandidates() {
    std::vector<std::wstring> list;
    int selection = 0;
    bool found = false;
    for (int i = 0; i < 4; ++i) {
        if (ReadCandidateList(i, list, selection)) {
            found = true;
            break;
        }
    }
    if (!found) {
        UpdateCandidates({}, 0);
    } else {
        UpdateCandidates(std::move(list), selection);
    }
}

std::wstring ReadCompositionString() {
    HIMC himc = GetImeContext();
    if (himc == nullptr) return {};
    const LONG bytes = ImmGetCompositionStringW(himc, GCS_COMPSTR, nullptr, 0);
    std::wstring result;
    if (bytes > 0) {
        result.resize(static_cast<size_t>(bytes) / sizeof(wchar_t));
        const LONG copied = ImmGetCompositionStringW(himc, GCS_COMPSTR, result.data(), bytes);
        if (copied > 0) {
            result.resize(static_cast<size_t>(copied) / sizeof(wchar_t));
        } else {
            result.clear();
        }
    }
    ImmReleaseContext(g.hwnd, himc);
    return result;
}

std::wstring ReadResultString() {
    HIMC himc = GetImeContext();
    if (himc == nullptr) return {};
    const LONG bytes = ImmGetCompositionStringW(himc, GCS_RESULTSTR, nullptr, 0);
    std::wstring result;
    if (bytes > 0) {
        result.resize(static_cast<size_t>(bytes) / sizeof(wchar_t));
        const LONG copied = ImmGetCompositionStringW(himc, GCS_RESULTSTR, result.data(), bytes);
        if (copied > 0) {
            result.resize(static_cast<size_t>(copied) / sizeof(wchar_t));
        } else {
            result.clear();
        }
    }
    ImmReleaseContext(g.hwnd, himc);
    return result;
}

int ReadCompositionCursor(int fallback) {
    HIMC himc = GetImeContext();
    if (himc == nullptr) return fallback;
    const LONG cursor = ImmGetCompositionStringW(himc, GCS_CURSORPOS, nullptr, 0);
    ImmReleaseContext(g.hwnd, himc);
    if (cursor < 0) return fallback;
    return static_cast<int>(cursor);
}

void ReadComposition() {
    std::wstring text = ReadCompositionString();
    if (text.empty() && !g.local_preedit.empty()) {
        // 系统输入法未给出组合串时保留本地重建的拼音串，避免空组合事件把拼音提示清掉。
        RefreshCandidates();
        return;
    }
    if (!text.empty()) g.local_preedit.clear();
    const int cursor = std::min(ReadCompositionCursor(static_cast<int>(text.size())), static_cast<int>(text.size()));
    const bool now_composing = !text.empty();
    const bool changed =
        now_composing != g.composing || text != g.composition || cursor != g.composition_cursor;
    g.composing = now_composing;
    g.composition = std::move(text);
    g.composition_cursor = cursor;
    if (changed && !g.suppress_events) PushComposition(g.composition, g.composition_cursor);
    if (g.composing) HideSystemImeWindows();
    RefreshCandidates();
}

void ClearCompositionAndCandidates() {
    const bool had_composition = g.composing || !g.composition.empty() || !g.local_preedit.empty();
    g.composing = false;
    g.composition.clear();
    g.composition_cursor = 0;
    g.local_preedit.clear();
    if (had_composition && !g.suppress_events) PushComposition({}, 0);
    UpdateCandidates({}, 0);
}

bool InterceptKeyMessage(const MSG& msg);
bool IsComposingForInput();

void PumpMessagesUntilCompositionCleared(DWORD timeout_ms) {
    const DWORD deadline = GetTickCount() + timeout_ms;
    while (true) {
        MSG msg = {};
        while (PeekMessageW(&msg, nullptr, 0, 0, PM_REMOVE)) {
            if (InterceptKeyMessage(msg)) continue;
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
        if (!g.composing && g.composition.empty() && g.candidates.empty()) break;
        if (GetTickCount() >= deadline) break;
        Sleep(2);
    }
}

void SendVirtualKey(uint32_t vk) {
    INPUT inputs[2] = {};
    inputs[0].type = INPUT_KEYBOARD;
    inputs[0].ki.wVk = static_cast<WORD>(vk);
    inputs[0].ki.wScan = static_cast<WORD>(MapVirtualKeyW(vk, MAPVK_VK_TO_VSC));
    inputs[0].ki.dwFlags = 0;
    inputs[1] = inputs[0];
    inputs[1].ki.dwFlags = KEYEVENTF_KEYUP;
    SendInput(2, inputs, sizeof(INPUT));
}

bool PumpMessagesUntilCandidatesChanged(const std::vector<std::wstring>& before, DWORD timeout_ms) {
    const DWORD deadline = GetTickCount() + timeout_ms;
    while (true) {
        MSG msg = {};
        while (PeekMessageW(&msg, nullptr, 0, 0, PM_REMOVE)) {
            if (InterceptKeyMessage(msg)) continue;
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
        if (g.candidates != before) return true;
        if (GetTickCount() >= deadline) return false;
        Sleep(2);
    }
}

void PumpMessagesUntilSelectionSettled(const std::vector<std::wstring>& before_candidates, uint64_t before_text,
                                       DWORD timeout_ms) {
    const DWORD deadline = GetTickCount() + timeout_ms;
    while (true) {
        MSG msg = {};
        while (PeekMessageW(&msg, nullptr, 0, 0, PM_REMOVE)) {
            if (InterceptKeyMessage(msg)) continue;
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
        if (g.text_event_counter > before_text || g.candidates != before_candidates) return;
        if (!g.composing && g.composition.empty() && g.candidates.empty()) return;
        if (GetTickCount() >= deadline) return;
        Sleep(2);
    }
}

void CancelCompositionOnHostThread(bool notify_ime) {
    if (g.hwnd == nullptr) return;
    const bool had_state = g.composing || !g.composition.empty() || !g.local_preedit.empty() || !g.candidates.empty();
    if (!had_state) return;
    g.suppress_result = true;
    if (notify_ime) {
        // 先尝试标准 IMM32 取消；部分 TSF 兼容层 IME（如搜狗输入法）不响应，再走真实 Esc 让 IME 自行取消。
        HIMC himc = GetImeContext();
        if (himc != nullptr) {
            ImmNotifyIME(himc, NI_COMPOSITIONSTR, CPS_CANCEL, 0);
            ImmReleaseContext(g.hwnd, himc);
        }
        PumpMessagesUntilCompositionCleared(80);
        if ((g.composing || !g.composition.empty() || !g.candidates.empty()) && GetForegroundWindow() == g.hwnd) {
            g.bypass_escape_once = true;
            g.suppress_escape_key_event = true;
            SendVirtualKey(VK_ESCAPE);
            PumpMessagesUntilCompositionCleared(350);
            g.bypass_escape_once = false;
            g.suppress_escape_key_event = false;
        }
    }
    const bool still_had_state = g.composing || !g.composition.empty() || !g.local_preedit.empty() || !g.candidates.empty();
    g.suppress_events = true;
    ClearCompositionAndCandidates();
    g.suppress_events = false;
    if (still_had_state) {
        PushComposition({}, 0);
        PushCandidates({}, 0);
    }
    g.suppress_result = false;
    RefreshMode();
}

void PrefetchCandidatesOnHostThread(int max_pages) {
    if (g.hwnd == nullptr || g.candidates.empty()) return;
    const int limit = std::clamp(max_pages, 1, 8);
    if (g.prefetched || g.prefetch_exhausted) {
        PushFlattenedCandidates(g.candidate_selection);
        return;
    }
    const std::vector<std::wstring> original = g.candidates;
    const int original_selection = g.candidate_selection;
    std::vector<std::vector<std::wstring>> pages;
    pages.push_back(original);
    int moved_forward = 0;
    bool reached_limit = false;
    g.internal_paging = true;
    for (int i = 1; i < limit; ++i) {
        const std::vector<std::wstring> before = g.candidates;
        SendVirtualKey(VK_NEXT);
        if (!PumpMessagesUntilCandidatesChanged(before, 260)) break;
        if (g.candidates.empty()) break;
        if (std::find(pages.begin(), pages.end(), g.candidates) != pages.end()) break;
        pages.push_back(g.candidates);
        ++moved_forward;
        if (i == limit - 1) reached_limit = true;
    }
    // 收集完成后把 IME 翻回原页，避免候选点击与后续空格/数字键选中错误页。
    for (int i = 0; i < moved_forward; ++i) {
        const std::vector<std::wstring> before = g.candidates;
        SendVirtualKey(VK_PRIOR);
        if (!PumpMessagesUntilCandidatesChanged(before, 260)) break;
    }
    g.internal_paging = false;
    if (g.candidates.empty()) {
        g.ime_pages.clear();
        g.ime_page_index = 0;
        g.prefetched = false;
        g.prefetch_exhausted = false;
        PushCandidates({}, 0);
        return;
    }
    if (g.candidates != pages.front()) {
        // 翻回失败时只保留当前页，避免全局序号错位。
        g.ime_pages.assign(1, g.candidates);
        g.ime_page_index = 0;
        g.prefetched = false;
        g.prefetch_exhausted = false;
        PushCandidates(g.candidates, g.candidate_selection);
        return;
    }
    g.ime_pages = std::move(pages);
    g.ime_page_index = 0;
    g.prefetched = g.ime_pages.size() > 1;
    // 未翻满 limit 就停止说明已确认没有更多页（例如只有 1 页或遇到重复页）。
    g.prefetch_exhausted = !reached_limit && moved_forward < limit - 1;
    PushFlattenedCandidates(original_selection);
}

bool SelectCandidateOnHostThread(int index) {
    if (g.hwnd == nullptr || index < 0 || index > 255) return false;
    if (!IsComposingForInput()) return false;
    int local_index = index;
    if (g.prefetched && !g.ime_pages.empty()) {
        int remaining = index;
        int target_page = -1;
        for (int page = 0; page < static_cast<int>(g.ime_pages.size()); ++page) {
            const int page_size = static_cast<int>(g.ime_pages[page].size());
            if (remaining < page_size) {
                target_page = page;
                local_index = remaining;
                break;
            }
            remaining -= page_size;
        }
        if (target_page < 0 || local_index > 8) return false;
        if (g.ime_page_index != target_page) {
            g.internal_paging = true;
            while (g.ime_page_index != target_page) {
                const std::vector<std::wstring> before = g.candidates;
                const int direction = target_page > g.ime_page_index ? 1 : -1;
                SendVirtualKey(static_cast<uint32_t>(direction > 0 ? VK_NEXT : VK_PRIOR));
                if (!PumpMessagesUntilCandidatesChanged(before, 260)) {
                    g.internal_paging = false;
                    return false;
                }
                g.ime_page_index += direction;
            }
            g.internal_paging = false;
            if (g.candidates != g.ime_pages[target_page]) return false;
        }
    } else if (index > 8) {
        return false;
    }
    const uint64_t text_before = g.text_event_counter;
    const std::vector<std::wstring> candidates_before = g.candidates;
    const int vk = '1' + local_index;
    g.bypass_select_vk = vk;
    SendVirtualKey(static_cast<uint32_t>(vk));
    PumpMessagesUntilSelectionSettled(candidates_before, text_before, 400);
    g.bypass_select_vk = 0;
    // 选词可能提交整词，也可能只提交第一个音节后继续组合（TEXT + 新候选），两者都算由 IME 处理成功。
    return g.text_event_counter > text_before || g.candidates != candidates_before || g.candidates.empty();
}

void PushTextCodePoint(uint32_t codepoint) {
    wchar_t buffer[2];
    int length = 1;
    if (codepoint <= 0xFFFFu) {
        buffer[0] = static_cast<wchar_t>(codepoint);
    } else {
        const uint32_t value = codepoint - 0x10000u;
        buffer[0] = static_cast<wchar_t>(0xD800u + (value >> 10));
        buffer[1] = static_cast<wchar_t>(0xDC00u + (value & 0x3FFu));
        length = 2;
    }
    PushEvent(KEEL_XR_IME_EVENT_TEXT, WideToUtf8(std::wstring(buffer, static_cast<size_t>(length))));
}

void HandleCharMessage(uint32_t codepoint) {
    if (codepoint == '\b') {
        PushEvent(KEEL_XR_IME_EVENT_KEY, {}, VK_BACK, 0, g.composing ? 1 : 0);
        return;
    }
    if (codepoint == '\r' || codepoint == '\n') {
        PushEvent(KEEL_XR_IME_EVENT_KEY, {}, VK_RETURN, 0, g.composing ? 1 : 0);
        return;
    }
    if (codepoint == '\t') {
        PushEvent(KEEL_XR_IME_EVENT_KEY, {}, VK_TAB, 0, g.composing ? 1 : 0);
        return;
    }
    if (codepoint < 32u || codepoint == 127u) return;
    if (codepoint >= 0xD800u && codepoint <= 0xDBFFu) {
        g.pending_high_surrogate = codepoint;
        return;
    }
    if (codepoint >= 0xDC00u && codepoint <= 0xDFFFu) {
        if (g.pending_high_surrogate != 0u) {
            const uint32_t combined =
                0x10000u + ((g.pending_high_surrogate - 0xD800u) << 10) + (codepoint - 0xDC00u);
            g.pending_high_surrogate = 0u;
            PushTextCodePoint(combined);
        }
        return;
    }
    if (g.pending_high_surrogate != 0u) {
        PushTextCodePoint(g.pending_high_surrogate);
        g.pending_high_surrogate = 0u;
    }
    if (!g.local_preedit.empty()) {
        // 直接收到上屏字符时清理本地拼音组合态，避免残留。
        g.local_preedit.clear();
        const bool had = g.composing || !g.composition.empty();
        g.composing = false;
        g.composition.clear();
        g.composition_cursor = 0;
        if (had) PushComposition({}, 0);
        UpdateCandidates({}, 0);
    }
    PushTextCodePoint(codepoint);
}

bool IsComposingForInput() {
    return g.composing || !g.composition.empty() || !g.local_preedit.empty() || !g.candidates.empty();
}

// IME 接管键盘后 WM_KEYDOWN 的 wParam 是 VK_PROCESSKEY，需要用 ImmGetVirtualKey 还原原虚拟键。
int ResolveVirtualKey(HWND hwnd, WPARAM wParam, LPARAM lParam) {
    if (wParam != VK_PROCESSKEY) return static_cast<int>(wParam);
    const UINT virtual_key = ImmGetVirtualKey(hwnd);
    if (virtual_key != 0 && virtual_key != VK_PROCESSKEY) return static_cast<int>(virtual_key);
    const UINT scan = static_cast<UINT>((lParam >> 16) & 0xFF);
    const UINT mapped = MapVirtualKeyW(scan, MAPVK_VSC_TO_VK_EX);
    return mapped != 0 ? static_cast<int>(mapped) : static_cast<int>(wParam);
}

// 组合态下由 UI 接管选词/翻页/取消键，避免系统 IME 先一步处理；返回 true 表示拦截且不再 Translate/Dispatch。
bool InterceptKeyMessage(const MSG& msg) {
    if (msg.message != WM_KEYDOWN && msg.message != WM_SYSKEYDOWN) return false;
    const int vk = ResolveVirtualKey(msg.hwnd, msg.wParam, msg.lParam);
    // 搜狗等 TSF 兼容层不提供 GCS_COMPSTR：按输入字母本地重建拼音串，供 UI 预编辑显示与退格计数。
    if (!g.suppress_events && g.chinese_mode.load() && g.composition.empty() && vk >= 'A' && vk <= 'Z' &&
        GetKeyState(VK_CONTROL) >= 0 && GetKeyState(VK_MENU) >= 0) {
        g.local_preedit.push_back(static_cast<wchar_t>(vk + ('a' - 'A')));
        PushStatus();
        PushComposition(g.local_preedit, static_cast<int>(g.local_preedit.size()));
    }
    if (vk == VK_BACK && !g.local_preedit.empty() && g.composition.empty()) {
        g.local_preedit.pop_back();
        if (g.local_preedit.empty()) {
            PushStatus();
            PushComposition({}, 0);
            UpdateCandidates({}, 0);
        } else {
            PushStatus();
            PushComposition(g.local_preedit, static_cast<int>(g.local_preedit.size()));
        }
        return false;
    }
    if (!IsComposingForInput()) return false;
    if (vk == VK_ESCAPE && g.bypass_escape_once) {
        g.bypass_escape_once = false;
        return false;
    }
    if (g.bypass_select_vk != 0 && vk == g.bypass_select_vk) {
        g.bypass_select_vk = 0;
        return false;
    }
    const bool intercept = (vk >= '1' && vk <= '9') || vk == VK_SPACE || vk == VK_RETURN || vk == VK_ESCAPE ||
                           vk == VK_LEFT || vk == VK_RIGHT || vk == VK_UP || vk == VK_DOWN;
    if (!intercept) return false;
    PushEvent(KEEL_XR_IME_EVENT_KEY, {}, vk, 0, 1);
    return true;
}

bool DoFocusOnHostThread() {
    if (g.hwnd == nullptr) return false;
    if (GetForegroundWindow() == g.hwnd) {
        g.focused.store(true);
        return true;
    }
    const HWND previous = GetForegroundWindow();
    if (previous != nullptr && previous != g.hwnd) g.prev_foreground = previous;
    const DWORD self_thread = GetCurrentThreadId();
    const DWORD foreground_thread = previous != nullptr ? GetWindowThreadProcessId(previous, nullptr) : 0;
    bool attached = false;
    if (foreground_thread != 0 && foreground_thread != self_thread) {
        attached = AttachThreadInput(self_thread, foreground_thread, TRUE) != 0;
    }
    ShowWindow(g.hwnd, SW_SHOWNA);
    SetForegroundWindow(g.hwnd);
    SetFocus(g.hwnd);
    if (attached) AttachThreadInput(self_thread, foreground_thread, FALSE);
    const bool ok = GetForegroundWindow() == g.hwnd;
    g.focused.store(ok);
    if (ok) {
        ImmAssociateContextEx(g.hwnd, nullptr, IACE_DEFAULT);
        HideSystemImeWindows();
        RefreshMode();
        HideThirdPartyImeWindows();
    }
    PushStatus();
    return ok;
}

void DoBlurOnHostThread() {
    if (g.hwnd == nullptr) return;
    CancelCompositionOnHostThread(GetForegroundWindow() == g.hwnd);
    const HWND current = GetForegroundWindow();
    const HWND previous = g.prev_foreground;
    if (current == g.hwnd && previous != nullptr && IsWindow(previous)) {
        const DWORD self_thread = GetCurrentThreadId();
        const DWORD foreground_thread = GetWindowThreadProcessId(previous, nullptr);
        bool attached = false;
        if (foreground_thread != 0 && foreground_thread != self_thread) {
            attached = AttachThreadInput(self_thread, foreground_thread, TRUE) != 0;
        }
        SetForegroundWindow(previous);
        if (attached) AttachThreadInput(self_thread, foreground_thread, FALSE);
    }
    if (GetForegroundWindow() != g.hwnd) {
        g.prev_foreground = nullptr;
        g.focused.store(false);
        PushStatus();
    }
}

LRESULT CALLBACK HostWndProc(HWND hwnd, UINT msg, WPARAM wParam, LPARAM lParam) {
    if (g.suppress_events &&
        (msg == WM_IME_STARTCOMPOSITION || msg == WM_IME_COMPOSITION || msg == WM_IME_ENDCOMPOSITION ||
         msg == WM_IME_NOTIFY || msg == WM_IME_CHAR)) {
        return 0;
    }
    switch (msg) {
        case WM_IME_SETCONTEXT: {
            // 清掉系统组合窗/候选窗显示位；个别 IME 仍会显示，额外用屏幕外位置兜底。
            DWORD flags = static_cast<DWORD>(lParam);
            flags &= ~kIscShowCompositionWindow;
            flags &= ~kIscShowAllCandidateWindow;
            return DefWindowProcW(hwnd, msg, wParam, static_cast<LPARAM>(flags));
        }
        case WM_IME_STARTCOMPOSITION:
            g.composing = true;
            HideSystemImeWindows();
            HideThirdPartyImeWindows();
            RefreshMode();
            return 0;
        case WM_IME_COMPOSITION: {
            if ((lParam & GCS_RESULTSTR) != 0) {
                const std::wstring result = ReadResultString();
                const bool emit = !g.suppress_result && !result.empty();
                if (emit) {
                    PushEvent(KEEL_XR_IME_EVENT_TEXT, WideToUtf8(result));
                    // 部分 IME 在 GCS_RESULTSTR 后还会投递 WM_CHAR/WM_IME_CHAR，短窗口抑制避免重复上屏。
                    g.suppress_chars_until = GetTickCount() + 40u;
                }
                ClearCompositionAndCandidates();
                RefreshMode();
                return 0;
            }
            if ((lParam & (GCS_COMPSTR | GCS_CURSORPOS | GCS_COMPATTR)) != 0) {
                ReadComposition();
            } else {
                HideSystemImeWindows();
            }
            return 0;
        }
        case WM_IME_ENDCOMPOSITION:
            ClearCompositionAndCandidates();
            RefreshMode();
            return 0;
        case WM_IME_NOTIFY: {
            switch (wParam) {
                case IMN_OPENCANDIDATE:
                case IMN_CHANGECANDIDATE:
                    RefreshCandidates();
                    HideSystemImeWindows();
                    HideThirdPartyImeWindows();
                    break;
                case IMN_CLOSECANDIDATE:
                    UpdateCandidates({}, 0);
                    break;
                case IMN_SETCONVERSIONMODE:
                case IMN_SETOPENSTATUS:
                case IMN_SETSENTENCEMODE:
                    RefreshMode();
                    break;
                default:
                    break;
            }
            return 0;
        }
        case WM_IME_REQUEST:
            return 0;
        case WM_IME_CHAR:
        case WM_CHAR: {
            if (g.suppress_chars_until != 0 && GetTickCount() < g.suppress_chars_until) {
                return 0;
            }
            HandleCharMessage(static_cast<uint32_t>(wParam));
            return 0;
        }
        case WM_KEYDOWN: {
            if (!IsComposingForInput()) {
                const int vk = ResolveVirtualKey(hwnd, wParam, lParam);
                switch (vk) {
                    case VK_ESCAPE:
                        if (g.suppress_escape_key_event) return 0;
                        PushEvent(KEEL_XR_IME_EVENT_KEY, {}, vk, 0, 0);
                        return 0;
                    case VK_LEFT:
                    case VK_RIGHT:
                    case VK_UP:
                    case VK_DOWN:
                    case VK_HOME:
                    case VK_END:
                    case VK_DELETE:
                        PushEvent(KEEL_XR_IME_EVENT_KEY, {}, vk, 0, 0);
                        return 0;
                    default:
                        break;
                }
            }
            break;
        }
        case WM_SETFOCUS:
            g.focused.store(true);
            HideSystemImeWindows();
            RefreshMode();
            PushStatus();
            return 0;
        case WM_KILLFOCUS:
            g.focused.store(false);
            CancelCompositionOnHostThread(false);
            PushStatus();
            return 0;
        case WM_INPUTLANGCHANGE:
            RefreshMode();
            return 0;
        case kMsgFocus:
            CancelCompositionOnHostThread(false);
            return DoFocusOnHostThread() ? 1 : 0;
        case kMsgBlur:
            DoBlurOnHostThread();
            return 0;
        case kMsgCancelComposition:
            CancelCompositionOnHostThread(true);
            return 0;
        case kMsgSelectCandidate:
            return SelectCandidateOnHostThread(static_cast<int>(wParam)) ? 1 : 0;
        case kMsgPrefetchCandidates:
            PrefetchCandidatesOnHostThread(static_cast<int>(wParam));
            return 0;
        case kMsgStop:
            DoBlurOnHostThread();
            DestroyWindow(hwnd);
            return 0;
        case WM_TIMER:
            if (wParam == kTimerHideSogouWindows) {
                HideThirdPartyImeWindows();
                return 0;
            }
            break;
        case WM_DESTROY:
            KillTimer(hwnd, kTimerHideSogouWindows);
            PostQuitMessage(0);
            return 0;
        default:
            break;
    }
    return DefWindowProcW(hwnd, msg, wParam, lParam);
}

void HostThreadMain() {
    const HRESULT com_result = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
    const bool com_initialized = SUCCEEDED(com_result);
    const HINSTANCE instance = GetModuleHandleW(nullptr);
    WNDCLASSEXW wc = {};
    wc.cbSize = sizeof(wc);
    wc.lpfnWndProc = HostWndProc;
    wc.hInstance = instance;
    wc.lpszClassName = kWindowClass;
    const ATOM atom = RegisterClassExW(&wc);
    if (atom == 0 && GetLastError() != ERROR_CLASS_ALREADY_EXISTS) {
        SetLastError("RegisterClassExW 失败");
        g.running.store(false);
        {
            std::lock_guard<std::mutex> lock(g.start_mutex);
            g.thread_ready = true;
            g.start_result = KEEL_XR_IME_E_FAILED;
        }
        g.start_cv.notify_all();
        return;
    }
    HWND hwnd = CreateWindowExW(WS_EX_TOOLWINDOW, kWindowClass, kWindowTitle, WS_POPUP, kOffscreen, kOffscreen, 1, 1,
                                nullptr, nullptr, instance, nullptr);
    if (hwnd == nullptr) {
        SetLastError("CreateWindowExW 创建隐藏 IME 宿主窗口失败");
        g.running.store(false);
        {
            std::lock_guard<std::mutex> lock(g.start_mutex);
            g.thread_ready = true;
            g.start_result = KEEL_XR_IME_E_FAILED;
        }
        g.start_cv.notify_all();
        return;
    }
    g.hwnd = hwnd;
    ShowWindow(hwnd, SW_SHOWNA);
    SetTimer(hwnd, kTimerHideSogouWindows, 16, nullptr);
    {
        std::lock_guard<std::mutex> lock(g.start_mutex);
        g.thread_ready = true;
        g.start_result = KEEL_XR_IME_OK;
    }
    g.start_cv.notify_all();

    MSG msg = {};
    while (GetMessageW(&msg, nullptr, 0, 0) > 0) {
        if (InterceptKeyMessage(msg)) continue;
        TranslateMessage(&msg);
        DispatchMessageW(&msg);
    }
    g.hwnd = nullptr;
    g.focused.store(false);
    g.running.store(false);
    if (com_initialized) CoUninitialize();
}

} // namespace

extern "C" {

uint32_t keel_xr_ime_abi_version(void) {
    return KEEL_XR_IME_HOST_ABI_VERSION;
}

int32_t keel_xr_ime_start(void) {
    if (g.running.exchange(true)) return KEEL_XR_IME_E_STATE;
    if (g.thread.joinable()) g.thread.join();
    {
        std::lock_guard<std::mutex> lock(g.queue_mutex);
        g.queue.clear();
    }
    {
        std::lock_guard<std::mutex> lock(g.start_mutex);
        g.thread_ready = false;
        g.start_result = KEEL_XR_IME_E_FAILED;
    }
    g.focused.store(false);
    g.chinese_mode.store(false);
    g.prev_foreground = nullptr;
    g.composing = false;
    g.composition.clear();
    g.composition_cursor = 0;
    g.local_preedit.clear();
    g.candidates.clear();
    g.candidate_selection = 0;
    g.suppress_result = false;
    g.suppress_events = false;
    g.suppress_chars_until = 0;
    g.pending_high_surrogate = 0;
    g.bypass_escape_once = false;
    g.suppress_escape_key_event = false;
    g.bypass_select_vk = 0;
    g.internal_paging = false;
    g.prefetched = false;
    g.prefetch_exhausted = false;
    g.ime_pages.clear();
    g.ime_page_index = 0;
    g.text_event_counter = 0;
    g.ime_description.clear();
    SetLastError("");
    g.thread = std::thread(HostThreadMain);
    std::unique_lock<std::mutex> lock(g.start_mutex);
    g.start_cv.wait(lock, [] { return g.thread_ready; });
    return g.start_result;
}

int32_t keel_xr_ime_stop(void) {
    if (!g.running.exchange(false) && !g.thread.joinable()) return KEEL_XR_IME_OK;
    if (g.hwnd != nullptr) {
        SendMessageW(g.hwnd, kMsgStop, 0, 0);
    }
    if (g.thread.joinable()) g.thread.join();
    g.hwnd = nullptr;
    g.focused.store(false);
    g.chinese_mode.store(false);
    return KEEL_XR_IME_OK;
}

int32_t keel_xr_ime_focus(void) {
    if (!g.running.load() || g.hwnd == nullptr) return KEEL_XR_IME_E_NOT_RUNNING;
    const LRESULT result = SendMessageW(g.hwnd, kMsgFocus, 0, 0);
    return result != 0 ? KEEL_XR_IME_OK : KEEL_XR_IME_E_FAILED;
}

int32_t keel_xr_ime_blur(void) {
    if (!g.running.load() || g.hwnd == nullptr) return KEEL_XR_IME_E_NOT_RUNNING;
    SendMessageW(g.hwnd, kMsgBlur, 0, 0);
    return KEEL_XR_IME_OK;
}

int32_t keel_xr_ime_cancel_composition(void) {
    if (!g.running.load() || g.hwnd == nullptr) return KEEL_XR_IME_E_NOT_RUNNING;
    SendMessageW(g.hwnd, kMsgCancelComposition, 0, 0);
    return KEEL_XR_IME_OK;
}

int32_t keel_xr_ime_select_candidate(int32_t index) {
    if (!g.running.load() || g.hwnd == nullptr) return KEEL_XR_IME_E_NOT_RUNNING;
    if (index < 0 || index > 255) return KEEL_XR_IME_E_INVALID_ARG;
    const LRESULT handled = SendMessageW(g.hwnd, kMsgSelectCandidate, static_cast<WPARAM>(index), 0);
    return handled != 0 ? KEEL_XR_IME_OK : KEEL_XR_IME_E_FAILED;
}

int32_t keel_xr_ime_prefetch_candidates(int32_t max_pages) {
    if (!g.running.load() || g.hwnd == nullptr) return KEEL_XR_IME_E_NOT_RUNNING;
    if (max_pages < 1 || max_pages > 8) return KEEL_XR_IME_E_INVALID_ARG;
    SendMessageW(g.hwnd, kMsgPrefetchCandidates, static_cast<WPARAM>(max_pages), 0);
    return KEEL_XR_IME_OK;
}

int32_t keel_xr_ime_inject_key(uint32_t vk) {
    if (!g.running.load() || g.hwnd == nullptr) return KEEL_XR_IME_E_NOT_RUNNING;
    if (vk == 0 || vk > 0xFFu) return KEEL_XR_IME_E_INVALID_ARG;
    if (GetForegroundWindow() != g.hwnd) {
        if (keel_xr_ime_focus() != KEEL_XR_IME_OK) return KEEL_XR_IME_E_FAILED;
    }
    if (GetForegroundWindow() != g.hwnd) return KEEL_XR_IME_E_FAILED;
    INPUT inputs[2] = {};
    inputs[0].type = INPUT_KEYBOARD;
    inputs[0].ki.wVk = static_cast<WORD>(vk);
    inputs[0].ki.wScan = static_cast<WORD>(MapVirtualKeyW(vk, MAPVK_VK_TO_VSC));
    inputs[0].ki.dwFlags = 0;
    if (vk == VK_SHIFT || vk == VK_LSHIFT || vk == VK_RSHIFT) {
        // 搜狗等输入法需要可感知的 Shift 按压时长才会切换中文/英文输入模式。
        if (SendInput(1, &inputs[0], sizeof(INPUT)) != 1) return KEEL_XR_IME_E_FAILED;
        Sleep(70);
        inputs[0].ki.dwFlags = KEYEVENTF_KEYUP;
        return SendInput(1, &inputs[0], sizeof(INPUT)) == 1 ? KEEL_XR_IME_OK : KEEL_XR_IME_E_FAILED;
    }
    inputs[1] = inputs[0];
    inputs[1].ki.dwFlags = KEYEVENTF_KEYUP;
    const UINT sent = SendInput(2, inputs, sizeof(INPUT));
    return sent == 2 ? KEEL_XR_IME_OK : KEEL_XR_IME_E_FAILED;
}

int32_t keel_xr_ime_poll_event(keel_xr_ime_event* out) {
    if (out == nullptr) return KEEL_XR_IME_E_INVALID_ARG;
    std::lock_guard<std::mutex> lock(g.queue_mutex);
    if (g.queue.empty()) return 0;
    *out = g.queue.front();
    g.queue.pop_front();
    return 1;
}

int32_t keel_xr_ime_is_chinese_mode(void) {
    return g.chinese_mode.load() ? 1 : 0;
}

int32_t keel_xr_ime_is_focused(void) {
    return g.focused.load() ? 1 : 0;
}

const char* keel_xr_ime_last_error(void) {
    std::lock_guard<std::mutex> lock(g.error_mutex);
    return g.last_error.c_str();
}

} // extern "C"
