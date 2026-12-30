// DisplayList 执行层：D3D11 + Direct2D + DirectWrite 渲染，OpenVR Overlay 提交与输入事件泵。
#include "keel_xr_ui.h"

#include "action_priority.h"
#include "keel_xr_openvr.h"

#include <openvr.h>
#include <windows.h>

#include <d2d1_1.h>
#include <d2d1effects.h>
#include <d3d11.h>
#include <dxgi.h>
#include <dwrite.h>
#include <wrl/client.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstdio>
#include <cstring>
#include <deque>
#include <fstream>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

using Microsoft::WRL::ComPtr;

namespace {

// 默认 2:1 逻辑窗口：单目与双目 SBS（每眼 2:1）切换时窗口比例一致
constexpr uint32_t kDefaultWidth = 1200;
constexpr uint32_t kDefaultHeight = 600;
constexpr int kMaxEvents = 256;

// 系统轮盘：沿用 vrc-panel 的摆放与左手位移选择模型
constexpr const char* kWheelOverlayKey = "keel-xr.system.wheel";
constexpr float kWheelForwardMeters = 0.62f;
constexpr float kWheelUpOffsetMeters = -0.02f;
constexpr float kWheelMaxRadiusMeters = 0.15f;
constexpr float kWheelInnerEdgePx = 215.0f;
constexpr float kWheelOuterStartPx = 255.0f;
constexpr float kWheelCursorMaxPx = 336.0f;
constexpr float kWheelBoundaryStrength = 8.0f;
constexpr float kWheelSelectEnterPx = 165.0f;
constexpr float kWheelLayoutCenterPx = 384.0f;
// vrc-panel 逻辑盘面 768 与系统轮盘表面 768dp 一致
constexpr float kWheelSurfaceScale = 1.0f;
constexpr float kWheelSurfaceSize = 768.0f;
constexpr float kWheelSurfaceCenter = 384.0f;

// 圆柱面移动拖拽：右摇杆前推变远、后拉变近，半径/高度与窗口设置范围一致
constexpr float kMoveStickDeadzone = 0.15f;
constexpr float kMoveStickRadiusSpeed = 1.0f;
constexpr float kMoveMinRadiusMeters = 0.5f;
constexpr float kMoveMaxRadiusMeters = 5.0f;
constexpr float kMoveMinHeightMeters = 0.3f;
constexpr float kMoveMaxHeightMeters = 3.0f;

std::wstring Utf8ToWide(const std::string& text) {
    if (text.empty()) return {};
    const int length = MultiByteToWideChar(CP_UTF8, 0, text.data(), static_cast<int>(text.size()), nullptr, 0);
    if (length <= 0) return {};
    std::wstring result(static_cast<size_t>(length), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, text.data(), static_cast<int>(text.size()), result.data(), length);
    return result;
}

/** 把键盘事件里的 UTF-8 字节串（cNewInput，最多 7 字节 + null）解码成码点；非法字节跳过。 */
void AppendUtf8Codepoints(const char* text, std::vector<uint32_t>& out) {
    if (text == nullptr) return;
    const auto* bytes = reinterpret_cast<const uint8_t*>(text);
    size_t i = 0;
    while (i < 7 && bytes[i] != 0) {
        const uint8_t c = bytes[i];
        uint32_t code = 0;
        size_t extra = 0;
        if (c < 0x80) {
            code = c;
        } else if ((c & 0xE0) == 0xC0) {
            code = c & 0x1F;
            extra = 1;
        } else if ((c & 0xF0) == 0xE0) {
            code = c & 0x0F;
            extra = 2;
        } else if ((c & 0xF8) == 0xF0) {
            code = c & 0x07;
            extra = 3;
        } else {
            ++i;
            continue;
        }
        bool valid = i + extra < 7;
        for (size_t k = 1; valid && k <= extra; ++k) {
            const uint8_t next = bytes[i + k];
            if ((next & 0xC0) != 0x80) valid = false;
            else code = (code << 6) | (next & 0x3F);
        }
        if (valid) out.push_back(code);
        i += extra + 1;
    }
}

std::string CopyField(const char* value, size_t capacity) {
    if (value == nullptr || capacity == 0) return {};
    return std::string(value, strnlen(value, capacity));
}

uint32_t ClampByte(int value) { return static_cast<uint32_t>(std::clamp(value, 0, 255)); }

D2D1_COLOR_F ArgbToColor(uint32_t argb) {
    const float a = static_cast<float>((argb >> 24) & 0xFF) / 255.0f;
    const float r = static_cast<float>((argb >> 16) & 0xFF) / 255.0f;
    const float g = static_cast<float>((argb >> 8) & 0xFF) / 255.0f;
    const float b = static_cast<float>(argb & 0xFF) / 255.0f;
    return D2D1::ColorF(r, g, b, a);
}

uint32_t WithAlpha(uint32_t argb, float alpha) {
    const int a = static_cast<int>(std::clamp(alpha, 0.0f, 1.0f) * 255.0f + 0.5f);
    return (ClampByte(a) << 24) | (argb & 0x00FFFFFFu);
}

bool HasColor(uint32_t argb) { return ((argb >> 24) & 0xFF) != 0; }

/** KXDL 二进制读取器，任一越界即失败。 */
class Reader {
public:
    Reader(const uint8_t* data, size_t size) : data_(data), size_(size) {}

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
        if (!ok_ || length > 1u << 20 || pos_ + length > size_) {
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

/** Direct2D 离屏渲染目标；纹理带 Mip 链并在每次提交前 GenerateMips。 */
class D2dSurface {
public:
    /**
     * width/height 为逻辑尺寸（dp）；scale = dpi × LOD 倍率，决定栅格像素与 D2D DPI；
     * stereo=true 时纹理宽加倍（左右眼各半，SBS 平行）。
     */
    bool Init(uint32_t width_dp, uint32_t height_dp, float scale, bool stereo, std::string& error) {
        width_ = std::max(1u, width_dp);
        height_ = std::max(1u, height_dp);
        stereo_ = stereo;
        scale_ = std::clamp(scale, 0.05f, 8.0f);
        per_eye_width_ = std::max(1u, static_cast<uint32_t>(std::lround(width_ * scale_)));
        per_eye_height_ = std::max(1u, static_cast<uint32_t>(std::lround(height_ * scale_)));
        texture_width_ = stereo_ ? per_eye_width_ * 2 : per_eye_width_;
        D3D_FEATURE_LEVEL levels[] = {D3D_FEATURE_LEVEL_11_1, D3D_FEATURE_LEVEL_11_0};
        HRESULT hr = D3D11CreateDevice(
            nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr, D3D11_CREATE_DEVICE_BGRA_SUPPORT, levels,
            static_cast<UINT>(std::size(levels)), D3D11_SDK_VERSION, &device_, nullptr, &d3d_ctx_);
        if (FAILED(hr) || device_ == nullptr || d3d_ctx_ == nullptr) {
            error = "创建 D3D11 设备失败";
            return false;
        }

        D2D1_FACTORY_OPTIONS options = {};
        hr = D2D1CreateFactory(D2D1_FACTORY_TYPE_SINGLE_THREADED, __uuidof(ID2D1Factory1), &options, &d2d_factory_);
        if (FAILED(hr) || d2d_factory_ == nullptr) {
            error = "创建 Direct2D 工厂失败";
            return false;
        }
        ComPtr<IDXGIDevice> dxgi_device;
        hr = device_.As(&dxgi_device);
        if (FAILED(hr)) {
            error = "获取 DXGI 设备失败";
            return false;
        }
        hr = d2d_factory_->CreateDevice(dxgi_device.Get(), &d2d_device_);
        if (FAILED(hr) || d2d_device_ == nullptr) {
            error = "创建 Direct2D 设备失败";
            return false;
        }
        hr = d2d_device_->CreateDeviceContext(D2D1_DEVICE_CONTEXT_OPTIONS_NONE, &d2d_ctx_);
        if (FAILED(hr) || d2d_ctx_ == nullptr) {
            error = "创建 Direct2D 上下文失败";
            return false;
        }
        hr = d2d_ctx_->CreateSolidColorBrush(D2D1::ColorF(D2D1::ColorF::Black), &solid_);
        if (FAILED(hr)) {
            error = "创建画刷失败";
            return false;
        }
        hr = DWriteCreateFactory(DWRITE_FACTORY_TYPE_SHARED, __uuidof(IDWriteFactory), &dwrite_);
        if (FAILED(hr) || dwrite_ == nullptr) {
            error = "创建 DirectWrite 工厂失败";
            return false;
        }
        return CreateTargets(error);
    }

    /** DPI / LOD / 逻辑尺寸变化时只重建纹理与位图目标，不重建设备。 */
    bool Resize(uint32_t width_dp, uint32_t height_dp, float scale, std::string& error) {
        const uint32_t w = std::max(1u, width_dp);
        const uint32_t h = std::max(1u, height_dp);
        const float s = std::clamp(scale, 0.05f, 8.0f);
        if (w == width_ && h == height_ && std::fabs(s - scale_) < 1e-4f && target_ != nullptr) return true;
        width_ = w;
        height_ = h;
        scale_ = s;
        per_eye_width_ = std::max(1u, static_cast<uint32_t>(std::lround(width_ * scale_)));
        per_eye_height_ = std::max(1u, static_cast<uint32_t>(std::lround(height_ * scale_)));
        texture_width_ = stereo_ ? per_eye_width_ * 2 : per_eye_width_;
        if (d2d_ctx_ != nullptr) d2d_ctx_->SetTarget(nullptr);
        clip_stack_.clear();
        images_.clear();
        target_.Reset();
        shadow_bitmap_.Reset();
        submit_srv_.Reset();
        submit_texture_.Reset();
        texture_.Reset();
        return CreateTargets(error);
    }

    bool CreateTargets(std::string& error) {
        // 渲染目标必须单 Mip（D2D 只能包单 Mip 纹理）；提交纹理单独建完整 Mip 链并 GenerateMips
        D3D11_TEXTURE2D_DESC desc = {};
        desc.Width = texture_width_;
        desc.Height = per_eye_height_;
        desc.MipLevels = 1;
        desc.ArraySize = 1;
        desc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
        desc.SampleDesc.Count = 1;
        desc.Usage = D3D11_USAGE_DEFAULT;
        desc.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
        desc.MiscFlags = 0;
        HRESULT hr = device_->CreateTexture2D(&desc, nullptr, &texture_);
        if (FAILED(hr) || texture_ == nullptr) {
            error = "创建 Overlay 渲染纹理失败";
            return false;
        }
        D3D11_TEXTURE2D_DESC submit_desc = desc;
        submit_desc.MipLevels = 0;
        submit_desc.BindFlags = D3D11_BIND_SHADER_RESOURCE | D3D11_BIND_RENDER_TARGET;
        submit_desc.MiscFlags = D3D11_RESOURCE_MISC_GENERATE_MIPS;
        hr = device_->CreateTexture2D(&submit_desc, nullptr, &submit_texture_);
        if (FAILED(hr) || submit_texture_ == nullptr) {
            error = "创建 Overlay 提交纹理失败";
            return false;
        }
        hr = device_->CreateShaderResourceView(submit_texture_.Get(), nullptr, &submit_srv_);
        if (FAILED(hr) || submit_srv_ == nullptr) {
            error = "创建 Overlay SRV 失败";
            return false;
        }
        const float dpi = 96.0f * scale_;
        ComPtr<IDXGISurface> surface;
        hr = texture_->QueryInterface(__uuidof(IDXGISurface), reinterpret_cast<void**>(surface.GetAddressOf()));
        if (FAILED(hr) || surface == nullptr) {
            D3D11_TEXTURE2D_DESC probe = {};
            texture_->GetDesc(&probe);
            char buffer[160] = {};
            snprintf(buffer, sizeof(buffer), "获取 DXGI Surface 失败 (0x%08lX, fmt=%u, mips=%u, w=%u)",
                     static_cast<unsigned long>(hr), static_cast<unsigned>(probe.Format),
                     static_cast<unsigned>(probe.MipLevels), static_cast<unsigned>(probe.Width));
            error = buffer;
            return false;
        }
        D2D1_BITMAP_PROPERTIES1 bitmap_props = D2D1::BitmapProperties1(
            D2D1_BITMAP_OPTIONS_TARGET,
            D2D1::PixelFormat(DXGI_FORMAT_R8G8B8A8_UNORM, D2D1_ALPHA_MODE_PREMULTIPLIED),
            dpi, dpi);
        hr = d2d_ctx_->CreateBitmapFromDxgiSurface(surface.Get(), &bitmap_props, &target_);
        if (FAILED(hr) || target_ == nullptr) {
            error = "创建 Direct2D 位图目标失败";
            return false;
        }
        d2d_ctx_->SetDpi(dpi, dpi);
        d2d_ctx_->SetTarget(target_.Get());
        d2d_ctx_->SetAntialiasMode(D2D1_ANTIALIAS_MODE_PER_PRIMITIVE);
        d2d_ctx_->SetTextAntialiasMode(D2D1_TEXT_ANTIALIAS_MODE_GRAYSCALE);
        shadow_bitmap_.Reset();
        return true;
    }

    void Release() {
        if (d2d_ctx_ != nullptr) {
            d2d_ctx_->SetTarget(nullptr);
        }
        formats_.clear();
        clip_stack_.clear();
        images_.clear();
        solid_.Reset();
        blur_.Reset();
        shadow_bitmap_.Reset();
        target_.Reset();
        d2d_ctx_.Reset();
        d2d_device_.Reset();
        d2d_factory_.Reset();
        dwrite_.Reset();
        submit_srv_.Reset();
        submit_texture_.Reset();
        texture_.Reset();
        d3d_ctx_.Reset();
        device_.Reset();
    }

    ID3D11Texture2D* texture() const { return submit_texture_.Get(); }
    uint32_t per_eye_width_px() const { return per_eye_width_; }
    uint32_t per_eye_height_px() const { return per_eye_height_; }

    void Render(const std::vector<uint8_t>& bytes, std::string& error) {
        if (!d2d_ctx_ || !solid_) {
            error = "渲染器未初始化";
            return;
        }
        if (!EnsureBlur()) {
            error = "创建 Direct2D 阴影模糊效果失败";
            return;
        }
        Reader header(bytes.data(), bytes.size());
        const uint8_t m0 = header.u8();
        const uint8_t m1 = header.u8();
        const uint8_t m2 = header.u8();
        const uint8_t m3 = header.u8();
        const uint16_t version = header.u16();
        (void)header.u16();
        const float width = header.f32();
        const float height = header.f32();
        const uint32_t background = header.u32();
        const uint32_t count = header.u32();
        if (!header.ok() || m0 != 'K' || m1 != 'X' || m2 != 'D' || m3 != 'L' ||
            (version != 1 && version != 2) || width <= 0.0f || height <= 0.0f || count > 200000) {
            error = "DisplayList 头无效";
            return;
        }
        if (version == 2) {
            if (!ParseImageResources(header, error)) return;
        }
        const size_t commands_start = bytes.size() - header.remaining();
        const float logical_width = static_cast<float>(width_);

        d2d_ctx_->BeginDraw();
        d2d_ctx_->SetTransform(D2D1::Matrix3x2F::Identity());
        d2d_ctx_->Clear(ArgbToColor(background));
        // 双目 SBS：左半给左眼、右半给右眼，两半绘制同一份 DisplayList；无背景采样时零额外布局
        const int eyes = stereo_ ? 2 : 1;
        for (int eye = 0; eye < eyes; ++eye) {
            const float offset_x = stereo_ ? logical_width * eye : 0.0f;
            current_offset_x_ = offset_x;
            d2d_ctx_->SetTransform(offset_x == 0.0f ? D2D1::Matrix3x2F::Identity()
                                                    : D2D1::Matrix3x2F::Translation(offset_x, 0.0f));
            Reader r(bytes.data() + commands_start, bytes.size() - commands_start);
            clip_stack_.clear();
            for (uint32_t i = 0; i < count && r.ok(); ++i) {
                const uint8_t op = r.u8();
                if (op == 1) {
                    DrawRoundRect(r);
                } else if (op == 2) {
                    DrawText(r);
                } else if (op == 3) {
                    DrawLine(r);
                } else if (op == 4) {
                    DrawCircle(r);
                } else if (op == 5) {
                    const float x = r.f32();
                    const float y = r.f32();
                    const float w = r.f32();
                    const float h = r.f32();
                    (void)r.f32();
                    if (!r.ok()) break;
                    const D2D1_RECT_F rect = D2D1::RectF(x, y, x + std::max(0.0f, w), y + std::max(0.0f, h));
                    d2d_ctx_->PushAxisAlignedClip(rect, D2D1_ANTIALIAS_MODE_PER_PRIMITIVE);
                    clip_stack_.push_back(rect);
                } else if (op == 6) {
                    if (!clip_stack_.empty()) {
                        d2d_ctx_->PopAxisAlignedClip();
                        clip_stack_.pop_back();
                    }
                } else if (op == 7) {
                    DrawTextExtended(r);
                } else if (op == 8) {
                    DrawImage(r);
                } else {
                    error = "DisplayList 含未知指令";
                    break;
                }
            }
            while (!clip_stack_.empty()) {
                d2d_ctx_->PopAxisAlignedClip();
                clip_stack_.pop_back();
            }
        }
        current_offset_x_ = 0.0f;
        const HRESULT hr = d2d_ctx_->EndDraw();
        if (FAILED(hr)) {
            char buffer[160] = {};
            snprintf(buffer, sizeof(buffer), "Direct2D 绘制失败 (0x%08lX%s%s)", static_cast<unsigned long>(hr),
                     shadow_error_.empty() ? "" : ", ", shadow_error_.c_str());
            error = buffer;
            shadow_error_.clear();
            return;
        }
        shadow_error_.clear();
        if (d3d_ctx_ != nullptr && submit_texture_ != nullptr && submit_srv_ != nullptr) {
            d3d_ctx_->CopySubresourceRegion(submit_texture_.Get(), 0, 0, 0, 0, texture_.Get(), 0, nullptr);
            d3d_ctx_->GenerateMips(submit_srv_.Get());
        }
    }

    /** 指针命中圆点：外圈半透明光晕 + 内核纯白，预乘 alpha。 */
    void RenderPointerDot() {
        if (!d2d_ctx_ || !target_) return;
        d2d_ctx_->SetTransform(D2D1::Matrix3x2F::Identity());
        d2d_ctx_->BeginDraw();
        d2d_ctx_->Clear(D2D1::ColorF(0.0f, 0.0f, 0.0f, 0.0f));
        ComPtr<ID2D1SolidColorBrush> brush;
        if (SUCCEEDED(d2d_ctx_->CreateSolidColorBrush(D2D1::ColorF(1.0f, 1.0f, 1.0f, 0.32f), &brush))) {
            const float cx = static_cast<float>(width_) * 0.5f;
            const float cy = static_cast<float>(height_) * 0.5f;
            const float r = static_cast<float>(std::min(width_, height_)) * 0.5f;
            d2d_ctx_->FillEllipse(D2D1::Ellipse(D2D1::Point2F(cx, cy), r * 0.9f, r * 0.9f), brush.Get());
            brush->SetColor(D2D1::ColorF(1.0f, 1.0f, 1.0f, 1.0f));
            d2d_ctx_->FillEllipse(D2D1::Ellipse(D2D1::Point2F(cx, cy), r * 0.58f, r * 0.58f), brush.Get());
        }
        const HRESULT hr = d2d_ctx_->EndDraw();
        if (FAILED(hr)) return;
        if (d3d_ctx_ != nullptr && submit_texture_ != nullptr && submit_srv_ != nullptr) {
            d3d_ctx_->CopySubresourceRegion(submit_texture_.Get(), 0, 0, 0, 0, texture_.Get(), 0, nullptr);
            d3d_ctx_->GenerateMips(submit_srv_.Get());
        }
    }

    /** 激光束：沿长边由手柄端透明渐变为末端亮白，预乘 alpha。 */
    void RenderPointerBeam() {
        if (!d2d_ctx_ || !target_) return;
        d2d_ctx_->SetTransform(D2D1::Matrix3x2F::Identity());
        d2d_ctx_->BeginDraw();
        d2d_ctx_->Clear(D2D1::ColorF(0.0f, 0.0f, 0.0f, 0.0f));
        D2D1_GRADIENT_STOP stops[3] = {
            {0.0f, D2D1::ColorF(1.0f, 1.0f, 1.0f, 0.0f)},
            {0.55f, D2D1::ColorF(1.0f, 1.0f, 1.0f, 0.35f)},
            {1.0f, D2D1::ColorF(1.0f, 1.0f, 1.0f, 0.95f)},
        };
        ComPtr<ID2D1GradientStopCollection> collection;
        ComPtr<ID2D1LinearGradientBrush> brush;
        if (SUCCEEDED(d2d_ctx_->CreateGradientStopCollection(stops, 3, &collection)) &&
            SUCCEEDED(d2d_ctx_->CreateLinearGradientBrush(
                D2D1::LinearGradientBrushProperties(D2D1::Point2F(0.0f, 0.0f),
                                                    D2D1::Point2F(static_cast<float>(width_), 0.0f)),
                collection.Get(), &brush))) {
            d2d_ctx_->FillRectangle(
                D2D1::RectF(0.0f, 0.0f, static_cast<float>(width_), static_cast<float>(height_)), brush.Get());
        }
        const HRESULT hr = d2d_ctx_->EndDraw();
        if (FAILED(hr)) return;
        if (d3d_ctx_ != nullptr && submit_texture_ != nullptr && submit_srv_ != nullptr) {
            d3d_ctx_->CopySubresourceRegion(submit_texture_.Get(), 0, 0, 0, 0, texture_.Get(), 0, nullptr);
            d3d_ctx_->GenerateMips(submit_srv_.Get());
        }
    }

    bool DumpBmp(const std::string& path_utf8, std::string& error) {
        if (!device_ || !d3d_ctx_ || !texture_) {
            error = "没有可导出的纹理";
            return false;
        }
        D3D11_TEXTURE2D_DESC desc = {};
        texture_->GetDesc(&desc);
        D3D11_TEXTURE2D_DESC staging_desc = desc;
        staging_desc.MipLevels = 1;
        staging_desc.BindFlags = 0;
        staging_desc.MiscFlags = 0;
        staging_desc.Usage = D3D11_USAGE_STAGING;
        staging_desc.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
        ComPtr<ID3D11Texture2D> staging;
        HRESULT hr = device_->CreateTexture2D(&staging_desc, nullptr, &staging);
        if (FAILED(hr) || !staging) {
            error = "创建回读纹理失败";
            return false;
        }
        d3d_ctx_->CopySubresourceRegion(staging.Get(), 0, 0, 0, 0, texture_.Get(), 0, nullptr);
        D3D11_MAPPED_SUBRESOURCE mapped = {};
        hr = d3d_ctx_->Map(staging.Get(), 0, D3D11_MAP_READ, 0, &mapped);
        if (FAILED(hr)) {
            error = "映射回读纹理失败";
            return false;
        }
        const int width = static_cast<int>(desc.Width);
        const int height = static_cast<int>(desc.Height);
        const int row_bytes = width * 4;
        std::vector<uint8_t> pixels(static_cast<size_t>(row_bytes) * height);
        const auto* base = static_cast<const uint8_t*>(mapped.pData);
        for (int y = 0; y < height; ++y) {
            const uint8_t* src_row = base + static_cast<size_t>(y) * mapped.RowPitch;
            uint8_t* dst_row = pixels.data() + static_cast<size_t>(y) * row_bytes;
            for (int x = 0; x < width; ++x) {
                dst_row[x * 4 + 0] = src_row[x * 4 + 2];
                dst_row[x * 4 + 1] = src_row[x * 4 + 1];
                dst_row[x * 4 + 2] = src_row[x * 4 + 0];
                dst_row[x * 4 + 3] = src_row[x * 4 + 3];
            }
        }
        d3d_ctx_->Unmap(staging.Get(), 0);

        const std::wstring wide = Utf8ToWide(path_utf8);
        FILE* file = nullptr;
        if (_wfopen_s(&file, wide.c_str(), L"wb") != 0 || file == nullptr) {
            error = "无法写入 BMP 文件";
            return false;
        }
        BITMAPFILEHEADER file_header = {};
        file_header.bfType = 0x4D42;
        file_header.bfOffBits = sizeof(BITMAPFILEHEADER) + sizeof(BITMAPINFOHEADER);
        file_header.bfSize = file_header.bfOffBits + static_cast<DWORD>(pixels.size());
        BITMAPINFOHEADER info = {};
        info.biSize = sizeof(BITMAPINFOHEADER);
        info.biWidth = width;
        info.biHeight = height;
        info.biPlanes = 1;
        info.biBitCount = 32;
        info.biCompression = BI_RGB;
        info.biSizeImage = static_cast<DWORD>(pixels.size());
        std::fwrite(&file_header, sizeof(file_header), 1, file);
        std::fwrite(&info, sizeof(info), 1, file);
        for (int y = height - 1; y >= 0; --y) {
            std::fwrite(pixels.data() + static_cast<size_t>(y) * row_bytes, 1, static_cast<size_t>(row_bytes), file);
        }
        std::fclose(file);
        return true;
    }

private:
    bool EnsureBlur() {
        if (blur_) return true;
        if (!d2d_ctx_) return false;
        ComPtr<ID2D1Effect> effect;
        if (FAILED(d2d_ctx_->CreateEffect(CLSID_D2D1GaussianBlur, &effect)) || !effect) return false;
        effect->SetValue(D2D1_GAUSSIANBLUR_PROP_OPTIMIZATION, D2D1_GAUSSIANBLUR_OPTIMIZATION_SPEED);
        effect->SetValue(D2D1_GAUSSIANBLUR_PROP_BORDER_MODE, D2D1_BORDER_MODE_SOFT);
        blur_ = effect;
        return true;
    }

    bool EnsureShadowBitmap() {
        if (shadow_bitmap_) return true;
        const float dpi = 96.0f * scale_;
        const D2D1_BITMAP_PROPERTIES1 props = D2D1::BitmapProperties1(
            D2D1_BITMAP_OPTIONS_TARGET,
            D2D1::PixelFormat(DXGI_FORMAT_R8G8B8A8_UNORM, D2D1_ALPHA_MODE_PREMULTIPLIED), dpi, dpi);
        return SUCCEEDED(d2d_ctx_->CreateBitmap(D2D1::SizeU(per_eye_width_, per_eye_height_), nullptr, 0, &props,
                                                &shadow_bitmap_)) &&
               shadow_bitmap_ != nullptr;
    }

    /**
     * 用 D2D 高斯模糊把圆角矩形画成柔和投影。
     * 阴影先画到逻辑尺寸的离屏位图再模糊回主目标；期间会结束/恢复主绘制（仅 revision 变化时发生）。
     */
    void DrawSoftShadow(float x, float y, float w, float h, float rx, uint32_t color, float blur, float offset_y) {
        if (!EnsureShadowBitmap() || !EnsureBlur()) return;
        const float alpha = std::clamp(static_cast<float>((color >> 24) & 0xFF) / 255.0f * 1.6f, 0.0f, 1.0f);
        const float sigma = std::max(0.5f, blur * 0.5f);
        // EndDraw 要求裁剪栈平衡：先临时弹出全部裁剪，画完阴影再恢复
        const size_t clip_count = clip_stack_.size();
        for (size_t i = 0; i < clip_count; ++i) d2d_ctx_->PopAxisAlignedClip();
        HRESULT hr = d2d_ctx_->EndDraw();
        if (FAILED(hr)) {
            RecordShadowError("EndDraw(main)", hr);
            return;
        }
        d2d_ctx_->SetTarget(shadow_bitmap_.Get());
        d2d_ctx_->SetTransform(D2D1::Matrix3x2F::Identity());
        d2d_ctx_->BeginDraw();
        d2d_ctx_->Clear(ArgbToColor(0x00000000));
        SetColor(WithAlpha(color, alpha));
        d2d_ctx_->FillRoundedRectangle(
            D2D1::RoundedRect(D2D1::RectF(x, y + offset_y, x + w, y + offset_y + h), rx, rx), solid_.Get());
        hr = d2d_ctx_->EndDraw();
        if (FAILED(hr)) {
            RecordShadowError("EndDraw(shadow)", hr);
            d2d_ctx_->SetTarget(target_.Get());
            d2d_ctx_->SetTransform(current_offset_x_ == 0.0f ? D2D1::Matrix3x2F::Identity()
                                                             : D2D1::Matrix3x2F::Translation(current_offset_x_, 0.0f));
            d2d_ctx_->BeginDraw();
            for (const D2D1_RECT_F& rect : clip_stack_) {
                d2d_ctx_->PushAxisAlignedClip(rect, D2D1_ANTIALIAS_MODE_PER_PRIMITIVE);
            }
            return;
        }
        d2d_ctx_->SetTarget(target_.Get());
        d2d_ctx_->SetTransform(current_offset_x_ == 0.0f ? D2D1::Matrix3x2F::Identity()
                                                         : D2D1::Matrix3x2F::Translation(current_offset_x_, 0.0f));
        d2d_ctx_->BeginDraw();
        for (const D2D1_RECT_F& rect : clip_stack_) {
            d2d_ctx_->PushAxisAlignedClip(rect, D2D1_ANTIALIAS_MODE_PER_PRIMITIVE);
        }
        blur_->SetInput(0, shadow_bitmap_.Get());
        blur_->SetValue(D2D1_GAUSSIANBLUR_PROP_STANDARD_DEVIATION, sigma);
        const float pad = sigma * 3.0f + 2.0f;
        d2d_ctx_->PushAxisAlignedClip(D2D1::RectF(x - pad, y + offset_y - pad, x + w + pad, y + offset_y + h + pad),
                                      D2D1_ANTIALIAS_MODE_PER_PRIMITIVE);
        d2d_ctx_->DrawImage(blur_.Get());
        d2d_ctx_->PopAxisAlignedClip();
    }

    void RecordShadowError(const char* stage, HRESULT hr) {
        char buffer[96] = {};
        snprintf(buffer, sizeof(buffer), "%s=0x%08lX", stage, static_cast<unsigned long>(hr));
        shadow_error_ = buffer;
    }

    void DrawRoundRect(Reader& r) {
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
                if (SUCCEEDED(d2d_ctx_->CreateGradientStopCollection(stops, 2, &collection)) && collection) {
                    ComPtr<ID2D1LinearGradientBrush> brush;
                    const D2D1_LINEAR_GRADIENT_BRUSH_PROPERTIES props = {
                        D2D1::Point2F(x, y), D2D1::Point2F(x, y + h)};
                    if (SUCCEEDED(d2d_ctx_->CreateLinearGradientBrush(props, collection.Get(), &brush)) && brush) {
                        d2d_ctx_->FillRoundedRectangle(rounded, brush.Get());
                    }
                }
            } else {
                SetColor(fill);
                d2d_ctx_->FillRoundedRectangle(rounded, solid_.Get());
            }
        }
        if (HasColor(border) && border_width > 0.0f) {
            SetColor(border);
            d2d_ctx_->DrawRoundedRectangle(rounded, solid_.Get(), border_width);
        }
    }

