// keel-xr 桌面窗口运行时：独立 Win32 窗口线程 + D2D1 HwndRenderTarget + DirectWrite 执行 DisplayList (KXDL)。
#include "keel_xr_desktop.h"

#include <windows.h>
#include <windowsx.h>
#include <shellapi.h>

#include <d2d1.h>
#include <dwrite.h>
#include <wrl/client.h>

#include <algorithm>
#include <atomic>
#include <cctype>
#include <cmath>
#include <condition_variable>
#include <cstdio>
#include <cstring>
#include <cwchar>
#include <deque>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

using Microsoft::WRL::ComPtr;

namespace {

constexpr const wchar_t* kWindowClass = L"KeelXrDesktopWindow";
constexpr UINT kMsgSync = WM_APP + 1;
constexpr UINT kMsgFrame = WM_APP + 2;
constexpr UINT kMsgStop = WM_APP + 3;
constexpr uint32_t kDefaultWidthDp = 1280;
constexpr uint32_t kDefaultHeightDp = 800;
constexpr size_t kMaxQueuedEvents = 2048;
constexpr uint32_t kDefaultBackground = 0xFFF3F7FFu;  // 浅色云母画布，首帧前占位

std::mutex g_lifecycle_mutex;
std::mutex g_ptr_mutex;
std::mutex g_error_mutex;
std::string g_last_error;

void SetError(const std::string& text) {
    std::lock_guard<std::mutex> lock(g_error_mutex);
    g_last_error = text;
}

void SetErrorCode(const char* stage, DWORD code) {
    char buffer[128] = {};
    std::snprintf(buffer, sizeof(buffer), "%s (err=%lu)", stage, static_cast<unsigned long>(code));
    SetError(buffer);
}

HINSTANCE ModuleHandle() {
    static HINSTANCE instance = [] {
        HMODULE module = nullptr;
        GetModuleHandleExW(
            GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
            reinterpret_cast<LPCWSTR>(&ModuleHandle),
            &module);
        return reinterpret_cast<HINSTANCE>(module);
    }();
    return instance;
}

std::wstring Utf8ToWide(const std::string& text) {
    if (text.empty()) return {};
    const int length = MultiByteToWideChar(CP_UTF8, 0, text.data(), static_cast<int>(text.size()), nullptr, 0);
    if (length <= 0) return {};
    std::wstring result(static_cast<size_t>(length), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, text.data(), static_cast<int>(text.size()), result.data(), length);
    return result;
}

std::string WideToUtf8(const wchar_t* data, int length) {
    if (data == nullptr || length <= 0) return {};
    const int length_bytes = WideCharToMultiByte(CP_UTF8, 0, data, length, nullptr, 0, nullptr, nullptr);
    if (length_bytes <= 0) return {};
    std::string result(static_cast<size_t>(length_bytes), '\0');
    WideCharToMultiByte(CP_UTF8, 0, data, length, result.data(), length_bytes, nullptr, nullptr);
    return result;
}

std::string CopyField(const char* value, size_t capacity) {
    if (value == nullptr || capacity == 0) return {};
    return std::string(value, strnlen(value, capacity));
}

D2D1_COLOR_F ArgbToColor(uint32_t argb) {
    const float a = static_cast<float>((argb >> 24) & 0xFF) / 255.0f;
    const float r = static_cast<float>((argb >> 16) & 0xFF) / 255.0f;
    const float g = static_cast<float>((argb >> 8) & 0xFF) / 255.0f;
    const float b = static_cast<float>(argb & 0xFF) / 255.0f;
    return D2D1::ColorF(r, g, b, a);
}

uint32_t WithAlpha(uint32_t argb, float alpha) {
    const int a = static_cast<int>(std::clamp(alpha, 0.0f, 1.0f) * 255.0f + 0.5f);
    const uint32_t clamped = static_cast<uint32_t>(std::clamp(a, 0, 255));
    return (clamped << 24) | (argb & 0x00FFFFFFu);
}

bool HasColor(uint32_t argb) { return ((argb >> 24) & 0xFF) != 0; }

#ifndef DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2
#define DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2 ((DPI_AWARENESS_CONTEXT)-4)
#endif

/** KXDL 二进制读取器，任一越界即失败。 */
class KxdlReader {
public:
    KxdlReader(const uint8_t* data, size_t size) : data_(data), size_(size) {}

    bool ok() const { return ok_; }
    size_t remaining() const { return pos_ <= size_ ? size_ - pos_ : 0; }

    uint8_t u8() {
        if (!ok_ || pos_ + 1 > size_) {
            ok_ = false;
            return 0;
        }
        return data_[pos_++];
    }

    uint16_t u16() {
        const uint16_t a = u8();
        const uint16_t b = u8();
        return static_cast<uint16_t>(a | (b << 8));
    }

    uint32_t u32() {
        const uint32_t a = u8();
        const uint32_t b = u8();
        const uint32_t c = u8();
        const uint32_t d = u8();
        return a | (b << 8) | (c << 16) | (d << 24);
    }

    float f32() {
        const uint32_t bits = u32();
        float value = 0.0f;
        std::memcpy(&value, &bits, sizeof(value));
        return value;
    }

    std::wstring wstr() {
        const uint32_t length = u32();
        if (!ok_ || length > (1u << 20) || pos_ + length > size_) {
            ok_ = false;
            return {};
        }
        std::string utf8(reinterpret_cast<const char*>(data_ + pos_), length);
        pos_ += length;
        return Utf8ToWide(utf8);
    }

    std::string str() {
        const uint32_t length = u32();
        if (!ok_ || length > (1u << 24) || pos_ + length > size_) {
            ok_ = false;
            return {};
        }
        std::string out(reinterpret_cast<const char*>(data_ + pos_), length);
        pos_ += length;
        return out;
    }

    const uint8_t* raw(size_t length) {
        if (!ok_ || pos_ + length > size_) {
            ok_ = false;
            return nullptr;
        }
        const uint8_t* ptr = data_ + pos_;
        pos_ += length;
        return ptr;
    }

private:
    const uint8_t* data_;
    size_t size_;
    size_t pos_ = 0;
    bool ok_ = true;
};

/** Direct2D HwndRenderTarget 渲染器：执行 KXDL 指令（RoundRect/Text/Line/Circle/PushClip/PopClip）。 */
class DesktopRenderer {
public:
    bool Ensure(HWND hwnd, UINT32 width_px, UINT32 height_px, float dpi, std::string& error) {
        if (!InitFactories(error)) return false;
        if (target_ != nullptr && hwnd_ == hwnd) {
            Resize(width_px, height_px, dpi);
            return target_ != nullptr;
        }
        ReleaseTarget();
        const D2D1_RENDER_TARGET_PROPERTIES props = D2D1::RenderTargetProperties(
            D2D1_RENDER_TARGET_TYPE_DEFAULT,
            D2D1::PixelFormat(DXGI_FORMAT_B8G8R8A8_UNORM, D2D1_ALPHA_MODE_PREMULTIPLIED),
            dpi,
            dpi);
        const D2D1_HWND_RENDER_TARGET_PROPERTIES hwnd_props =
            D2D1::HwndRenderTargetProperties(hwnd, D2D1::SizeU(std::max(1u, width_px), std::max(1u, height_px)));
        const HRESULT hr = factory_->CreateHwndRenderTarget(props, hwnd_props, &target_);
        if (FAILED(hr) || target_ == nullptr) {
            error = "创建 Direct2D 窗口渲染目标失败";
            return false;
        }
        const HRESULT brush_hr = target_->CreateSolidColorBrush(D2D1::ColorF(D2D1::ColorF::White), &brush_);
        if (FAILED(brush_hr) || brush_ == nullptr) {
            error = "创建 Direct2D 画刷失败";
            ReleaseTarget();
            return false;
        }
        hwnd_ = hwnd;
        width_px_ = std::max(1u, width_px);
        height_px_ = std::max(1u, height_px);
        dpi_ = dpi;
        return true;
    }

