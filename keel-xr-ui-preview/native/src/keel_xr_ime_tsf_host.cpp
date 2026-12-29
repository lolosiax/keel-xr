/*
 * keel-xr IME 演示用 Windows TSF 隐藏宿主窗口 C ABI（实验后端）。
 *
 * 与 IMM32 宿主导出相同接口与事件结构，Kotlin 侧可无感切换：
 * - 创建最小 TSF 文本存储/上下文，接收组合串（预编辑）与光标位置；
 * - 通过 ITfUIElementSink 读取候选列表并请求不显示系统候选 UI；
 * - 隐藏宿主窗口位于屏幕外，但会把搜狗候选窗口 SoPY_Comp 一并隐藏。
 *
 * 本文件只用于验证 TSF 路径，保留 keel_xr_ime_host.cpp 的 IMM32 实现作为回退。
 */
#include "keel_xr_ime_host.h"

#include <windows.h>
#include <imm.h>
#include <msctf.h>
#include <oleauto.h>
#include <textstor.h>
#include <InputScope.h>
#include <tsattrs.h>

#include <algorithm>
#include <atomic>
#include <condition_variable>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

namespace {

constexpr int kOffscreen = -30000;
constexpr const wchar_t* kWindowClass = L"KeelXrImeTsfHostWindow";
constexpr const wchar_t* kWindowTitle = L"KeelXrImeTsfHost";
constexpr UINT kMsgFocus = WM_APP + 10;
constexpr UINT kMsgBlur = WM_APP + 11;
constexpr UINT kMsgCancelComposition = WM_APP + 13;
constexpr UINT kMsgStop = WM_APP + 14;
constexpr UINT kMsgSelectCandidate = WM_APP + 15;
constexpr UINT kMsgPrefetchCandidates = WM_APP + 16;
constexpr UINT kMsgReadComposition = WM_APP + 17;
constexpr UINT_PTR kTimerHideSogouWindows = 1;
constexpr wchar_t kSogouCandidateClass[] = L"SoPY_Comp";
const GUID kGuidPropInputScope = {0x1713dd5a, 0x68e7, 0x4a5b, {0x9a, 0xf6, 0x59, 0x2a, 0x59, 0x5c, 0x77, 0x8d}};
const GUID kTsAttrVerticalWriting = {0x6bba8195, 0x046f, 0x4ea9, {0xb3, 0x11, 0x97, 0xfd, 0x66, 0xc4, 0x27, 0x4b}};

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
    std::vector<std::wstring> candidates;
    int candidate_selection = 0;
    uint64_t text_event_counter = 0;
    std::string ime_description;

    ITfThreadMgr* thread_mgr = nullptr;
    ITfMessagePump* message_pump = nullptr;
    ITfKeystrokeMgr* keystroke_mgr = nullptr;
    ITfDocumentMgr* doc_mgr = nullptr;
    ITfContext* context = nullptr;
    ITfUIElementMgr* ui_element_mgr = nullptr;
    TfClientId client_id = 0;
    TfEditCookie edit_cookie = 0;
    DWORD layout_cookie = 0;
    DWORD ui_cookie = 0;
    DWORD edit_sink_cookie = 0;
    DWORD key_trace_cookie = 0;
    bool tsf_ready = false;

    std::mutex error_mutex;
    std::string last_error;
};

HostState g;

void Trace(const char* format, ...) {
    static const char* log_path = nullptr;
    static bool checked = false;
    if (!checked) {
        checked = true;
        log_path = std::getenv("KEEL_XR_IME_TSF_LOG");
    }
    if (log_path == nullptr || log_path[0] == '\0') return;
    FILE* file = nullptr;
    if (fopen_s(&file, log_path, "a") != 0 || file == nullptr) return;
    va_list args;
    va_start(args, format);
    vfprintf(file, format, args);
    va_end(args);
    fprintf(file, "\n");
    fclose(file);
}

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

void SetLastErrorText(const std::string& text) {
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
    if (type == KEEL_XR_IME_EVENT_TEXT) ++g.text_event_counter;
    if (!text.empty()) {
        const size_t size = std::min(text.size(), sizeof(event.text_utf8) - 1);
        std::memcpy(event.text_utf8, text.data(), size);
        event.text_utf8[size] = '\0';
    }
    std::lock_guard<std::mutex> lock(g.queue_mutex);
    g.queue.push_back(event);
    Trace("EVENT type=%u index=%d count=%d composing=%d text_len=%zu", type, index, count, composing, text.size());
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
    Trace("CANDIDATES count=%d selection=%d", count, selection);
}

void PushStatus() {
    int32_t flags = 0;
    if (g.chinese_mode.load()) flags |= static_cast<int32_t>(KEEL_XR_IME_STATUS_CHINESE);
    if (g.composing) flags |= static_cast<int32_t>(KEEL_XR_IME_STATUS_COMPOSING);
    if (g.focused.load()) flags |= static_cast<int32_t>(KEEL_XR_IME_STATUS_FOCUSED);
    PushEvent(KEEL_XR_IME_EVENT_STATUS, g.ime_description, flags, 0, g.composing ? 1 : 0);
}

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

void RefreshImeName() {
    std::string name = QueryActiveTsfImeName();
    if (name.empty()) name = QueryLegacyImeDescription();
    if (!name.empty() && name != g.ime_description) {
        g.ime_description = std::move(name);
        PushStatus();
    }
}

HIMC GetImeContext();

bool QueryTsfChineseMode() {
    if (g.thread_mgr == nullptr) return false;
    bool chinese = false;
    bool queried = false;
    ITfCompartmentMgr* mgr = nullptr;
    if (SUCCEEDED(g.thread_mgr->GetGlobalCompartment(&mgr)) && mgr != nullptr) {
        ITfCompartment* open_comp = nullptr;
        bool is_open = true;
        if (SUCCEEDED(mgr->GetCompartment(GUID_COMPARTMENT_KEYBOARD_OPENCLOSE, &open_comp)) && open_comp != nullptr) {
            VARIANT value;
            VariantInit(&value);
            if (SUCCEEDED(open_comp->GetValue(&value)) && value.vt == VT_I4) {
                is_open = value.lVal != 0;
                queried = true;
            }
            VariantClear(&value);
            open_comp->Release();
        }
        ITfCompartment* conv_comp = nullptr;
        if (SUCCEEDED(mgr->GetCompartment(GUID_COMPARTMENT_KEYBOARD_INPUTMODE_CONVERSION, &conv_comp)) &&
            conv_comp != nullptr) {
            VARIANT value;
            VariantInit(&value);
            if (SUCCEEDED(conv_comp->GetValue(&value)) && value.vt == VT_I4) {
                chinese = is_open && (value.lVal & TF_CONVERSIONMODE_NATIVE) != 0;
                queried = true;
            }
            VariantClear(&value);
            conv_comp->Release();
        }
        mgr->Release();
    }
    if (queried) return chinese;
    HIMC himc = GetImeContext();
    if (himc != nullptr) {
        DWORD conversion = 0;
        DWORD sentence = 0;
        if (ImmGetConversionStatus(himc, &conversion, &sentence)) {
            chinese = (conversion & IME_CMODE_NATIVE) != 0;
            queried = true;
        }
        ImmReleaseContext(g.hwnd, himc);
    }
    return queried ? chinese : g.chinese_mode.load();
}

HIMC GetImeContext() {
    if (g.hwnd == nullptr) return nullptr;
    return ImmGetContext(g.hwnd);
}

void RefreshMode() {
    const bool chinese = QueryTsfChineseMode();
    if (chinese != g.chinese_mode.load()) {
        g.chinese_mode.store(chinese);
        Trace("MODE chinese=%d", chinese ? 1 : 0);
        PushStatus();
    }
}