    void DrawText(Reader& r) {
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

    // 扩展文本指令（opcode 7）：在旧字段后追加 u32 flags（bit0 = 等宽字体）
    void DrawTextExtended(Reader& r) {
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
        if (text.empty() || font_size <= 0.0f || !HasColor(color) || !dwrite_) return;
        IDWriteTextFormat* format = TextFormat(font_size, weight, max_width > 0.0f, monospace);
        if (format == nullptr) return;
        ComPtr<IDWriteTextLayout> layout;
        const float layout_width = max_width > 0.0f ? max_width : 100000.0f;
        const float layout_height = max_height > 0.0f ? max_height : 100000.0f;
        if (FAILED(dwrite_->CreateTextLayout(text.c_str(), static_cast<UINT32>(text.size()), format, layout_width,
                                             layout_height, &layout)) ||
            !layout) {
            return;
        }
        SetColor(color);
        d2d_ctx_->DrawTextLayout(D2D1::Point2F(x, y), layout.Get(), solid_.Get(),
                                 D2D1_DRAW_TEXT_OPTIONS_ENABLE_COLOR_FONT);
    }

    void DrawLine(Reader& r) {
        const float x1 = r.f32();
        const float y1 = r.f32();
        const float x2 = r.f32();
        const float y2 = r.f32();
        const float width = r.f32();
        const uint32_t color = r.u32();
        if (!r.ok() || !HasColor(color) || width <= 0.0f) return;
        SetColor(color);
        d2d_ctx_->DrawLine(D2D1::Point2F(x1, y1), D2D1::Point2F(x2, y2), solid_.Get(), width);
    }

    void DrawCircle(Reader& r) {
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
            d2d_ctx_->FillEllipse(ellipse, solid_.Get());
        }
        if (HasColor(border) && border_width > 0.0f) {
            SetColor(border);
            d2d_ctx_->DrawEllipse(ellipse, solid_.Get(), border_width);
        }
    }

    /** 解析 KXDL v2 图片资源表：RGBA8 直通 alpha → 预乘 RGBA 位图并按 id 缓存。 */
    bool ParseImageResources(Reader& r, std::string& error) {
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
                premul[p * 4 + 0] = static_cast<uint8_t>((pixels[p * 4 + 0] * a + 127u) / 255u);
                premul[p * 4 + 1] = static_cast<uint8_t>((pixels[p * 4 + 1] * a + 127u) / 255u);
                premul[p * 4 + 2] = static_cast<uint8_t>((pixels[p * 4 + 2] * a + 127u) / 255u);
                premul[p * 4 + 3] = static_cast<uint8_t>(a);
            }
            const float dpi = 96.0f * scale_;
            const D2D1_BITMAP_PROPERTIES1 props = D2D1::BitmapProperties1(
                D2D1_BITMAP_OPTIONS_NONE,
                D2D1::PixelFormat(DXGI_FORMAT_R8G8B8A8_UNORM, D2D1_ALPHA_MODE_PREMULTIPLIED), dpi, dpi);
            ComPtr<ID2D1Bitmap1> bitmap;
            const HRESULT hr = d2d_ctx_->CreateBitmap(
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
    void DrawImage(Reader& r) {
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
            d2d_ctx_->DrawBitmap(bitmap, &dst, op, D2D1_INTERPOLATION_MODE_LINEAR, &src);
            return;
        }
        ComPtr<ID2D1RoundedRectangleGeometry> geometry;
        ComPtr<ID2D1Layer> layer;
        if (FAILED(d2d_factory_->CreateRoundedRectangleGeometry(
                       D2D1::RoundedRect(D2D1::RectF(x, y, x + w, y + h), rx, rx), &geometry)) ||
            !geometry || FAILED(d2d_ctx_->CreateLayer(nullptr, &layer)) || !layer) {
            d2d_ctx_->DrawBitmap(bitmap, &dst, op, D2D1_INTERPOLATION_MODE_LINEAR, &src);
            return;
        }
        const D2D1_LAYER_PARAMETERS1 params = D2D1::LayerParameters1(
            D2D1::InfiniteRect(), geometry.Get(), D2D1_ANTIALIAS_MODE_PER_PRIMITIVE,
            D2D1::IdentityMatrix(), 1.0f, nullptr, D2D1_LAYER_OPTIONS1_NONE);
        d2d_ctx_->PushLayer(&params, layer.Get());
        d2d_ctx_->DrawBitmap(bitmap, &dst, op, D2D1_INTERPOLATION_MODE_LINEAR, &src);
        d2d_ctx_->PopLayer();
    }

    void SetColor(uint32_t argb) {
        if (solid_) solid_->SetColor(ArgbToColor(argb));
    }

    IDWriteTextFormat* TextFormat(float font_size, int32_t weight, bool wrap, bool monospace = false) {
        const int size_key = static_cast<int>(font_size * 10.0f + 0.5f);
        const int key = (size_key * 1000) + (std::clamp(weight, 100, 999)) + (wrap ? 1000000 : 0) +
                        (monospace ? 5000000 : 0);
        auto it = formats_.find(key);
        if (it != formats_.end()) return it->second.Get();
        DWRITE_FONT_WEIGHT dw_weight = DWRITE_FONT_WEIGHT_NORMAL;
        if (weight >= 600) {
            dw_weight = DWRITE_FONT_WEIGHT_SEMI_BOLD;
        } else if (weight >= 500) {
            dw_weight = DWRITE_FONT_WEIGHT_MEDIUM;
        }
        ComPtr<IDWriteTextFormat> format;
        HRESULT hr = E_FAIL;
        if (monospace) {
            hr = dwrite_->CreateTextFormat(L"Consolas", nullptr, dw_weight, DWRITE_FONT_STYLE_NORMAL,
                                           DWRITE_FONT_STRETCH_NORMAL, font_size, L"zh-CN", &format);
            if (FAILED(hr) || !format) {
                hr = dwrite_->CreateTextFormat(L"Courier New", nullptr, dw_weight, DWRITE_FONT_STYLE_NORMAL,
                                               DWRITE_FONT_STRETCH_NORMAL, font_size, L"zh-CN", &format);
            }
        }
        if (FAILED(hr) || !format) {
            hr = dwrite_->CreateTextFormat(L"Microsoft YaHei UI", nullptr, dw_weight, DWRITE_FONT_STYLE_NORMAL,
                                           DWRITE_FONT_STRETCH_NORMAL, font_size, L"zh-CN", &format);
        }
        if (FAILED(hr) || !format) {
            hr = dwrite_->CreateTextFormat(L"Segoe UI", nullptr, dw_weight, DWRITE_FONT_STYLE_NORMAL,
                                           DWRITE_FONT_STRETCH_NORMAL, font_size, L"en-US", &format);
        }
        if (FAILED(hr) || !format) return nullptr;
        format->SetTextAlignment(DWRITE_TEXT_ALIGNMENT_LEADING);
        format->SetParagraphAlignment(DWRITE_PARAGRAPH_ALIGNMENT_NEAR);
        format->SetWordWrapping(wrap ? DWRITE_WORD_WRAPPING_WRAP : DWRITE_WORD_WRAPPING_NO_WRAP);
        formats_.emplace(key, format);
        return format.Get();
    }

    uint32_t width_ = 0;
    uint32_t height_ = 0;
    uint32_t texture_width_ = 0;
    uint32_t per_eye_width_ = 0;
    uint32_t per_eye_height_ = 0;
    float scale_ = 1.0f;
    bool stereo_ = false;
    float current_offset_x_ = 0.0f;
    ComPtr<ID3D11Device> device_;
    ComPtr<ID3D11DeviceContext> d3d_ctx_;
    ComPtr<ID2D1Factory1> d2d_factory_;
    ComPtr<ID2D1Device> d2d_device_;
    ComPtr<ID2D1DeviceContext> d2d_ctx_;
    ComPtr<ID2D1Bitmap1> target_;
    ComPtr<ID2D1SolidColorBrush> solid_;
    ComPtr<ID2D1Effect> blur_;
    ComPtr<ID2D1Bitmap1> shadow_bitmap_;
    std::string shadow_error_;
    std::vector<D2D1_RECT_F> clip_stack_;
    ComPtr<IDWriteFactory> dwrite_;
    ComPtr<ID3D11Texture2D> texture_;
    ComPtr<ID3D11Texture2D> submit_texture_;
    ComPtr<ID3D11ShaderResourceView> submit_srv_;
    std::unordered_map<int, ComPtr<IDWriteTextFormat>> formats_;
    std::unordered_map<std::string, ComPtr<ID2D1Bitmap1>> images_;
};
constexpr float kPi = 3.14159265358979323846f;

struct UiEngine {
    std::mutex mutex;
    std::condition_variable cv;
    std::thread thread;
    std::atomic<bool> running{false};
    bool init_done = false;
    int32_t init_result = KEEL_XR_E_INIT;
    std::string last_error;

    std::deque<keel_xr_window_event> events;

    std::deque<keel_xr_window_config> pending_registers;
    std::vector<std::string> pending_unregisters;
    struct PendingFrame {
        std::vector<uint8_t> bytes;
        uint32_t revision = 0;
    };
    std::unordered_map<std::string, PendingFrame> pending_frames;
    struct PendingGeometry {
        uint32_t surface_w = 0;
        uint32_t surface_h = 0;
        uint32_t card_w = 0;
        uint32_t card_h = 0;
        float dpi = 1.0f;
        float width_meters_at_dpi1 = 0.9f;
    };
    std::unordered_map<std::string, PendingGeometry> pending_geometry;
    std::unordered_map<std::string, float> pending_lod;
    struct PendingPolar {
        float azimuth_deg = 0.0f;
        float radius = 1.6f;
        float height = 1.15f;
    };
    std::unordered_map<std::string, PendingPolar> pending_polar;
    struct PendingPlacement {
        bool follow = false;
        float distance = 1.6f;
    };
    std::unordered_map<std::string, PendingPlacement> pending_placement;
    std::unordered_map<std::string, bool> pending_visible;
    std::unordered_map<std::string, float> pending_opacity;
    struct PendingKeyboard {
        std::string key;
        bool show = false;
    };
    std::deque<PendingKeyboard> pending_keyboards;
    struct PendingDump {
        std::string key;
        std::string path;
    };
    std::deque<PendingDump> pending_dumps;
    int dump_completed_count = 0;
    int32_t dump_result = KEEL_XR_OK;

    struct Measure {
        float distance_m = 0.0f;
        float angular_deg = 0.0f;
        bool valid = false;
    };
    std::unordered_map<std::string, Measure> measurements;

    /* 按手轮盘提权掩码：bit0 左手 / bit1 右手（keel_xr_ui_set_wheel_active 设置）。 */
    std::atomic<int32_t> wheel_active_mask{0};
    /* 操作模式开关（keel_xr_ui_set_operate 设置）：进入后由引擎自建激光指针驱动窗口。 */
    std::atomic<int32_t> operate_mode{0};
    /* 当前正悬停/捕获我们窗口的手（bit0=左手，bit1=右手）：对应手 action set 提优先级屏蔽 VRChat 输入。 */
    std::atomic<int32_t> pointer_interacting_mask{0};