    void Resize(UINT32 width_px, UINT32 height_px, float dpi) {
        if (target_ == nullptr) return;
        const UINT32 w = std::max(1u, width_px);
        const UINT32 h = std::max(1u, height_px);
        if (w != width_px_ || h != height_px_) {
            const HRESULT hr = target_->Resize(D2D1::SizeU(w, h));
            if (FAILED(hr)) {
                ReleaseTarget();
                return;
            }
            width_px_ = w;
            height_px_ = h;
        }
        if (std::fabs(dpi - dpi_) > 0.001f) {
            target_->SetDpi(dpi, dpi);
            dpi_ = dpi;
        }
        clip_stack_.clear();
    }

    bool Render(const uint8_t* data, size_t size, std::string& error) {
        if (target_ == nullptr || brush_ == nullptr) {
            error = "渲染器未初始化";
            return false;
        }
        bool has_frame = false;
        float width = 0.0f;
        float height = 0.0f;
        uint32_t background = kDefaultBackground;
        uint32_t count = 0;
        size_t commands_start = 0;
        std::string header_error;
        if (data != nullptr && size > 0) {
            KxdlReader header(data, size);
            const uint8_t m0 = header.u8();
            const uint8_t m1 = header.u8();
            const uint8_t m2 = header.u8();
            const uint8_t m3 = header.u8();
            const uint16_t version = header.u16();
            (void)header.u16();
            width = header.f32();
            height = header.f32();
            background = header.u32();
            count = header.u32();
            if (!header.ok() || m0 != 'K' || m1 != 'X' || m2 != 'D' || m3 != 'L' ||
                (version != 1 && version != 2) || width <= 0.0f || height <= 0.0f || count > 200000u) {
                header_error = "DisplayList 头无效";
            } else if (version == 2) {
                std::string image_error;
                if (!ParseImageResources(header, image_error)) {
                    header_error = image_error;
                } else {
                    commands_start = size - header.remaining();
                    has_frame = true;
                }
            } else {
                commands_start = size - header.remaining();
                has_frame = true;
            }
        }

        target_->BeginDraw();
        target_->SetTransform(D2D1::Matrix3x2F::Identity());
        target_->Clear(ArgbToColor(has_frame ? background : kDefaultBackground));
        clip_stack_.clear();
        bool ok = header_error.empty();
        if (has_frame) {
            KxdlReader reader(data + commands_start, size - commands_start);
            for (uint32_t i = 0; i < count && reader.ok(); ++i) {
                const uint8_t op = reader.u8();
                if (op == 1) {
                    DrawRoundRect(reader);
                } else if (op == 2) {
                    DrawText(reader);
                } else if (op == 3) {
                    DrawLine(reader);
                } else if (op == 4) {
                    DrawCircle(reader);
                } else if (op == 5) {
                    const float x = reader.f32();
                    const float y = reader.f32();
                    const float w = reader.f32();
                    const float h = reader.f32();
                    (void)reader.f32();  // 圆角裁剪简化为轴对齐裁剪
                    if (!reader.ok()) {
                        ok = false;
                        break;
                    }
                    const D2D1_RECT_F rect = D2D1::RectF(x, y, x + std::max(0.0f, w), y + std::max(0.0f, h));
                    target_->PushAxisAlignedClip(rect, D2D1_ANTIALIAS_MODE_PER_PRIMITIVE);
                    clip_stack_.push_back(rect);
                } else if (op == 6) {
                    if (!clip_stack_.empty()) {
                        target_->PopAxisAlignedClip();
                        clip_stack_.pop_back();
                    }
                } else if (op == 7) {
                    DrawTextExtended(reader);
                } else if (op == 8) {
                    DrawImage(reader);
                } else {
                    error = "DisplayList 含未知指令";
                    ok = false;
                    break;
                }
            }
            if (!reader.ok()) {
                error = "DisplayList 指令读取越界";
                ok = false;
            }
        }
        while (!clip_stack_.empty()) {
            target_->PopAxisAlignedClip();
            clip_stack_.pop_back();
        }
        const HRESULT hr = target_->EndDraw();
        if (hr == D2DERR_RECREATE_TARGET) {
            ReleaseTarget();
            error = "Direct2D 目标需重建";
            return false;
        }
        if (FAILED(hr)) {
            error = "Direct2D 绘制失败";
            return false;
        }
        if (!header_error.empty()) {
            error = header_error;
            return false;
        }
        return ok;
    }

    void Release() {
        ReleaseTarget();
        formats_.clear();
        brush_.Reset();
        dwrite_.Reset();
        factory_.Reset();
    }

private:
    bool InitFactories(std::string& error) {
        if (factory_ == nullptr) {
            D2D1_FACTORY_OPTIONS options = {};
            const HRESULT hr = D2D1CreateFactory(
                D2D1_FACTORY_TYPE_SINGLE_THREADED,
                __uuidof(ID2D1Factory),
                &options,
                reinterpret_cast<void**>(factory_.GetAddressOf()));
            if (FAILED(hr) || factory_ == nullptr) {
                error = "创建 Direct2D 工厂失败";
                return false;
            }
        }
        if (dwrite_ == nullptr) {
            const HRESULT hr = DWriteCreateFactory(DWRITE_FACTORY_TYPE_SHARED, __uuidof(IDWriteFactory), &dwrite_);
            if (FAILED(hr) || dwrite_ == nullptr) {
                error = "创建 DirectWrite 工厂失败";
                return false;
            }
        }
        return true;
    }

    void ReleaseTarget() {
        clip_stack_.clear();
        images_.clear();
        brush_.Reset();
        target_.Reset();
        hwnd_ = nullptr;
        width_px_ = 0;
        height_px_ = 0;
    }

    void DrawSoftShadow(float x, float y, float w, float h, float rx, uint32_t color, float blur, float offset_y) {
        if (!HasColor(color)) return;
        const float alpha = static_cast<float>((color >> 24) & 0xFF) / 255.0f;
        const float spread = std::max(0.0f, blur) * 0.18f;
        for (int layer = 2; layer >= 1; --layer) {
            const float grow = spread * static_cast<float>(layer);
            SetColor(WithAlpha(color, alpha * 0.30f));
            target_->FillRoundedRectangle(
                D2D1::RoundedRect(
                    D2D1::RectF(x - grow, y + offset_y - grow, x + w + grow, y + offset_y + h + grow),
                    rx + grow,
                    rx + grow),
                brush_.Get());
        }
        SetColor(WithAlpha(color, alpha * 0.52f));
        target_->FillRoundedRectangle(
            D2D1::RoundedRect(D2D1::RectF(x, y + offset_y, x + w, y + offset_y + h), rx, rx), brush_.Get());
    }

    void DrawRoundRect(KxdlReader& r) {
        const float x = r.f32();
        const float y = r.f32();
        const float w = r.f32();
        const float h = r.f32();
        const float radius = r.f32();
        const uint32_t fill = r.u32();
        const uint32_t fill_end = r.u32();
        const uint32_t border = r.u32();
        const float border_width = r.f32();
        const uint32_t shadow = r.u32();
        const float shadow_blur = r.f32();
        const float shadow_offset_y = r.f32();
        if (!r.ok() || w <= 0.0f || h <= 0.0f) return;
        const float rx = std::clamp(radius, 0.0f, std::min(w, h) / 2.0f);
        if (HasColor(shadow) && shadow_blur > 0.0f) {
            DrawSoftShadow(x, y, w, h, rx, shadow, shadow_blur, shadow_offset_y);
        }
        const D2D1_ROUNDED_RECT rounded = D2D1::RoundedRect(D2D1::RectF(x, y, x + w, y + h), rx, rx);
        if (HasColor(fill)) {
            if (HasColor(fill_end) && fill_end != fill) {
                D2D1_GRADIENT_STOP stops[2] = {};
                stops[0].position = 0.0f;
                stops[0].color = ArgbToColor(fill);
                stops[1].position = 1.0f;
                stops[1].color = ArgbToColor(fill_end);
                ComPtr<ID2D1GradientStopCollection> collection;
                if (SUCCEEDED(target_->CreateGradientStopCollection(stops, 2, &collection)) && collection) {
                    ComPtr<ID2D1LinearGradientBrush> brush;
                    const D2D1_LINEAR_GRADIENT_BRUSH_PROPERTIES props = {
                        D2D1::Point2F(x, y), D2D1::Point2F(x, y + h)};
                    if (SUCCEEDED(target_->CreateLinearGradientBrush(props, collection.Get(), &brush)) && brush) {
                        target_->FillRoundedRectangle(rounded, brush.Get());
                    }
                }
            } else {
                SetColor(fill);
                target_->FillRoundedRectangle(rounded, brush_.Get());
            }
        }
        if (HasColor(border) && border_width > 0.0f) {
            SetColor(border);
            target_->DrawRoundedRectangle(rounded, brush_.Get(), border_width);
        }
    }