BOOL CALLBACK CollectThirdPartyImeWindowProc(HWND hwnd, LPARAM lParam) {
    auto* windows = reinterpret_cast<std::vector<HWND>*>(lParam);
    wchar_t class_name[128] = {};
    if (GetClassNameW(hwnd, class_name, 127) > 0 && wcscmp(class_name, kSogouCandidateClass) == 0) {
        windows->push_back(hwnd);
    }
    return TRUE;
}

void HideThirdPartyImeWindows() {
    if (!g.focused.load() || g.hwnd == nullptr) return;
    std::vector<HWND> windows;
    EnumWindows(CollectThirdPartyImeWindowProc, reinterpret_cast<LPARAM>(&windows));
    for (HWND window : windows) {
        if (IsWindowVisible(window)) ShowWindow(window, SW_HIDE);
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

bool PeekMessageCompat(MSG* msg) {
    if (g.message_pump != nullptr) {
        BOOL result = FALSE;
        const HRESULT hr = g.message_pump->PeekMessageW(msg, nullptr, 0, 0, PM_REMOVE, &result);
        return SUCCEEDED(hr) && result != FALSE;
    }
    return PeekMessageW(msg, nullptr, 0, 0, PM_REMOVE) != FALSE;
}

bool ProcessTsfKeyMessage(const MSG& msg) {
    if (g.keystroke_mgr == nullptr) return false;
    BOOL eaten = FALSE;
    HRESULT hr = S_OK;
    if (msg.message == WM_KEYDOWN || msg.message == WM_SYSKEYDOWN) {
        hr = g.keystroke_mgr->TestKeyDown(msg.wParam, msg.lParam, &eaten);
        if (SUCCEEDED(hr) && eaten) {
            eaten = FALSE;
            hr = g.keystroke_mgr->KeyDown(msg.wParam, msg.lParam, &eaten);
            if (SUCCEEDED(hr) && eaten) {
                Trace("TSF KeyDown eaten vk=0x%llx", static_cast<unsigned long long>(msg.wParam));
                RefreshMode();
                return true;
            }
        }
    } else if (msg.message == WM_KEYUP || msg.message == WM_SYSKEYUP) {
        hr = g.keystroke_mgr->TestKeyUp(msg.wParam, msg.lParam, &eaten);
        if (SUCCEEDED(hr) && eaten) {
            eaten = FALSE;
            hr = g.keystroke_mgr->KeyUp(msg.wParam, msg.lParam, &eaten);
            if (SUCCEEDED(hr) && eaten) {
                Trace("TSF KeyUp eaten vk=0x%llx", static_cast<unsigned long long>(msg.wParam));
                RefreshMode();
                return true;
            }
        }
    }
    // 非组合态的方向/编辑/取消键交由上层 UI 处理，不走系统输入法。
    if ((msg.message == WM_KEYDOWN || msg.message == WM_SYSKEYDOWN) && !g.composing) {
        const UINT vk = static_cast<UINT>(msg.wParam);
        if (vk == VK_ESCAPE || vk == VK_BACK || vk == VK_DELETE || vk == VK_LEFT || vk == VK_RIGHT || vk == VK_HOME ||
            vk == VK_END) {
            PushEvent(KEEL_XR_IME_EVENT_KEY, {}, static_cast<int32_t>(vk), 0, 0);
            return true;
        }
    }
    return false;
}

void PumpPendingMessages() {
    MSG msg = {};
    while (PeekMessageCompat(&msg)) {
        if (ProcessTsfKeyMessage(msg)) continue;
        TranslateMessage(&msg);
        DispatchMessageW(&msg);
    }
}

bool PumpUntilStateChanged(uint64_t before_text, bool before_composing, const std::vector<std::wstring>& before_candidates,
                           DWORD timeout_ms) {
    const DWORD deadline = GetTickCount() + timeout_ms;
    while (true) {
        PumpPendingMessages();
        if (g.text_event_counter > before_text || g.composing != before_composing || g.candidates != before_candidates) {
            return true;
        }
        if (GetTickCount() >= deadline) return false;
        Sleep(2);
    }
}

class TsfInputScope : public ITfInputScope {
public:
    TsfInputScope() = default;

    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, void** ppvObject) override {
        if (ppvObject == nullptr) return E_POINTER;
        if (IsEqualIID(riid, IID_IUnknown) || IsEqualIID(riid, IID_ITfInputScope)) {
            *ppvObject = static_cast<ITfInputScope*>(this);
            AddRef();
            return S_OK;
        }
        *ppvObject = nullptr;
        return E_NOINTERFACE;
    }
    ULONG STDMETHODCALLTYPE AddRef() override { return ++ref_count_; }
    ULONG STDMETHODCALLTYPE Release() override {
        const ULONG count = --ref_count_;
        if (count == 0) delete this;
        return count;
    }
    HRESULT STDMETHODCALLTYPE GetInputScopes(InputScope** input_scopes, UINT* count) override {
        if (input_scopes == nullptr || count == nullptr) return E_INVALIDARG;
        *input_scopes = static_cast<InputScope*>(CoTaskMemAlloc(sizeof(InputScope)));
        if (*input_scopes == nullptr) return E_OUTOFMEMORY;
        (*input_scopes)[0] = IS_DEFAULT;
        *count = 1;
        return S_OK;
    }
    HRESULT STDMETHODCALLTYPE GetPhrase(BSTR** phrases, UINT* count) override {
        (void)phrases;
        (void)count;
        return E_NOTIMPL;
    }
    HRESULT STDMETHODCALLTYPE GetRegularExpression(BSTR* regexp) override {
        (void)regexp;
        return E_NOTIMPL;
    }
    HRESULT STDMETHODCALLTYPE GetSRGS(BSTR* srgs) override {
        (void)srgs;
        return E_NOTIMPL;
    }
    HRESULT STDMETHODCALLTYPE GetXML(BSTR* xml) override {
        (void)xml;
        return E_NOTIMPL;
    }

private:
    ULONG ref_count_ = 0;
};

class TsfTextStore : public ITextStoreACP,
                     public ITfContextOwnerCompositionSink,
                     public ITfTextLayoutSink,
                     public ITfTextEditSink,
                     public ITfKeyTraceEventSink,
                     public ITfUIElementSink {
public:
    TsfTextStore(HWND hwnd, ITfThreadMgr* thread_mgr, TfClientId client_id)
        : hwnd_(hwnd), thread_mgr_(thread_mgr), client_id_(client_id) {
        if (thread_mgr_ != nullptr) thread_mgr_->AddRef();
    }

    ~TsfTextStore() {
        if (sink_ != nullptr) sink_->Release();
        if (thread_mgr_ != nullptr) thread_mgr_->Release();
    }

    void Attach(ITfDocumentMgr* doc_mgr, ITfContext* context) {
        doc_mgr_ = doc_mgr;
        context_ = context;
        if (context_ != nullptr) context_->AddRef();
    }

    void ResetForFocus() {
        buffer_.clear();
        sel_start_ = 0;
        sel_end_ = 0;
        composing_ = false;
        g.composing = false;
        last_comp_text_.clear();
        last_comp_cursor_ = -1;
        g.candidates.clear();
        g.candidate_selection = 0;
    }

    void ClearCandidates() {
        if (g.candidates.empty()) return;
        g.candidates.clear();
        g.candidate_selection = 0;
        PushCandidates({}, 0);
    }

    // IUnknown
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, void** ppvObject) override {
        if (ppvObject == nullptr) return E_POINTER;
        if (IsEqualIID(riid, IID_IUnknown) || IsEqualIID(riid, IID_ITextStoreACP)) {
            *ppvObject = static_cast<ITextStoreACP*>(this);
        } else if (IsEqualIID(riid, IID_ITfContextOwnerCompositionSink)) {
            *ppvObject = static_cast<ITfContextOwnerCompositionSink*>(this);
        } else if (IsEqualIID(riid, IID_ITfTextLayoutSink)) {
            *ppvObject = static_cast<ITfTextLayoutSink*>(this);
        } else if (IsEqualIID(riid, IID_ITfTextEditSink)) {
            *ppvObject = static_cast<ITfTextEditSink*>(this);
        } else if (IsEqualIID(riid, IID_ITfKeyTraceEventSink)) {
            *ppvObject = static_cast<ITfKeyTraceEventSink*>(this);
        } else if (IsEqualIID(riid, IID_ITfUIElementSink)) {
            *ppvObject = static_cast<ITfUIElementSink*>(this);
        } else {
            *ppvObject = nullptr;
            return E_NOINTERFACE;
        }
        AddRef();
        return S_OK;
    }

    ULONG STDMETHODCALLTYPE AddRef() override { return ++ref_count_; }

    ULONG STDMETHODCALLTYPE Release() override {
        const ULONG count = --ref_count_;
        if (count == 0) delete this;
        return count;
    }

    // ITextStoreACP
    HRESULT STDMETHODCALLTYPE AdviseSink(REFIID riid, IUnknown* punk, DWORD dwMask) override {
        if (!IsEqualIID(riid, IID_ITextStoreACPSink) || punk == nullptr) return E_INVALIDARG;
        if (sink_ != nullptr) sink_->Release();
        sink_ = nullptr;
        const HRESULT hr = punk->QueryInterface(IID_ITextStoreACPSink, reinterpret_cast<void**>(&sink_));
        if (FAILED(hr) || sink_ == nullptr) return E_NOINTERFACE;
        sink_mask_ = dwMask;
        Trace("AdviseSink mask=0x%lx", static_cast<unsigned long>(dwMask));
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE UnadviseSink(IUnknown* punk) override {
        if (sink_ == punk && sink_ != nullptr) {
            sink_->Release();
            sink_ = nullptr;
        }
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE RequestLock(DWORD dwLockFlags, HRESULT* phrSession) override {
        if (phrSession == nullptr) return E_POINTER;
        Trace("RequestLock flags=0x%lx active=%ld composing=%d", static_cast<unsigned long>(dwLockFlags),
              lock_flags_, composing_ ? 1 : 0);
        if (sink_ == nullptr) {
            *phrSession = E_FAIL;
            return S_OK;
        }
        if (lock_flags_ != 0) {
            *phrSession = TS_E_SYNCHRONOUS;
            return S_OK;
        }
        lock_flags_ = dwLockFlags;
        *phrSession = sink_->OnLockGranted(dwLockFlags);
        lock_flags_ = 0;
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE GetStatus(TS_STATUS* pdcs) override {
        if (pdcs == nullptr) return E_POINTER;
        pdcs->dwDynamicFlags = TS_SD_INPUTPANEMANUALDISPLAYENABLE;
        pdcs->dwStaticFlags = TS_SS_TRANSITORY | TS_SS_NOHIDDENTEXT;
        Trace("GetStatus");
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE QueryInsert(LONG acpTestStart, LONG acpTestEnd, ULONG cch, LONG* pacpResultStart,
                                          LONG* pacpResultEnd) override {
        if (pacpResultStart == nullptr || pacpResultEnd == nullptr) return E_POINTER;
        const LONG length = static_cast<LONG>(buffer_.size());
        if (acpTestStart < 0 || acpTestStart > acpTestEnd || acpTestEnd > length) return TS_E_NOLOCK;
        *pacpResultStart = acpTestStart;
        *pacpResultEnd = acpTestEnd;
        (void)cch;
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE GetSelection(ULONG ulIndex, ULONG ulCount, TS_SELECTION_ACP* pSelection,
                                           ULONG* pcFetched) override {
        if (pcFetched == nullptr) return E_POINTER;
        *pcFetched = 0;
        if (ulIndex != TF_DEFAULT_SELECTION || ulCount < 1 || pSelection == nullptr) return S_OK;
        pSelection[0].acpStart = sel_start_;
        pSelection[0].acpEnd = sel_end_;
        pSelection[0].style.ase = TS_AE_END;
        pSelection[0].style.fInterimChar = FALSE;
        *pcFetched = 1;
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE SetSelection(ULONG ulCount, const TS_SELECTION_ACP* pSelection) override {
        if (ulCount == 0 || pSelection == nullptr) return S_OK;
        const LONG length = static_cast<LONG>(buffer_.size());
        sel_start_ = std::clamp<LONG>(pSelection[0].acpStart, 0, length);
        sel_end_ = std::clamp<LONG>(pSelection[0].acpEnd, 0, length);
        Trace("SetSelection start=%ld end=%ld composing=%d", sel_start_, sel_end_, composing_ ? 1 : 0);
        NotifyCompositionState();
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE GetText(LONG acpStart, LONG acpEnd, WCHAR* pchPlain, ULONG cchPlainReq,
                                      ULONG* pcchPlainRet, TS_RUNINFO* prgRunInfo, ULONG cRunInfoReq,
                                      ULONG* pcRunInfoRet, LONG* pacpNext) override {
        if (pcchPlainRet == nullptr || pcRunInfoRet == nullptr || pacpNext == nullptr) return E_POINTER;
        *pcchPlainRet = 0;
        *pcRunInfoRet = 0;
        const LONG length = static_cast<LONG>(buffer_.size());
        const LONG start = std::clamp<LONG>(acpStart, 0, length);
        LONG end = acpEnd < 0 ? length : std::clamp<LONG>(acpEnd, start, length);
        const LONG count = std::min<LONG>(end - start, static_cast<LONG>(cchPlainReq));
        if (composing_) Trace("GetText start=%ld end=%ld req=%lu ret=%ld buflen=%zu", acpStart, acpEnd,
                              static_cast<unsigned long>(cchPlainReq), count, buffer_.size());
        if (pchPlain != nullptr && count > 0) {
            std::memcpy(pchPlain, buffer_.data() + start, static_cast<size_t>(count) * sizeof(WCHAR));
            *pcchPlainRet = static_cast<ULONG>(count);
        }
        if (prgRunInfo != nullptr && cRunInfoReq > 0) {
            prgRunInfo[0].type = TS_RT_PLAIN;
            prgRunInfo[0].uCount = static_cast<ULONG>(count);
            *pcRunInfoRet = 1;
        }
        *pacpNext = end;
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE SetText(DWORD dwFlags, LONG acpStart, LONG acpEnd, const WCHAR* pchText, ULONG cch,
                                      TS_TEXTCHANGE* pChange) override {
        const LONG length = static_cast<LONG>(buffer_.size());
        const LONG start = std::clamp<LONG>(acpStart, 0, length);
        LONG end = acpEnd < 0 ? length : std::clamp<LONG>(acpEnd, start, length);
        std::wstring inserted(pchText != nullptr ? pchText : L"", pchText != nullptr ? cch : 0);
        buffer_.replace(static_cast<size_t>(start), static_cast<size_t>(end - start), inserted);
        sel_start_ = sel_end_ = std::clamp<LONG>(start + static_cast<LONG>(inserted.size()), 0,
                                                static_cast<LONG>(buffer_.size()));
        if (pChange != nullptr) {
            pChange->acpStart = start;
            pChange->acpOldEnd = end;
            pChange->acpNewEnd = start + static_cast<LONG>(inserted.size());
        }
        Trace("SetText flags=0x%lx start=%ld end=%ld cch=%lu composing=%d buflen=%zu", static_cast<unsigned long>(dwFlags),
              acpStart, acpEnd, static_cast<unsigned long>(cch), composing_ ? 1 : 0, buffer_.size());
        HandleTextEdited(inserted, start, end);
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE GetFormattedText(LONG acpStart, LONG acpEnd, IDataObject** ppDataObject) override {
        (void)acpStart;
        (void)acpEnd;
        if (ppDataObject != nullptr) *ppDataObject = nullptr;
        return E_NOTIMPL;
    }

    HRESULT STDMETHODCALLTYPE GetEmbedded(LONG acpPos, REFGUID rguidService, REFIID riid, IUnknown** ppunk) override {
        (void)acpPos;
        (void)rguidService;
        (void)riid;
        if (ppunk != nullptr) *ppunk = nullptr;
        return E_NOTIMPL;
    }

    HRESULT STDMETHODCALLTYPE QueryInsertEmbedded(const GUID* pguidService, const FORMATETC* pFormatEtc,
                                                  BOOL* pfInsertable) override {
        (void)pguidService;
        (void)pFormatEtc;
        if (pfInsertable != nullptr) *pfInsertable = FALSE;
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE InsertEmbedded(DWORD dwFlags, LONG acpStart, LONG acpEnd, IDataObject* pDataObject,
                                             TS_TEXTCHANGE* pChange) override {
        (void)dwFlags;
        (void)acpStart;
        (void)acpEnd;
        (void)pDataObject;
        (void)pChange;
        return E_NOTIMPL;
    }

    HRESULT STDMETHODCALLTYPE InsertTextAtSelection(DWORD dwFlags, const WCHAR* pchText, ULONG cch, LONG* pacpStart,
                                                    LONG* pacpEnd, TS_TEXTCHANGE* pChange) override {
        const LONG start = sel_start_;
        const LONG end = std::max(sel_start_, sel_end_);
        if ((dwFlags & TF_IAS_QUERYONLY) == 0) {
            std::wstring inserted(pchText != nullptr ? pchText : L"", pchText != nullptr ? cch : 0);
            const LONG length = static_cast<LONG>(buffer_.size());
            const LONG clamped_start = std::clamp<LONG>(start, 0, length);
            const LONG clamped_end = std::clamp<LONG>(end, clamped_start, length);
            buffer_.replace(static_cast<size_t>(clamped_start), static_cast<size_t>(clamped_end - clamped_start),
                            inserted);
            sel_start_ = sel_end_ =
                std::clamp<LONG>(clamped_start + static_cast<LONG>(inserted.size()), 0,
                                 static_cast<LONG>(buffer_.size()));
            if (pChange != nullptr) {
                pChange->acpStart = clamped_start;
                pChange->acpOldEnd = clamped_end;
                pChange->acpNewEnd = clamped_start + static_cast<LONG>(inserted.size());
            }
            Trace("InsertTextAtSelection flags=0x%lx cch=%lu composing=%d buflen=%zu", static_cast<unsigned long>(dwFlags),
                  static_cast<unsigned long>(cch), composing_ ? 1 : 0, buffer_.size());
            HandleTextEdited(inserted, clamped_start, clamped_end);
        }
        if ((dwFlags & TF_IAS_NOQUERY) == 0) {
            if (pacpStart != nullptr) *pacpStart = start;
            if (pacpEnd != nullptr) *pacpEnd = start + static_cast<LONG>(cch);
        }
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE InsertEmbeddedAtSelection(DWORD dwFlags, IDataObject* pDataObject, LONG* pacpStart,
                                                        LONG* pacpEnd, TS_TEXTCHANGE* pChange) override {
        (void)dwFlags;
        (void)pDataObject;
        (void)pacpStart;
        (void)pacpEnd;
        (void)pChange;
        return E_NOTIMPL;
    }

    HRESULT STDMETHODCALLTYPE RequestSupportedAttrs(DWORD dwFlags, ULONG cFilterAttrs,
                                                    const TS_ATTRID* paFilterAttrs) override {
        Trace("RequestSupportedAttrs flags=0x%lx count=%lu", static_cast<unsigned long>(dwFlags),
              static_cast<unsigned long>(cFilterAttrs));
        for (ULONG i = 0; paFilterAttrs != nullptr && i < cFilterAttrs; ++i) {
            const GUID& id = paFilterAttrs[i];
            Trace("  attr %08lx-%04x-%04x-%02x%02x%02x%02x%02x%02x%02x%02x", static_cast<unsigned long>(id.Data1),
                  id.Data2, id.Data3, id.Data4[0], id.Data4[1], id.Data4[2], id.Data4[3], id.Data4[4], id.Data4[5],
                  id.Data4[6], id.Data4[7]);
        }
        (void)dwFlags;
        supported_attrs_.clear();
        for (ULONG i = 0; paFilterAttrs != nullptr && i < cFilterAttrs; ++i) {
            if (IsEqualGUID(paFilterAttrs[i], kGuidPropInputScope) ||
                IsEqualGUID(paFilterAttrs[i], kTsAttrVerticalWriting)) {
                supported_attrs_.push_back(paFilterAttrs[i]);
            }
        }
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE RequestAttrsAtPosition(LONG acpPos, ULONG cFilterAttrs, const TS_ATTRID* paFilterAttrs,
                                                     DWORD dwFlags) override {
        (void)acpPos;
        (void)cFilterAttrs;
        (void)paFilterAttrs;
        (void)dwFlags;
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE RequestAttrsTransitioningAtPosition(LONG acpPos, ULONG cFilterAttrs,
                                                                  const TS_ATTRID* paFilterAttrs,
                                                                  DWORD dwFlags) override {
        (void)acpPos;
        (void)cFilterAttrs;
        (void)paFilterAttrs;
        (void)dwFlags;
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE FindNextAttrTransition(LONG acpStart, LONG acpHalt, ULONG cFilterAttrs,
                                                     const TS_ATTRID* paFilterAttrs, DWORD dwFlags, LONG* pacpNext,
                                                     BOOL* pfFound, LONG* plFoundOffset) override {
        (void)acpHalt;
        (void)cFilterAttrs;
        (void)paFilterAttrs;
        (void)dwFlags;
        if (pacpNext != nullptr) *pacpNext = acpStart;
        if (pfFound != nullptr) *pfFound = FALSE;
        if (plFoundOffset != nullptr) *plFoundOffset = 0;
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE RetrieveRequestedAttrs(ULONG ulCount, TS_ATTRVAL* paAttrVals, ULONG* pcFetched) override {
        if (pcFetched == nullptr || paAttrVals == nullptr) return E_INVALIDARG;
        *pcFetched = 0;
        const ULONG count = std::min<ULONG>(ulCount, static_cast<ULONG>(supported_attrs_.size()));
        for (ULONG i = 0; i < count; ++i) {
            TS_ATTRVAL& attr = paAttrVals[i];
            attr.idAttr = supported_attrs_[i];
            attr.dwOverlapId = 0;
            VariantInit(&attr.varValue);
            if (IsEqualGUID(supported_attrs_[i], kGuidPropInputScope)) {
                auto* scope = new TsfInputScope();
                scope->AddRef();
                attr.varValue.vt = VT_UNKNOWN;
                attr.varValue.punkVal = static_cast<IUnknown*>(static_cast<ITfInputScope*>(scope));
            } else if (IsEqualGUID(supported_attrs_[i], kTsAttrVerticalWriting)) {
                attr.varValue.vt = VT_BOOL;
                attr.varValue.boolVal = VARIANT_FALSE;
            }
        }
        *pcFetched = count;
        Trace("RetrieveRequestedAttrs count=%lu fetched=%lu", static_cast<unsigned long>(ulCount),
              static_cast<unsigned long>(count));
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE GetEndACP(LONG* pacp) override {
        if (pacp == nullptr) return E_POINTER;
        *pacp = static_cast<LONG>(buffer_.size());
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE GetActiveView(TsViewCookie* pvcView) override {
        if (pvcView == nullptr) return E_POINTER;
        *pvcView = kViewCookie;
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE GetACPFromPoint(TsViewCookie vcView, const POINT* ptScreen, DWORD dwFlags,
                                              LONG* pacp) override {
        (void)vcView;
        (void)ptScreen;
        (void)dwFlags;
        if (pacp != nullptr) *pacp = sel_start_;
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE GetTextExt(TsViewCookie vcView, LONG acpStart, LONG acpEnd, RECT* prc,
                                         BOOL* pfClipped) override {
        (void)vcView;
        (void)acpStart;
        (void)acpEnd;
        Trace("GetTextExt start=%ld end=%ld", acpStart, acpEnd);
        if (prc != nullptr) {
            prc->left = 0;
            prc->top = 0;
            prc->right = 120;
            prc->bottom = 24;
        }
        if (pfClipped != nullptr) *pfClipped = FALSE;
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE GetScreenExt(TsViewCookie vcView, RECT* prc) override {
        (void)vcView;
        if (prc != nullptr) {
            prc->left = 0;
            prc->top = 0;
            prc->right = 800;
            prc->bottom = 600;
        }
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE GetWnd(TsViewCookie vcView, HWND* phwnd) override {
        (void)vcView;
        if (phwnd == nullptr) return E_POINTER;
        Trace("GetWnd");
        *phwnd = hwnd_;
        return S_OK;
    }

    // ITfContextOwnerCompositionSink
    HRESULT STDMETHODCALLTYPE OnStartComposition(ITfCompositionView* pComposition, BOOL* pfOk) override {
        if (composition_view_ != nullptr) composition_view_->Release();
        composition_view_ = pComposition;
        if (composition_view_ != nullptr) composition_view_->AddRef();
        composing_ = true;
        g.composing = true;
        last_comp_text_.clear();
        last_comp_cursor_ = -1;
        Trace("OnStartComposition buffer=%zu", buffer_.size());
        if (pfOk != nullptr) *pfOk = TRUE;
        PushStatus();
        NotifyCompositionState();
        RequestCompositionRead();
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE OnUpdateComposition(ITfCompositionView* pComposition, ITfRange* pRangeNew) override {
        (void)pRangeNew;
        if (pComposition != nullptr) {
            if (composition_view_ != nullptr) composition_view_->Release();
            composition_view_ = pComposition;
            composition_view_->AddRef();
        }
        Trace("OnUpdateComposition buffer=%zu sel=%ld", buffer_.size(), sel_start_);
        NotifyCompositionState();
        RequestCompositionRead();
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE OnEndComposition(ITfCompositionView* pComposition) override {
        (void)pComposition;
        const std::wstring result = buffer_;
        const bool was_composing = composing_;
        composing_ = false;
        g.composing = false;
        buffer_.clear();
        sel_start_ = 0;
        sel_end_ = 0;
        last_comp_text_.clear();
        last_comp_cursor_ = -1;
        if (composition_view_ != nullptr) {
            composition_view_->Release();
            composition_view_ = nullptr;
        }
        Trace("OnEndComposition was=%d result_len=%zu", was_composing ? 1 : 0, result.size());
        if (!result.empty()) PushEvent(KEEL_XR_IME_EVENT_TEXT, WideToUtf8(result));
        if (was_composing) PushComposition({}, 0);
        ClearCandidates();
        PushStatus();
        return S_OK;
    }

    // ITfTextLayoutSink
    HRESULT STDMETHODCALLTYPE OnLayoutChange(ITfContext* pic, TfLayoutCode lcode, ITfContextView* pView) override {
        (void)pic;
        (void)lcode;
        (void)pView;
        Trace("OnLayoutChange composing=%d", composing_ ? 1 : 0);
        NotifyCompositionState();
        RequestCompositionRead();
        return S_OK;
    }

    // ITfTextEditSink
    HRESULT STDMETHODCALLTYPE OnEndEdit(ITfContext* pic, TfEditCookie read_only_edit_cookie,
                                        ITfEditRecord* edit_record) override {
        (void)pic;
        (void)read_only_edit_cookie;
        (void)edit_record;
        Trace("OnEndEdit composing=%d buflen=%zu", composing_ ? 1 : 0, buffer_.size());
        return S_OK;
    }

    void RequestCompositionRead() {
        if (!composing_ || g.hwnd == nullptr) return;
        static const bool enabled = [] {
            const char* value = std::getenv("KEEL_XR_IME_TSF_READ_RANGE");
            return value != nullptr && value[0] == '1';
        }();
        if (!enabled) return;
        PostMessageW(g.hwnd, kMsgReadComposition, 0, 0);
    }

    bool ReadCompositionInSession(TfEditCookie ec, std::wstring& text, int& cursor) {
        if (composition_view_ == nullptr || context_ == nullptr) return false;
        ITfRange* range = nullptr;
        if (FAILED(composition_view_->GetRange(&range)) || range == nullptr) return false;
        WCHAR buffer[1024] = {};
        ULONG fetched = 0;
        const HRESULT hr = range->GetText(ec, 0, buffer, 1023, &fetched);
        if (FAILED(hr)) {
            range->Release();
            Trace("range GetText failed hr=0x%08lx", static_cast<unsigned long>(hr));
            return false;
        }
        text.assign(buffer, fetched);
        int composition_start = 0;
        int composition_length = 0;
        ITfRangeACP* acp_range = nullptr;
        if (SUCCEEDED(range->QueryInterface(IID_ITfRangeACP, reinterpret_cast<void**>(&acp_range))) &&
            acp_range != nullptr) {
            LONG anchor = 0;
            LONG length = 0;
            if (SUCCEEDED(acp_range->GetExtent(&anchor, &length))) {
                composition_start = anchor;
                composition_length = length;
            }
            acp_range->Release();
        }
        Trace("read composition range fetched=%lu start=%d len=%d", static_cast<unsigned long>(fetched),
              composition_start, composition_length);
        cursor = static_cast<int>(text.size());
        TF_SELECTION selection = {};
        ULONG selection_count = 0;
        if (SUCCEEDED(context_->GetSelection(ec, TF_DEFAULT_SELECTION, 1, &selection, &selection_count)) &&
            selection_count > 0 && selection.range != nullptr) {
            int selection_start = composition_start;
            ITfRangeACP* selection_acp = nullptr;
            if (SUCCEEDED(selection.range->QueryInterface(IID_ITfRangeACP, reinterpret_cast<void**>(&selection_acp))) &&
                selection_acp != nullptr) {
                LONG anchor = 0;
                LONG length = 0;
                if (SUCCEEDED(selection_acp->GetExtent(&anchor, &length))) selection_start = anchor;
                selection_acp->Release();
            }
            cursor = std::clamp<int>(selection_start - composition_start, 0, static_cast<int>(text.size()));
            selection.range->Release();
        }
        range->Release();
        return true;
    }

    void ApplyCompositionRead(const std::wstring& text, int cursor) {
        if (!composing_) return;
        if (text == last_comp_text_ && cursor == last_comp_cursor_) return;
        last_comp_text_ = text;
        last_comp_cursor_ = cursor;
        Trace("TSF COMPOSITION text_len=%zu cursor=%d", text.size(), cursor);
        PushComposition(text, cursor);
    }

    // ITfKeyTraceEventSink
    HRESULT STDMETHODCALLTYPE OnKeyTraceDown(WPARAM wParam, LPARAM lParam) override {
        (void)lParam;
        Trace("OnKeyTraceDown vk=0x%llx composing=%d", static_cast<unsigned long long>(wParam), composing_ ? 1 : 0);
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE OnKeyTraceUp(WPARAM wParam, LPARAM lParam) override {
        (void)lParam;
        Trace("OnKeyTraceUp vk=0x%llx composing=%d", static_cast<unsigned long long>(wParam), composing_ ? 1 : 0);
        return S_OK;
    }

    // ITfUIElementSink
    HRESULT STDMETHODCALLTYPE BeginUIElement(DWORD dwUIElementId, BOOL* pbShow) override {
        if (pbShow != nullptr) *pbShow = FALSE;
        Trace("BeginUIElement id=%lu", static_cast<unsigned long>(dwUIElementId));
        ReadCandidateElement(dwUIElementId);
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE UpdateUIElement(DWORD dwUIElementId) override {
        Trace("UpdateUIElement id=%lu", static_cast<unsigned long>(dwUIElementId));
        ReadCandidateElement(dwUIElementId);
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE EndUIElement(DWORD dwUIElementId) override {
        Trace("EndUIElement id=%lu", static_cast<unsigned long>(dwUIElementId));
        ClearCandidates();
        return S_OK;
    }

private:
    static constexpr TsViewCookie kViewCookie = 1;

    void HandleTextEdited(const std::wstring& inserted, LONG start, LONG old_end) {
        if (composing_) {
            NotifyCompositionState();
        } else if (!inserted.empty()) {
            PushEvent(KEEL_XR_IME_EVENT_TEXT, WideToUtf8(inserted));
        }
        if (sink_ != nullptr) {
            TS_TEXTCHANGE change = {};
            change.acpStart = start;
            change.acpOldEnd = old_end;
            change.acpNewEnd = start + static_cast<LONG>(inserted.size());
            sink_->OnTextChange(0, &change);
            sink_->OnSelectionChange();
        }
    }

    void NotifyCompositionState() {
        if (!composing_) return;
        std::wstring text = buffer_;
        if (text.empty()) return;
        const int cursor = std::clamp<int>(sel_start_, 0, static_cast<int>(text.size()));
        if (text == last_comp_text_ && cursor == last_comp_cursor_) return;
        last_comp_text_ = text;
        last_comp_cursor_ = cursor;
        Trace("COMPOSITION text_len=%zu cursor=%d", text.size(), cursor);
        PushComposition(text, cursor);
    }

    void ReadCandidateElement(DWORD element_id) {
        if (g.ui_element_mgr == nullptr) return;
        ITfUIElement* element = nullptr;
        HRESULT hr = g.ui_element_mgr->GetUIElement(element_id, &element);
        if (FAILED(hr) || element == nullptr) {
            Trace("GetUIElement failed hr=0x%08lx", static_cast<unsigned long>(hr));
            return;
        }
        BSTR element_desc = nullptr;
        if (SUCCEEDED(element->GetDescription(&element_desc)) && element_desc != nullptr) {
            Trace("UIElement desc=%s", WideToUtf8(std::wstring(element_desc, SysStringLen(element_desc))).c_str());
            SysFreeString(element_desc);
        }
        ITfReadingInformationUIElement* reading = nullptr;
        if (SUCCEEDED(element->QueryInterface(IID_ITfReadingInformationUIElement, reinterpret_cast<void**>(&reading))) &&
            reading != nullptr) {
            BSTR reading_string = nullptr;
            if (SUCCEEDED(reading->GetString(&reading_string)) && reading_string != nullptr) {
                Trace("ReadingUIElement string=%s",
                      WideToUtf8(std::wstring(reading_string, SysStringLen(reading_string))).c_str());
                SysFreeString(reading_string);
            }
            reading->Release();
        }
        ITfCandidateListUIElement* list = nullptr;
        hr = element->QueryInterface(IID_ITfCandidateListUIElement, reinterpret_cast<void**>(&list));
        if (SUCCEEDED(hr) && list != nullptr) {
            UINT count = 0;
            UINT selection = 0;
            list->GetCount(&count);
            list->GetSelection(&selection);
            std::vector<std::wstring> candidates;
            candidates.reserve(count);
            for (UINT i = 0; i < count; ++i) {
                BSTR value = nullptr;
                if (SUCCEEDED(list->GetString(i, &value)) && value != nullptr) {
                    candidates.emplace_back(value, SysStringLen(value));
                    SysFreeString(value);
                }
            }
            UINT page_count = 0;
            list->GetPageIndex(nullptr, 0, &page_count);
            UINT current_page = 0;
            list->GetCurrentPage(&current_page);
            Trace("CandidateElement count=%u selection=%u pages=%u current=%u", count, selection, page_count,
                  current_page);
            if (candidates != g.candidates || static_cast<int>(selection) != g.candidate_selection) {
                g.candidates = candidates;
                g.candidate_selection = static_cast<int>(selection);
                PushCandidates(g.candidates, g.candidate_selection);
            }
            RequestCompositionRead();
            list->Release();
        } else {
            BSTR desc = nullptr;
            if (SUCCEEDED(element->GetDescription(&desc)) && desc != nullptr) {
                Trace("UIElement non-candidate desc=%s", WideToUtf8(std::wstring(desc, SysStringLen(desc))).c_str());
                SysFreeString(desc);
            }
        }
        element->Release();
    }

    ULONG ref_count_ = 1;
    HWND hwnd_ = nullptr;
    ITfThreadMgr* thread_mgr_ = nullptr;
    ITfDocumentMgr* doc_mgr_ = nullptr;
    ITfContext* context_ = nullptr;
    TfClientId client_id_ = 0;
    ITextStoreACPSink* sink_ = nullptr;
    DWORD sink_mask_ = 0;
    DWORD lock_flags_ = 0;
    std::wstring buffer_;
    LONG sel_start_ = 0;
    LONG sel_end_ = 0;
    bool composing_ = false;
    std::wstring last_comp_text_;
    int last_comp_cursor_ = -1;
    ITfCompositionView* composition_view_ = nullptr;
    std::vector<GUID> supported_attrs_;
};

TsfTextStore* g_store = nullptr;

class CompositionReadSession : public ITfEditSession {
public:
    explicit CompositionReadSession(TsfTextStore* store) : store_(store) {}

    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, void** ppvObject) override {
        if (ppvObject == nullptr) return E_POINTER;
        if (IsEqualIID(riid, IID_IUnknown) || IsEqualIID(riid, IID_ITfEditSession)) {
            *ppvObject = static_cast<ITfEditSession*>(this);
            AddRef();
            return S_OK;
        }
        *ppvObject = nullptr;
        return E_NOINTERFACE;
    }
    ULONG STDMETHODCALLTYPE AddRef() override { return ++ref_count_; }
    ULONG STDMETHODCALLTYPE Release() override {
        const ULONG count = --ref_count_;
        if (count == 0) delete this;
        return count;
    }
    HRESULT STDMETHODCALLTYPE DoEditSession(TfEditCookie ec) override {
        if (store_ == nullptr) return S_OK;
        std::wstring text;
        int cursor = 0;
        if (store_->ReadCompositionInSession(ec, text, cursor)) {
            store_->ApplyCompositionRead(text, cursor);
        }
        return S_OK;
    }

private:
    ULONG ref_count_ = 1;
    TsfTextStore* store_ = nullptr;
};

void ReadCompositionFromTsf() {
    if (g_store == nullptr || g.context == nullptr || g.client_id == 0) return;
    CompositionReadSession* session = new CompositionReadSession(g_store);
    HRESULT session_result = E_FAIL;
    const HRESULT hr =
        g.context->RequestEditSession(g.client_id, session, TF_ES_SYNC | TF_ES_READ, &session_result);
    if (FAILED(hr) || FAILED(session_result)) {
        Trace("RequestEditSession read hr=0x%08lx result=0x%08lx", static_cast<unsigned long>(hr),
              static_cast<unsigned long>(session_result));
    }
    session->Release();
}

bool InitTsf() {
    HRESULT hr = CoCreateInstance(CLSID_TF_ThreadMgr, nullptr, CLSCTX_INPROC_SERVER, IID_ITfThreadMgr,
                                  reinterpret_cast<void**>(&g.thread_mgr));
    Trace("CoCreateInstance ThreadMgr hr=0x%08lx", static_cast<unsigned long>(hr));
    if (FAILED(hr) || g.thread_mgr == nullptr) {
        SetLastErrorText("TSF: 创建线程管理器失败");
        return false;
    }
    hr = g.thread_mgr->QueryInterface(IID_ITfMessagePump, reinterpret_cast<void**>(&g.message_pump));
    Trace("QI MessagePump hr=0x%08lx", static_cast<unsigned long>(hr));
    hr = g.thread_mgr->QueryInterface(IID_ITfKeystrokeMgr, reinterpret_cast<void**>(&g.keystroke_mgr));
    Trace("QI KeystrokeMgr hr=0x%08lx", static_cast<unsigned long>(hr));
    hr = g.thread_mgr->Activate(&g.client_id);
    Trace("Activate client=%u hr=0x%08lx", g.client_id, static_cast<unsigned long>(hr));
    hr = g.thread_mgr->CreateDocumentMgr(&g.doc_mgr);
    Trace("CreateDocumentMgr hr=0x%08lx", static_cast<unsigned long>(hr));
    if (FAILED(hr) || g.doc_mgr == nullptr) {
        SetLastErrorText("TSF: 创建文档管理器失败");
        return false;
    }
    g_store = new TsfTextStore(g.hwnd, g.thread_mgr, g.client_id);
    hr = g.doc_mgr->CreateContext(g.client_id, 0, static_cast<ITextStoreACP*>(g_store), &g.context, &g.edit_cookie);
    Trace("CreateContext hr=0x%08lx cookie=%lu", static_cast<unsigned long>(hr),
          static_cast<unsigned long>(g.edit_cookie));
    if (FAILED(hr) || g.context == nullptr) {
        SetLastErrorText("TSF: 创建上下文失败");
        return false;
    }
    g_store->Attach(g.doc_mgr, g.context);
    hr = g.doc_mgr->Push(g.context);
    Trace("Push hr=0x%08lx", static_cast<unsigned long>(hr));

    ITfSource* source = nullptr;
    hr = g.context->QueryInterface(IID_ITfSource, reinterpret_cast<void**>(&source));
    Trace("Context QI ITfSource hr=0x%08lx", static_cast<unsigned long>(hr));
    if (SUCCEEDED(hr) && source != nullptr) {
        hr = source->AdviseSink(IID_ITfTextEditSink, static_cast<ITfTextEditSink*>(g_store), &g.edit_sink_cookie);
        Trace("Advise edit sink hr=0x%08lx cookie=%lu", static_cast<unsigned long>(hr),
              static_cast<unsigned long>(g.edit_sink_cookie));
        source->Release();
    }

    ITfSource* thread_source = nullptr;
    hr = g.thread_mgr->QueryInterface(IID_ITfSource, reinterpret_cast<void**>(&thread_source));
    if (SUCCEEDED(hr) && thread_source != nullptr) {
        hr = thread_source->AdviseSink(IID_ITfKeyTraceEventSink, static_cast<ITfKeyTraceEventSink*>(g_store),
                                       &g.key_trace_cookie);
        Trace("Advise key trace sink hr=0x%08lx cookie=%lu", static_cast<unsigned long>(hr),
              static_cast<unsigned long>(g.key_trace_cookie));
        thread_source->Release();
    }

    ITfCompartmentMgr* thread_compartments = nullptr;
    hr = g.thread_mgr->QueryInterface(IID_ITfCompartmentMgr, reinterpret_cast<void**>(&thread_compartments));
    if (SUCCEEDED(hr) && thread_compartments != nullptr) {
        ITfCompartment* sentence = nullptr;
        hr = thread_compartments->GetCompartment(GUID_COMPARTMENT_KEYBOARD_INPUTMODE_SENTENCE, &sentence);
        if (SUCCEEDED(hr) && sentence != nullptr) {
            VARIANT value;
            VariantInit(&value);
            value.vt = VT_I4;
            value.lVal = TF_SENTENCEMODE_PHRASEPREDICT;
            hr = sentence->SetValue(g.client_id, &value);
            Trace("Set sentence mode hr=0x%08lx", static_cast<unsigned long>(hr));
            sentence->Release();
        }
        thread_compartments->Release();
    }

    hr = g.thread_mgr->QueryInterface(IID_ITfUIElementMgr, reinterpret_cast<void**>(&g.ui_element_mgr));
    Trace("ThreadMgr QI UIElementMgr hr=0x%08lx", static_cast<unsigned long>(hr));
    if (FAILED(hr) || g.ui_element_mgr == nullptr) {
        hr = g.context->QueryInterface(IID_ITfUIElementMgr, reinterpret_cast<void**>(&g.ui_element_mgr));
        Trace("Context QI UIElementMgr hr=0x%08lx", static_cast<unsigned long>(hr));
    }
    if (g.ui_element_mgr != nullptr) {
        ITfSource* ui_source = nullptr;
        hr = g.ui_element_mgr->QueryInterface(IID_ITfSource, reinterpret_cast<void**>(&ui_source));
        Trace("UIElementMgr QI ITfSource hr=0x%08lx", static_cast<unsigned long>(hr));
        if (FAILED(hr) || ui_source == nullptr) {
            hr = g.thread_mgr->QueryInterface(IID_ITfSource, reinterpret_cast<void**>(&ui_source));
            Trace("ThreadMgr QI ITfSource hr=0x%08lx", static_cast<unsigned long>(hr));
        }
        if (ui_source != nullptr) {
            hr = ui_source->AdviseSink(IID_ITfUIElementSink, static_cast<ITfUIElementSink*>(g_store), &g.ui_cookie);
            Trace("Advise UIElementSink hr=0x%08lx cookie=%lu", static_cast<unsigned long>(hr),
                  static_cast<unsigned long>(g.ui_cookie));
            ui_source->Release();
        }
    }

    // 也尝试按 TSF 文本编辑通知登记（部分输入法提交时触发）。
    g.tsf_ready = true;
    SetLastErrorText("");
    return true;
}

void CleanupTsf() {
    if (g_store != nullptr) {
        g_store->ResetForFocus();
    }
    if (g.doc_mgr != nullptr && g.context != nullptr) {
        g.doc_mgr->Pop(TF_POPF_ALL);
    }
    if (g.context != nullptr) {
        g.context->Release();
        g.context = nullptr;
    }
    if (g.doc_mgr != nullptr) {
        g.doc_mgr->Release();
        g.doc_mgr = nullptr;
    }
    if (g.ui_element_mgr != nullptr) {
        g.ui_element_mgr->Release();
        g.ui_element_mgr = nullptr;
    }
    if (g.keystroke_mgr != nullptr) {
        g.keystroke_mgr->Release();
        g.keystroke_mgr = nullptr;
    }
    if (g.message_pump != nullptr) {
        g.message_pump->Release();
        g.message_pump = nullptr;
    }
    if (g.thread_mgr != nullptr) {
        if (g.client_id != 0) g.thread_mgr->Deactivate();
        g.thread_mgr->Release();
        g.thread_mgr = nullptr;
    }
    if (g_store != nullptr) {
        g_store->Release();
        g_store = nullptr;
    }
    g.tsf_ready = false;
}

void ClearCandidatesFromHost();

bool CancelCompositionOnHostThread() {
    if (g.hwnd == nullptr) return false;
    if (!g.composing && g.candidates.empty()) return true;
    SendVirtualKey(VK_ESCAPE);
    const DWORD deadline = GetTickCount() + 350;
    while (true) {
        PumpPendingMessages();
        if (!g.composing && g.candidates.empty()) break;
        if (GetTickCount() >= deadline) break;
        Sleep(2);
    }
    if (g.composing && g_store != nullptr) {
        // 某些输入法不响应 Esc 时清空宿主自身状态，避免卡在组合态。
        g_store->ResetForFocus();
        PushComposition({}, 0);
        ClearCandidatesFromHost();
        PushStatus();
    }
    return !g.composing && g.candidates.empty();
}

void ClearCandidatesFromHost() {
    if (g.candidates.empty()) return;
    g.candidates.clear();
    g.candidate_selection = 0;
    PushCandidates({}, 0);
}

bool SelectCandidateOnHostThread(int index) {
    if (g.hwnd == nullptr || index < 0 || index > 8) return false;
    if (!g.composing) return false;
    const uint64_t before_text = g.text_event_counter;
    const bool before_composing = g.composing;
    const std::vector<std::wstring> before_candidates = g.candidates;
    const int vk = '1' + index;
    SendVirtualKey(static_cast<uint32_t>(vk));
    const bool changed = PumpUntilStateChanged(before_text, before_composing, before_candidates, 400);
    Trace("SelectCandidate index=%d changed=%d composing=%d", index, changed ? 1 : 0, g.composing ? 1 : 0);
    return changed;
}

bool DoFocusOnHostThread() {
    if (g.hwnd == nullptr) return false;
    g.prev_foreground = GetForegroundWindow();
    const DWORD self_thread = GetCurrentThreadId();
    const DWORD foreground_thread =
        g.prev_foreground != nullptr ? GetWindowThreadProcessId(g.prev_foreground, nullptr) : 0;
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
    Trace("DoFocus ok=%d", ok ? 1 : 0);
    if (ok) {
        if (g_store != nullptr) g_store->ResetForFocus();
        if (g.thread_mgr != nullptr && g.doc_mgr != nullptr) {
            const HRESULT hr = g.thread_mgr->SetFocus(g.doc_mgr);
            Trace("SetFocus hr=0x%08lx", static_cast<unsigned long>(hr));
        }
        RefreshMode();
        RefreshImeName();
        HideThirdPartyImeWindows();
    }
    PushStatus();
    return ok;
}

void DoBlurOnHostThread() {
    if (g.hwnd == nullptr) return;
    CancelCompositionOnHostThread();
    if (g.thread_mgr != nullptr) {
        g.thread_mgr->SetFocus(nullptr);
    }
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
        if (g_store != nullptr) g_store->ResetForFocus();
        PushStatus();
    }
}

LRESULT CALLBACK HostWndProc(HWND hwnd, UINT msg, WPARAM wParam, LPARAM lParam) {
    if (msg == WM_KEYDOWN || msg == WM_KEYUP || msg == WM_CHAR || msg == WM_SETFOCUS || msg == WM_KILLFOCUS ||
        msg == WM_ACTIVATE) {
        Trace("WNDPROC msg=0x%04x wParam=0x%llx lParam=0x%llx", msg, static_cast<unsigned long long>(wParam),
              static_cast<unsigned long long>(lParam));
    }
    switch (msg) {
        case WM_TIMER:
            if (wParam == kTimerHideSogouWindows) {
                HideThirdPartyImeWindows();
                return 0;
            }
            break;
        case WM_KEYDOWN:
        case WM_KEYUP:
            RefreshMode();
            return DefWindowProcW(hwnd, msg, wParam, lParam);
        case WM_CHAR:
            if (!g.composing && wParam >= 0x20) {
                const wchar_t utf16[1] = {static_cast<wchar_t>(wParam)};
                PushEvent(KEEL_XR_IME_EVENT_TEXT, WideToUtf8(std::wstring(utf16, 1)));
                return 0;
            }
            return DefWindowProcW(hwnd, msg, wParam, lParam);
        case WM_INPUTLANGCHANGE:
            RefreshMode();
            RefreshImeName();
            return 0;
        case kMsgFocus:
            return DoFocusOnHostThread() ? 1 : 0;
        case kMsgBlur:
            DoBlurOnHostThread();
            return 0;
        case kMsgCancelComposition:
            CancelCompositionOnHostThread();
            return 0;
        case kMsgSelectCandidate:
            return SelectCandidateOnHostThread(static_cast<int>(wParam)) ? 1 : 0;
        case kMsgPrefetchCandidates:
            if (g_store != nullptr && !g.candidates.empty()) {
                PushCandidates(g.candidates, g.candidate_selection);
            }
            return 0;
        case kMsgReadComposition:
            ReadCompositionFromTsf();
            return 0;
        case kMsgStop:
            DoBlurOnHostThread();
            DestroyWindow(hwnd);
            return 0;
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
        SetLastErrorText("TSF: RegisterClassExW 失败");
        {
            std::lock_guard<std::mutex> lock(g.start_mutex);
            g.thread_ready = true;
            g.start_result = KEEL_XR_IME_E_FAILED;
        }
        g.start_cv.notify_all();
        if (com_initialized) CoUninitialize();
        return;
    }
    HWND hwnd = CreateWindowExW(WS_EX_TOOLWINDOW, kWindowClass, kWindowTitle, WS_POPUP, kOffscreen, kOffscreen, 1, 1,
                                nullptr, nullptr, instance, nullptr);
    if (hwnd == nullptr) {
        SetLastErrorText("TSF: 创建隐藏窗口失败");
        {
            std::lock_guard<std::mutex> lock(g.start_mutex);
            g.thread_ready = true;
            g.start_result = KEEL_XR_IME_E_FAILED;
        }
        g.start_cv.notify_all();
        if (com_initialized) CoUninitialize();
        return;
    }
    g.hwnd = hwnd;
    ShowWindow(hwnd, SW_SHOWNA);
    SetTimer(hwnd, kTimerHideSogouWindows, 16, nullptr);

    const bool tsf_ok = InitTsf();
    {
        std::lock_guard<std::mutex> lock(g.start_mutex);
        g.thread_ready = true;
        g.start_result = tsf_ok ? KEEL_XR_IME_OK : KEEL_XR_IME_E_FAILED;
    }
    g.start_cv.notify_all();

    if (tsf_ok) {
        while (g.running.load()) {
            MSG msg = {};
            if (g.message_pump != nullptr) {
                BOOL result = FALSE;
                const HRESULT hr = g.message_pump->GetMessageW(&msg, nullptr, 0, 0, &result);
                if (FAILED(hr) || result <= 0) {
                    Trace("message loop exit hr=0x%08lx result=%d", static_cast<unsigned long>(hr), result);
                    break;
                }
            } else if (GetMessageW(&msg, nullptr, 0, 0) <= 0) {
                break;
            }
            if (ProcessTsfKeyMessage(msg)) continue;
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
    }

    CleanupTsf();
    KillTimer(hwnd, kTimerHideSogouWindows);
    g.hwnd = nullptr;
    g.focused.store(false);
    g.running.store(false);
    if (com_initialized) CoUninitialize();
}

void ResetHostState() {
    g.focused.store(false);
    g.chinese_mode.store(false);
    g.prev_foreground = nullptr;
    g.composing = false;
    g.candidates.clear();
    g.candidate_selection = 0;
    g.text_event_counter = 0;
    g.ime_description.clear();
    g.tsf_ready = false;
    SetLastErrorText("");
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
    ResetHostState();
    g.thread = std::thread(HostThreadMain);
    std::unique_lock<std::mutex> lock(g.start_mutex);
    g.start_cv.wait(lock, [] { return g.thread_ready; });
    return g.start_result;
}

int32_t keel_xr_ime_stop(void) {
    if (!g.running.exchange(false) && !g.thread.joinable()) return KEEL_XR_IME_OK;
    if (g.hwnd != nullptr) SendMessageW(g.hwnd, kMsgStop, 0, 0);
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
        Trace("inject_key foreground mismatch fg=%p hwnd=%p", GetForegroundWindow(), g.hwnd);
        if (keel_xr_ime_focus() != KEEL_XR_IME_OK) return KEEL_XR_IME_E_FAILED;
    }
    if (GetForegroundWindow() != g.hwnd) {
        Trace("inject_key still mismatch after focus fg=%p hwnd=%p", GetForegroundWindow(), g.hwnd);
        return KEEL_XR_IME_E_FAILED;
    }
    Trace("inject_key vk=0x%x fg=%p hwnd=%p", vk, GetForegroundWindow(), g.hwnd);
    INPUT inputs[2] = {};
    inputs[0].type = INPUT_KEYBOARD;
    inputs[0].ki.wVk = static_cast<WORD>(vk);
    inputs[0].ki.wScan = static_cast<WORD>(MapVirtualKeyW(vk, MAPVK_VK_TO_VSC));
    inputs[0].ki.dwFlags = 0;
    if (vk == VK_SHIFT || vk == VK_LSHIFT || vk == VK_RSHIFT) {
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