    /* 3D Surface 指令与系统策略（AUTO 默认；无声明零开销）。 */
    std::deque<keel_xr_scene3d_config> pending_scene3d;
    struct PendingSceneAnchor {
        uint32_t billboard = 0;
        float anchor_x = 0.0f;
        float anchor_y = 1.15f;
        float anchor_z = -1.6f;
        std::string anchor_window;
        float offset = 0.055f;
    };
    std::unordered_map<std::string, PendingSceneAnchor> pending_scene3d_anchor;
    struct PendingRotation {
        float yaw = 0.0f;
        float pitch = 0.0f;
        float roll = 0.0f;
    };
    std::unordered_map<std::string, PendingRotation> pending_rotation;
    struct PendingPointerCapture {
        std::string key;
        bool active = false;
        int32_t mode = KEEL_XR_UI_CAPTURE_MODE_PLANE;
    };
    std::deque<PendingPointerCapture> pending_pointer_capture;
    /* 最近一次覆盖层鼠标按下位置（引擎线程写读，用于指针捕获时判断是哪只手在操作激光）。 */
    std::string last_overlay_mouse_key;
    float last_overlay_mouse_x = 0.5f;
    float last_overlay_mouse_y = 0.5f;
    vr::TrackedDeviceIndex_t last_overlay_mouse_device = vr::k_unTrackedDeviceIndexInvalid;
    std::atomic<int32_t> scene3d_mode{KEEL_XR_SCENE3D_MODE_AUTO};
};

UiEngine& State() {
    static UiEngine engine;
    return engine;
}

void SetError(UiEngine& engine, const std::string& message) {
    std::lock_guard<std::mutex> lock(engine.mutex);
    engine.last_error = message;
}

void SetEventKey(keel_xr_window_event& out, const std::string& key) {
    std::memset(out.key, 0, sizeof(out.key));
    const size_t n = std::min(key.size(), sizeof(out.key) - 1);
    if (n > 0) std::memcpy(out.key, key.data(), n);
}

void PushEvent(UiEngine& engine, const keel_xr_window_event& event) {
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (static_cast<int>(engine.events.size()) >= kMaxEvents) engine.events.pop_front();
    engine.events.push_back(event);
}

void PushPointerEvent(UiEngine& engine, uint32_t type, const std::string& key, float x, float y, int32_t button,
                      float wheel = 0.0f, int32_t pointer = KEEL_XR_POINTER_DEFAULT) {
    keel_xr_window_event out = {};
    out.type = type;
    SetEventKey(out, key);
    out.x = x;
    out.y = y;
    out.button = button;
    out.pointer = pointer;
    out.wheel = wheel;
    PushEvent(engine, out);
}

/** 动作 slot（0=左手 / 1=右手）→ C ABI 指针身份。 */
int32_t PointerIdForSlot(int slot) {
    return slot == 0 ? KEEL_XR_POINTER_LEFT : KEEL_XR_POINTER_RIGHT;
}

/** 追踪设备索引 → 指针身份；鼠标/未知设备归为默认指针 0。 */
int32_t PointerIdForDevice(vr::IVRSystem* system, vr::TrackedDeviceIndex_t device) {
    if (system != nullptr && device != vr::k_unTrackedDeviceIndexInvalid) {
        const vr::ETrackedControllerRole role = system->GetControllerRoleForTrackedDeviceIndex(device);
        if (role == vr::TrackedControllerRole_LeftHand) return KEEL_XR_POINTER_LEFT;
        if (role == vr::TrackedControllerRole_RightHand) return KEEL_XR_POINTER_RIGHT;
    }
    if (device == 1) return KEEL_XR_POINTER_LEFT;
    if (device == 2) return KEEL_XR_POINTER_RIGHT;
    return KEEL_XR_POINTER_DEFAULT;
}

vr::HmdMatrix34_t IdentityMat34() {
    vr::HmdMatrix34_t m = {};
    m.m[0][0] = 1.0f;
    m.m[1][1] = 1.0f;
    m.m[2][2] = 1.0f;
    return m;
}

vr::HmdMatrix34_t MultiplyMat34(const vr::HmdMatrix34_t& a, const vr::HmdMatrix34_t& b) {
    vr::HmdMatrix34_t out = {};
    for (int col = 0; col < 3; ++col) {
        for (int row = 0; row < 3; ++row) {
            out.m[row][col] = a.m[row][0] * b.m[0][col] + a.m[row][1] * b.m[1][col] + a.m[row][2] * b.m[2][col];
        }
    }
    for (int row = 0; row < 3; ++row) {
        out.m[row][3] = a.m[row][0] * b.m[0][3] + a.m[row][1] * b.m[1][3] + a.m[row][2] * b.m[2][3] + a.m[row][3];
    }
    return out;
}

/** 在已有朝向（列向量为局部 X/Y/Z 轴）上右乘局部旋转 Rz(roll)·Rx(pitch)·Ry(yaw)，绕面板中心旋转。 */
void ApplyLocalRotation(vr::HmdMatrix34_t& m, float yaw_deg, float pitch_deg, float roll_deg) {
    if (std::fabs(yaw_deg) < 1e-4f && std::fabs(pitch_deg) < 1e-4f && std::fabs(roll_deg) < 1e-4f) return;
    const float yaw = yaw_deg * static_cast<float>(kPi) / 180.0f;
    const float pitch = pitch_deg * static_cast<float>(kPi) / 180.0f;
    const float roll = roll_deg * static_cast<float>(kPi) / 180.0f;
    const float cy = std::cos(yaw);
    const float sy = std::sin(yaw);
    const float cp = std::cos(pitch);
    const float sp = std::sin(pitch);
    const float cr = std::cos(roll);
    const float sr = std::sin(roll);
    const float r[3][3] = {
        {cr * cy - sr * sp * sy, -sr * cp, cr * sy + sr * sp * cy},
        {sr * cy + cr * sp * sy, cr * cp, sr * sy - cr * sp * cy},
        {-cp * sy, sp, cp * cy},
    };
    vr::HmdMatrix34_t out = m;
    for (int row = 0; row < 3; ++row) {
        for (int col = 0; col < 3; ++col) {
            out.m[row][col] = m.m[row][0] * r[0][col] + m.m[row][1] * r[1][col] + m.m[row][2] * r[2][col];
        }
    }
    m = out;
}

/**
 * 计算激光指针位姿：优先读取控制器渲染模型 Tip 组件（各手柄枪管方向由模型定义），
 * 取不到时按手枪握持夹角回退：将设备位姿的 -Z（握把轴向上）向下俯转约 70° 作为枪管方向。
 */
vr::HmdMatrix34_t ResolvePointerPose(vr::IVRSystem* system, vr::VRInputValueHandle_t source,
                                     vr::TrackedDeviceIndex_t index, const vr::HmdMatrix34_t& device) {
    static vr::IVRRenderModels* models = nullptr;
    static bool resolved_models = false;
    if (!resolved_models) {
        resolved_models = true;
        HMODULE module = GetModuleHandleW(L"openvr_api.dll");
        if (module != nullptr) {
            auto get_interface = reinterpret_cast<decltype(&vr::VR_GetGenericInterface)>(
                GetProcAddress(module, "VR_GetGenericInterface"));
            if (get_interface != nullptr) {
                vr::EVRInitError error = vr::VRInitError_None;
                models = static_cast<vr::IVRRenderModels*>(
                    get_interface(vr::IVRRenderModels_Version, &error));
            }
        }
    }
    if (models != nullptr && system != nullptr && source != vr::k_ulInvalidInputValueHandle &&
        index != vr::k_unTrackedDeviceIndexInvalid) {
        char model_name[vr::k_unMaxPropertyStringSize] = {};
        vr::ETrackedPropertyError prop_error = vr::TrackedProp_Success;
        system->GetStringTrackedDeviceProperty(index, vr::Prop_RenderModelName_String, model_name,
                                               static_cast<uint32_t>(sizeof(model_name)), &prop_error);
        if (prop_error == vr::TrackedProp_Success && model_name[0] != '\0') {
            vr::RenderModel_ControllerMode_State_t mode = {};
            vr::RenderModel_ComponentState_t component = {};
            if (models->GetComponentStateForDevicePath(model_name, vr::k_pch_Controller_Component_Tip, source,
                                                       &mode, &component)) {
                return MultiplyMat34(device, component.mTrackingToComponentLocal);
            }
        }
    }
    vr::HmdMatrix34_t fallback = device;
    ApplyLocalRotation(fallback, 0.0f, 70.0f, 0.0f);
    return fallback;
}

struct WheelVec3 {
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;
};

WheelVec3 WheelCross(const WheelVec3& a, const WheelVec3& b) {
    return {a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x};
}

WheelVec3 WheelNormalize(const WheelVec3& v) {
    const float len = std::sqrt(v.x * v.x + v.y * v.y + v.z * v.z);
    if (len < 1e-6f) return {0.0f, 0.0f, -1.0f};
    return {v.x / len, v.y / len, v.z / len};
}

/** 与 vrc-panel 一致：HMD 地平线锁定朝向（yaw 为主、世界 +Y 向上）与头前 0.62m / 上移 -0.02m 摆放。 */
vr::HmdMatrix34_t ComputeVrcpWheelTransform(const vr::HmdMatrix34_t& hmd) {
    WheelVec3 raw_forward = WheelNormalize({-hmd.m[0][2], -hmd.m[1][2], -hmd.m[2][2]});
    WheelVec3 right = WheelCross(raw_forward, {0.0f, 1.0f, 0.0f});
    const float right_len = std::sqrt(right.x * right.x + right.z * right.z);
    if (right_len > 1e-4f) {
        right = {right.x / right_len, 0.0f, right.z / right_len};
    } else {
        right = WheelNormalize({hmd.m[0][0], 0.0f, hmd.m[2][0]});
    }
    const WheelVec3 up = WheelNormalize(WheelCross(right, raw_forward));
    const float head_x = hmd.m[0][3];
    const float head_y = hmd.m[1][3];
    const float head_z = hmd.m[2][3];
    vr::HmdMatrix34_t transform = {};
    transform.m[0][0] = right.x;
    transform.m[1][0] = right.y;
    transform.m[2][0] = right.z;
    transform.m[0][1] = up.x;
    transform.m[1][1] = up.y;
    transform.m[2][1] = up.z;
    transform.m[0][2] = -raw_forward.x;
    transform.m[1][2] = -raw_forward.y;
    transform.m[2][2] = -raw_forward.z;
    transform.m[0][3] = head_x + raw_forward.x * kWheelForwardMeters + up.x * kWheelUpOffsetMeters;
    transform.m[1][3] = head_y + raw_forward.y * kWheelForwardMeters + up.y * kWheelUpOffsetMeters;
    transform.m[2][3] = head_z + raw_forward.z * kWheelForwardMeters + up.z * kWheelUpOffsetMeters;
    return transform;
}

struct AnchorBase {
    float x = 0.0f;
    float y = 1.6f;
    float z = 0.0f;
    float forward_x = 0.0f;
    float forward_z = -1.0f;
    float right_x = 1.0f;
    float right_z = 0.0f;
};

AnchorBase ComputeAnchorBase(vr::IVRSystem* system) {
    AnchorBase base;
    if (system == nullptr) return base;
    vr::TrackedDevicePose_t poses[vr::k_unMaxTrackedDeviceCount] = {};
    system->GetDeviceToAbsoluteTrackingPose(vr::TrackingUniverseStanding, 0.0f, poses,
                                            vr::k_unMaxTrackedDeviceCount);
    const vr::TrackedDevicePose_t& hmd = poses[vr::k_unTrackedDeviceIndex_Hmd];
    if (!hmd.bPoseIsValid) return base;
    const auto& m = hmd.mDeviceToAbsoluteTracking;
    base.x = m.m[0][3];
    base.y = m.m[1][3] > 0.2f ? m.m[1][3] : 1.6f;
    base.z = m.m[2][3];
    const float fx = -m.m[0][2];
    const float fz = -m.m[2][2];
    const float length = std::sqrt(fx * fx + fz * fz);
    if (length > 1e-4f) {
        base.forward_x = fx / length;
        base.forward_z = fz / length;
        base.right_x = -base.forward_z;
        base.right_z = base.forward_x;
    }
    return base;
}

struct EngineWindow {
    std::string key;
    std::string title;
    D2dSurface surface;
    bool surface_ready = false;
    uint32_t generation = 0;
    vr::IVROverlay* overlay = nullptr;
    vr::VROverlayHandle_t handle = vr::k_ulOverlayHandleInvalid;

    uint32_t surface_w_dp = 1310;
    uint32_t surface_h_dp = 766;
    uint32_t card_w_dp = 1280;
    uint32_t card_h_dp = 720;
    float width_meters_at_dpi1 = 0.9f;
    float dpi = 1.0f;
    float lod_scale = 1.0f;
    bool stereo = false;

    bool follow_head = false;
    // 系统轮盘：注册时按 vrc-panel 规则一次性放到世界空间，展开期间不跟随头显
    bool is_wheel = false;
    bool wheel_pose_applied = false;
    float follow_distance = 1.6f;
    float azimuth_rad = 0.0f;
    float radius = 1.6f;
    float height = 1.15f;
    AnchorBase base;
    vr::HmdMatrix34_t world_transform = {};
    vr::HmdMatrix34_t local_transform = {};

    bool visible = true;
    bool auto_show = true;
    float opacity = 1.0f;
    bool has_frame = false;
    std::vector<uint8_t> frame;
    uint32_t revision = 0;
    bool dirty = false;
    bool keyboard_open = false;

    // 系统级 3D Surface（billboard Overlay）与局部旋转偏移
    bool scene3d = false;
    uint32_t scene3d_billboard = 0;
    float anchor_x = 0.0f;
    float anchor_y = 1.15f;
    float anchor_z = -1.6f;
    std::string anchor_window;
    float anchor_offset = 0.055f;
    bool receives_pointer = true;
    float rot_yaw = 0.0f;
    float rot_pitch = 0.0f;
    float rot_roll = 0.0f;

    float render_scale() const {
        const float desired = std::max(0.05f, dpi * lod_scale);
        const float max_w = static_cast<float>(std::max(1u, surface_w_dp));
        const float max_h = static_cast<float>(std::max(1u, surface_h_dp));
        const float cap = std::min(2560.0f / max_w, 1600.0f / max_h);
        return std::max(0.05f, std::min(desired, cap));
    }

    /** 卡片物理宽度：DPI 只改界面密度/栅格分辨率，不改变窗口物理尺寸。 */
    float card_physical_width_meters() const { return std::max(0.05f, width_meters_at_dpi1); }

    float overlay_width_meters() const {
        const float ratio = static_cast<float>(std::max(1u, surface_w_dp)) / static_cast<float>(std::max(1u, card_w_dp));
        return card_physical_width_meters() * ratio;
    }

    void RecomputeWorldTransform() {
        const float c = std::cos(azimuth_rad);
        const float s = std::sin(azimuth_rad);
        float dx = base.forward_x * c + base.right_x * s;
        float dz = base.forward_z * c + base.right_z * s;
        const float len = std::sqrt(dx * dx + dz * dz);
        if (len > 1e-5f) {
            dx /= len;
            dz /= len;
        }
        // 窗口局部 +Z 正对用户（指向极点），+Y 向上，+X = Y × Z
        const float zx = -dx;
        const float zz = -dz;
        const float xx = zz;
        const float xz = -zx;
        world_transform = {};
        world_transform.m[0][0] = xx;
        world_transform.m[1][0] = 0.0f;
        world_transform.m[2][0] = xz;
        world_transform.m[0][1] = 0.0f;
        world_transform.m[1][1] = 1.0f;
        world_transform.m[2][1] = 0.0f;
        world_transform.m[0][2] = zx;
        world_transform.m[1][2] = 0.0f;
        world_transform.m[2][2] = zz;
        world_transform.m[0][3] = base.x + dx * radius;
        world_transform.m[1][3] = height;
        world_transform.m[2][3] = base.z + dz * radius;
        ApplyLocalRotation(world_transform, rot_yaw, rot_pitch, rot_roll);
    }

    void UpdateOverlayWidth() {
        if (overlay == nullptr || handle == vr::k_ulOverlayHandleInvalid) return;
        overlay->SetOverlayWidthInMeters(handle, overlay_width_meters());
    }

    /**
     * 不使用 SteamVR 全局激光鼠标模式（MakeOverlaysInteractiveIfVisible + Mouse）：
     * 该模式会接管控制器输入导致 IVRInput action 全部 bActive=false。
     * 窗口统一 InputMethod_None，由引擎自建激光指针系统投递 POINTER_* 事件。
     */
    void ApplyInteractivity(bool operate) {
        (void)operate;
        if (overlay == nullptr || handle == vr::k_ulOverlayHandleInvalid) return;
        overlay->SetOverlayFlag(handle, vr::VROverlayFlags_MakeOverlaysInteractiveIfVisible, false);
        overlay->SetOverlayInputMethod(handle, vr::VROverlayInputMethod_None);
    }

    void ApplyTransform() {
        if (overlay == nullptr || handle == vr::k_ulOverlayHandleInvalid) return;
        if (is_wheel) return;
        if (follow_head) {
            local_transform = IdentityMat34();
            local_transform.m[2][3] = -std::max(0.2f, follow_distance);
            ApplyLocalRotation(local_transform, rot_yaw, rot_pitch, rot_roll);
            overlay->SetOverlayTransformTrackedDeviceRelative(handle, vr::k_unTrackedDeviceIndex_Hmd, &local_transform);
        } else {
            RecomputeWorldTransform();
            overlay->SetOverlayTransformAbsolute(handle, vr::TrackingUniverseStanding, &world_transform);
        }
    }

    bool RebuildSurface(std::string& error) {
        const float scale = render_scale();
        if (!surface_ready) {
            if (!surface.Init(surface_w_dp, surface_h_dp, scale, stereo, error)) return false;
            surface_ready = true;
        } else if (!surface.Resize(surface_w_dp, surface_h_dp, scale, error)) {
            return false;
        }
        UpdateOverlayWidth();
        if (overlay != nullptr && handle != vr::k_ulOverlayHandleInvalid) {
            vr::HmdVector2_t mouse_scale = {};
            mouse_scale.v[0] = static_cast<float>(surface.per_eye_width_px());
            mouse_scale.v[1] = static_cast<float>(surface.per_eye_height_px());
            overlay->SetOverlayMouseScale(handle, &mouse_scale);
        }
        return true;
    }

    bool CreateOverlay(const keel_xr_native_context& native, bool operate, std::string& error) {
        overlay = static_cast<vr::IVROverlay*>(native.vr_overlay);
        if (overlay == nullptr) {
            error = "OpenVR Overlay 接口不可用";
            return false;
        }
        generation = native.generation;
        const std::string overlay_title = title.empty() ? key : title;
        vr::EVROverlayError overlay_error =
            overlay->CreateOverlay(key.c_str(), overlay_title.c_str(), &handle);
        if (overlay_error != vr::VROverlayError_None || handle == vr::k_ulOverlayHandleInvalid) {
            error = "创建 Overlay 失败：" + std::string(overlay->GetOverlayErrorNameFromEnum(overlay_error));
            handle = vr::k_ulOverlayHandleInvalid;
            return false;
        }
        overlay->SetOverlayFlag(handle, vr::VROverlayFlags_IsPremultiplied, true);
        overlay->SetOverlayFlag(handle, vr::VROverlayFlags_SendVRDiscreteScrollEvents, true);
        if (stereo) overlay->SetOverlayFlag(handle, vr::VROverlayFlags_SideBySide_Parallel, true);
        // 叠放顺序：普通窗口 0，坐标轴 Gizmo 在上，轮盘最高，避免同位置被窗口遮挡
        if (is_wheel) overlay->SetOverlaySortOrder(handle, 400);
        else if (scene3d) overlay->SetOverlaySortOrder(handle, 300);
        ApplyInteractivity(operate);
        overlay->SetOverlayAlpha(handle, std::clamp(opacity, 0.0f, 1.0f));
        UpdateOverlayWidth();
        ApplyTransform();
        if (auto_show && visible && !is_wheel) {
            overlay->ShowOverlay(handle);
        }
        return true;
    }

    void DestroyOverlay() {
        if (keyboard_open && overlay != nullptr) overlay->HideKeyboard();
        keyboard_open = false;
        if (overlay != nullptr && handle != vr::k_ulOverlayHandleInvalid) {
            overlay->DestroyOverlay(handle);
        }
        handle = vr::k_ulOverlayHandleInvalid;
        overlay = nullptr;
    }

    void RenderAndSubmit(UiEngine& engine) {
        if (!surface_ready || !has_frame || overlay == nullptr || handle == vr::k_ulOverlayHandleInvalid) return;
        std::string error;
        surface.Render(frame, error);
        if (!error.empty()) {
            SetError(engine, error);
            return;
        }
        vr::Texture_t texture = {};
        texture.handle = surface.texture();
        texture.eType = vr::TextureType_DirectX;
        texture.eColorSpace = vr::ColorSpace_Auto;
        const vr::EVROverlayError overlay_error = overlay->SetOverlayTexture(handle, &texture);
        if (overlay_error != vr::VROverlayError_None) {
            SetError(engine, std::string("SetOverlayTexture 失败：") +
                                 overlay->GetOverlayErrorNameFromEnum(overlay_error));
        }
    }

    void HideKeyboardIfOpen() {
        if (keyboard_open && overlay != nullptr) overlay->HideKeyboard();
        keyboard_open = false;
    }

    void ShowKeyboard(const keel_xr_native_context& native) {
        (void)native;
        if (overlay == nullptr || handle == vr::k_ulOverlayHandleInvalid) return;
        overlay->ShowKeyboardForOverlay(handle, vr::k_EGamepadTextInputModeNormal,
                                        vr::k_EGamepadTextInputLineModeSingleLine, vr::KeyboardFlag_Modal, "输入", 128,
                                        "", 0);
        keyboard_open = true;
    }
};

EngineWindow* FindWindow(std::vector<std::unique_ptr<EngineWindow>>& windows, const std::string& key) {
    for (auto& item : windows) {
        if (item != nullptr && item->key == key) return item.get();
    }
    return nullptr;
}

/** 自建激光指针视觉：圆点命中标记与激光束两个独立 Overlay（InputMethod_None，不影响 action 输入）。 */
class PointerVisuals {
public:
    void Ensure(vr::IVROverlay* overlay, uint64_t generation) {
        if (overlay == nullptr) return;
        if (overlay_ == overlay && generation_ == generation && dot_handle_ != vr::k_ulOverlayHandleInvalid) return;
        Destroy();
        overlay_ = overlay;
        generation_ = generation;
        std::string error;
        if (!dot_surface_.Init(64, 64, 1.0f, false, error)) return;
        dot_surface_.RenderPointerDot();
        if (!beam_surface_.Init(512, 2, 1.0f, false, error)) return;
        beam_surface_.RenderPointerBeam();
        if (overlay_->CreateOverlay("keel-xr.pointer.dot", "Keel XR Pointer Dot", &dot_handle_) !=
            vr::VROverlayError_None) {
            dot_handle_ = vr::k_ulOverlayHandleInvalid;
        }
        if (overlay_->CreateOverlay("keel-xr.pointer.beam", "Keel XR Pointer Beam", &beam_handle_) !=
            vr::VROverlayError_None) {
            beam_handle_ = vr::k_ulOverlayHandleInvalid;
        }
        SetupOverlay(dot_handle_, &dot_surface_, 501);
        SetupOverlay(beam_handle_, &beam_surface_, 500);
    }

    void Destroy() {
        if (overlay_ != nullptr) {
            if (dot_handle_ != vr::k_ulOverlayHandleInvalid) overlay_->DestroyOverlay(dot_handle_);
            if (beam_handle_ != vr::k_ulOverlayHandleInvalid) overlay_->DestroyOverlay(beam_handle_);
        }
        dot_handle_ = vr::k_ulOverlayHandleInvalid;
        beam_handle_ = vr::k_ulOverlayHandleInvalid;
        overlay_ = nullptr;
        generation_ = 0;
        dot_shown_ = false;
        beam_shown_ = false;
    }

    void Update(bool show, const vr::HmdMatrix34_t& hand_pose, const vr::HmdMatrix34_t& hmd_pose, bool has_hit,
                float hit_distance, const float hit_point[3]) {
        if (overlay_ == nullptr || dot_handle_ == vr::k_ulOverlayHandleInvalid) return;
        if (!show) {
            HideIfShown(overlay_, dot_handle_, dot_shown_);
            HideIfShown(overlay_, beam_handle_, beam_shown_);
            return;
        }
        const float ox = hand_pose.m[0][3];
        const float oy = hand_pose.m[1][3];
        const float oz = hand_pose.m[2][3];
        float dx = -hand_pose.m[0][2];
        float dy = -hand_pose.m[1][2];
        float dz = -hand_pose.m[2][2];
        const float dlen = std::sqrt(dx * dx + dy * dy + dz * dz);
        if (dlen < 1e-4f) return;
        dx /= dlen;
        dy /= dlen;
        dz /= dlen;
        const float len = std::clamp(has_hit ? hit_distance - 0.01f : 1.5f, 0.05f, 5.0f);
        const float ex = ox + dx * len;
        const float ey = oy + dy * len;
        const float ez = oz + dz * len;
        const float hx = hmd_pose.m[0][3];
        const float hy = hmd_pose.m[1][3];
        const float hz = hmd_pose.m[2][3];
        // 光束 Overlay：X 沿光束，Y 为厚度方向，Z 面向头显
        const float mx = (ox + ex) * 0.5f;
        const float my = (oy + ey) * 0.5f;
        const float mz = (oz + ez) * 0.5f;
        float zx = hx - mx;
        float zy = hy - my;
        float zz = hz - mz;
        const float xdotz = dx * zx + dy * zy + dz * zz;
        zx -= dx * xdotz;
        zy -= dy * xdotz;
        zz -= dz * xdotz;
        float zl = std::sqrt(zx * zx + zy * zy + zz * zz);
        if (zl < 1e-4f) {
            zx = 0.0f;
            zy = 1.0f;
            zz = 0.0f;
            zl = 1.0f;
        }
        zx /= zl;
        zy /= zl;
        zz /= zl;
        const float yx = zy * dz - zz * dy;
        const float yy = zz * dx - zx * dz;
        const float yz = zx * dy - zy * dx;
        vr::HmdMatrix34_t beam = {};
        beam.m[0][0] = dx;
        beam.m[1][0] = dy;
        beam.m[2][0] = dz;
        beam.m[0][1] = yx;
        beam.m[1][1] = yy;
        beam.m[2][1] = yz;
        beam.m[0][2] = zx;
        beam.m[1][2] = zy;
        beam.m[2][2] = zz;
        beam.m[0][3] = mx;
        beam.m[1][3] = my;
        beam.m[2][3] = mz;
        if (beam_handle_ != vr::k_ulOverlayHandleInvalid) {
            overlay_->SetOverlayWidthInMeters(beam_handle_, len);
            overlay_->SetOverlayTransformAbsolute(beam_handle_, vr::TrackingUniverseStanding, &beam);
            if (!beam_shown_) {
                overlay_->ShowOverlay(beam_handle_);
                beam_shown_ = true;
            }
        }
        if (dot_handle_ != vr::k_ulOverlayHandleInvalid) {
            if (has_hit) {
                float px = hit_point[0];
                float py = hit_point[1];
                float pz = hit_point[2];
                // 沿指向头显方向微移，避免与窗口表面 z-fight
                float tx = hx - px;
                float ty = hy - py;
                float tz = hz - pz;
                const float tl = std::sqrt(tx * tx + ty * ty + tz * tz);
                if (tl > 1e-4f) {
                    px += tx / tl * 0.002f;
                    py += ty / tl * 0.002f;
                    pz += tz / tl * 0.002f;
                }
                vr::HmdMatrix34_t dot = {};
                for (int r = 0; r < 3; ++r) {
                    for (int c = 0; c < 3; ++c) dot.m[r][c] = hmd_pose.m[r][c];
                }
                dot.m[0][3] = px;
                dot.m[1][3] = py;
                dot.m[2][3] = pz;
                overlay_->SetOverlayWidthInMeters(dot_handle_,
                                                  std::clamp((tl * 0.012f), 0.008f, 0.024f));
                overlay_->SetOverlayTransformAbsolute(dot_handle_, vr::TrackingUniverseStanding, &dot);
                if (!dot_shown_) {
                    overlay_->ShowOverlay(dot_handle_);
                    dot_shown_ = true;
                }
            } else {
                HideIfShown(overlay_, dot_handle_, dot_shown_);
            }
        }
    }

private:
    void SetupOverlay(vr::VROverlayHandle_t& handle, D2dSurface* surface, uint32_t sort_order) {
        if (handle == vr::k_ulOverlayHandleInvalid || overlay_ == nullptr || surface == nullptr) return;
        overlay_->SetOverlayFlag(handle, vr::VROverlayFlags_IsPremultiplied, true);
        overlay_->SetOverlayFlag(handle, vr::VROverlayFlags_MakeOverlaysInteractiveIfVisible, false);
        overlay_->SetOverlayInputMethod(handle, vr::VROverlayInputMethod_None);
        overlay_->SetOverlaySortOrder(handle, sort_order);
        vr::Texture_t texture = {};
        texture.handle = surface->texture();
        texture.eType = vr::TextureType_DirectX;
        texture.eColorSpace = vr::ColorSpace_Auto;
        overlay_->SetOverlayTexture(handle, &texture);
        overlay_->SetOverlayWidthInMeters(handle, 0.1f);
        overlay_->HideOverlay(handle);
    }

    static void HideIfShown(vr::IVROverlay* overlay, vr::VROverlayHandle_t handle, bool& shown) {
        if (shown && overlay != nullptr) {
            overlay->HideOverlay(handle);
            shown = false;
        }
    }