    void DrawText(KxdlReader& r) {
        const float x = r.f32();
        const float y = r.f32();
        const float font_size = r.f32();
        const int32_t weight = static_cast<int32_t>(r.u32());
        const uint32_t color = r.u32();
        const float max_width = r.f32();
        const float max_height = r.f32();
        const std::wstring text = r.wstr();
        if (!r.ok()) return;
        DrawTextRun(x, y, font_size, weight, color, max_width, max_height, text, false);
    }

    // 扩展文本指令（opcode 7）：旧字段后追加 u32 flags（bit0 = 等宽字体）
    void DrawTextExtended(KxdlReader& r) {
        const float x = r.f32();
        const float y = r.f32();
        const float font_size = r.f32();
        const int32_t weight = static_cast<int32_t>(r.u32());
        const uint32_t color = r.u32();
        const float max_width = r.f32();
        const float max_height = r.f32();
        const uint32_t flags = r.u32();
        const std::wstring text = r.wstr();
        if (!r.ok()) return;
        DrawTextRun(x, y, font_size, weight, color, max_width, max_height, text, (flags & 1u) != 0u);
    }

    void DrawTextRun(float x, float y, float font_size, int32_t weight, uint32_t color, float max_width,
                     float max_height, const std::wstring& text, bool monospace) {
        if (text.empty() || font_size <= 0.0f || !HasColor(color) || dwrite_ == nullptr) return;
        IDWriteTextFormat* format = TextFormat(font_size, weight, max_width > 0.0f, monospace);
        if (format == nullptr) return;
        ComPtr<IDWriteTextLayout> layout;
        const float layout_width = max_width > 0.0f ? max_width : 100000.0f;
        const float layout_height = max_height > 0.0f ? max_height : 100000.0f;
        if (FAILED(dwrite_->CreateTextLayout(
                text.c_str(), static_cast<UINT32>(text.size()), format, layout_width, layout_height, &layout)) ||
            !layout) {
            return;
        }
        const bool clip = max_width > 0.0f || max_height > 0.0f;
        if (clip) {
            const float cw = max_width > 0.0f ? max_width : 100000.0f;
            const float ch = max_height > 0.0f ? max_height : 100000.0f;
            target_->PushAxisAlignedClip(D2D1::RectF(x, y, x + cw, y + ch), D2D1_ANTIALIAS_MODE_PER_PRIMITIVE);
        }
        SetColor(color);
        target_->DrawTextLayout(D2D1::Point2F(x, y), layout.Get(), brush_.Get(), D2D1_DRAW_TEXT_OPTIONS_ENABLE_COLOR_FONT);
        if (clip) target_->PopAxisAlignedClip();
    }

    void DrawLine(KxdlReader& r) {
        const float x1 = r.f32();
        const float y1 = r.f32();
        const float x2 = r.f32();
        const float y2 = r.f32();
        const float width = r.f32();
        const uint32_t color = r.u32();
        if (!r.ok() || !HasColor(color) || width <= 0.0f) return;
        SetColor(color);
        target_->DrawLine(D2D1::Point2F(x1, y1), D2D1::Point2F(x2, y2), brush_.Get(), width);
    }

    void DrawCircle(KxdlReader& r) {
        const float cx = r.f32();
        const float cy = r.f32();
        const float radius = r.f32();
        const uint32_t fill = r.u32();
        const uint32_t border = r.u32();
        const float border_width = r.f32();
        if (!r.ok() || radius <= 0.0f) return;
        const D2D1_ELLIPSE ellipse = D2D1::Ellipse(D2D1::Point2F(cx, cy), radius, radius);
        if (HasColor(fill)) {
            SetColor(fill);
            target_->FillEllipse(ellipse, brush_.Get());
        }
        if (HasColor(border) && border_width > 0.0f) {
            SetColor(border);
            target_->DrawEllipse(ellipse, brush_.Get(), border_width);
        }
    }

    /** 解析 KXDL v2 图片资源表：RGBA8 直通 alpha → 预乘 BGRA 位图并按 id 缓存。 */
    bool ParseImageResources(KxdlReader& r, std::string& error) {
        const uint32_t count = r.u32();
        if (!r.ok() || count > 512u) {
            error = "DisplayList 图片资源数量非法";
            return false;
        }
        if (images_.size() > 256u) images_.clear();
        for (uint32_t i = 0; i < count; ++i) {
            const std::string id = r.str();
            const uint32_t w = r.u32();
            const uint32_t h = r.u32();
            const uint32_t len = r.u32();
            if (!r.ok() || id.empty() || w == 0 || h == 0 || w > 8192u || h > 8192u) {
                error = "DisplayList 图片资源头无效";
                return false;
            }
            const uint64_t expected = static_cast<uint64_t>(w) * h * 4u;
            if (len != expected || len > 64u * 1024u * 1024u) {
                error = "DisplayList 图片像素长度非法";
                return false;
            }
            const uint8_t* pixels = r.raw(len);
            if (pixels == nullptr) {
                error = "DisplayList 图片像素越界";
                return false;
            }
            if (images_.find(id) != images_.end()) continue;
            std::vector<uint8_t> premul(len);
            const size_t pixel_count = static_cast<size_t>(w) * h;
            for (size_t p = 0; p < pixel_count; ++p) {
                const uint32_t a = pixels[p * 4 + 3];
                const uint8_t r8 = static_cast<uint8_t>((pixels[p * 4 + 0] * a + 127u) / 255u);
                const uint8_t g8 = static_cast<uint8_t>((pixels[p * 4 + 1] * a + 127u) / 255u);
                const uint8_t b8 = static_cast<uint8_t>((pixels[p * 4 + 2] * a + 127u) / 255u);
                premul[p * 4 + 0] = b8;
                premul[p * 4 + 1] = g8;
                premul[p * 4 + 2] = r8;
                premul[p * 4 + 3] = static_cast<uint8_t>(a);
            }
            const D2D1_BITMAP_PROPERTIES props = D2D1::BitmapProperties(
                D2D1::PixelFormat(DXGI_FORMAT_B8G8R8A8_UNORM, D2D1_ALPHA_MODE_PREMULTIPLIED), dpi_, dpi_);
            ComPtr<ID2D1Bitmap> bitmap;
            const HRESULT hr = target_->CreateBitmap(
                D2D1::SizeU(w, h), premul.data(), w * 4u, &props, &bitmap);
            if (FAILED(hr) || !bitmap) {
                error = "创建图片位图失败";
                return false;
            }
            images_.emplace(id, bitmap);
        }
        return r.ok();
    }