    vr::IVROverlay* overlay_ = nullptr;
    uint64_t generation_ = 0;
    vr::VROverlayHandle_t dot_handle_ = vr::k_ulOverlayHandleInvalid;
    vr::VROverlayHandle_t beam_handle_ = vr::k_ulOverlayHandleInvalid;
    D2dSurface dot_surface_;
    D2dSurface beam_surface_;
    bool dot_shown_ = false;
    bool beam_shown_ = false;
};

/**
 * 每帧按 HMD 位姿更新 3D Surface 的 billboard 变换：位置 = 锚点沿视线朝眼睛前移 offset，
 * 朝向复制 HMD（EYE）/仅水平偏航（YAW）/固定（FIXED）。
 */
void UpdateScene3dTransform(EngineWindow& window, const vr::TrackedDevicePose_t& hmd, bool hmd_valid,
                            std::vector<std::unique_ptr<EngineWindow>>& windows) {
    if (!hmd_valid) return;
    const auto& hm = hmd.mDeviceToAbsoluteTracking;
    float ax = window.anchor_x;
    float ay = window.anchor_y;
    float az = window.anchor_z;
    if (!window.anchor_window.empty()) {
        EngineWindow* target = FindWindow(windows, window.anchor_window);
        if (target != nullptr) {
            ax = target->world_transform.m[0][3];
            ay = target->world_transform.m[1][3];
            az = target->world_transform.m[2][3];
        }
    }
    const float fx = -hm.m[0][2];
    const float fy = -hm.m[1][2];
    const float fz = -hm.m[2][2];
    vr::HmdMatrix34_t m = {};
    if (window.scene3d_billboard == KEEL_XR_SCENE3D_BILLBOARD_FIXED) {
        m = IdentityMat34();
        m.m[0][3] = ax;
        m.m[1][3] = ay;
        m.m[2][3] = az;
    } else {
        if (window.scene3d_billboard == KEEL_XR_SCENE3D_BILLBOARD_YAW) {
            // 只取水平朝向：面板 +Z 指向眼睛方向（-forward），+Y 保持竖直
            const float flen = std::sqrt(fx * fx + fz * fz);
            const float zx = flen > 1e-4f ? -fx / flen : 0.0f;
            const float zz = flen > 1e-4f ? -fz / flen : -1.0f;
            m.m[0][0] = zz;
            m.m[1][0] = 0.0f;
            m.m[2][0] = -zx;
            m.m[0][1] = 0.0f;
            m.m[1][1] = 1.0f;
            m.m[2][1] = 0.0f;
            m.m[0][2] = zx;
            m.m[1][2] = 0.0f;
            m.m[2][2] = zz;
        } else {
            for (int r = 0; r < 3; ++r) {
                for (int c = 0; c < 3; ++c) m.m[r][c] = hm.m[r][c];
            }
        }
        m.m[0][3] = ax - fx * window.anchor_offset;
        m.m[1][3] = ay - fy * window.anchor_offset;
        m.m[2][3] = az - fz * window.anchor_offset;
        ApplyLocalRotation(m, window.rot_yaw, window.rot_pitch, window.rot_roll);
    }
    window.world_transform = m;
    if (window.overlay != nullptr && window.handle != vr::k_ulOverlayHandleInvalid) {
        window.overlay->SetOverlayTransformAbsolute(window.handle, vr::TrackingUniverseStanding, &m);
    }
}

void PollWindowOverlayEvents(UiEngine& engine, vr::IVRSystem* system, EngineWindow& window, bool suppress_mouse,
                             bool pass_mouse_up, const std::string* capture_key, float* capture_radius_target) {
    if (window.overlay == nullptr || window.handle == vr::k_ulOverlayHandleInvalid) return;
    vr::VREvent_t event = {};
    while (window.overlay->PollNextOverlayEvent(window.handle, &event, sizeof(event))) {
        keel_xr_window_event out = {};
        SetEventKey(out, window.key);
        out.pointer = PointerIdForDevice(system, event.trackedDeviceIndex);
        switch (event.eventType) {
            case vr::VREvent_MouseMove:
            case vr::VREvent_MouseButtonDown:
            case vr::VREvent_MouseButtonUp: {
                if (window.is_wheel) break;
                // 捕获期间抑制鼠标移动/按下，避免移动/缩放窗口后坐标反馈；鼠标抬起仅在无法读取按键时兜底放行
                if (suppress_mouse && !(event.eventType == vr::VREvent_MouseButtonUp && pass_mouse_up)) break;
                const float pw = static_cast<float>(std::max(1u, window.surface.per_eye_width_px()));
                const float ph = static_cast<float>(std::max(1u, window.surface.per_eye_height_px()));
                const float x = std::clamp(event.data.mouse.x / pw, 0.0f, 1.0f);
                const float y = 1.0f - std::clamp(event.data.mouse.y / ph, 0.0f, 1.0f);
                if (event.eventType == vr::VREvent_MouseButtonDown) {
                    engine.last_overlay_mouse_key = window.key;
                    engine.last_overlay_mouse_x = x;
                    engine.last_overlay_mouse_y = y;
                    engine.last_overlay_mouse_device = event.trackedDeviceIndex;
                }
                if (event.eventType == vr::VREvent_MouseMove) {
                    out.type = KEEL_XR_UI_EVENT_POINTER_MOVE;
                } else {
                    out.type = event.eventType == vr::VREvent_MouseButtonDown ? KEEL_XR_UI_EVENT_POINTER_DOWN
                                                                              : KEEL_XR_UI_EVENT_POINTER_UP;
                    if ((event.data.mouse.button & vr::VRMouseButton_Left) != 0) {
                        out.button = 0;
                    } else if ((event.data.mouse.button & vr::VRMouseButton_Right) != 0) {
                        out.button = 1;
                    } else {
                        out.button = 2;
                    }
                }
                out.x = x;
                out.y = y;
                PushEvent(engine, out);
                break;
            }
            case vr::VREvent_MouseLeave: {
                if (window.is_wheel || suppress_mouse) break;
                // 激光离开窗口：通知宿主清除悬停（空 key + 负坐标）
                keel_xr_window_event leave = {};
                leave.type = KEEL_XR_UI_EVENT_POINTER_MOVE;
                leave.x = -1.0f;
                leave.y = -1.0f;
                leave.pointer = PointerIdForDevice(system, event.trackedDeviceIndex);
                PushEvent(engine, leave);
                break;
            }
            case vr::VREvent_ScrollDiscrete:
            case vr::VREvent_ScrollSmooth: {
                if (window.is_wheel) break;
                if (suppress_mouse) {
                    // 拖拽捕获期间（按住扳机）SteamVR 把摇杆翻译成 Overlay 滚轮事件；直接用于调窗口远近，
                    // 不依赖 IVRInput Stick action（与 VRChat 共用输入时可能被场景应用占用）。
                    if (capture_key != nullptr && capture_radius_target != nullptr && *capture_key == window.key) {
                        const float delta = event.data.scroll.ydelta;
                        if (std::fabs(delta) > 1e-4f) {
                            *capture_radius_target =
                                std::clamp(*capture_radius_target + delta * 0.05f, 0.5f, 5.0f);
                        }
                    }
                    break;
                }
                out.type = KEEL_XR_UI_EVENT_WHEEL;
                out.wheel = -event.data.scroll.ydelta;
                PushEvent(engine, out);
                break;
            }
            case vr::VREvent_KeyboardCharInput: {
                std::vector<uint32_t> codes;
                AppendUtf8Codepoints(event.data.keyboard.cNewInput, codes);
                for (uint32_t code : codes) {
                    keel_xr_window_event key_event = {};
                    SetEventKey(key_event, window.key);
                    if (code == 0x08 || code == 0x7F) {
                        key_event.type = KEEL_XR_UI_EVENT_KEY_BACKSPACE;
                    } else if (code == '\n' || code == '\r') {
                        key_event.type = KEEL_XR_UI_EVENT_KEY_ENTER;
                    } else {
                        key_event.type = KEEL_XR_UI_EVENT_KEY_CHAR;
                        key_event.codepoint = code;
                    }
                    PushEvent(engine, key_event);
                }
                break;
            }
            case vr::VREvent_KeyboardDone: {
                out.type = KEEL_XR_UI_EVENT_KEY_ENTER;
                PushEvent(engine, out);
                break;
            }
            case vr::VREvent_KeyboardClosed: {
                out.type = KEEL_XR_UI_EVENT_KEY_CLOSE;
                PushEvent(engine, out);
                window.keyboard_open = false;
                break;
            }
            default:
                break;
        }
    }
}

/** 控制器射线与窗口面板求交（面板局部 +X 右、+Y 上、+Z 朝观察者，uv 左上原点）。 */
bool IntersectWindowRay(const EngineWindow& window, const vr::HmdMatrix34_t& panel,
                        const vr::HmdMatrix34_t& device, bool bounded, float& out_t, float& out_x, float& out_y) {
    const float cx = panel.m[0][3];
    const float cy = panel.m[1][3];
    const float cz = panel.m[2][3];
    const float rx = panel.m[0][0];
    const float ry = panel.m[1][0];
    const float rz = panel.m[2][0];
    const float ux = panel.m[0][1];
    const float uy = panel.m[1][1];
    const float uz = panel.m[2][1];
    const float nx = panel.m[0][2];
    const float ny = panel.m[1][2];
    const float nz = panel.m[2][2];
    float dx = -device.m[0][2];
    float dy = -device.m[1][2];
    float dz = -device.m[2][2];
    const float dlen = std::sqrt(dx * dx + dy * dy + dz * dz);
    if (dlen < 1e-6f) return false;
    dx /= dlen;
    dy /= dlen;
    dz /= dlen;
    const float ox = device.m[0][3];
    const float oy = device.m[1][3];
    const float oz = device.m[2][3];
    const float denom = nx * dx + ny * dy + nz * dz;
    if (std::fabs(denom) < 1e-5f) return false;
    const float t = ((cx - ox) * nx + (cy - oy) * ny + (cz - oz) * nz) / denom;
    if (t <= 0.02f) return false;
    const float hx = ox + dx * t - cx;
    const float hy = oy + dy * t - cy;
    const float hz = oz + dz * t - cz;
    const float half_w = window.overlay_width_meters() * 0.5f;
    const float aspect = static_cast<float>(std::max(1u, window.surface_w_dp)) /
                         static_cast<float>(std::max(1u, window.surface_h_dp));
    const float half_h = half_w / std::max(aspect, 0.05f);
    const float s = (hx * rx + hy * ry + hz * rz) / half_w;
    const float u = (hx * ux + hy * uy + hz * uz) / half_h;
    if (bounded && (std::fabs(s) > 1.0f || std::fabs(u) > 1.0f)) return false;
    out_t = t;
    out_x = (s + 1.0f) * 0.5f;
    out_y = (1.0f - u) * 0.5f;
    return true;
}

struct PointerPumpState {
    /**
     * 单手独立指针状态；下标为动作 slot：0=左手，1=右手。
     * 两只手可同时悬停/按下不同目标（例如左手按住 Shift、右手点 A），松开一只手不会抢走另一只手的状态。
     */
    struct HandState {
        bool outside_down = false;
        bool button_down = false;
        bool prev_trigger = false;
        std::string hover_key;
        float hover_x = -1.0f;
        float hover_y = -1.0f;
        std::string down_key;
        float down_x = -1.0f;
        float down_y = -1.0f;
        std::chrono::steady_clock::time_point last_scroll = std::chrono::steady_clock::now();
    };
    HandState hands[2];
};

struct PointerCaptureState {
    bool active = false;
    bool initial_sent = false;
    bool has_release_mask = false;
    bool button_was_down = false;
    uint64_t release_mask = 0;
    int trigger_slot = -1;
    int32_t mode = KEEL_XR_UI_CAPTURE_MODE_PLANE;
    std::string key;
    vr::HmdMatrix34_t panel = IdentityMat34();
    float half_w = 0.1f;
    float half_h = 0.1f;
    vr::TrackedDeviceIndex_t hand = vr::k_unTrackedDeviceIndexInvalid;
    /* 捕获开始时用「鼠标按下的世界点 - 手柄位置」校准出的手柄局部射线方向，消除设备位姿与激光射线夹角偏差。 */
    float local_dir[3] = {0.0f, 0.0f, -1.0f};
    float last_x = 0.5f;
    float last_y = 0.5f;
    float smooth_x = 0.5f;
    float smooth_y = 0.5f;
    /* 圆柱面拖拽（mode=CYLINDER_MOVE）：轴心=捕获时头显水平位置，窗口沿圆柱面移动并始终面向用户。 */
    AnchorBase base;
    float grab_s = 0.0f;
    float grab_u = 0.0f;
    float radius_target = 1.0f;
    float radius_smooth = 1.0f;
    float phi_smooth = 0.0f;
    float z_smooth = 1.15f;
    float applied_az = 0.0f;
    float applied_radius = 1.0f;
    float applied_height = 1.15f;
    std::chrono::steady_clock::time_point last_update = std::chrono::steady_clock::now();
    std::chrono::steady_clock::time_point last_debug = std::chrono::steady_clock::now();
};

struct StickDebugInfo {
    bool action_valid = false;
    int32_t action_error = 0;
    bool action_active = false;
    float action_y = 0.0f;
    int32_t dev_error = 0;
    bool dev_active = false;
    float dev_y = 0.0f;
    bool bindings_ready = false;
    bool submit_ok = false;
    uint64_t action_set = 0;
    uint64_t stick_action = 0;
    uint64_t trigger_action = 0;
    uint64_t dev_left = 0;
    uint64_t dev_right = 0;
    int32_t wheel_active = 0;
    int32_t trigger_active_mask = 0;
    int32_t trigger_state_mask = 0;
    int32_t source_error[2] = {0, 0};
    int32_t operate = 0;
    int32_t mask = 0;
};

struct LegacyStickRead {
    bool state_ok = false;
    bool active = false;
    int axis = -1;
    int axis_type = -1;
    int right_index = -1;
    float y = 0.0f;
};

/** 面板冻结平面上归一化坐标对应的世界点。 */
void FrozenPanelPoint(const vr::HmdMatrix34_t& panel, float half_w, float half_h, float nx, float ny, float out[3]) {
    const float s = (nx * 2.0f - 1.0f) * half_w;
    const float u = (1.0f - ny * 2.0f) * half_h;
    out[0] = panel.m[0][3] + panel.m[0][0] * s + panel.m[0][1] * u;
    out[1] = panel.m[1][3] + panel.m[1][0] * s + panel.m[1][1] * u;
    out[2] = panel.m[2][3] + panel.m[2][0] * s + panel.m[2][1] * u;
}

/** 任意原点/方向射线与冻结面板求交，返回不做 0..1 限制的归一化坐标（用于拖拽越界/缩放）。 */
bool IntersectFrozenPanelDir(const vr::HmdMatrix34_t& panel, float half_w, float half_h, float ox, float oy, float oz,
                             float fx, float fy, float fz, float& out_x, float& out_y) {
    const float cx = panel.m[0][3];
    const float cy = panel.m[1][3];
    const float cz = panel.m[2][3];
    const float nx = panel.m[0][2];
    const float ny = panel.m[1][2];
    const float nz = panel.m[2][2];
    const float denom = fx * nx + fy * ny + fz * nz;
    if (std::fabs(denom) < 1e-6f) return false;
    const float t = ((cx - ox) * nx + (cy - oy) * ny + (cz - oz) * nz) / denom;
    if (t <= 0.05f || t > 8.0f) return false;
    const float dx = ox + fx * t - cx;
    const float dy = oy + fy * t - cy;
    const float dz = oz + fz * t - cz;
    const float s = (dx * panel.m[0][0] + dy * panel.m[1][0] + dz * panel.m[2][0]) / std::max(1e-4f, half_w);
    const float u = (dx * panel.m[0][1] + dy * panel.m[1][1] + dz * panel.m[2][1]) / std::max(1e-4f, half_h);
    out_x = (s + 1.0f) * 0.5f;
    out_y = (1.0f - u) * 0.5f;
    return true;
}

float NormalizeAngleRad(float angle) {
    while (angle > static_cast<float>(kPi)) angle -= 2.0f * static_cast<float>(kPi);
    while (angle < -static_cast<float>(kPi)) angle += 2.0f * static_cast<float>(kPi);
    return angle;
}

void EmitDragPose(UiEngine& engine, const std::string& key, float azimuth_deg, float radius_m, float height_m) {
    keel_xr_window_event out = {};
    out.type = KEEL_XR_UI_EVENT_DRAG_POSE;
    SetEventKey(out, key);
    out.x = azimuth_deg;
    out.y = radius_m;
    out.wheel = height_m;
    PushEvent(engine, out);
}

/** 拖拽窗口直接更新极坐标位姿并同步 Overlay 变换（不入宿主效果队列，避免回声）。 */
void ApplyMovePose(EngineWindow& window, float azimuth_rad, float radius, float height) {
    window.follow_head = false;
    window.azimuth_rad = azimuth_rad;
    window.radius = radius;
    window.height = height;
    window.RecomputeWorldTransform();
    if (window.overlay != nullptr && window.handle != vr::k_ulOverlayHandleInvalid) {
        window.overlay->SetOverlayTransformAbsolute(window.handle, vr::TrackingUniverseStanding,
                                                    &window.world_transform);
    }
}

/** 手柄射线与竖直圆柱面求交，返回交点相对轴心的方位角与高度。 */
bool IntersectVerticalCylinder(const AnchorBase& base, float radius, float ox, float oy, float oz, float fx,
                               float fy, float fz, float& out_azimuth, float& out_height) {
    const float rx = ox - base.x;
    const float rz = oz - base.z;
    const float a = fx * fx + fz * fz;
    if (a < 1e-6f) return false;
    const float b = 2.0f * (rx * fx + rz * fz);
    const float c = rx * rx + rz * rz - radius * radius;
    const float disc = b * b - 4.0f * a * c;
    if (disc < 0.0f) return false;
    const float sqrt_disc = std::sqrt(disc);
    const float t1 = (-b - sqrt_disc) / (2.0f * a);
    const float t2 = (-b + sqrt_disc) / (2.0f * a);
    float t = 0.0f;
    if (t1 > 0.05f) t = t1;
    else if (t2 > 0.05f) t = t2;
    else return false;
    if (t > 8.0f) return false;
    const float px = ox + fx * t;
    const float pz = oz + fz * t;
    const float vx = px - base.x;
    const float vz = pz - base.z;
    const float fdot = vx * base.forward_x + vz * base.forward_z;
    const float rdot = vx * base.right_x + vz * base.right_z;
    out_azimuth = std::atan2(rdot, fdot);
    out_height = oy + fy * t;
    return true;
}

/** 旧控制器状态回退：按设备属性寻找摇杆轴（Oculus Touch Axis0 / Index Axis3）。 */
LegacyStickRead ReadLegacyRightStickY(vr::IVRSystem* system) {
    LegacyStickRead result;
    if (system == nullptr) return result;
    const vr::TrackedDeviceIndex_t right =
        system->GetTrackedDeviceIndexForControllerRole(vr::TrackedControllerRole_RightHand);
    result.right_index = static_cast<int>(right);
    if (right == vr::k_unTrackedDeviceIndexInvalid) return result;
    vr::VRControllerState_t state = {};
    {
        vr::TrackedDevicePose_t throwaway = {};
        if (!system->GetControllerStateWithPose(vr::TrackingUniverseStanding, right, &state, sizeof(state),
                                                &throwaway)) {
            if (!system->GetControllerState(right, &state, sizeof(state))) return result;
        }
    }
    result.state_ok = true;
    for (uint32_t axis = 0; axis < vr::k_unControllerStateAxisCount; ++axis) {
        const int32_t type = system->GetInt32TrackedDeviceProperty(
            right, static_cast<vr::ETrackedDeviceProperty>(static_cast<int32_t>(vr::Prop_Axis0Type_Int32) +
                                                           static_cast<int32_t>(axis)));
        result.axis = static_cast<int>(axis);
        result.axis_type = type;
        if (type == vr::k_eControllerAxis_Joystick) {
            result.active = true;
            result.y = state.rAxis[axis].y;
            return result;
        }
    }
    return result;
}

/**
 * 圆柱面拖拽：窗口在「轴心=捕获时头显水平位置、半径=窗口中心到轴心距离」的圆柱面上移动，
 * 窗口朝向始终沿圆柱切面（面向用户）。抓取点固定在窗口局部 (grab_s, grab_u)，
 * 反解使抓取点落在手柄射线与「过抓取点的同轴圆柱（半径 sqrt(R^2+s0^2)）」交点上，
 * 这样右摇杆改变 R 时抓取点仍跟随激光，角度偏移随半径按 atan2(s0, R) 同步修正。
 */
void UpdateCylinderDrag(UiEngine& engine, EngineWindow& window, PointerCaptureState& capture,
                        const vr::TrackedDevicePose_t& hand_pose, float stick_y, bool stick_active) {
    const auto now = std::chrono::steady_clock::now();
    float dt = std::chrono::duration<float>(now - capture.last_update).count();
    capture.last_update = now;
    dt = std::clamp(dt, 0.0f, 0.1f);
    float stick = stick_active ? std::clamp(stick_y, -1.0f, 1.0f) : 0.0f;
    if (std::fabs(stick) < kMoveStickDeadzone) {
        stick = 0.0f;
    } else {
        stick = (stick - std::copysign(kMoveStickDeadzone, stick)) / (1.0f - kMoveStickDeadzone);
    }
    if (stick != 0.0f) {
        capture.radius_target = std::clamp(capture.radius_target + stick * kMoveStickRadiusSpeed * dt,
                                           kMoveMinRadiusMeters, kMoveMaxRadiusMeters);
    }
    const vr::HmdMatrix34_t& m = hand_pose.mDeviceToAbsoluteTracking;
    const float ox = m.m[0][3];
    const float oy = m.m[1][3];
    const float oz = m.m[2][3];
    const float fx = m.m[0][0] * capture.local_dir[0] + m.m[0][1] * capture.local_dir[1] +
                     m.m[0][2] * capture.local_dir[2];
    const float fy = m.m[1][0] * capture.local_dir[0] + m.m[1][1] * capture.local_dir[1] +
                     m.m[1][2] * capture.local_dir[2];
    const float fz = m.m[2][0] * capture.local_dir[0] + m.m[2][1] * capture.local_dir[1] +
                     m.m[2][2] * capture.local_dir[2];
    const float point_radius = std::sqrt(capture.radius_target * capture.radius_target +
                                         capture.grab_s * capture.grab_s);
    float target_phi = capture.phi_smooth;
    float target_z = capture.z_smooth;
    float hit_phi = 0.0f;
    float hit_z = 0.0f;
    if (IntersectVerticalCylinder(capture.base, point_radius, ox, oy, oz, fx, fy, fz, hit_phi, hit_z)) {
        target_phi = hit_phi;
        target_z = hit_z;
    }
    // 低通 + 死区：过滤手柄追踪微抖，避免静止握持时窗口持续颤动
    const float alpha = 0.35f;
    const float dphi = NormalizeAngleRad(target_phi - capture.phi_smooth);
    capture.phi_smooth = NormalizeAngleRad(capture.phi_smooth + dphi * alpha);
    capture.z_smooth += (target_z - capture.z_smooth) * alpha;
    capture.radius_smooth += (capture.radius_target - capture.radius_smooth) * alpha;
    const float applied_radius = std::clamp(capture.radius_smooth, kMoveMinRadiusMeters, kMoveMaxRadiusMeters);
    const float applied_height = std::clamp(capture.z_smooth - capture.grab_u, kMoveMinHeightMeters, kMoveMaxHeightMeters);
    const float applied_az = NormalizeAngleRad(capture.phi_smooth - std::atan2(capture.grab_s, applied_radius));
    if (std::fabs(NormalizeAngleRad(applied_az - capture.applied_az)) < 2e-4f &&
        std::fabs(applied_radius - capture.applied_radius) < 2e-4f &&
        std::fabs(applied_height - capture.applied_height) < 2e-4f) {
        return;
    }
    capture.applied_az = applied_az;
    capture.applied_radius = applied_radius;
    capture.applied_height = applied_height;
    window.base = capture.base;
    ApplyMovePose(window, applied_az, applied_radius, applied_height);
    EmitDragPose(engine, window.key, applied_az * 180.0f / static_cast<float>(kPi), applied_radius, applied_height);
}

/** 捕获期间用持握手柄的校准射线生成指针坐标（PLANE）或直接求解圆柱面位姿（CYLINDER）；按键释放时补发 POINTER_UP。 */
void PollPointerCapture(UiEngine& engine, std::vector<std::unique_ptr<EngineWindow>>& windows,
                        vr::IVRSystem* system, PointerCaptureState& capture, const bool* trigger_held,
                        float stick_y, bool stick_active, const StickDebugInfo& stick_debug) {
    if (!capture.active) return;
    if (system == nullptr || capture.hand == vr::k_unTrackedDeviceIndexInvalid) {
        capture = PointerCaptureState{};
        return;
    }
    const int32_t capture_pointer = PointerIdForDevice(system, capture.hand);
    // 位姿统一用 GetDeviceToAbsoluteTrackingPose（与轮盘光标同一条已知可用路径），
    // 控制器按键状态作为可选补充，避免 GetControllerStateWithPose 在覆盖层应用里失败导致捕获失效
    vr::TrackedDevicePose_t poses[vr::k_unMaxTrackedDeviceCount] = {};
    system->GetDeviceToAbsoluteTrackingPose(vr::TrackingUniverseStanding, 0.0f, poses,
                                            vr::k_unMaxTrackedDeviceCount);
    const vr::TrackedDevicePose_t& pose = poses[capture.hand];
    if (!pose.bPoseIsValid) return;
    vr::VRControllerState_t controller_state = {};
    bool has_state = false;
    {
        vr::TrackedDevicePose_t throwaway = {};
        has_state = system->GetControllerStateWithPose(vr::TrackingUniverseStanding, capture.hand, &controller_state,
                                                       sizeof(controller_state), &throwaway);
        if (!has_state) {
            has_state = system->GetControllerState(capture.hand, &controller_state, sizeof(controller_state));
        }
    }
    bool button_down = false;
    if (trigger_held != nullptr && capture.trigger_slot >= 0 && capture.trigger_slot < 2) {
        button_down = trigger_held[capture.trigger_slot];
    }
    if (has_state && capture.has_release_mask && (controller_state.ulButtonPressed & capture.release_mask) != 0) {
        button_down = true;
    }
    if (capture.button_was_down && !button_down) {
        PushPointerEvent(engine, KEEL_XR_UI_EVENT_POINTER_UP, capture.key, capture.last_x, capture.last_y, 0, 0.0f,
                         capture_pointer);
        capture = PointerCaptureState{};
        return;
    }
    if (capture.mode == KEEL_XR_UI_CAPTURE_MODE_CYLINDER) {
        EngineWindow* target = FindWindow(windows, capture.key);
        if (target == nullptr) {
            PushPointerEvent(engine, KEEL_XR_UI_EVENT_POINTER_UP, capture.key, capture.last_x, capture.last_y, 0, 0.0f,
                             capture_pointer);
            capture = PointerCaptureState{};
            return;
        }
        float move_stick = stick_y;
        bool move_stick_active = stick_active;
        const LegacyStickRead legacy = ReadLegacyRightStickY(system);
        if (legacy.active && (!move_stick_active || std::fabs(legacy.y) > std::fabs(move_stick))) {
            move_stick = legacy.y;
            move_stick_active = true;
        }
        const auto debug_now = std::chrono::steady_clock::now();
        if (debug_now - capture.last_debug >= std::chrono::milliseconds(500)) {
            capture.last_debug = debug_now;
            char buffer[120] = {};
            snprintf(buffer, sizeof(buffer),
                     "op=%d mk=%d se=%d,%d dl=%d dr=%d s=%d wA=%d tA=%d tS=%d "
                     "L(%d/%d/ri%d/%.2f) A(%d/%d/%.2f) D(%d/%d/%.2f) r=%.2f",
                     stick_debug.operate, stick_debug.mask, stick_debug.source_error[0], stick_debug.source_error[1],
                     stick_debug.dev_left != vr::k_ulInvalidInputValueHandle ? 1 : 0,
                     stick_debug.dev_right != vr::k_ulInvalidInputValueHandle ? 1 : 0,
                     stick_debug.submit_ok ? 1 : 0, stick_debug.wheel_active, stick_debug.trigger_active_mask,
                     stick_debug.trigger_state_mask, legacy.state_ok ? 1 : 0, legacy.active ? 1 : 0,
                     legacy.right_index, legacy.y, stick_debug.action_error,
                     stick_debug.action_active ? 1 : 0, stick_debug.action_y, stick_debug.dev_error,
                     stick_debug.dev_active ? 1 : 0, stick_debug.dev_y, capture.radius_target);
            keel_xr_window_event out = {};
            out.type = KEEL_XR_UI_EVENT_STICK_DEBUG;
            std::strncpy(out.key, buffer, sizeof(out.key) - 1);
            PushEvent(engine, out);
        }
        UpdateCylinderDrag(engine, *target, capture, pose, move_stick, move_stick_active);
        return;
    }
    if (!capture.initial_sent) {
        // 捕获激活后先补发初始点（按下位置），让宿主 rebase 到原生捕获坐标基准
        capture.initial_sent = true;
        PushPointerEvent(engine, KEEL_XR_UI_EVENT_POINTER_MOVE, capture.key, capture.last_x, capture.last_y, 0,
                         7777.0f, capture_pointer);
        return;
    }
    const vr::HmdMatrix34_t& m = pose.mDeviceToAbsoluteTracking;
    const float ox = m.m[0][3];
    const float oy = m.m[1][3];
    const float oz = m.m[2][3];
    const float fx = m.m[0][0] * capture.local_dir[0] + m.m[0][1] * capture.local_dir[1] +
                     m.m[0][2] * capture.local_dir[2];
    const float fy = m.m[1][0] * capture.local_dir[0] + m.m[1][1] * capture.local_dir[1] +
                     m.m[1][2] * capture.local_dir[2];
    const float fz = m.m[2][0] * capture.local_dir[0] + m.m[2][1] * capture.local_dir[1] +
                     m.m[2][2] * capture.local_dir[2];
    float nx = 0.5f;
    float ny = 0.5f;
    if (!IntersectFrozenPanelDir(capture.panel, capture.half_w, capture.half_h, ox, oy, oz, fx, fy, fz, nx, ny)) {
        return;
    }
    nx = std::clamp(nx, -2.0f, 3.0f);
    ny = std::clamp(ny, -2.0f, 3.0f);
    // 低通 + 死区：过滤手柄追踪微抖，避免静止握持时窗口持续颤动
    const float alpha = 0.35f;
    capture.smooth_x += (nx - capture.smooth_x) * alpha;
    capture.smooth_y += (ny - capture.smooth_y) * alpha;
    if (std::fabs(capture.smooth_x - capture.last_x) < 8e-4f &&
        std::fabs(capture.smooth_y - capture.last_y) < 8e-4f) {
        return;
    }
    capture.last_x = capture.smooth_x;
    capture.last_y = capture.smooth_y;
    // wheel 写哨兵值，宿主日志可区分原生捕获坐标与 SteamVR 鼠标事件
    PushPointerEvent(engine, KEEL_XR_UI_EVENT_POINTER_MOVE, capture.key, capture.last_x, capture.last_y, 0, 7777.0f,
                     capture_pointer);
}

/**
 * 自建激光指针系统（参考 EasyVR 架构）：窗口 Overlay 全部 InputMethod_None，
 * 不使用 SteamVR 全局激光鼠标模式（否则 IVRInput action 全失效）。
 * 这里用控制器位姿射线做窗口命中、悬停/按下/抬起/滚轮投递与窗口外点击退出，并更新自绘激光束与命中圆点。
 */
void PollWindowsPointer(UiEngine& engine, const std::vector<std::unique_ptr<EngineWindow>>& windows,
                        vr::IVRSystem* system, const vr::TrackedDevicePose_t& hmd_pose, bool hmd_valid,
                        PointerPumpState& state, bool capture_active, const bool* trigger_held, float stick_y,
                        bool stick_active, PointerVisuals& visuals,
                        const vr::VRInputValueHandle_t* hand_sources,
                        vr::TrackedDeviceIndex_t capture_hand) {
    if (system == nullptr) {
        visuals.Update(false, {}, hmd_pose.mDeviceToAbsoluteTracking, false, 1.0f, nullptr);
        return;
    }
    auto panelFor = [&](const EngineWindow& window, vr::HmdMatrix34_t& panel) -> bool {
        if (window.follow_head) {
            if (!hmd_valid) return false;
            panel = MultiplyMat34(hmd_pose.mDeviceToAbsoluteTracking, window.local_transform);
            return true;
        }
        panel = window.world_transform;
        return true;
    };

    vr::TrackedDevicePose_t poses[vr::k_unMaxTrackedDeviceCount] = {};
    system->GetDeviceToAbsoluteTrackingPose(vr::TrackingUniverseStanding, 0.0f, poses, vr::k_unMaxTrackedDeviceCount);
    const vr::TrackedDeviceIndex_t hand_indices[2] = {
        system->GetTrackedDeviceIndexForControllerRole(vr::TrackedControllerRole_RightHand),
        system->GetTrackedDeviceIndexForControllerRole(vr::TrackedControllerRole_LeftHand),
    };
    const int hand_slots[2] = {1, 0};
    struct RayHit {
        bool valid = false;
        std::string key;
        float x = 0.0f;
        float y = 0.0f;
        float t = 0.0f;
    };
    RayHit hits[2];
    vr::HmdMatrix34_t aim_poses[2] = {};
    bool aim_ok[2] = {false, false};
    const bool wheel_active = engine.wheel_active_mask.load() != 0;
    if (!wheel_active) {
        for (int h = 0; h < 2; ++h) {
            const vr::TrackedDeviceIndex_t index = hand_indices[h];
            if (index == vr::k_unTrackedDeviceIndexInvalid || index >= vr::k_unMaxTrackedDeviceCount) continue;
            const vr::TrackedDevicePose_t& pose = poses[index];
            if (!pose.bPoseIsValid) continue;
            const vr::VRInputValueHandle_t source =
                hand_sources != nullptr ? hand_sources[hand_slots[h]] : vr::k_ulInvalidInputValueHandle;
            aim_poses[h] = ResolvePointerPose(system, source, index, pose.mDeviceToAbsoluteTracking);
            aim_ok[h] = true;
            float best_t = 1e9f;
            for (const auto& item : windows) {
                if (item == nullptr || item->is_wheel || !item->visible || !item->surface_ready ||
                    item->handle == vr::k_ulOverlayHandleInvalid) {
                    continue;
                }
                if (item->scene3d && !item->receives_pointer) continue;
                vr::HmdMatrix34_t panel = {};
                if (!panelFor(*item, panel)) continue;
                float t = 0.0f;
                float nx = 0.0f;
                float ny = 0.0f;
                if (IntersectWindowRay(*item, panel, aim_poses[h], true, t, nx, ny) && t < best_t) {
                    best_t = t;
                    hits[h].valid = true;
                    hits[h].key = item->key;
                    hits[h].x = nx;
                    hits[h].y = ny;
                    hits[h].t = t;
                }
            }
        }
    }
    const bool operate = engine.operate_mode.load() != 0;
    // trigger_held 按动作 slot 索引：0=左手 / 1=右手
    const bool trig_slot[2] = {trigger_held != nullptr && trigger_held[0], trigger_held != nullptr && trigger_held[1]};
    auto cancelHand = [&](int slot) {
        auto& hs = state.hands[slot];
        const int32_t pointer_id = PointerIdForSlot(slot);
        if (hs.outside_down) {
            hs.outside_down = false;
            PushPointerEvent(engine, KEEL_XR_UI_EVENT_POINTER_UP, "", -1.0f, -1.0f, 0, 0.0f, pointer_id);
        }
        hs.button_down = false;
        hs.down_key.clear();
        if (!hs.hover_key.empty()) {
            PushPointerEvent(engine, KEEL_XR_UI_EVENT_POINTER_MOVE, "", -1.0f, -1.0f, 0, 0.0f, pointer_id);
            hs.hover_key.clear();
            hs.hover_x = -1.0f;
            hs.hover_y = -1.0f;
        }
        hs.prev_trigger = trig_slot[slot];
    };
    if (wheel_active) {
        // 轮盘展开期间窗口交互完全让位：冻结 pointer_interacting_mask，避免激光扫过轮盘下方窗口时
        // 该位翻转导致 action set 优先级变化、SteamVR 瞬时失活 X 键被误判为松开而反复开关轮盘。
        for (int slot = 0; slot < 2; ++slot) cancelHand(slot);
        visuals.Update(false, {}, hmd_pose.mDeviceToAbsoluteTracking, false, 1.0f, nullptr);
        if (!operate) engine.pointer_interacting_mask.store(0);
        return;
    }
    // EasyVR 方案：仅当某只手的激光命中（或正在捕获）我们窗口时，把该手 action set 优先级提到最大，
    // 使 SteamVR 屏蔽场景应用（VRChat）对这些源（扳机/摇杆/握持/X）的绑定；离开窗口即恢复 0。
    int32_t interacting_mask = 0;
    if (operate) {
        for (int h = 0; h < 2; ++h) {
            if (hits[h].valid) interacting_mask |= (1 << hand_slots[h]);
            if (capture_active && capture_hand != vr::k_unTrackedDeviceIndexInvalid &&
                hand_indices[h] == capture_hand) {
                interacting_mask |= (1 << hand_slots[h]);
            }
        }
    }
    engine.pointer_interacting_mask.store(interacting_mask);
    if (!operate || capture_active) {
        for (int slot = 0; slot < 2; ++slot) cancelHand(slot);
        return;
    }

    // 双手各自维护悬停/按下/抬起状态，按 pointer 身份投递事件：
    // 左手按住某键时右手可以同时按另一个键，两只手的指针互不抢占。
    int visual_hand = -1;
    int visual_score = -1;
    for (int h = 0; h < 2; ++h) {
        const int slot = hand_slots[h];
        const int32_t pointer_id = PointerIdForSlot(slot);
        auto& hs = state.hands[slot];
        const vr::TrackedDeviceIndex_t hand_index = hand_indices[h];
        const bool pose_ok = hand_index != vr::k_unTrackedDeviceIndexInvalid &&
                             hand_index < vr::k_unMaxTrackedDeviceCount && poses[hand_index].bPoseIsValid &&
                             aim_ok[h];
        const RayHit hit = pose_ok ? hits[h] : RayHit{};
        if (hit.valid) {
            if (hs.hover_key != hit.key || std::fabs(hit.x - hs.hover_x) > 1e-4f ||
                std::fabs(hit.y - hs.hover_y) > 1e-4f) {
                PushPointerEvent(engine, KEEL_XR_UI_EVENT_POINTER_MOVE, hit.key, hit.x, hit.y, 0, 0.0f, pointer_id);
                hs.hover_key = hit.key;
                hs.hover_x = hit.x;
                hs.hover_y = hit.y;
            }
        } else if (!hs.hover_key.empty()) {
            PushPointerEvent(engine, KEEL_XR_UI_EVENT_POINTER_MOVE, "", -1.0f, -1.0f, 0, 0.0f, pointer_id);
            hs.hover_key.clear();
            hs.hover_x = -1.0f;
            hs.hover_y = -1.0f;
        }

        const bool trig_down = pose_ok && trig_slot[slot];
        if (trig_down && !hs.prev_trigger && !hs.button_down) {
            hs.button_down = true;
            if (hit.valid) {
                hs.down_key = hit.key;
                hs.down_x = hit.x;
                hs.down_y = hit.y;
                engine.last_overlay_mouse_key = hit.key;
                engine.last_overlay_mouse_x = hit.x;
                engine.last_overlay_mouse_y = hit.y;
                engine.last_overlay_mouse_device = hand_index;
                PushPointerEvent(engine, KEEL_XR_UI_EVENT_POINTER_DOWN, hit.key, hit.x, hit.y, 0, 0.0f, pointer_id);
            } else {
                hs.down_key.clear();
                hs.outside_down = true;
                PushPointerEvent(engine, KEEL_XR_UI_EVENT_POINTER_DOWN, "", -1.0f, -1.0f, 0, 0.0f, pointer_id);
            }
        } else if (!trig_down && hs.button_down) {
            hs.button_down = false;
            if (hs.outside_down) {
                hs.outside_down = false;
                PushPointerEvent(engine, KEEL_XR_UI_EVENT_POINTER_UP, "", -1.0f, -1.0f, 0, 0.0f, pointer_id);
            } else if (!hs.down_key.empty()) {
                float ux = hs.down_x;
                float uy = hs.down_y;
                if (hit.valid && hit.key == hs.down_key) {
                    ux = hit.x;
                    uy = hit.y;
                } else if (!hs.hover_key.empty() && hs.hover_key == hs.down_key) {
                    ux = hs.hover_x;
                    uy = hs.hover_y;
                }
                PushPointerEvent(engine, KEEL_XR_UI_EVENT_POINTER_UP, hs.down_key, ux, uy, 0, 0.0f, pointer_id);
                hs.down_key.clear();
            }
        }
        hs.prev_trigger = trig_down;

        // 视觉只展示一只主指针（按下 > 扳机 > 命中 > 右手优先），不影响另一只手的输入状态
        int score = -1;
        if (pose_ok) {
            if (hs.button_down) score = 4;
            else if (trig_slot[slot]) score = 3;
            else if (hit.valid) score = 2;
            else score = 0;
        }
        if (score > visual_score) {
            visual_score = score;
            visual_hand = h;
        }
    }
    if (visual_hand >= 0) {
        const int vh = visual_hand;
        const RayHit& vhit = hits[vh];
        const vr::HmdMatrix34_t& aim = aim_poses[vh];
        float hit_point[3] = {0.0f, 0.0f, 0.0f};
        if (vhit.valid) {
            hit_point[0] = aim.m[0][3] - aim.m[0][2] * vhit.t;
            hit_point[1] = aim.m[1][3] - aim.m[1][2] * vhit.t;
            hit_point[2] = aim.m[2][3] - aim.m[2][2] * vhit.t;
        }
        visuals.Update(true, aim, hmd_pose.mDeviceToAbsoluteTracking, vhit.valid, vhit.t, hit_point);
    } else {
        visuals.Update(false, {}, hmd_pose.mDeviceToAbsoluteTracking, false, 1.0f, nullptr);
    }

    // 瞄准窗口时右摇杆滚动内容（与 EasyVR 一致；拖拽捕获期间摇杆用于调半径）
    for (int h = 0; h < 2; ++h) {
        if (!hits[h].valid) continue;
        const int slot = hand_slots[h];
        auto& hs = state.hands[slot];
        if (stick_active && std::fabs(stick_y) > 0.25f) {
            const auto now = std::chrono::steady_clock::now();
            if (now - hs.last_scroll >= std::chrono::milliseconds(60)) {
                hs.last_scroll = now;
                PushPointerEvent(engine, KEEL_XR_UI_EVENT_WHEEL, hits[h].key, hits[h].x, hits[h].y, 0,
                                 -stick_y * 0.6f, PointerIdForSlot(slot));
            }
        }
        break;
    }
}

// ---------------------------------------------------------------------------
// 轮盘 / X 键输入：OpenVR Input action（左 X → Wheel，右 A → Confirm）+ 旧运行时回退 + mock 注入。
// 轮盘展开期间通过 action_priority 按手提权，关闭即降回 0；不使用 MakeOverlaysInteractiveIfVisible。
// ---------------------------------------------------------------------------

void WriteTextFile(const std::wstring& path, const std::string& content) {
    std::ofstream file(path, std::ios::binary | std::ios::trunc);
    if (!file) return;
    file.write(content.data(), static_cast<std::streamsize>(content.size()));
}

/** 生成并缓存轮盘/确认 action 清单到临时目录，返回 manifest 的 UTF-8 绝对路径。 */
std::string EnsureWheelManifest() {
    static std::string cached_path;
    if (!cached_path.empty()) return cached_path;
    wchar_t temp[MAX_PATH] = {};
    const DWORD length = GetTempPathW(MAX_PATH, temp);
    if (length == 0 || length >= MAX_PATH) return {};
    const std::wstring dir = std::wstring(temp) + L"keel-xr";
    CreateDirectoryW(dir.c_str(), nullptr);
    const std::wstring openvr_dir = dir + L"\\openvr";
    CreateDirectoryW(openvr_dir.c_str(), nullptr);
    const std::string manifest = R"JSON({
  "default_bindings": [
    {"controller_type": "oculus_touch", "binding_url": "keelxr_bindings_oculus_touch.json"},
    {"controller_type": "knuckles", "binding_url": "keelxr_bindings_knuckles.json"},
    {"controller_type": "htc_vive", "binding_url": "keelxr_bindings_vive.json"},
    {"controller_type": "pico_controller", "binding_url": "keelxr_bindings_pico.json"}
  ],
  "actions": [
    {"name": "/actions/keelxr/in/Wheel", "type": "boolean", "requirement": "optional"},
    {"name": "/actions/keelxr/in/Confirm", "type": "boolean", "requirement": "optional"},
    {"name": "/actions/keelxr/in/Modifier", "type": "boolean", "requirement": "optional"},
    {"name": "/actions/keelxr/in/Trigger", "type": "boolean", "requirement": "optional"},
    {"name": "/actions/keelxr/in/Stick", "type": "vector2", "requirement": "optional"}
  ],
  "action_sets": [
    {"name": "/actions/keelxr", "usage": "leftright"}
  ],
  "localization": [
    {"language_tag": "en_US", "/actions/keelxr": "Keel XR",
     "/actions/keelxr/in/Wheel": "轮盘", "/actions/keelxr/in/Confirm": "操作模式确认",
     "/actions/keelxr/in/Modifier": "握持修饰键", "/actions/keelxr/in/Trigger": "点击",
     "/actions/keelxr/in/Stick": "右摇杆"}
  ]
})JSON";
    const std::string bindings_oculus = R"JSON({
  "bindings": {
    "/actions/keelxr": {
      "sources": [
        {"path": "/user/hand/left/input/x/click", "mode": "button",
         "inputs": {"click": {"output": "/actions/keelxr/in/Wheel"}}},
        {"path": "/user/hand/right/input/a/click", "mode": "button",
         "inputs": {"click": {"output": "/actions/keelxr/in/Confirm"}}},
        {"path": "/user/hand/right/input/grip/click", "mode": "button",
         "inputs": {"click": {"output": "/actions/keelxr/in/Modifier"}}},
        {"path": "/user/hand/left/input/trigger/click", "mode": "button",
         "inputs": {"click": {"output": "/actions/keelxr/in/Trigger"}}},
        {"path": "/user/hand/right/input/trigger/click", "mode": "button",
         "inputs": {"click": {"output": "/actions/keelxr/in/Trigger"}}},
        {"path": "/user/hand/right/input/joystick", "mode": "joystick",
         "inputs": {"position": {"output": "/actions/keelxr/in/Stick"}}}
      ]
    }
  },
  "controller_type": "oculus_touch"
})JSON";
    const std::string bindings_knuckles = R"JSON({
  "bindings": {
    "/actions/keelxr": {
      "sources": [
        {"path": "/user/hand/left/input/a/click", "mode": "button",
         "inputs": {"click": {"output": "/actions/keelxr/in/Wheel"}}},
        {"path": "/user/hand/right/input/a/click", "mode": "button",
         "inputs": {"click": {"output": "/actions/keelxr/in/Confirm"}}},
        {"path": "/user/hand/right/input/grip/click", "mode": "button",
         "inputs": {"click": {"output": "/actions/keelxr/in/Modifier"}}},
        {"path": "/user/hand/left/input/trigger/click", "mode": "button",
         "inputs": {"click": {"output": "/actions/keelxr/in/Trigger"}}},
        {"path": "/user/hand/right/input/trigger/click", "mode": "button",
         "inputs": {"click": {"output": "/actions/keelxr/in/Trigger"}}},
        {"path": "/user/hand/right/input/thumbstick", "mode": "joystick",
         "inputs": {"position": {"output": "/actions/keelxr/in/Stick"}}}
      ]
    }
  },
  "controller_type": "knuckles"
})JSON";
    const std::string bindings_vive = R"JSON({
  "bindings": {
    "/actions/keelxr": {
      "sources": [
        {"path": "/user/hand/left/input/application_menu/click", "mode": "button",
         "inputs": {"click": {"output": "/actions/keelxr/in/Wheel"}}},
        {"path": "/user/hand/right/input/application_menu/click", "mode": "button",
         "inputs": {"click": {"output": "/actions/keelxr/in/Confirm"}}},
        {"path": "/user/hand/right/input/grip/click", "mode": "button",
         "inputs": {"click": {"output": "/actions/keelxr/in/Modifier"}}},
        {"path": "/user/hand/left/input/trigger/click", "mode": "button",
         "inputs": {"click": {"output": "/actions/keelxr/in/Trigger"}}},
        {"path": "/user/hand/right/input/trigger/click", "mode": "button",
         "inputs": {"click": {"output": "/actions/keelxr/in/Trigger"}}},
        {"path": "/user/hand/right/input/trackpad", "mode": "trackpad",
         "inputs": {"position": {"output": "/actions/keelxr/in/Stick"}}}
      ]
    }
  },
  "controller_type": "htc_vive"
})JSON";
    const std::string bindings_pico = R"JSON({
  "bindings": {
    "/actions/keelxr": {
      "sources": [
        {"path": "/user/hand/left/input/x", "mode": "button",
         "inputs": {"click": {"output": "/actions/keelxr/in/Wheel"}}},
        {"path": "/user/hand/right/input/a", "mode": "button",
         "inputs": {"click": {"output": "/actions/keelxr/in/Confirm"}}},
        {"path": "/user/hand/right/input/grip", "mode": "button",
         "inputs": {"click": {"output": "/actions/keelxr/in/Modifier"}}},
        {"path": "/user/hand/left/input/trigger", "mode": "button",
         "inputs": {"click": {"output": "/actions/keelxr/in/Trigger"}}},
        {"path": "/user/hand/right/input/trigger", "mode": "button",
         "inputs": {"click": {"output": "/actions/keelxr/in/Trigger"}}},
        {"path": "/user/hand/right/input/joystick", "mode": "joystick",
         "inputs": {"position": {"output": "/actions/keelxr/in/Stick"}}}
      ]
    }
  },
  "controller_type": "pico_controller"
})JSON";
    const std::wstring manifest_path = openvr_dir + L"\\keelxr_actions.json";
    WriteTextFile(manifest_path, manifest);
    WriteTextFile(openvr_dir + L"\\keelxr_bindings_oculus_touch.json", bindings_oculus);
    WriteTextFile(openvr_dir + L"\\keelxr_bindings_knuckles.json", bindings_knuckles);
    WriteTextFile(openvr_dir + L"\\keelxr_bindings_vive.json", bindings_vive);
    WriteTextFile(openvr_dir + L"\\keelxr_bindings_pico.json", bindings_pico);
    const int needed = WideCharToMultiByte(CP_UTF8, 0, manifest_path.c_str(), -1, nullptr, 0, nullptr, nullptr);
    if (needed <= 1) return {};
    std::string utf8(static_cast<size_t>(needed - 1), '\0');
    WideCharToMultiByte(CP_UTF8, 0, manifest_path.c_str(), -1, utf8.data(), needed, nullptr, nullptr);
    cached_path = utf8;
    return cached_path;
}