    // 图片指令（opcode 8）：x/y/w/h、圆角、不透明度、fit（0 Cover / 1 Contain / 2 Fill）、imageId
    void DrawImage(KxdlReader& r) {
        const float x = r.f32();
        const float y = r.f32();
        const float w = r.f32();
        const float h = r.f32();
        const float radius = r.f32();
        const float opacity = r.f32();
        const uint32_t fit = r.u32();
        const std::string id = r.str();
        if (!r.ok() || w <= 0.0f || h <= 0.0f || opacity <= 0.001f) return;
        auto it = images_.find(id);
        if (it == images_.end() || !it->second) return;
        ID2D1Bitmap* bitmap = it->second.Get();
        const D2D1_SIZE_F size = bitmap->GetSize();
        if (size.width <= 0.0f || size.height <= 0.0f) return;
        D2D1_RECT_F src = D2D1::RectF(0.0f, 0.0f, size.width, size.height);
        D2D1_RECT_F dst = D2D1::RectF(x, y, x + w, y + h);
        if (fit == 1u) {
            const float s = std::min(w / size.width, h / size.height);
            const float dw = size.width * s;
            const float dh = size.height * s;
            dst = D2D1::RectF(x + (w - dw) / 2.0f, y + (h - dh) / 2.0f, x + (w + dw) / 2.0f, y + (h + dh) / 2.0f);
        } else if (fit == 0u) {
            const float s = std::max(w / size.width, h / size.height);
            const float sw = std::min(size.width, w / s);
            const float sh = std::min(size.height, h / s);
            src = D2D1::RectF(
                (size.width - sw) / 2.0f, (size.height - sh) / 2.0f,
                (size.width + sw) / 2.0f, (size.height + sh) / 2.0f);
        }
        const float op = std::clamp(opacity, 0.0f, 1.0f);
        const float rx = std::clamp(radius, 0.0f, std::min(w, h) / 2.0f);
        if (rx <= 0.01f) {
            target_->DrawBitmap(bitmap, &dst, op, D2D1_BITMAP_INTERPOLATION_MODE_LINEAR, &src);
            return;
        }
        ComPtr<ID2D1RoundedRectangleGeometry> geometry;
        ComPtr<ID2D1Layer> layer;
        if (FAILED(factory_->CreateRoundedRectangleGeometry(
                       D2D1::RoundedRect(D2D1::RectF(x, y, x + w, y + h), rx, rx), &geometry)) ||
            !geometry || FAILED(target_->CreateLayer(nullptr, &layer)) || !layer) {
            target_->DrawBitmap(bitmap, &dst, op, D2D1_BITMAP_INTERPOLATION_MODE_LINEAR, &src);
            return;
        }
        const D2D1_LAYER_PARAMETERS params = D2D1::LayerParameters(
            D2D1::InfiniteRect(), geometry.Get(), D2D1_ANTIALIAS_MODE_PER_PRIMITIVE,
            D2D1::IdentityMatrix(), 1.0f, nullptr);
        target_->PushLayer(params, layer.Get());
        target_->DrawBitmap(bitmap, &dst, op, D2D1_BITMAP_INTERPOLATION_MODE_LINEAR, &src);
        target_->PopLayer();
    }

    void SetColor(uint32_t argb) {
        if (brush_ != nullptr) brush_->SetColor(ArgbToColor(argb));
    }

    IDWriteTextFormat* TextFormat(float font_size, int32_t weight, bool wrap, bool monospace = false) {
        if (dwrite_ == nullptr) return nullptr;
        const int clamped_weight = std::clamp(weight, 100, 999);
        const int size_key = static_cast<int>(font_size * 10.0f + 0.5f);
        const int key = (size_key * 2000) + clamped_weight + (wrap ? 1000000 : 0) + (monospace ? 5000000 : 0);
        auto it = formats_.find(key);
        if (it != formats_.end()) return it->second.Get();
        const DWRITE_FONT_WEIGHT dw_weight = static_cast<DWRITE_FONT_WEIGHT>(clamped_weight);
        ComPtr<IDWriteTextFormat> format;
        HRESULT hr = E_FAIL;
        if (monospace) {
            hr = dwrite_->CreateTextFormat(
                L"Consolas", nullptr, dw_weight, DWRITE_FONT_STYLE_NORMAL, DWRITE_FONT_STRETCH_NORMAL, font_size,
                L"zh-CN", &format);
            if (FAILED(hr) || !format) {
                hr = dwrite_->CreateTextFormat(
                    L"Courier New", nullptr, dw_weight, DWRITE_FONT_STYLE_NORMAL, DWRITE_FONT_STRETCH_NORMAL,
                    font_size, L"zh-CN", &format);
            }
        }
        if (FAILED(hr) || !format) {
            hr = dwrite_->CreateTextFormat(
                L"Microsoft YaHei UI", nullptr, dw_weight, DWRITE_FONT_STYLE_NORMAL, DWRITE_FONT_STRETCH_NORMAL,
                font_size, L"zh-CN", &format);
        }
        if (FAILED(hr) || !format) {
            hr = dwrite_->CreateTextFormat(
                L"Segoe UI", nullptr, dw_weight, DWRITE_FONT_STYLE_NORMAL, DWRITE_FONT_STRETCH_NORMAL, font_size,
                L"en-US", &format);
        }
        if (FAILED(hr) || !format) return nullptr;
        format->SetTextAlignment(DWRITE_TEXT_ALIGNMENT_LEADING);
        format->SetParagraphAlignment(DWRITE_PARAGRAPH_ALIGNMENT_NEAR);
        format->SetWordWrapping(wrap ? DWRITE_WORD_WRAPPING_WRAP : DWRITE_WORD_WRAPPING_NO_WRAP);
        formats_.emplace(key, format);
        return format.Get();
    }

    ComPtr<ID2D1Factory> factory_;
    ComPtr<IDWriteFactory> dwrite_;
    ComPtr<ID2D1HwndRenderTarget> target_;
    ComPtr<ID2D1SolidColorBrush> brush_;
    HWND hwnd_ = nullptr;
    UINT32 width_px_ = 0;
    UINT32 height_px_ = 0;
    float dpi_ = 96.0f;
    std::vector<D2D1_RECT_F> clip_stack_;
    std::unordered_map<int, ComPtr<IDWriteTextFormat>> formats_;
    std::unordered_map<std::string, ComPtr<ID2D1Bitmap>> images_;
};

struct DesktopEvent {
    uint32_t type = 0;
    float x = 0.0f;
    float y = 0.0f;
    int32_t button = 0;
    float wheel = 0.0f;
    uint32_t codepoint = 0;
    float width_dp = 0.0f;
    float height_dp = 0.0f;
    uint32_t file_count = 0;
    std::string files;
};

struct DesktopConfig {
    uint32_t width_dp = kDefaultWidthDp;
    uint32_t height_dp = kDefaultHeightDp;
    std::string title = "Keel";
};

struct Runtime {
    std::mutex mutex;
    std::condition_variable cv;
    bool create_done = false;
    int32_t create_result = KEEL_XR_DESKTOP_E_FAILED;
    std::thread thread;
    std::atomic<bool> running{false};
    HWND hwnd = nullptr;
    DWORD thread_id = 0;

    std::vector<uint8_t> pending_frame;
    uint32_t pending_revision = 0;
    bool has_pending_frame = false;
    bool has_accepted_revision = false;
    uint32_t accepted_revision = 0;

    std::deque<DesktopEvent> events;
    float width_dp = static_cast<float>(kDefaultWidthDp);
    float height_dp = static_cast<float>(kDefaultHeightDp);

    std::wstring pending_title;
    bool has_pending_title = false;
    int pending_visibility = -1;  // 1 = show, 0 = hide
    uint32_t pending_set_width = 0;
    uint32_t pending_set_height = 0;
    bool has_pending_size = false;
};

std::shared_ptr<Runtime> g_runtime;

std::shared_ptr<Runtime> AcquireRuntime() {
    std::lock_guard<std::mutex> lock(g_ptr_mutex);
    return g_runtime;
}

void PushEvent(const std::shared_ptr<Runtime>& rt, DesktopEvent event) {
    if (!rt) return;
    std::lock_guard<std::mutex> lock(rt->mutex);
    if (rt->events.size() >= kMaxQueuedEvents) {
        rt->events.pop_front();
    }
    rt->events.push_back(std::move(event));
}

struct WindowUi {
    std::shared_ptr<Runtime> rt;
    HWND hwnd = nullptr;
    DesktopRenderer renderer;
    std::vector<uint8_t> frame;
    bool has_frame = false;
    uint32_t frame_revision = 0;
    UINT width_px = 0;
    UINT height_px = 0;
    float dpi = 96.0f;
    bool has_emitted_resize = false;
    float emitted_width_dp = 0.0f;
    float emitted_height_dp = 0.0f;
    uint32_t pending_high_surrogate = 0;
    bool render_error_logged = false;

    float CurrentDpi() const {
        const UINT value = hwnd != nullptr ? GetDpiForWindow(hwnd) : 96;
        return value > 0 ? static_cast<float>(value) : 96.0f;
    }

    bool NormalizeClient(int client_x, int client_y, float& nx, float& ny) const {
        RECT rc = {};
        if (hwnd == nullptr || !GetClientRect(hwnd, &rc)) return false;
        const int w = rc.right - rc.left;
        const int h = rc.bottom - rc.top;
        if (w <= 0 || h <= 0) return false;
        nx = std::clamp(static_cast<float>(client_x) / static_cast<float>(w), 0.0f, 1.0f);
        ny = std::clamp(static_cast<float>(client_y) / static_cast<float>(h), 0.0f, 1.0f);
        return true;
    }

    void PushSimple(uint32_t type) {
        DesktopEvent event;
        event.type = type;
        PushEvent(rt, std::move(event));
    }

    void PushKey(uint32_t type, uint32_t codepoint) {
        DesktopEvent event;
        event.type = type;
        event.codepoint = codepoint;
        PushEvent(rt, std::move(event));
    }

    void PushPointer(uint32_t type, float nx, float ny, int32_t button) {
        DesktopEvent event;
        event.type = type;
        event.x = nx;
        event.y = ny;
        event.button = button;
        PushEvent(rt, std::move(event));
    }

    void HandleSize(UINT w, UINT h) {
        if (w == 0 || h == 0) return;
        width_px = w;
        height_px = h;
        float d = CurrentDpi();
        if (d <= 0.0f) d = 96.0f;
        dpi = d;
        renderer.Resize(w, h, d);
        const float wdp = static_cast<float>(w) * 96.0f / d;
        const float hdp = static_cast<float>(h) * 96.0f / d;
        if (rt) {
            std::lock_guard<std::mutex> lock(rt->mutex);
            rt->width_dp = wdp;
            rt->height_dp = hdp;
        }
        const bool changed = !has_emitted_resize || std::fabs(wdp - emitted_width_dp) > 0.01f ||
                             std::fabs(hdp - emitted_height_dp) > 0.01f;
        if (changed) {
            has_emitted_resize = true;
            emitted_width_dp = wdp;
            emitted_height_dp = hdp;
            DesktopEvent event;
            event.type = KEEL_XR_DESKTOP_EVENT_RESIZE;
            event.width_dp = wdp;
            event.height_dp = hdp;
            PushEvent(rt, std::move(event));
        }
        InvalidateRect(hwnd, nullptr, FALSE);
    }

    void HandleSync() {
        if (!rt || hwnd == nullptr) return;
        std::wstring title;
        bool has_title = false;
        int visibility = -1;
        uint32_t set_width = 0;
        uint32_t set_height = 0;
        bool has_size = false;
        {
            std::lock_guard<std::mutex> lock(rt->mutex);
            if (rt->has_pending_title) {
                title = rt->pending_title;
                has_title = true;
                rt->has_pending_title = false;
            }
            visibility = rt->pending_visibility;
            rt->pending_visibility = -1;
            if (rt->has_pending_size) {
                set_width = rt->pending_set_width;
                set_height = rt->pending_set_height;
                has_size = true;
                rt->has_pending_size = false;
            }
        }
        if (has_title) SetWindowTextW(hwnd, title.c_str());
        if (visibility == 1) {
            ShowWindow(hwnd, SW_SHOW);
            SetForegroundWindow(hwnd);
        } else if (visibility == 0) {
            ShowWindow(hwnd, SW_HIDE);
        }
        if (has_size && set_width > 0 && set_height > 0) {
            float d = CurrentDpi();
            if (d <= 0.0f) d = 96.0f;
            RECT wr = {};
            RECT cr = {};
            GetWindowRect(hwnd, &wr);
            GetClientRect(hwnd, &cr);
            const int frame_w = (wr.right - wr.left) - (cr.right - cr.left);
            const int frame_h = (wr.bottom - wr.top) - (cr.bottom - cr.top);
            const int client_w = static_cast<int>(std::lround(static_cast<double>(set_width) * d / 96.0));
            const int client_h = static_cast<int>(std::lround(static_cast<double>(set_height) * d / 96.0));
            SetWindowPos(hwnd, nullptr, 0, 0, client_w + frame_w, client_h + frame_h,
                         SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE);
        }
    }

    void HandleFrame() {
        if (!rt) return;
        bool changed = false;
        {
            std::lock_guard<std::mutex> lock(rt->mutex);
            if (rt->has_pending_frame) {
                if (!has_frame || rt->pending_revision > frame_revision) {
                    frame = std::move(rt->pending_frame);
                    frame_revision = rt->pending_revision;
                    has_frame = true;
                    changed = true;
                }
                rt->pending_frame.clear();
                rt->has_pending_frame = false;
            }
        }
        if (changed) InvalidateRect(hwnd, nullptr, FALSE);
    }