struct WheelInputState {
    uint32_t generation = 0;
    vr::IVRInput* input = nullptr;
    vr::VRActionSetHandle_t action_set = vr::k_ulInvalidActionSetHandle;
    vr::VRActionHandle_t wheel_action = vr::k_ulInvalidActionHandle;
    vr::VRActionHandle_t confirm_action = vr::k_ulInvalidActionHandle;
    vr::VRActionHandle_t modifier_action = vr::k_ulInvalidActionHandle;
    vr::VRActionHandle_t trigger_action = vr::k_ulInvalidActionHandle;
    vr::VRActionHandle_t stick_action = vr::k_ulInvalidActionHandle;
    bool trigger_held[2] = {false, false};
    bool stick_active = false;
    float stick_x = 0.0f;
    float stick_y = 0.0f;
    int32_t source_error[2] = {0, 0};
    StickDebugInfo stick_debug;
    vr::VRInputValueHandle_t devices[2] = {vr::k_ulInvalidInputValueHandle, vr::k_ulInvalidInputValueHandle};
    vr::TrackedDeviceIndex_t right_index = vr::k_unTrackedDeviceIndexInvalid;
    int32_t right_joystick_axis = 0;
    keel_xr::HandActionBinding hands[2] = {};
    bool bindings_ready = false;
    bool held_prev = false;
    bool confirm_prev = false;
    bool modifier_prev = false;
    // 左手柄位移驱动轮盘指针（与 vrc-panel 一致）
    bool cursor_ready = false;
    bool has_sent = false;
    WheelVec3 origin;
    WheelVec3 axis_right = {1.0f, 0.0f, 0.0f};
    WheelVec3 axis_up = {0.0f, 1.0f, 0.0f};
    float cursor_x = 384.0f;
    float cursor_y = 384.0f;
    float last_sent_x = -1.0f;
    float last_sent_y = -1.0f;
    std::chrono::steady_clock::time_point cursor_time = std::chrono::steady_clock::now();
};