    void HandlePaint() {
        PAINTSTRUCT ps = {};
        HDC hdc = BeginPaint(hwnd, &ps);
        RECT rc = {};
        GetClientRect(hwnd, &rc);
        const UINT w = static_cast<UINT>(std::max<LONG>(1, rc.right - rc.left));
        const UINT h = static_cast<UINT>(std::max<LONG>(1, rc.bottom - rc.top));
        if (w != width_px || h != height_px) {
            width_px = w;
            height_px = h;
        }
        float d = CurrentDpi();
        if (d <= 0.0f) d = 96.0f;
        dpi = d;
        std::string error;
        if (renderer.Ensure(hwnd, w, h, d, error)) {
            const uint8_t* data = has_frame && !frame.empty() ? frame.data() : nullptr;
            const size_t size = has_frame ? frame.size() : 0;
            std::string render_error;
            if (!renderer.Render(data, size, render_error)) {
                if (!render_error_logged && !render_error.empty()) {
                    render_error_logged = true;
                    SetError(render_error);
                }
            } else {
                render_error_logged = false;
            }
        } else {
            FillRect(hdc, &rc, static_cast<HBRUSH>(GetStockObject(WHITE_BRUSH)));
            if (!render_error_logged && !error.empty()) {
                render_error_logged = true;
                SetError(error);
            }
        }
        EndPaint(hwnd, &ps);
    }
};

LRESULT CALLBACK WndProc(HWND hwnd, UINT msg, WPARAM wParam, LPARAM lParam) {
    if (msg == WM_NCCREATE) {
        auto* create = reinterpret_cast<CREATESTRUCTW*>(lParam);
        auto* ui = static_cast<WindowUi*>(create->lpCreateParams);
        if (ui != nullptr) {
            ui->hwnd = hwnd;
            SetWindowLongPtrW(hwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(ui));
        }
        return TRUE;
    }
    auto* ui = reinterpret_cast<WindowUi*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
    if (ui == nullptr) return DefWindowProcW(hwnd, msg, wParam, lParam);

    switch (msg) {
        case WM_SIZE:
            ui->HandleSize(LOWORD(lParam), HIWORD(lParam));
            return 0;
        case WM_DPICHANGED: {
            const RECT* suggested = reinterpret_cast<const RECT*>(lParam);
            if (suggested != nullptr) {
                SetWindowPos(hwnd, nullptr, suggested->left, suggested->top, suggested->right - suggested->left,
                             suggested->bottom - suggested->top, SWP_NOZORDER | SWP_NOACTIVATE);
            }
            ui->dpi = ui->CurrentDpi();
            ui->renderer.Resize(ui->width_px, ui->height_px, ui->dpi);
            InvalidateRect(hwnd, nullptr, FALSE);
            return 0;
        }
        case WM_ERASEBKGND:
            return 1;
        case WM_PAINT:
            ui->HandlePaint();
            return 0;
        case kMsgSync:
            ui->HandleSync();
            return 0;
        case kMsgFrame:
            ui->HandleFrame();
            return 0;
        case WM_MOUSEMOVE: {
            float nx = 0.0f;
            float ny = 0.0f;
            if (ui->NormalizeClient(GET_X_LPARAM(lParam), GET_Y_LPARAM(lParam), nx, ny)) {
                ui->PushPointer(KEEL_XR_DESKTOP_EVENT_POINTER_MOVE, nx, ny, 0);
            }
            return 0;
        }
        case WM_LBUTTONDOWN:
        case WM_RBUTTONDOWN:
        case WM_MBUTTONDOWN: {
            SetFocus(hwnd);
            SetCapture(hwnd);
            float nx = 0.0f;
            float ny = 0.0f;
            if (ui->NormalizeClient(GET_X_LPARAM(lParam), GET_Y_LPARAM(lParam), nx, ny)) {
                const int32_t button = msg == WM_LBUTTONDOWN ? 0 : (msg == WM_RBUTTONDOWN ? 1 : 2);
                ui->PushPointer(KEEL_XR_DESKTOP_EVENT_POINTER_DOWN, nx, ny, button);
            }
            return 0;
        }
        case WM_LBUTTONUP:
        case WM_RBUTTONUP:
        case WM_MBUTTONUP: {
            if (GetCapture() == hwnd) ReleaseCapture();
            float nx = 0.0f;
            float ny = 0.0f;
            if (ui->NormalizeClient(GET_X_LPARAM(lParam), GET_Y_LPARAM(lParam), nx, ny)) {
                const int32_t button = msg == WM_LBUTTONUP ? 0 : (msg == WM_RBUTTONUP ? 1 : 2);
                ui->PushPointer(KEEL_XR_DESKTOP_EVENT_POINTER_UP, nx, ny, button);
            }
            return 0;
        }
        case WM_MOUSEWHEEL: {
            POINT pt = {GET_X_LPARAM(lParam), GET_Y_LPARAM(lParam)};
            ScreenToClient(hwnd, &pt);
            float nx = 0.0f;
            float ny = 0.0f;
            if (ui->NormalizeClient(pt.x, pt.y, nx, ny)) {
                const int delta = GET_WHEEL_DELTA_WPARAM(wParam);
                DesktopEvent event;
                event.type = KEEL_XR_DESKTOP_EVENT_WHEEL;
                event.x = nx;
                event.y = ny;
                // Windows 向前滚为正；keel-xr 输入约定正数向下滚动，故取反并按每格 1.0 归一。
                event.wheel = -static_cast<float>(delta) / static_cast<float>(WHEEL_DELTA);
                PushEvent(ui->rt, std::move(event));
            }
            return 0;
        }
        case WM_KEYDOWN: {
            if (wParam == VK_BACK) {
                ui->PushKey(KEEL_XR_DESKTOP_EVENT_KEY_BACKSPACE, 0);
                return 0;
            }
            if (wParam == VK_RETURN) {
                ui->PushKey(KEEL_XR_DESKTOP_EVENT_KEY_ENTER, 0);
                return 0;
            }
            if (wParam == VK_ESCAPE) {
                ui->PushKey(KEEL_XR_DESKTOP_EVENT_KEY_ESC, 0);
                return 0;
            }
            if (wParam == VK_DELETE) {
                ui->PushKey(KEEL_XR_DESKTOP_EVENT_KEY_DELETE, 0);
                return 0;
            }
            if (wParam == VK_LEFT) {
                ui->PushKey(KEEL_XR_DESKTOP_EVENT_KEY_LEFT, 0);
                return 0;
            }
            if (wParam == VK_RIGHT) {
                ui->PushKey(KEEL_XR_DESKTOP_EVENT_KEY_RIGHT, 0);
                return 0;
            }
            if (wParam == VK_UP) {
                ui->PushKey(KEEL_XR_DESKTOP_EVENT_KEY_UP, 0);
                return 0;
            }
            if (wParam == VK_DOWN) {
                ui->PushKey(KEEL_XR_DESKTOP_EVENT_KEY_DOWN, 0);
                return 0;
            }
            if (wParam == VK_HOME) {
                ui->PushKey(KEEL_XR_DESKTOP_EVENT_KEY_HOME, 0);
                return 0;
            }
            if (wParam == VK_END) {
                ui->PushKey(KEEL_XR_DESKTOP_EVENT_KEY_END, 0);
                return 0;
            }
            break;
        }
        case WM_CHAR: {
            const uint32_t cp = static_cast<uint32_t>(wParam);
            if (cp < 32u || cp == 127u) return 0;
            if (cp >= 0xD800u && cp <= 0xDBFFu) {
                ui->pending_high_surrogate = cp;
                return 0;
            }
            if (cp >= 0xDC00u && cp <= 0xDFFFu) {
                if (ui->pending_high_surrogate != 0u) {
                    const uint32_t combined =
                        0x10000u + ((ui->pending_high_surrogate - 0xD800u) << 10) + (cp - 0xDC00u);
                    ui->pending_high_surrogate = 0u;
                    ui->PushKey(KEEL_XR_DESKTOP_EVENT_KEY_CHAR, combined);
                }
                return 0;
            }
            if (ui->pending_high_surrogate != 0u) {
                const uint32_t high = ui->pending_high_surrogate;
                ui->pending_high_surrogate = 0u;
                ui->PushKey(KEEL_XR_DESKTOP_EVENT_KEY_CHAR, high);
            }
            ui->PushKey(KEEL_XR_DESKTOP_EVENT_KEY_CHAR, cp);
            return 0;
        }
        case WM_DROPFILES: {
            auto drop = reinterpret_cast<HDROP>(wParam);
            const UINT count = DragQueryFileW(drop, 0xFFFFFFFFu, nullptr, 0);
            DesktopEvent event;
            event.type = KEEL_XR_DESKTOP_EVENT_FILE_DROP;
            constexpr size_t capacity = KEEL_XR_DESKTOP_FILES_BUFFER_BYTES;
            for (UINT i = 0; i < count; ++i) {
                const UINT len = DragQueryFileW(drop, i, nullptr, 0);
                if (len == 0) continue;
                std::wstring wide(static_cast<size_t>(len) + 1, L'\0');
                const UINT copied = DragQueryFileW(drop, i, wide.data(), len + 1);
                if (copied == 0) continue;
                wide.resize(copied);
                const std::string utf8 = WideToUtf8(wide.c_str(), static_cast<int>(wide.size()));
                if (utf8.empty()) continue;
                if (event.files.size() + utf8.size() + 1 > capacity - 1) break;
                event.files.append(utf8);
                event.files.push_back('\0');
                event.file_count += 1;
            }
            DragFinish(drop);
            PushEvent(ui->rt, std::move(event));
            return 0;
        }
        case WM_SETFOCUS:
            ui->PushSimple(KEEL_XR_DESKTOP_EVENT_FOCUS);
            return 0;
        case WM_KILLFOCUS:
            ui->PushSimple(KEEL_XR_DESKTOP_EVENT_BLUR);
            return 0;
        case WM_CLOSE:
            // 只隐藏窗口并产生 CLOSE 事件；真正销毁由 keel_xr_desktop_stop/destroy 触发。
            ui->PushSimple(KEEL_XR_DESKTOP_EVENT_CLOSE);
            ShowWindow(hwnd, SW_HIDE);
            return 0;
        case WM_DESTROY:
            PostQuitMessage(0);
            return 0;
        default:
            break;
    }
    return DefWindowProcW(hwnd, msg, wParam, lParam);
}

void FinishCreate(const std::shared_ptr<Runtime>& rt, int32_t result) {
    {
        std::lock_guard<std::mutex> lock(rt->mutex);
        rt->create_result = result;
        rt->create_done = true;
    }
    rt->cv.notify_all();
}

void ThreadMain(std::shared_ptr<Runtime> rt, DesktopConfig config) {
    // 每显示器 V2 DPI：窗口像素尺寸与逻辑 dp 通过 GetDpiForWindow 换算。
    SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    const HINSTANCE instance = ModuleHandle();
    WNDCLASSEXW wc = {};
    wc.cbSize = sizeof(wc);
    wc.style = CS_HREDRAW | CS_VREDRAW | CS_DBLCLKS;
    wc.lpfnWndProc = WndProc;
    wc.hInstance = instance;
    wc.hCursor = LoadCursorW(nullptr, IDC_ARROW);
    wc.hbrBackground = nullptr;
    wc.lpszClassName = kWindowClass;
    const ATOM atom = RegisterClassExW(&wc);
    if (atom == 0 && GetLastError() != ERROR_CLASS_ALREADY_EXISTS) {
        SetErrorCode("注册桌面窗口类失败", GetLastError());
        rt->running.store(false);
        FinishCreate(rt, KEEL_XR_DESKTOP_E_WINDOW);
        return;
    }

    WindowUi ui;
    ui.rt = rt;
    float scale = static_cast<float>(GetDpiForSystem()) / 96.0f;
    if (scale <= 0.0f) scale = 1.0f;
    const int client_w = static_cast<int>(std::lround(static_cast<double>(config.width_dp) * scale));
    const int client_h = static_cast<int>(std::lround(static_cast<double>(config.height_dp) * scale));
    const DWORD style = WS_OVERLAPPEDWINDOW | WS_CLIPCHILDREN;
    RECT rect = {0, 0, std::max(1, client_w), std::max(1, client_h)};
    AdjustWindowRectEx(&rect, style, FALSE, 0);
    const int win_w = rect.right - rect.left;
    const int win_h = rect.bottom - rect.top;
    const int screen_w = GetSystemMetrics(SM_CXSCREEN);
    const int screen_h = GetSystemMetrics(SM_CYSCREEN);
    const int x = std::max(0, (screen_w - win_w) / 2);
    const int y = std::max(0, (screen_h - win_h) / 2);
    const std::wstring title = Utf8ToWide(config.title.empty() ? std::string("Keel") : config.title);
    HWND hwnd = CreateWindowExW(0, kWindowClass, title.c_str(), style, x, y, win_w, win_h, nullptr, nullptr, instance,
                                &ui);
    if (hwnd == nullptr) {
        SetErrorCode("创建桌面窗口失败", GetLastError());
        rt->running.store(false);
        FinishCreate(rt, KEEL_XR_DESKTOP_E_WINDOW);
        return;
    }
    ui.hwnd = hwnd;
    {
        std::lock_guard<std::mutex> lock(rt->mutex);
        rt->hwnd = hwnd;
        rt->thread_id = GetCurrentThreadId();
    }
    DragAcceptFiles(hwnd, TRUE);
    ShowWindow(hwnd, SW_SHOW);
    UpdateWindow(hwnd);
    FinishCreate(rt, KEEL_XR_DESKTOP_OK);

    MSG msg = {};
    while (GetMessageW(&msg, nullptr, 0, 0) > 0) {
        if (msg.message == kMsgStop) {
            if (ui.hwnd != nullptr) DestroyWindow(ui.hwnd);
            continue;
        }
        TranslateMessage(&msg);
        DispatchMessageW(&msg);
    }
    rt->running.store(false);
    {
        std::lock_guard<std::mutex> lock(rt->mutex);
        rt->hwnd = nullptr;
    }
    ui.hwnd = nullptr;
    ui.renderer.Release();
}

bool OpenClipboardWithRetry(HWND hwnd) {
    for (int i = 0; i < 10; ++i) {
        if (OpenClipboard(hwnd)) return true;
        Sleep(5);
    }
    return false;
}

bool ReadClipboardUtf8(std::string& text, std::string& error) {
    text.clear();
    if (!OpenClipboardWithRetry(nullptr)) {
        error = "打开剪贴板失败";
        return false;
    }
    HANDLE handle = GetClipboardData(CF_UNICODETEXT);
    if (handle != nullptr) {
        const auto* wide = static_cast<const wchar_t*>(GlobalLock(handle));
        if (wide != nullptr) {
            const int len = static_cast<int>(wcslen(wide));
            text = WideToUtf8(wide, len);
            GlobalUnlock(handle);
        }
    }
    CloseClipboard();
    return true;
}

bool WriteClipboardUtf8(const std::string& text, std::string& error) {
    const std::wstring wide = Utf8ToWide(text);
    if (!OpenClipboardWithRetry(nullptr)) {
        error = "打开剪贴板失败";
        return false;
    }
    EmptyClipboard();
    const size_t bytes = (wide.size() + 1) * sizeof(wchar_t);
    HGLOBAL memory = GlobalAlloc(GMEM_MOVEABLE, bytes);
    if (memory == nullptr) {
        CloseClipboard();
        error = "分配剪贴板内存失败";
        return false;
    }
    void* dst = GlobalLock(memory);
    if (dst != nullptr) {
        std::memcpy(dst, wide.c_str(), bytes);
        GlobalUnlock(memory);
    }
    if (SetClipboardData(CF_UNICODETEXT, memory) == nullptr) {
        GlobalFree(memory);
        CloseClipboard();
        error = "写入剪贴板失败";
        return false;
    }
    CloseClipboard();
    return true;
}

int32_t StopInternal() {
    std::shared_ptr<Runtime> rt;
    {
        std::lock_guard<std::mutex> lock(g_ptr_mutex);
        rt = g_runtime;
        g_runtime.reset();
    }
    if (!rt) return KEEL_XR_DESKTOP_OK;
    rt->running.store(false);
    DWORD thread_id = 0;
    HWND hwnd = nullptr;
    {
        std::lock_guard<std::mutex> lock(rt->mutex);
        thread_id = rt->thread_id;
        hwnd = rt->hwnd;
    }
    if (thread_id != 0) {
        if (!PostThreadMessageW(thread_id, kMsgStop, 0, 0) && hwnd != nullptr) {
            PostMessageW(hwnd, kMsgStop, 0, 0);
        }
    } else if (hwnd != nullptr) {
        PostMessageW(hwnd, kMsgStop, 0, 0);
    }
    if (rt->thread.joinable()) rt->thread.join();
    return KEEL_XR_DESKTOP_OK;
}

}  // namespace