float WheelFieldRadius(float norm) {
    if (norm <= 0.0f) return 0.0f;
    const float layer_visual = kWheelInnerEdgePx + (kWheelCursorMaxPx - kWheelOuterStartPx);
    const float barrier = kWheelOuterStartPx - kWheelInnerEdgePx;
    const float factor = kWheelBoundaryStrength;
    const float layer_gain = layer_visual + barrier * factor;
    const float inner_end = kWheelInnerEdgePx / layer_gain;
    const float crest = (kWheelInnerEdgePx + barrier * factor) / layer_gain;
    if (norm <= inner_end) return norm * layer_gain;
    if (norm <= crest) return kWheelInnerEdgePx + (norm - inner_end) * (layer_gain / factor);
    return kWheelOuterStartPx + (norm - crest) * layer_gain;
}

/** 轮盘按下瞬间记录左手柄原点与 HMD 水平朝向轴（与 vrc-panel 的 YawOnlyBasis 一致）。 */
void CaptureWheelCursorOrigin(vr::IVRSystem* system, WheelInputState& state) {
    state.cursor_ready = false;
    state.has_sent = false;
    if (system == nullptr) return;
    vr::TrackedDevicePose_t poses[vr::k_unMaxTrackedDeviceCount] = {};
    system->GetDeviceToAbsoluteTrackingPose(vr::TrackingUniverseStanding, 0.0f, poses, vr::k_unMaxTrackedDeviceCount);
    const vr::TrackedDevicePose_t& hmd = poses[vr::k_unTrackedDeviceIndex_Hmd];
    if (!hmd.bPoseIsValid) return;
    const vr::TrackedDeviceIndex_t left =
        system->GetTrackedDeviceIndexForControllerRole(vr::TrackedControllerRole_LeftHand);
    if (left == vr::k_unTrackedDeviceIndexInvalid || left >= vr::k_unMaxTrackedDeviceCount) return;
    const vr::TrackedDevicePose_t& ctrl = poses[left];
    if (!ctrl.bPoseIsValid) return;
    // 以左手柄水平朝向为基准（不是头显朝向）：背对/转头时水平判定不反向
    const vr::HmdMatrix34_t& cm = ctrl.mDeviceToAbsoluteTracking;
    float fx = -cm.m[0][2];
    float fz = -cm.m[2][2];
    const float fl = std::sqrt(fx * fx + fz * fz);
    float rx = 0.0f;
    float rz = 0.0f;
    if (fl > 1e-4f) {
        fx /= fl;
        fz /= fl;
        rx = -fz;
        rz = fx;
    } else {
        rx = cm.m[0][0];
        rz = cm.m[2][0];
        const float right_len = std::sqrt(rx * rx + rz * rz);
        if (right_len > 1e-4f) {
            rx /= right_len;
            rz /= right_len;
        } else {
            rx = 1.0f;
            rz = 0.0f;
        }
    }
    state.origin = {ctrl.mDeviceToAbsoluteTracking.m[0][3], ctrl.mDeviceToAbsoluteTracking.m[1][3],
                    ctrl.mDeviceToAbsoluteTracking.m[2][3]};
    state.axis_right = {rx, 0.0f, rz};
    state.axis_up = {0.0f, 1.0f, 0.0f};
    state.cursor_x = 384.0f;
    state.cursor_y = 384.0f;
    state.last_sent_x = -1.0f;
    state.last_sent_y = -1.0f;
    state.cursor_time = std::chrono::steady_clock::now();
    state.cursor_ready = true;
}

/** 轮盘展开期间把左手柄相对按下点的位移映射为轮盘指针（选区角度与 vrc-panel 一致）。 */
void UpdateWheelCursorPointer(UiEngine& engine, vr::IVRSystem* system, WheelInputState& state) {
    if (engine.wheel_active_mask.load() == 0) {
        // 宿主尚未注册轮盘或已收起：保留按下瞬间记录的位移原点，等轮盘真正展开后再驱动指针
        return;
    }
    if (system == nullptr || !state.cursor_ready) return;
    vr::TrackedDevicePose_t poses[vr::k_unMaxTrackedDeviceCount] = {};
    system->GetDeviceToAbsoluteTrackingPose(vr::TrackingUniverseStanding, 0.0f, poses, vr::k_unMaxTrackedDeviceCount);
    const vr::TrackedDeviceIndex_t left =
        system->GetTrackedDeviceIndexForControllerRole(vr::TrackedControllerRole_LeftHand);
    if (left == vr::k_unTrackedDeviceIndexInvalid || left >= vr::k_unMaxTrackedDeviceCount) return;
    const vr::TrackedDevicePose_t& ctrl = poses[left];
    if (!ctrl.bPoseIsValid) return;
    const WheelVec3 ctrl_pos = {ctrl.mDeviceToAbsoluteTracking.m[0][3], ctrl.mDeviceToAbsoluteTracking.m[1][3],
                                ctrl.mDeviceToAbsoluteTracking.m[2][3]};
    const WheelVec3 delta = {ctrl_pos.x - state.origin.x, ctrl_pos.y - state.origin.y, ctrl_pos.z - state.origin.z};
    float dx = delta.x * state.axis_right.x + delta.y * state.axis_right.y + delta.z * state.axis_right.z;
    float dy = delta.x * state.axis_up.x + delta.y * state.axis_up.y + delta.z * state.axis_up.z;
    const float dist = std::sqrt(dx * dx + dy * dy);
    if (dist > kWheelMaxRadiusMeters) {
        const float clamp_scale = kWheelMaxRadiusMeters / dist;
        dx *= clamp_scale;
        dy *= clamp_scale;
        // 超出后原点跟手，保持手柄始终位于最大行程边缘
        state.origin.x = ctrl_pos.x - delta.x * clamp_scale;
        state.origin.y = ctrl_pos.y - delta.y * clamp_scale;
        state.origin.z = ctrl_pos.z - delta.z * clamp_scale;
    }
    const float nx = dx / kWheelMaxRadiusMeters;
    const float ny = dy / kWheelMaxRadiusMeters;
    const float norm = std::sqrt(nx * nx + ny * ny);
    const float mapped = WheelFieldRadius(norm);
    float target_x = kWheelSurfaceCenter;
    float target_y = kWheelSurfaceCenter;
    // 与 vrc-panel 一致：光标从圆心连续跟随手部位移（不再等跨过选区阈值才跳出来）
    if (mapped > 1e-3f && norm > 1e-4f) {
        const float dir_x = nx / norm;
        const float dir_y = ny / norm;
        const float radius = std::min(mapped, kWheelCursorMaxPx) * kWheelSurfaceScale;
        target_x = std::clamp(kWheelSurfaceCenter + dir_x * radius, 0.0f, kWheelSurfaceSize);
        target_y = std::clamp(kWheelSurfaceCenter - dir_y * radius, 0.0f, kWheelSurfaceSize);
    }
    const auto now = std::chrono::steady_clock::now();
    const float dt = std::clamp(
        std::chrono::duration<float>(now - state.cursor_time).count(), 0.0f, 0.1f);
    state.cursor_time = now;
    const float alpha = dt > 0.0f ? 1.0f - std::exp(-dt / 0.015f) : 1.0f;
    state.cursor_x += (target_x - state.cursor_x) * alpha;
    state.cursor_y += (target_y - state.cursor_y) * alpha;
    if (!state.has_sent || std::fabs(state.cursor_x - state.last_sent_x) > 0.25f ||
        std::fabs(state.cursor_y - state.last_sent_y) > 0.25f) {
        state.cursor_x = std::clamp(state.cursor_x, 0.0f, kWheelSurfaceSize);
        state.cursor_y = std::clamp(state.cursor_y, 0.0f, kWheelSurfaceSize);
        state.last_sent_x = state.cursor_x;
        state.last_sent_y = state.cursor_y;
        state.has_sent = true;
        PushPointerEvent(engine, KEEL_XR_UI_EVENT_POINTER_MOVE, kWheelOverlayKey,
                         state.cursor_x / kWheelSurfaceSize, state.cursor_y / kWheelSurfaceSize, 0);
    }
}

void PollWheelInput(UiEngine& engine, vr::IVRSystem* system, vr::IVRInput* input, uint32_t generation,
                    WheelInputState& state, bool& wheel_key_down, int32_t (*mock_take_wheel)(void)) {
    if (input != nullptr && (state.input != input || state.generation != generation)) {
        state.input = input;
        state.generation = generation;
        const std::string manifest = EnsureWheelManifest();
        if (!manifest.empty()) input->SetActionManifestPath(manifest.c_str());
        input->GetActionSetHandle("/actions/keelxr", &state.action_set);
        input->GetActionHandle("/actions/keelxr/in/Wheel", &state.wheel_action);
        input->GetActionHandle("/actions/keelxr/in/Confirm", &state.confirm_action);
        input->GetActionHandle("/actions/keelxr/in/Modifier", &state.modifier_action);
        input->GetActionHandle("/actions/keelxr/in/Trigger", &state.trigger_action);
        input->GetActionHandle("/actions/keelxr/in/Stick", &state.stick_action);
        state.source_error[0] = static_cast<int32_t>(input->GetInputSourceHandle("/user/hand/left", &state.devices[0]));
        state.source_error[1] = static_cast<int32_t>(input->GetInputSourceHandle("/user/hand/right", &state.devices[1]));
        state.bindings_ready = state.action_set != vr::k_ulInvalidActionSetHandle &&
                               state.wheel_action != vr::k_ulInvalidActionHandle;
        state.held_prev = false;
        state.confirm_prev = false;
        state.modifier_prev = false;
    }

    bool held = false;
    bool confirm = false;
    bool modifier = false;
    state.stick_active = false;
    state.stick_x = 0.0f;
    state.stick_y = 0.0f;
    state.stick_debug = StickDebugInfo{};
    state.stick_debug.operate = engine.operate_mode.load();
    state.stick_debug.mask = engine.wheel_active_mask.load() | (engine.operate_mode.load() != 0 ? 3 : 0);
    state.stick_debug.bindings_ready = state.bindings_ready;
    state.stick_debug.action_set = static_cast<uint64_t>(state.action_set);
    state.stick_debug.stick_action = static_cast<uint64_t>(state.stick_action);
    state.stick_debug.trigger_action = static_cast<uint64_t>(state.trigger_action);
    state.stick_debug.dev_left = static_cast<uint64_t>(state.devices[0]);
    state.stick_debug.dev_right = static_cast<uint64_t>(state.devices[1]);
    state.stick_debug.source_error[0] = state.source_error[0];
    state.stick_debug.source_error[1] = state.source_error[1];
    if (input != nullptr && state.bindings_ready) {
        // 与 EasyVR 一致：同一 action set 按左右手各提交一条（不限定设备读取拿不到分手指针按键）
        vr::VRActiveActionSet_t sets[2] = {};
        const int32_t interacting = engine.pointer_interacting_mask.load();
        sets[0].ulActionSet = state.action_set;
        sets[0].ulRestrictedToDevice = state.devices[0];
        sets[0].ulSecondaryActionSet = vr::k_ulInvalidActionSetHandle;
        sets[0].nPriority = (interacting & 1) != 0 ? vr::k_nActionSetOverlayGlobalPriorityMax : 0;
        sets[1].ulActionSet = state.action_set;
        sets[1].ulRestrictedToDevice = state.devices[1];
        sets[1].ulSecondaryActionSet = vr::k_ulInvalidActionSetHandle;
        sets[1].nPriority = (interacting & 2) != 0 ? vr::k_nActionSetOverlayGlobalPriorityMax : 0;
        state.stick_debug.submit_ok =
            input->UpdateActionState(sets, sizeof(sets[0]), 2) == vr::VRInputError_None;
        auto queryDigital = [&](vr::VRActionHandle_t handle, vr::VRInputValueHandle_t restrict, bool& active,
                                bool& pressed) {
            active = false;
            pressed = false;
            if (handle == vr::k_ulInvalidActionHandle) return;
            vr::InputDigitalActionData_t data = {};
            if (input->GetDigitalActionData(handle, &data, sizeof(data), restrict) == vr::VRInputError_None &&
                data.bActive) {
                active = true;
                pressed = data.bState;
            }
        };
        auto queryAny = [&](vr::VRActionHandle_t handle, bool& active, bool& pressed) {
            active = false;
            pressed = false;
            queryDigital(handle, vr::k_ulInvalidInputValueHandle, active, pressed);
            if (pressed) return;
            for (int i = 0; i < 2; ++i) {
                bool a = false;
                bool p = false;
                queryDigital(handle, state.devices[i], a, p);
                if (a) active = true;
                if (p) pressed = true;
            }
        };
        bool wheel_active = false;
        queryAny(state.wheel_action, wheel_active, held);
        state.stick_debug.wheel_active = wheel_active ? 1 : 0;
        bool any_trigger_active = false;
        for (int i = 0; i < 2; ++i) {
            bool a = false;
            bool p = false;
            queryDigital(state.trigger_action, state.devices[i], a, p);
            if (a) {
                any_trigger_active = true;
                state.stick_debug.trigger_active_mask |= (1 << i);
                state.trigger_held[i] = p;
            } else {
                state.trigger_held[i] = false;
            }
            if (state.trigger_held[i]) state.stick_debug.trigger_state_mask |= (1 << i);
        }
        if (!any_trigger_active) {
            bool a = false;
            bool p = false;
            queryDigital(state.trigger_action, vr::k_ulInvalidInputValueHandle, a, p);
            if (a) {
                state.stick_debug.trigger_active_mask = 3;
                state.trigger_held[0] = p;
                state.trigger_held[1] = p;
                if (p) state.stick_debug.trigger_state_mask = 3;
            }
        }
        bool confirm_active = false;
        queryAny(state.confirm_action, confirm_active, confirm);
        bool modifier_active = false;
        queryAny(state.modifier_action, modifier_active, modifier);
        if (state.stick_action != vr::k_ulInvalidActionHandle) {
            state.stick_debug.action_valid = true;
            vr::InputAnalogActionData_t stick = {};
            const vr::EVRInputError error = input->GetAnalogActionData(state.stick_action, &stick, sizeof(stick),
                                                                      vr::k_ulInvalidInputValueHandle);
            state.stick_debug.action_error = static_cast<int32_t>(error);
            state.stick_debug.action_active = error == vr::VRInputError_None && stick.bActive;
            state.stick_debug.action_y = stick.y;
            if (state.stick_debug.action_active) {
                state.stick_active = true;
                state.stick_x = stick.x;
                state.stick_y = stick.y;
            }
            for (int i = 1; i >= 0; --i) {
                vr::InputAnalogActionData_t dev_stick = {};
                const vr::EVRInputError dev_error = input->GetAnalogActionData(state.stick_action, &dev_stick,
                                                                               sizeof(dev_stick), state.devices[i]);
                if (i == 1) {
                    state.stick_debug.dev_error = static_cast<int32_t>(dev_error);
                    state.stick_debug.dev_active = dev_error == vr::VRInputError_None && dev_stick.bActive;
                    state.stick_debug.dev_y = dev_stick.y;
                }
                if (dev_error == vr::VRInputError_None && dev_stick.bActive) {
                    state.stick_active = true;
                    state.stick_x = dev_stick.x;
                    state.stick_y = dev_stick.y;
                    break;
                }
            }
        }
    } else if (system != nullptr) {
        // action 清单未就绪时的兜底：仍无法读取时保持静默
        state.trigger_held[0] = false;
        state.trigger_held[1] = false;
    }

    if (held && !state.held_prev) CaptureWheelCursorOrigin(system, state);
    if (held != state.held_prev) {
        state.held_prev = held;
        wheel_key_down = held;
        keel_xr_window_event out = {};
        out.type = KEEL_XR_UI_EVENT_WHEEL_KEY;
        out.codepoint = held ? 0u : 1u;
        PushEvent(engine, out);
    }
    if (confirm && !state.confirm_prev) {
        keel_xr_window_event out = {};
        out.type = KEEL_XR_UI_EVENT_WHEEL_X;
        PushEvent(engine, out);
    }
    state.confirm_prev = confirm;
    if (modifier != state.modifier_prev) {
        state.modifier_prev = modifier;
        keel_xr_window_event out = {};
        out.type = KEEL_XR_UI_EVENT_GIZMO_MODIFIER;
        out.codepoint = modifier ? 0u : 1u;
        PushEvent(engine, out);
    }

    if (mock_take_wheel != nullptr) {
        const int32_t request = mock_take_wheel();
        if (request >= 1 && request <= 5) {
            keel_xr_window_event out = {};
            if (request == 1) {
                if (!wheel_key_down) {
                    wheel_key_down = true;
                    out.type = KEEL_XR_UI_EVENT_WHEEL_KEY;
                    out.codepoint = 0u;
                    PushEvent(engine, out);
                }
            } else if (request == 2) {
                if (wheel_key_down) {
                    wheel_key_down = false;
                    out.type = KEEL_XR_UI_EVENT_WHEEL_KEY;
                    out.codepoint = 1u;
                    PushEvent(engine, out);
                }
            } else if (request == 3) {
                wheel_key_down = !wheel_key_down;
                out.type = KEEL_XR_UI_EVENT_WHEEL_KEY;
                out.codepoint = wheel_key_down ? 0u : 1u;
                PushEvent(engine, out);
            } else if (request == 4) {
                wheel_key_down = false;
                out.type = KEEL_XR_UI_EVENT_WHEEL_X;
                PushEvent(engine, out);
            } else {
                wheel_key_down = false;
                out.type = KEEL_XR_UI_EVENT_WHEEL_CANCEL;
                PushEvent(engine, out);
            }
        } else if (request >= 6 && request < 14) {
            wheel_key_down = false;
            keel_xr_window_event out = {};
            out.type = KEEL_XR_UI_EVENT_WHEEL_SELECT;
            out.codepoint = static_cast<uint32_t>(request - 6);
            PushEvent(engine, out);
        }
    }
    UpdateWheelCursorPointer(engine, system, state);
}

/**
 * 开始圆柱面移动捕获：先把圆柱轴心重锚定到当前头显水平位置（窗口中心不动、朝向改为面向用户），
 * 再用按下瞬间激光落点校准手柄局部射线，记录抓取点在面板上的局部坐标 (grab_s, grab_u)，
 * 之后每帧由 UpdateCylinderDrag 在圆柱面上反解窗口极坐标位姿。
 */