extern "C" {

uint32_t keel_xr_desktop_abi_version(void) { return KEEL_XR_DESKTOP_ABI_VERSION; }

int32_t keel_xr_desktop_start(const keel_xr_desktop_config* config) {
    std::lock_guard<std::mutex> lifecycle(g_lifecycle_mutex);
    {
        std::lock_guard<std::mutex> lock(g_ptr_mutex);
        if (g_runtime && g_runtime->running.load()) return KEEL_XR_DESKTOP_E_STATE;
    }
    DesktopConfig cfg;
    if (config != nullptr) {
        if (config->abi_version != 0 && config->abi_version != KEEL_XR_DESKTOP_ABI_VERSION) {
            SetError("keel_xr_desktop_config.abi_version 不匹配");
            return KEEL_XR_DESKTOP_E_INVALID_ARG;
        }
        if (config->width_dp > 0) cfg.width_dp = config->width_dp;
        if (config->height_dp > 0) cfg.height_dp = config->height_dp;
        const std::string title = CopyField(config->title, sizeof(config->title));
        if (!title.empty()) cfg.title = title;
    }
    auto rt = std::make_shared<Runtime>();
    rt->width_dp = static_cast<float>(cfg.width_dp);
    rt->height_dp = static_cast<float>(cfg.height_dp);
    rt->running.store(true);
    rt->thread = std::thread(ThreadMain, rt, cfg);
    {
        std::unique_lock<std::mutex> lock(rt->mutex);
        rt->cv.wait(lock, [&rt] { return rt->create_done; });
    }
    if (rt->create_result != KEEL_XR_DESKTOP_OK) {
        if (rt->thread.joinable()) rt->thread.join();
        return rt->create_result;
    }
    {
        std::lock_guard<std::mutex> lock(g_ptr_mutex);
        g_runtime = rt;
    }
    return KEEL_XR_DESKTOP_OK;
}

int32_t keel_xr_desktop_stop(void) {
    std::lock_guard<std::mutex> lifecycle(g_lifecycle_mutex);
    return StopInternal();
}

int32_t keel_xr_desktop_destroy(void) {
    std::lock_guard<std::mutex> lifecycle(g_lifecycle_mutex);
    return StopInternal();
}

int32_t keel_xr_desktop_is_running(void) {
    auto rt = AcquireRuntime();
    return (rt && rt->running.load()) ? 1 : 0;
}

int32_t keel_xr_desktop_show(void) {
    auto rt = AcquireRuntime();
    if (!rt) return KEEL_XR_DESKTOP_E_NOT_RUNNING;
    HWND hwnd = nullptr;
    {
        std::lock_guard<std::mutex> lock(rt->mutex);
        rt->pending_visibility = 1;
        hwnd = rt->hwnd;
    }
    if (hwnd == nullptr) return KEEL_XR_DESKTOP_E_NOT_RUNNING;
    PostMessageW(hwnd, kMsgSync, 0, 0);
    return KEEL_XR_DESKTOP_OK;
}

int32_t keel_xr_desktop_hide(void) {
    auto rt = AcquireRuntime();
    if (!rt) return KEEL_XR_DESKTOP_E_NOT_RUNNING;
    HWND hwnd = nullptr;
    {
        std::lock_guard<std::mutex> lock(rt->mutex);
        rt->pending_visibility = 0;
        hwnd = rt->hwnd;
    }
    if (hwnd == nullptr) return KEEL_XR_DESKTOP_E_NOT_RUNNING;
    PostMessageW(hwnd, kMsgSync, 0, 0);
    return KEEL_XR_DESKTOP_OK;
}

int32_t keel_xr_desktop_set_title(const char* title_utf8) {
    auto rt = AcquireRuntime();
    if (!rt) return KEEL_XR_DESKTOP_E_NOT_RUNNING;
    if (title_utf8 == nullptr) return KEEL_XR_DESKTOP_E_INVALID_ARG;
    HWND hwnd = nullptr;
    {
        std::lock_guard<std::mutex> lock(rt->mutex);
        rt->pending_title = Utf8ToWide(title_utf8);
        rt->has_pending_title = true;
        hwnd = rt->hwnd;
    }
    if (hwnd == nullptr) return KEEL_XR_DESKTOP_E_NOT_RUNNING;
    PostMessageW(hwnd, kMsgSync, 0, 0);
    return KEEL_XR_DESKTOP_OK;
}

int32_t keel_xr_desktop_set_size(uint32_t width_dp, uint32_t height_dp) {
    auto rt = AcquireRuntime();
    if (!rt) return KEEL_XR_DESKTOP_E_NOT_RUNNING;
    if (width_dp == 0 || height_dp == 0) return KEEL_XR_DESKTOP_E_INVALID_ARG;
    HWND hwnd = nullptr;
    {
        std::lock_guard<std::mutex> lock(rt->mutex);
        rt->pending_set_width = width_dp;
        rt->pending_set_height = height_dp;
        rt->has_pending_size = true;
        hwnd = rt->hwnd;
    }
    if (hwnd == nullptr) return KEEL_XR_DESKTOP_E_NOT_RUNNING;
    PostMessageW(hwnd, kMsgSync, 0, 0);
    return KEEL_XR_DESKTOP_OK;
}

int32_t keel_xr_desktop_submit_frame(const uint8_t* data, uint32_t length, uint32_t revision) {
    auto rt = AcquireRuntime();
    if (!rt) return KEEL_XR_DESKTOP_E_NOT_RUNNING;
    if (data == nullptr || length == 0) return KEEL_XR_DESKTOP_E_INVALID_ARG;
    std::lock_guard<std::mutex> lock(rt->mutex);
    if (rt->has_accepted_revision && revision <= rt->accepted_revision) return KEEL_XR_DESKTOP_OK;
    rt->accepted_revision = revision;
    rt->has_accepted_revision = true;
    rt->pending_frame.assign(data, data + length);
    rt->pending_revision = revision;
    rt->has_pending_frame = true;
    HWND hwnd = rt->hwnd;
    if (hwnd == nullptr) return KEEL_XR_DESKTOP_E_NOT_RUNNING;
    PostMessageW(hwnd, kMsgFrame, 0, 0);
    return KEEL_XR_DESKTOP_OK;
}

int32_t keel_xr_desktop_get_size(float* out_width_dp, float* out_height_dp) {
    auto rt = AcquireRuntime();
    if (!rt) return KEEL_XR_DESKTOP_E_NOT_RUNNING;
    std::lock_guard<std::mutex> lock(rt->mutex);
    if (out_width_dp != nullptr) *out_width_dp = rt->width_dp;
    if (out_height_dp != nullptr) *out_height_dp = rt->height_dp;
    return KEEL_XR_DESKTOP_OK;
}

int32_t keel_xr_desktop_poll_event(keel_xr_desktop_event* out) {
    if (out == nullptr) return KEEL_XR_DESKTOP_E_INVALID_ARG;
    auto rt = AcquireRuntime();
    if (!rt) return KEEL_XR_DESKTOP_E_NOT_RUNNING;
    DesktopEvent event;
    {
        std::lock_guard<std::mutex> lock(rt->mutex);
        if (rt->events.empty()) return 0;
        event = std::move(rt->events.front());
        rt->events.pop_front();
    }
    std::memset(out, 0, sizeof(*out));
    out->type = event.type;
    out->x = event.x;
    out->y = event.y;
    out->button = event.button;
    out->wheel = event.wheel;
    out->codepoint = event.codepoint;
    out->width_dp = event.width_dp;
    out->height_dp = event.height_dp;
    out->file_count = event.file_count;
    size_t copy_bytes = std::min(event.files.size(), static_cast<size_t>(KEEL_XR_DESKTOP_FILES_BUFFER_BYTES - 1));
    if (copy_bytes > 0) {
        std::memcpy(out->files_utf8, event.files.data(), copy_bytes);
        out->files_utf8[copy_bytes] = '\0';
        out->files_length = static_cast<uint32_t>(copy_bytes);
    } else {
        out->files_length = 0;
    }
    return 1;
}

int32_t keel_xr_desktop_clipboard_get(char* buffer, uint32_t capacity, uint32_t* out_required) {
    std::string text;
    std::string error;
    if (!ReadClipboardUtf8(text, error)) {
        SetError(error);
        return KEEL_XR_DESKTOP_E_FAILED;
    }
    const uint64_t required = static_cast<uint64_t>(text.size()) + 1;
    if (out_required != nullptr) *out_required = static_cast<uint32_t>(required);
    if (buffer == nullptr || capacity < required) return KEEL_XR_DESKTOP_E_BUFFER_TOO_SMALL;
    if (!text.empty()) std::memcpy(buffer, text.data(), text.size());
    buffer[text.size()] = '\0';
    return KEEL_XR_DESKTOP_OK;
}

int32_t keel_xr_desktop_clipboard_set(const char* text_utf8) {
    if (text_utf8 == nullptr) return KEEL_XR_DESKTOP_E_INVALID_ARG;
    std::string error;
    if (!WriteClipboardUtf8(std::string(text_utf8), error)) {
        SetError(error);
        return KEEL_XR_DESKTOP_E_FAILED;
    }
    return KEEL_XR_DESKTOP_OK;
}

int32_t keel_xr_desktop_open_url(const char* url_utf8) {
    if (url_utf8 == nullptr) return KEEL_XR_DESKTOP_E_INVALID_ARG;
    std::string url(url_utf8);
    const size_t start = url.find_first_not_of(" \t\r\n");
    const size_t end = url.find_last_not_of(" \t\r\n");
    if (start == std::string::npos || end == std::string::npos) {
        SetError("链接为空");
        return KEEL_XR_DESKTOP_E_INVALID_ARG;
    }
    url = url.substr(start, end - start + 1);
    std::string lower = url;
    std::transform(lower.begin(), lower.end(), lower.begin(),
                   [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
    if (lower.rfind("http://", 0) != 0 && lower.rfind("https://", 0) != 0) {
        SetError("仅支持 http/https 链接");
        return KEEL_XR_DESKTOP_E_INVALID_ARG;
    }
    const std::wstring wide = Utf8ToWide(url);
    if (wide.empty()) return KEEL_XR_DESKTOP_E_INVALID_ARG;
    const HINSTANCE result = ShellExecuteW(nullptr, L"open", wide.c_str(), nullptr, nullptr, SW_SHOWNORMAL);
    if (reinterpret_cast<INT_PTR>(result) <= 32) {
        SetError("打开外部链接失败");
        return KEEL_XR_DESKTOP_E_FAILED;
    }
    return KEEL_XR_DESKTOP_OK;
}

const char* keel_xr_desktop_last_error(void) {
    static thread_local std::string cache;
    {
        std::lock_guard<std::mutex> lock(g_error_mutex);
        cache = g_last_error;
    }
    return cache.c_str();
}

}  // extern "C"