void BeginCylinderCapture(UiEngine& engine, EngineWindow& target, const std::string& key, vr::IVRSystem* system,
                          WheelInputState& wheel_state, PointerCaptureState& capture) {
    capture = PointerCaptureState{};
    capture.mode = KEEL_XR_UI_CAPTURE_MODE_CYLINDER;
    capture.key = key;
    capture.last_update = std::chrono::steady_clock::now();
    if (system == nullptr) return;

    vr::TrackedDevicePose_t all_poses[vr::k_unMaxTrackedDeviceCount] = {};
    system->GetDeviceToAbsoluteTrackingPose(vr::TrackingUniverseStanding, 0.0f, all_poses,
                                            vr::k_unMaxTrackedDeviceCount);
    const vr::TrackedDevicePose_t& hmd = all_poses[vr::k_unTrackedDeviceIndex_Hmd];
    const bool head_valid = hmd.bPoseIsValid;
    const vr::HmdMatrix34_t identity = IdentityMat34();
    const vr::HmdMatrix34_t& head = head_valid ? hmd.mDeviceToAbsoluteTracking : identity;

    // 按下瞬间的旧面板（SteamVR 激光落点所在的切面）
    vr::HmdMatrix34_t old_panel = target.world_transform;
    if (target.follow_head && head_valid) {
        old_panel = MultiplyMat34(head, target.local_transform);
    }
    const float center_x = old_panel.m[0][3];
    const float center_y = old_panel.m[1][3];
    const float center_z = old_panel.m[2][3];
    const float half_w = std::max(0.01f, target.overlay_width_meters() * 0.5f);
    const float aspect = static_cast<float>(std::max(1u, target.surface_w_dp)) /
                         static_cast<float>(std::max(1u, target.surface_h_dp));
    const float half_h = half_w / std::max(0.05f, aspect);
    float target_x = 0.5f;
    float target_y = 0.5f;
    if (engine.last_overlay_mouse_key == key) {
        target_x = engine.last_overlay_mouse_x;
        target_y = engine.last_overlay_mouse_y;
    }
    float clicked[3] = {0.0f, 0.0f, 0.0f};
    FrozenPanelPoint(old_panel, half_w, half_h, target_x, target_y, clicked);

    // 圆柱轴心 = 当前头显水平位置；窗口中心不变，改为面向用户（切面吸附）
    AnchorBase base = ComputeAnchorBase(system);
    if (head_valid) {
        base.x = head.m[0][3];
        base.z = head.m[2][3];
        base.y = head.m[1][3] > 0.2f ? head.m[1][3] : base.y;
        const float ffx = -head.m[0][2];
        const float ffz = -head.m[2][2];
        const float flen = std::sqrt(ffx * ffx + ffz * ffz);
        if (flen > 1e-4f) {
            base.forward_x = ffx / flen;
            base.forward_z = ffz / flen;
            base.right_x = -base.forward_z;
            base.right_z = base.forward_x;
        }
    }
    const float vx = center_x - base.x;
    const float vz = center_z - base.z;
    float radius = std::sqrt(vx * vx + vz * vz);
    float azimuth = 0.0f;
    if (radius > 1e-4f) {
        const float fdot = vx * base.forward_x + vz * base.forward_z;
        const float rdot = vx * base.right_x + vz * base.right_z;
        azimuth = std::atan2(rdot, fdot);
    }
    radius = std::clamp(radius, kMoveMinRadiusMeters, kMoveMaxRadiusMeters);
    const float height = std::clamp(center_y, kMoveMinHeightMeters, kMoveMaxHeightMeters);
    target.base = base;
    ApplyMovePose(target, azimuth, radius, height);
    const vr::HmdMatrix34_t new_panel = target.world_transform;

    // 用「按下世界点 - 手柄位置」挑操作手并校准手柄局部射线方向
    const vr::TrackedDeviceIndex_t hands[2] = {
        system->GetTrackedDeviceIndexForControllerRole(vr::TrackedControllerRole_RightHand),
        system->GetTrackedDeviceIndexForControllerRole(vr::TrackedControllerRole_LeftHand),
    };
    float best_score = -1e9f;
    vr::VRControllerState_t best_state = {};
    vr::HmdMatrix34_t best_pose = {};
    vr::TrackedDeviceIndex_t chosen = vr::k_unTrackedDeviceIndexInvalid;
    bool best_found = false;
    for (vr::TrackedDeviceIndex_t hand : hands) {
        if (hand == vr::k_unTrackedDeviceIndexInvalid) continue;
        vr::VRControllerState_t state = {};
        {
            vr::TrackedDevicePose_t throwaway = {};
            if (!system->GetControllerStateWithPose(vr::TrackingUniverseStanding, hand, &state, sizeof(state),
                                                    &throwaway)) {
                system->GetControllerState(hand, &state, sizeof(state));
            }
        }
        const vr::TrackedDevicePose_t& pose = all_poses[hand];
        if (!pose.bPoseIsValid) continue;
        const vr::HmdMatrix34_t& m = pose.mDeviceToAbsoluteTracking;
        const float dx = clicked[0] - m.m[0][3];
        const float dy = clicked[1] - m.m[1][3];
        const float dz = clicked[2] - m.m[2][3];
        const float len = std::sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1e-4f) continue;
        const float align = (dx * -m.m[0][2] + dy * -m.m[1][2] + dz * -m.m[2][2]) / len;
        float score = align;
        if (hand == engine.last_overlay_mouse_device) score += 10.0f;
        const int trigger_slot = (hand == hands[0]) ? 1 : 0;
        if (wheel_state.trigger_held[trigger_slot]) score += 2.0f;
        if (state.ulButtonPressed != 0) score += 0.05f;
        if (!best_found || score > best_score) {
            best_found = true;
            best_score = score;
            chosen = hand;
            best_state = state;
            best_pose = m;
        }
    }
    EmitDragPose(engine, key, azimuth * 180.0f / static_cast<float>(kPi), radius, height);
    if (!best_found) {
        // 无可用持握手：不启动捕获，保持已重新面向用户的窗口位姿
        capture = PointerCaptureState{};
        return;
    }
    capture.hand = chosen;
    const float dx = clicked[0] - best_pose.m[0][3];
    const float dy = clicked[1] - best_pose.m[1][3];
    const float dz = clicked[2] - best_pose.m[2][3];
    const float len = std::sqrt(dx * dx + dy * dy + dz * dz);
    float wx = -best_pose.m[0][2];
    float wy = -best_pose.m[1][2];
    float wz = -best_pose.m[2][2];
    if (len > 1e-4f) {
        wx = dx / len;
        wy = dy / len;
        wz = dz / len;
    }
    capture.local_dir[0] = best_pose.m[0][0] * wx + best_pose.m[1][0] * wy + best_pose.m[2][0] * wz;
    capture.local_dir[1] = best_pose.m[0][1] * wx + best_pose.m[1][1] * wy + best_pose.m[2][1] * wz;
    capture.local_dir[2] = best_pose.m[0][2] * wx + best_pose.m[1][2] * wy + best_pose.m[2][2] * wz;
    const uint64_t trigger_mask = vr::ButtonMaskFromId(vr::k_EButton_SteamVR_Trigger);
    const uint64_t mask = (best_state.ulButtonPressed & trigger_mask) != 0 ? trigger_mask : best_state.ulButtonPressed;
    capture.release_mask = mask;
    capture.has_release_mask = mask != 0;
    capture.trigger_slot = (chosen == hands[0]) ? 1 : 0;
    capture.button_was_down = wheel_state.trigger_held[capture.trigger_slot] || best_state.ulButtonPressed != 0;
    capture.last_x = target_x;
    capture.last_y = target_y;
    capture.smooth_x = target_x;
    capture.smooth_y = target_y;
    capture.initial_sent = true;

    // 新朝向下手部射线与面板的交点即为抓取点局部坐标，使重定向后面板不因鼠标位置突变而跳动
    const float wdx = best_pose.m[0][0] * capture.local_dir[0] + best_pose.m[0][1] * capture.local_dir[1] +
                      best_pose.m[0][2] * capture.local_dir[2];
    const float wdy = best_pose.m[1][0] * capture.local_dir[0] + best_pose.m[1][1] * capture.local_dir[1] +
                      best_pose.m[1][2] * capture.local_dir[2];
    const float wdz = best_pose.m[2][0] * capture.local_dir[0] + best_pose.m[2][1] * capture.local_dir[1] +
                      best_pose.m[2][2] * capture.local_dir[2];
    float nx = 0.5f;
    float ny = 0.5f;
    float grab_s = 0.0f;
    float grab_u = 0.0f;
    if (IntersectFrozenPanelDir(new_panel, half_w, half_h, best_pose.m[0][3], best_pose.m[1][3], best_pose.m[2][3],
                                wdx, wdy, wdz, nx, ny)) {
        grab_s = (nx * 2.0f - 1.0f) * half_w;
        grab_u = (1.0f - ny * 2.0f) * half_h;
    } else {
        const float cx = clicked[0] - center_x;
        const float cy = clicked[1] - center_y;
        const float cz = clicked[2] - center_z;
        grab_s = cx * new_panel.m[0][0] + cy * new_panel.m[1][0] + cz * new_panel.m[2][0];
        grab_u = cx * new_panel.m[0][1] + cy * new_panel.m[1][1] + cz * new_panel.m[2][1];
    }
    capture.active = true;
    capture.base = base;
    capture.grab_s = std::clamp(grab_s, -half_w, half_w);
    capture.grab_u = std::clamp(grab_u, -half_h, half_h);
    capture.radius_target = radius;
    capture.radius_smooth = radius;
    capture.phi_smooth = NormalizeAngleRad(azimuth + std::atan2(capture.grab_s, radius));
    capture.z_smooth = height + capture.grab_u;
    capture.applied_az = azimuth;
    capture.applied_radius = radius;
    capture.applied_height = height;
}

void EngineThreadMain() {
    UiEngine& engine = State();
    std::vector<std::unique_ptr<EngineWindow>> windows;
    std::string error;

    {
        std::lock_guard<std::mutex> lock(engine.mutex);
        engine.last_error.clear();
        engine.init_result = KEEL_XR_OK;
        engine.init_done = true;
    }
    engine.cv.notify_all();

    PointerPumpState pointer_state;
    PointerVisuals pointer_visuals;
    PointerCaptureState pointer_capture;
    WheelInputState wheel_state;
    bool wheel_key_down = false;
    bool last_operate = false;
    typedef int32_t (*MockTakeOperateFn)(void);
    MockTakeOperateFn mock_take_operate = nullptr;
    typedef int32_t (*MockTakeWheelFn)(void);
    MockTakeWheelFn mock_take_wheel = nullptr;
    typedef int32_t (*MockTakeEscFn)(void);
    MockTakeEscFn mock_take_esc = nullptr;
    HMODULE mock_module = nullptr;

    while (engine.running.load()) {
        // ---- 收集主线程提交的指令 ----
        std::deque<keel_xr_window_config> registers;
        std::vector<std::string> unregisters;
        std::unordered_map<std::string, UiEngine::PendingFrame> frames;
        std::unordered_map<std::string, UiEngine::PendingGeometry> geometries;
        std::unordered_map<std::string, float> lods;
        std::unordered_map<std::string, UiEngine::PendingPolar> polars;
        std::unordered_map<std::string, UiEngine::PendingPlacement> placements;
        std::unordered_map<std::string, bool> visibles;
        std::unordered_map<std::string, float> opacities;
        std::deque<UiEngine::PendingKeyboard> keyboards;
        std::deque<UiEngine::PendingDump> dumps;
        std::deque<keel_xr_scene3d_config> scene3d_regs;
        std::unordered_map<std::string, UiEngine::PendingSceneAnchor> scene3d_anchors;
        std::unordered_map<std::string, UiEngine::PendingRotation> rotations;
        std::deque<UiEngine::PendingPointerCapture> capture_requests;
        {
            std::lock_guard<std::mutex> lock(engine.mutex);
            registers.swap(engine.pending_registers);
            unregisters.swap(engine.pending_unregisters);
            frames.swap(engine.pending_frames);
            geometries.swap(engine.pending_geometry);
            lods.swap(engine.pending_lod);
            polars.swap(engine.pending_polar);
            placements.swap(engine.pending_placement);
            visibles.swap(engine.pending_visible);
            opacities.swap(engine.pending_opacity);
            keyboards.swap(engine.pending_keyboards);
            dumps.swap(engine.pending_dumps);
            scene3d_regs.swap(engine.pending_scene3d);
            scene3d_anchors.swap(engine.pending_scene3d_anchor);
            rotations.swap(engine.pending_rotation);
            capture_requests.swap(engine.pending_pointer_capture);
        }

        keel_xr_native_context native = {};
        const bool native_ok = keel_xr_get_native_context(&native) == KEEL_XR_OK && native.vr_overlay != nullptr;
        const bool operate_now = engine.operate_mode.load() != 0;
        vr::IVRSystem* system = native_ok ? static_cast<vr::IVRSystem*>(native.vr_system) : nullptr;
        vr::IVRInput* input = native_ok ? static_cast<vr::IVRInput*>(native.vr_input) : nullptr;
        if (native_ok && native.generation != 0 && mock_module == nullptr) {
            mock_module = GetModuleHandleW(L"openvr_api.dll");
            if (mock_module != nullptr) {
                mock_take_operate = reinterpret_cast<MockTakeOperateFn>(
                    reinterpret_cast<void*>(GetProcAddress(mock_module, "keel_xr_mock_take_operate_request")));
                mock_take_wheel = reinterpret_cast<MockTakeWheelFn>(
                    reinterpret_cast<void*>(GetProcAddress(mock_module, "keel_xr_mock_take_wheel_request")));
                mock_take_esc = reinterpret_cast<MockTakeEscFn>(
                    reinterpret_cast<void*>(GetProcAddress(mock_module, "keel_xr_mock_take_key_esc_request")));
            }
        }

        // ---- 注销 ----
        for (const std::string& key : unregisters) {
            for (auto it = windows.begin(); it != windows.end(); ++it) {
                if (*it != nullptr && (*it)->key == key) {
                    (*it)->DestroyOverlay();
                    (*it)->surface.Release();
                    windows.erase(it);
                    break;
                }
            }
        }
        // ---- 注册 ----
        for (const keel_xr_window_config& config : registers) {
            std::string key = CopyField(config.key, sizeof(config.key));
            if (key.empty()) continue;
            for (auto it = windows.begin(); it != windows.end(); ++it) {
                if (*it != nullptr && (*it)->key == key) {
                    (*it)->DestroyOverlay();
                    (*it)->surface.Release();
                    windows.erase(it);
                    break;
                }
            }
            auto window = std::make_unique<EngineWindow>();
            window->key = key;
            window->title = CopyField(config.title, sizeof(config.title));
            window->card_w_dp = std::max(1u, config.card_width_dp ? config.card_width_dp : 1280u);
            window->card_h_dp = std::max(1u, config.card_height_dp ? config.card_height_dp : 720u);
            window->surface_w_dp = std::max(1u, config.surface_width_dp ? config.surface_width_dp : window->card_w_dp + 30u);
            window->surface_h_dp = std::max(1u, config.surface_height_dp ? config.surface_height_dp : window->card_h_dp + 46u);
            window->width_meters_at_dpi1 = config.width_meters_at_dpi1 > 0.05f ? config.width_meters_at_dpi1 : 0.9f;
            window->dpi = config.dpi > 0.05f ? config.dpi : 1.0f;
            window->stereo = config.stereo != 0;
            window->auto_show = config.auto_show != 0;
            window->visible = true;
            window->base = ComputeAnchorBase(system);
            window->is_wheel = key == kWheelOverlayKey;
            window->follow_head = config.world_anchor == 0 && !window->is_wheel;
            if (window->is_wheel) window->width_meters_at_dpi1 = 0.54f;
            const float distance = config.anchor_distance_meters > 0.2f ? config.anchor_distance_meters : 1.6f;
            const float lateral = config.anchor_lateral_meters;
            const float height_m = config.anchor_height_meters > 0.1f ? config.anchor_height_meters : 1.15f;
            window->follow_distance = distance;
            window->radius = std::max(0.5f, std::sqrt(distance * distance + lateral * lateral));
            window->azimuth_rad = static_cast<float>(std::atan2(lateral, distance));
            window->height = height_m;
            if (!window->RebuildSurface(error)) {
                SetError(engine, error);
                window->surface.Release();
                continue;
            }
            if (native_ok) {
                if (!window->CreateOverlay(native, operate_now, error)) SetError(engine, error);
            }
            windows.push_back(std::move(window));
        }

        // ---- 3D Surface 注册（AUTO/ALWAYS 才创建；NEVER 忽略并销毁已存在的 3D Surface，保持零开销） ----
        const int32_t scene3d_mode = engine.scene3d_mode.load();
        if (scene3d_mode == KEEL_XR_SCENE3D_MODE_NEVER) {
            for (auto it = windows.begin(); it != windows.end();) {
                if (*it != nullptr && (*it)->scene3d) {
                    (*it)->DestroyOverlay();
                    (*it)->surface.Release();
                    it = windows.erase(it);
                } else {
                    ++it;
                }
            }
        }
        for (const keel_xr_scene3d_config& config : scene3d_regs) {
            if (scene3d_mode == KEEL_XR_SCENE3D_MODE_NEVER) break;
            std::string key = CopyField(config.key, sizeof(config.key));
            if (key.empty()) continue;
            for (auto it = windows.begin(); it != windows.end(); ++it) {
                if (*it != nullptr && (*it)->key == key) {
                    (*it)->DestroyOverlay();
                    (*it)->surface.Release();
                    windows.erase(it);
                    break;
                }
            }
            auto window = std::make_unique<EngineWindow>();
            window->scene3d = true;
            window->key = key;
            window->title = CopyField(config.title, sizeof(config.title));
            const uint32_t w = std::max(1u, config.surface_width_dp ? config.surface_width_dp : 360u);
            const uint32_t h = std::max(1u, config.surface_height_dp ? config.surface_height_dp : 360u);
            window->surface_w_dp = w;
            window->surface_h_dp = h;
            window->card_w_dp = w;
            window->card_h_dp = h;
            window->width_meters_at_dpi1 = config.width_meters > 0.02f ? config.width_meters : 0.35f;
            window->dpi = 1.0f;
            window->lod_scale = 1.0f;  // 3D Surface 强制最高档
            window->stereo = config.stereo != 0;
            window->visible = config.visible != 0;
            window->auto_show = config.visible != 0;
            window->scene3d_billboard = config.billboard;
            window->anchor_x = config.anchor_x;
            window->anchor_y = config.anchor_y;
            window->anchor_z = config.anchor_z;
            window->anchor_window = CopyField(config.anchor_window, sizeof(config.anchor_window));
            window->anchor_offset = config.anchor_offset_meters > 0.0f ? config.anchor_offset_meters : 0.055f;
            window->receives_pointer = config.receives_pointer != 0;
            window->follow_head = false;
            window->base = ComputeAnchorBase(system);
            window->world_transform = IdentityMat34();
            if (!window->RebuildSurface(error)) {
                SetError(engine, error);
                window->surface.Release();
                continue;
            }
            if (native_ok) {
                if (!window->CreateOverlay(native, operate_now, error)) SetError(engine, error);
            }
            windows.push_back(std::move(window));
        }

        // ---- 会话换代：重建 Overlay 句柄 ----
        if (native_ok) {
            for (auto& item : windows) {
                if (item == nullptr) continue;
                if (item->overlay != nullptr && item->generation != native.generation) {
                    item->DestroyOverlay();
                    item->overlay = nullptr;
                    if (!item->CreateOverlay(native, operate_now, error)) SetError(engine, error);
                    if (item->visible && item->auto_show && item->handle != vr::k_ulOverlayHandleInvalid) {
                        item->overlay->ShowOverlay(item->handle);
                    }
                    item->dirty = true;
                } else if (item->overlay == nullptr) {
                    if (!item->CreateOverlay(native, operate_now, error)) SetError(engine, error);
                    item->dirty = true;
                }
            }
        }

        // ---- 几何 / LOD / 位姿 / 可见性 ----
        for (auto& [key, geometry] : geometries) {
            EngineWindow* window = FindWindow(windows, key);
            if (window == nullptr) continue;
            window->surface_w_dp = std::max(1u, geometry.surface_w ? geometry.surface_w : window->surface_w_dp);
            window->surface_h_dp = std::max(1u, geometry.surface_h ? geometry.surface_h : window->surface_h_dp);
            window->card_w_dp = std::max(1u, geometry.card_w ? geometry.card_w : window->card_w_dp);
            window->card_h_dp = std::max(1u, geometry.card_h ? geometry.card_h : window->card_h_dp);
            window->dpi = geometry.dpi > 0.05f ? geometry.dpi : window->dpi;
            window->width_meters_at_dpi1 =
                geometry.width_meters_at_dpi1 > 0.05f ? geometry.width_meters_at_dpi1 : window->width_meters_at_dpi1;
            if (!window->RebuildSurface(error)) SetError(engine, error);
            window->dirty = true;
        }
        for (auto& [key, scale] : lods) {
            EngineWindow* window = FindWindow(windows, key);
            if (window == nullptr || scale <= 0.0f) continue;
            if (std::fabs(window->lod_scale - scale) < 1e-4f) continue;
            window->lod_scale = scale;
            if (!window->RebuildSurface(error)) SetError(engine, error);
            window->dirty = true;
        }
        for (auto& [key, polar] : polars) {
            EngineWindow* window = FindWindow(windows, key);
            if (window == nullptr) continue;
            window->follow_head = false;
            window->azimuth_rad = polar.azimuth_deg * static_cast<float>(kPi) / 180.0f;
            window->radius = std::clamp(polar.radius, 0.2f, 20.0f);
            window->height = polar.height;
            window->ApplyTransform();
        }
        for (auto& [key, placement] : placements) {
            EngineWindow* window = FindWindow(windows, key);
            if (window == nullptr) continue;
            window->follow_head = placement.follow;
            if (placement.distance > 0.1f) window->follow_distance = placement.distance;
            window->ApplyTransform();
        }
        for (auto& [key, rotation] : rotations) {
            EngineWindow* window = FindWindow(windows, key);
            if (window == nullptr) continue;
            window->rot_yaw = rotation.yaw;
            window->rot_pitch = rotation.pitch;
            window->rot_roll = rotation.roll;
            if (!window->scene3d) window->ApplyTransform();
        }
        for (auto& [key, anchor] : scene3d_anchors) {
            EngineWindow* window = FindWindow(windows, key);
            if (window == nullptr || !window->scene3d) continue;
            window->scene3d_billboard = anchor.billboard;
            window->anchor_x = anchor.anchor_x;
            window->anchor_y = anchor.anchor_y;
            window->anchor_z = anchor.anchor_z;
            window->anchor_window = anchor.anchor_window;
            window->anchor_offset = anchor.offset > 0.0f ? anchor.offset : window->anchor_offset;
        }
        for (auto& [key, visible] : visibles) {
            EngineWindow* window = FindWindow(windows, key);
            if (window == nullptr) continue;
            window->visible = visible;
            if (window->overlay != nullptr && window->handle != vr::k_ulOverlayHandleInvalid) {
                if (visible) window->overlay->ShowOverlay(window->handle);
                else window->overlay->HideOverlay(window->handle);
            }
        }
        for (auto& [key, opacity] : opacities) {
            EngineWindow* window = FindWindow(windows, key);
            if (window == nullptr) continue;
            window->opacity = std::clamp(opacity, 0.05f, 1.0f);
            if (window->overlay != nullptr && window->handle != vr::k_ulOverlayHandleInvalid) {
                window->overlay->SetOverlayAlpha(window->handle, window->opacity);
            }
        }
        for (auto& [key, frame] : frames) {
            EngineWindow* window = FindWindow(windows, key);
            if (window == nullptr) continue;
            window->frame = std::move(frame.bytes);
            window->revision = frame.revision;
            window->has_frame = true;
            window->dirty = true;
        }
        for (const UiEngine::PendingKeyboard& request : keyboards) {
            if (request.show) {
                for (auto& item : windows) {
                    if (item != nullptr && item->key != request.key) item->HideKeyboardIfOpen();
                }
                EngineWindow* window = FindWindow(windows, request.key);
                if (window != nullptr) window->ShowKeyboard(native);
            } else {
                EngineWindow* window = FindWindow(windows, request.key);
                if (window != nullptr) window->HideKeyboardIfOpen();
            }
        }

        // ---- HMD 位姿与窗口测量 ----
        vr::TrackedDevicePose_t hmd_pose = {};
        bool hmd_valid = false;
        if (system != nullptr) {
            system->GetDeviceToAbsoluteTrackingPose(vr::TrackingUniverseStanding, 0.0f, &hmd_pose, 1);
            hmd_valid = hmd_pose.bPoseIsValid;
        }
        // 边框拖拽指针捕获：冻结面板位姿与尺寸，用持握手柄射线生成稳定坐标
        for (const auto& request : capture_requests) {
            if (!request.active) {
                pointer_capture = PointerCaptureState{};
                continue;
            }
            EngineWindow* target = FindWindow(windows, request.key);
            if (target == nullptr || target->handle == vr::k_ulOverlayHandleInvalid) {
                pointer_capture = PointerCaptureState{};
                continue;
            }
            if (request.mode == KEEL_XR_UI_CAPTURE_MODE_CYLINDER) {
                if (target->is_wheel) {
                    pointer_capture = PointerCaptureState{};
                    continue;
                }
                PointerCaptureState next;
                BeginCylinderCapture(engine, *target, request.key, system, wheel_state, next);
                pointer_capture = next;
                continue;
            }
            PointerCaptureState next;
            next.key = request.key;
            next.panel = target->world_transform;
            if (target->follow_head && hmd_valid) {
                next.panel = MultiplyMat34(hmd_pose.mDeviceToAbsoluteTracking, target->local_transform);
            }
            next.half_w = std::max(0.01f, target->overlay_width_meters() * 0.5f);
            const float aspect = static_cast<float>(std::max(1u, target->surface_w_dp)) /
                                 static_cast<float>(std::max(1u, target->surface_h_dp));
            next.half_h = next.half_w / std::max(0.05f, aspect);
            if (system != nullptr) {
                const vr::TrackedDeviceIndex_t hands[2] = {
                    system->GetTrackedDeviceIndexForControllerRole(vr::TrackedControllerRole_RightHand),
                    system->GetTrackedDeviceIndexForControllerRole(vr::TrackedControllerRole_LeftHand),
                };
                float target_x = 0.5f;
                float target_y = 0.5f;
                if (engine.last_overlay_mouse_key == request.key) {
                    target_x = engine.last_overlay_mouse_x;
                    target_y = engine.last_overlay_mouse_y;
                }
                float point[3] = {0.0f, 0.0f, 0.0f};
                FrozenPanelPoint(next.panel, next.half_w, next.half_h, target_x, target_y, point);
                float best_score = -1e9f;
                vr::VRControllerState_t best_state = {};
                vr::HmdMatrix34_t best_pose = {};
                bool best_found = false;
                vr::TrackedDevicePose_t all_poses[vr::k_unMaxTrackedDeviceCount] = {};
                system->GetDeviceToAbsoluteTrackingPose(vr::TrackingUniverseStanding, 0.0f, all_poses,
                                                        vr::k_unMaxTrackedDeviceCount);
                for (vr::TrackedDeviceIndex_t hand : hands) {
                    if (hand == vr::k_unTrackedDeviceIndexInvalid) continue;
                    vr::VRControllerState_t state = {};
                    {
                        vr::TrackedDevicePose_t throwaway = {};
                        if (!system->GetControllerStateWithPose(vr::TrackingUniverseStanding, hand, &state,
                                                                sizeof(state), &throwaway)) {
                            system->GetControllerState(hand, &state, sizeof(state));
                        }
                    }
                    const vr::TrackedDevicePose_t& pose = all_poses[hand];
                    if (!pose.bPoseIsValid) continue;
                    const vr::HmdMatrix34_t& m = pose.mDeviceToAbsoluteTracking;
                    const float dx = point[0] - m.m[0][3];
                    const float dy = point[1] - m.m[1][3];
                    const float dz = point[2] - m.m[2][3];
                    const float len = std::sqrt(dx * dx + dy * dy + dz * dz);
                    if (len < 1e-4f) continue;
                    // 用「按下世界点 - 手柄位置」与该手柄前向（-Z）的对齐度挑操作手，不依赖 SteamVR 是否上报按键位
                    const float align = (dx * -m.m[0][2] + dy * -m.m[1][2] + dz * -m.m[2][2]) / len;
                    float score = align;
                    if (hand == engine.last_overlay_mouse_device) score += 10.0f;
                    const int trigger_slot = (hand == hands[0]) ? 1 : 0;
                    if (wheel_state.trigger_held[trigger_slot]) score += 2.0f;
                    if (state.ulButtonPressed != 0) score += 0.05f;
                    if (!best_found || score > best_score) {
                        best_found = true;
                        best_score = score;
                        next.hand = hand;
                        best_state = state;
                        best_pose = m;
                    }
                }
                if (best_found) {
                    // 以按下瞬间的实际世界点校准手柄局部射线方向，之后按手柄位姿跟随（消除设备位姿与激光射线夹角误差）
                    const float dx = point[0] - best_pose.m[0][3];
                    const float dy = point[1] - best_pose.m[1][3];
                    const float dz = point[2] - best_pose.m[2][3];
                    const float len = std::sqrt(dx * dx + dy * dy + dz * dz);
                    float wx = -best_pose.m[0][2];
                    float wy = -best_pose.m[1][2];
                    float wz = -best_pose.m[2][2];
                    if (len > 1e-4f) {
                        wx = dx / len;
                        wy = dy / len;
                        wz = dz / len;
                    }
                    next.local_dir[0] = best_pose.m[0][0] * wx + best_pose.m[1][0] * wy + best_pose.m[2][0] * wz;
                    next.local_dir[1] = best_pose.m[0][1] * wx + best_pose.m[1][1] * wy + best_pose.m[2][1] * wz;
                    next.local_dir[2] = best_pose.m[0][2] * wx + best_pose.m[1][2] * wy + best_pose.m[2][2] * wz;
                    const uint64_t trigger_mask = vr::ButtonMaskFromId(vr::k_EButton_SteamVR_Trigger);
                    const uint64_t mask = (best_state.ulButtonPressed & trigger_mask) != 0
                                              ? trigger_mask
                                              : best_state.ulButtonPressed;
                    next.release_mask = mask;
                    next.has_release_mask = mask != 0;
                    next.trigger_slot = (next.hand == hands[0]) ? 1 : 0;
                    next.button_was_down = wheel_state.trigger_held[next.trigger_slot] || best_state.ulButtonPressed != 0;
                    next.smooth_x = target_x;
                    next.smooth_y = target_y;
                    next.last_x = target_x;
                    next.last_y = target_y;
                }
            }
            next.active = next.hand != vr::k_unTrackedDeviceIndexInvalid;
            pointer_capture = next;
        }
        // 3D Surface 每帧按 HMD 位姿更新 billboard 变换（贴窗锚点 + 正对眼睛）
        for (auto& item : windows) {
            if (item == nullptr || !item->scene3d) continue;
            if (item->overlay != nullptr && item->handle != vr::k_ulOverlayHandleInvalid) {
                UpdateScene3dTransform(*item, hmd_pose, hmd_valid, windows);
            }
        }
        // 系统轮盘：打开瞬间按 vrc-panel 规则放到 HMD 前方世界坐标，之后不随头显移动
        for (auto& item : windows) {
            if (item == nullptr || !item->is_wheel || !item->visible || item->wheel_pose_applied) continue;
            if (!hmd_valid) continue;
            const vr::HmdMatrix34_t transform = ComputeVrcpWheelTransform(hmd_pose.mDeviceToAbsoluteTracking);
            item->world_transform = transform;
            item->wheel_pose_applied = true;
            if (item->overlay != nullptr && item->handle != vr::k_ulOverlayHandleInvalid) {
                item->overlay->SetOverlayTransformAbsolute(item->handle, vr::TrackingUniverseStanding, &transform);
                if (item->auto_show) item->overlay->ShowOverlay(item->handle);
            }
        }
        {
            std::unordered_map<std::string, UiEngine::Measure> measurements;
            for (auto& item : windows) {
                if (item == nullptr) continue;
                UiEngine::Measure measure;
                if (hmd_valid) {
                    vr::HmdMatrix34_t panel = item->world_transform;
                    if (item->follow_head) panel = MultiplyMat34(hmd_pose.mDeviceToAbsoluteTracking, item->local_transform);
                    const float hx = hmd_pose.mDeviceToAbsoluteTracking.m[0][3];
                    const float hy = hmd_pose.mDeviceToAbsoluteTracking.m[1][3];
                    const float hz = hmd_pose.mDeviceToAbsoluteTracking.m[2][3];
                    const float dx = panel.m[0][3] - hx;
                    const float dy = panel.m[1][3] - hy;
                    const float dz = panel.m[2][3] - hz;
                    const float distance = std::sqrt(dx * dx + dy * dy + dz * dz);
                    if (distance > 0.05f) {
                        const float width = item->card_physical_width_meters();
                        const float angle = static_cast<float>(2.0 * std::atan(width / (2.0 * distance)) * 180.0 / kPi);
                        measure.distance_m = distance;
                        measure.angular_deg = angle;
                        measure.valid = true;
                    }
                }
                measurements[item->key] = measure;
            }
            std::lock_guard<std::mutex> lock(engine.mutex);
            engine.measurements.swap(measurements);
        }

        // ---- 操作模式切换：刷新所有 Overlay 的激光交互状态，并复位指针泵 ----
        if (operate_now != last_operate) {
            last_operate = operate_now;
            for (auto& item : windows) {
                if (item != nullptr) item->ApplyInteractivity(operate_now);
            }
            pointer_state = PointerPumpState{};
        }

        // ---- 事件泵 ----
        for (auto& item : windows) {
            if (item != nullptr) {
                PollWindowOverlayEvents(
                    engine, system, *item, pointer_capture.active,
                    pointer_capture.active && !pointer_capture.button_was_down,
                    pointer_capture.active ? &pointer_capture.key : nullptr,
                    pointer_capture.active ? &pointer_capture.radius_target : nullptr);
            }
        }
        PollWheelInput(engine, system, input, native_ok ? native.generation : 0, wheel_state, wheel_key_down,
                       mock_take_wheel);
        PollPointerCapture(engine, windows, system, pointer_capture, wheel_state.trigger_held, wheel_state.stick_y,
                           wheel_state.stick_active, wheel_state.stick_debug);
        if (native_ok && native.vr_overlay != nullptr) {
            pointer_visuals.Ensure(static_cast<vr::IVROverlay*>(native.vr_overlay), native.generation);
        }
        PollWindowsPointer(engine, windows, system, hmd_pose, hmd_valid, pointer_state, pointer_capture.active,
                           wheel_state.trigger_held, wheel_state.stick_y, wheel_state.stick_active, pointer_visuals,
                           wheel_state.devices, pointer_capture.hand);
        if (mock_take_operate != nullptr) {
            const int32_t request = mock_take_operate();
            if (request != 0) {
                keel_xr_window_event out = {};
                out.type = KEEL_XR_UI_EVENT_OPERATE;
                // mock: 1=toggle, 2=enter, 3=exit
                out.codepoint = request == 2 ? 1u : (request == 3 ? 2u : 0u);
                PushEvent(engine, out);
            }
        }
        if (mock_take_esc != nullptr && mock_take_esc() != 0) {
            keel_xr_window_event out = {};
            out.type = KEEL_XR_UI_EVENT_KEY_ESC;
            PushEvent(engine, out);
        }

        // ---- 渲染脏窗口 ----
        for (auto& item : windows) {
            if (item == nullptr) continue;
            if (item->dirty && item->has_frame) {
                item->RenderAndSubmit(engine);
                item->dirty = false;
            }
        }

        // ---- 帧导出请求 ----
        if (!dumps.empty()) {
            std::lock_guard<std::mutex> lock(engine.mutex);
            for (const UiEngine::PendingDump& dump : dumps) {
                EngineWindow* window = FindWindow(windows, dump.key);
                std::string dump_error;
                bool ok = false;
                if (window != nullptr && window->surface_ready) {
                    ok = window->surface.DumpBmp(dump.path, dump_error);
                } else {
                    dump_error = "未找到窗口或纹理";
                }
                engine.dump_result = ok ? KEEL_XR_OK : KEEL_XR_E_IO;
                if (!ok) engine.last_error = dump_error;
                engine.dump_completed_count += 1;
            }
            engine.cv.notify_all();
        }

        std::this_thread::sleep_for(std::chrono::milliseconds(8));
    }

    for (auto& item : windows) {
        if (item != nullptr) {
            item->DestroyOverlay();
            item->surface.Release();
        }
    }
    windows.clear();
    engine.wheel_active_mask.store(0);
    engine.pointer_interacting_mask.store(0);
    engine.operate_mode.store(0);
    {
        std::lock_guard<std::mutex> lock(engine.mutex);
        engine.init_done = false;
        engine.events.clear();
        engine.measurements.clear();
        engine.pending_frames.clear();
        engine.pending_geometry.clear();
        engine.pending_lod.clear();
        engine.pending_polar.clear();
        engine.pending_placement.clear();
        engine.pending_visible.clear();
        engine.pending_opacity.clear();
        engine.pending_keyboards.clear();
        engine.pending_dumps.clear();
        engine.pending_scene3d.clear();
        engine.pending_scene3d_anchor.clear();
        engine.pending_rotation.clear();
    }
}

}  // namespace

extern "C" {

int32_t keel_xr_ui_start(void) {
    UiEngine& engine = State();
    std::thread old_thread;
    {
        std::lock_guard<std::mutex> lock(engine.mutex);
        if (engine.running.load()) return KEEL_XR_E_ALREADY_RUNNING;
        if (engine.thread.joinable()) old_thread = std::move(engine.thread);
    }
    if (old_thread.joinable()) old_thread.join();
    {
        std::lock_guard<std::mutex> lock(engine.mutex);
        engine.init_done = false;
        engine.init_result = KEEL_XR_E_INIT;
        engine.dump_completed_count = 0;
        engine.running.store(true);
        engine.thread = std::thread(EngineThreadMain);
    }
    std::unique_lock<std::mutex> lock(engine.mutex);
    const bool ready = engine.cv.wait_for(lock, std::chrono::seconds(15), [&engine] { return engine.init_done; });
    if (!ready) {
        engine.last_error = "UI 引擎初始化超时";
        engine.running.store(false);
        lock.unlock();
        if (engine.thread.joinable()) engine.thread.join();
        return KEEL_XR_E_INIT;
    }
    const int32_t result = engine.init_result;
    lock.unlock();
    if (result != KEEL_XR_OK && engine.thread.joinable()) engine.thread.join();
    return result;
}

int32_t keel_xr_ui_stop(void) {
    UiEngine& engine = State();
    std::thread thread;
    {
        std::lock_guard<std::mutex> lock(engine.mutex);
        if (!engine.running.load() && !engine.thread.joinable()) return KEEL_XR_OK;
        engine.running.store(false);
        if (engine.thread.joinable()) thread = std::move(engine.thread);
    }
    if (thread.joinable()) thread.join();
    return KEEL_XR_OK;
}

int32_t keel_xr_ui_is_running(void) {
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    return engine.running.load() && engine.init_result == KEEL_XR_OK ? 1 : 0;
}

int32_t keel_xr_window_register(const keel_xr_window_config* config) {
    if (config == nullptr || config->key[0] == '\0') return KEEL_XR_E_INVALID_ARG;
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    engine.pending_registers.push_back(*config);
    return KEEL_XR_OK;
}

int32_t keel_xr_window_unregister(const char* key) {
    if (key == nullptr || key[0] == '\0') return KEEL_XR_E_INVALID_ARG;
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    engine.pending_unregisters.emplace_back(key);
    return KEEL_XR_OK;
}

int32_t keel_xr_window_submit(const char* key, const uint8_t* data, uint32_t length, uint32_t revision) {
    if (key == nullptr || key[0] == '\0' || data == nullptr || length == 0) return KEEL_XR_E_INVALID_ARG;
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    UiEngine::PendingFrame frame;
    frame.bytes.assign(data, data + length);
    frame.revision = revision;
    engine.pending_frames[std::string(key)] = std::move(frame);
    return KEEL_XR_OK;
}

int32_t keel_xr_window_set_geometry(const char* key, uint32_t surface_width_dp, uint32_t surface_height_dp,
                                    uint32_t card_width_dp, uint32_t card_height_dp, float dpi,
                                    float width_meters_at_dpi1) {
    if (key == nullptr || key[0] == '\0') return KEEL_XR_E_INVALID_ARG;
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    UiEngine::PendingGeometry geometry;
    geometry.surface_w = surface_width_dp;
    geometry.surface_h = surface_height_dp;
    geometry.card_w = card_width_dp;
    geometry.card_h = card_height_dp;
    geometry.dpi = dpi;
    geometry.width_meters_at_dpi1 = width_meters_at_dpi1;
    engine.pending_geometry[std::string(key)] = geometry;
    return KEEL_XR_OK;
}

int32_t keel_xr_window_set_lod(const char* key, float scale) {
    if (key == nullptr || key[0] == '\0' || scale <= 0.0f) return KEEL_XR_E_INVALID_ARG;
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    engine.pending_lod[std::string(key)] = scale;
    return KEEL_XR_OK;
}

int32_t keel_xr_window_set_polar_pose(const char* key, float azimuth_deg, float radius_m, float height_m) {
    if (key == nullptr || key[0] == '\0') return KEEL_XR_E_INVALID_ARG;
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    UiEngine::PendingPolar polar;
    polar.azimuth_deg = azimuth_deg;
    polar.radius = radius_m;
    polar.height = height_m;
    engine.pending_polar[std::string(key)] = polar;
    return KEEL_XR_OK;
}

int32_t keel_xr_window_set_placement(const char* key, uint32_t follow_head, float distance_m) {
    if (key == nullptr || key[0] == '\0') return KEEL_XR_E_INVALID_ARG;
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    UiEngine::PendingPlacement placement;
    placement.follow = follow_head != 0;
    placement.distance = distance_m;
    engine.pending_placement[std::string(key)] = placement;
    return KEEL_XR_OK;
}

int32_t keel_xr_window_set_visible(const char* key, int32_t visible) {
    if (key == nullptr || key[0] == '\0') return KEEL_XR_E_INVALID_ARG;
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    engine.pending_visible[std::string(key)] = visible != 0;
    return KEEL_XR_OK;
}

int32_t keel_xr_window_set_opacity(const char* key, float opacity) {
    if (key == nullptr || key[0] == '\0') return KEEL_XR_E_INVALID_ARG;
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    engine.pending_opacity[std::string(key)] = opacity;
    return KEEL_XR_OK;
}

int32_t keel_xr_window_set_rotation(const char* key, float yaw_deg, float pitch_deg, float roll_deg) {
    if (key == nullptr || key[0] == '\0') return KEEL_XR_E_INVALID_ARG;
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    UiEngine::PendingRotation rotation;
    rotation.yaw = yaw_deg;
    rotation.pitch = pitch_deg;
    rotation.roll = roll_deg;
    engine.pending_rotation[std::string(key)] = rotation;
    return KEEL_XR_OK;
}

int32_t keel_xr_window_set_pointer_capture(const char* key, int32_t active) {
    return keel_xr_window_set_pointer_capture_ex(key, active, KEEL_XR_UI_CAPTURE_MODE_PLANE);
}

int32_t keel_xr_window_set_pointer_capture_ex(const char* key, int32_t active, int32_t mode) {
    if (key == nullptr || key[0] == '\0') return KEEL_XR_E_INVALID_ARG;
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    UiEngine::PendingPointerCapture request;
    request.key = key;
    request.active = active != 0;
    request.mode = mode;
    engine.pending_pointer_capture.push_back(request);
    return KEEL_XR_OK;
}

int32_t keel_xr_scene3d_register(const keel_xr_scene3d_config* config) {
    if (config == nullptr || config->key[0] == '\0') return KEEL_XR_E_INVALID_ARG;
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    engine.pending_scene3d.push_back(*config);
    return KEEL_XR_OK;
}

int32_t keel_xr_scene3d_unregister(const char* key) {
    if (key == nullptr || key[0] == '\0') return KEEL_XR_E_INVALID_ARG;
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    engine.pending_unregisters.push_back(std::string(key));
    return KEEL_XR_OK;
}

int32_t keel_xr_scene3d_submit(const char* key, const uint8_t* data, uint32_t length, uint32_t revision) {
    if (key == nullptr || key[0] == '\0' || (data == nullptr && length > 0)) return KEEL_XR_E_INVALID_ARG;
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    UiEngine::PendingFrame frame;
    if (data != nullptr && length > 0) frame.bytes.assign(data, data + length);
    frame.revision = revision;
    engine.pending_frames[std::string(key)] = std::move(frame);
    return KEEL_XR_OK;
}

int32_t keel_xr_scene3d_set_anchor(const char* key, uint32_t billboard, float anchor_x, float anchor_y,
                                   float anchor_z, const char* anchor_window, float offset_meters) {
    if (key == nullptr || key[0] == '\0') return KEEL_XR_E_INVALID_ARG;
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    UiEngine::PendingSceneAnchor anchor;
    anchor.billboard = billboard;
    anchor.anchor_x = anchor_x;
    anchor.anchor_y = anchor_y;
    anchor.anchor_z = anchor_z;
    anchor.anchor_window = anchor_window != nullptr ? anchor_window : "";
    anchor.offset = offset_meters;
    engine.pending_scene3d_anchor[std::string(key)] = std::move(anchor);
    return KEEL_XR_OK;
}

int32_t keel_xr_scene3d_set_visible(const char* key, int32_t visible) {
    if (key == nullptr || key[0] == '\0') return KEEL_XR_E_INVALID_ARG;
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    engine.pending_visible[std::string(key)] = visible != 0;
    return KEEL_XR_OK;
}

int32_t keel_xr_scene3d_set_mode(int32_t mode) {
    UiEngine& engine = State();
    if (mode != KEEL_XR_SCENE3D_MODE_AUTO && mode != KEEL_XR_SCENE3D_MODE_NEVER && mode != KEEL_XR_SCENE3D_MODE_ALWAYS) {
        return KEEL_XR_E_INVALID_ARG;
    }
    engine.scene3d_mode.store(mode);
    return KEEL_XR_OK;
}

int32_t keel_xr_window_show_keyboard(const char* key, int32_t show) {
    if (key == nullptr || key[0] == '\0') return KEEL_XR_E_INVALID_ARG;
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    UiEngine::PendingKeyboard request;
    request.key = key;
    request.show = show != 0;
    engine.pending_keyboards.push_back(std::move(request));
    return KEEL_XR_OK;
}

int32_t keel_xr_window_measure(const char* key, float* out_distance_m, float* out_angular_deg) {
    if (key == nullptr || key[0] == '\0' || out_distance_m == nullptr || out_angular_deg == nullptr) {
        return KEEL_XR_E_INVALID_ARG;
    }
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    const auto it = engine.measurements.find(key);
    if (it == engine.measurements.end() || !it->second.valid) return KEEL_XR_E_NOT_FOUND;
    *out_distance_m = it->second.distance_m;
    *out_angular_deg = it->second.angular_deg;
    return KEEL_XR_OK;
}

int32_t keel_xr_window_save_frame_bmp(const char* key, const char* path_utf8) {
    if (key == nullptr || key[0] == '\0' || path_utf8 == nullptr || path_utf8[0] == '\0') {
        return KEEL_XR_E_INVALID_ARG;
    }
    UiEngine& engine = State();
    std::unique_lock<std::mutex> lock(engine.mutex);
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    const int before = engine.dump_completed_count;
    UiEngine::PendingDump dump;
    dump.key = key;
    dump.path = path_utf8;
    engine.pending_dumps.push_back(std::move(dump));
    const bool done = engine.cv.wait_for(lock, std::chrono::seconds(3),
                                         [&engine, before] { return engine.dump_completed_count > before; });
    if (!done) return KEEL_XR_E_IO;
    return engine.dump_result;
}

int32_t keel_xr_ui_set_wheel_active(int32_t active, int32_t hand) {
    UiEngine& engine = State();
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    int32_t mask = 0;
    if (active != 0) {
        if (hand < 0) mask = 3;
        else if (hand == 0) mask = 1;
        else if (hand == 1) mask = 2;
        else return KEEL_XR_E_INVALID_ARG;
    }
    engine.wheel_active_mask.store(mask);
    return KEEL_XR_OK;
}

int32_t keel_xr_ui_set_operate(int32_t active) {
    UiEngine& engine = State();
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    engine.operate_mode.store(active != 0 ? 1 : 0);
    return KEEL_XR_OK;
}

int32_t keel_xr_ui_poll_event(keel_xr_window_event* out) {
    if (out == nullptr) return KEEL_XR_E_INVALID_ARG;
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (engine.events.empty()) return KEEL_XR_E_NOT_FOUND;
    *out = engine.events.front();
    engine.events.pop_front();
    return KEEL_XR_OK;
}

const char* keel_xr_ui_last_error(void) {
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    thread_local std::string buffer;
    buffer = engine.last_error;
    return buffer.c_str();
}

}  // extern "C"
