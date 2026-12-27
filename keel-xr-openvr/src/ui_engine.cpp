// DisplayList 执行层：D3D11 + Direct2D + DirectWrite 渲染，OpenVR Overlay 提交与输入事件泵。
#include "keel_xr_ui.h"

#include "keel_xr_openvr.h"

#include <openvr.h>
#include <windows.h>

#include <d2d1_1.h>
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
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

using Microsoft::WRL::ComPtr;

namespace {

constexpr uint32_t kDefaultWidth = 760;
constexpr uint32_t kDefaultHeight = 960;
constexpr int kMaxEvents = 256;
constexpr int kMaxBlurLayers = 4;

std::wstring Utf8ToWide(const std::string& text) {
    if (text.empty()) return {};
    const int length = MultiByteToWideChar(CP_UTF8, 0, text.data(), static_cast<int>(text.size()), nullptr, 0);
    if (length <= 0) return {};
    std::wstring result(static_cast<size_t>(length), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, text.data(), static_cast<int>(text.size()), result.data(), length);
    return result;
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

private:
    const uint8_t* data_;
    size_t size_;
    size_t pos_ = 0;
    bool ok_ = true;
};

/** Direct2D 离屏渲染目标；纹理带 Mip 链并在每次提交前 GenerateMips。 */
class D2dSurface {
public:
    bool Init(uint32_t width, uint32_t height, std::string& error) {
        width_ = std::max(1u, width);
        height_ = std::max(1u, height);
        D3D_FEATURE_LEVEL levels[] = {D3D_FEATURE_LEVEL_11_1, D3D_FEATURE_LEVEL_11_0};
        HRESULT hr = D3D11CreateDevice(
            nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr, D3D11_CREATE_DEVICE_BGRA_SUPPORT, levels,
            static_cast<UINT>(std::size(levels)), D3D11_SDK_VERSION, &device_, nullptr, &d3d_ctx_);
        if (FAILED(hr) || device_ == nullptr || d3d_ctx_ == nullptr) {
            error = "创建 D3D11 设备失败";
            return false;
        }

        // 渲染目标必须单 Mip（D2D 只能包单 Mip 纹理）；提交纹理单独建完整 Mip 链并 GenerateMips
        D3D11_TEXTURE2D_DESC desc = {};
        desc.Width = width_;
        desc.Height = height_;
        desc.MipLevels = 1;
        desc.ArraySize = 1;
        desc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
        desc.SampleDesc.Count = 1;
        desc.Usage = D3D11_USAGE_DEFAULT;
        desc.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
        desc.MiscFlags = 0;
        hr = device_->CreateTexture2D(&desc, nullptr, &texture_);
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
        d2d_ctx_->SetDpi(96.0f, 96.0f);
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
            96.0f, 96.0f);
        hr = d2d_ctx_->CreateBitmapFromDxgiSurface(surface.Get(), &bitmap_props, &target_);
        if (FAILED(hr) || target_ == nullptr) {
            error = "创建 Direct2D 位图目标失败";
            return false;
        }
        d2d_ctx_->SetTarget(target_.Get());
        d2d_ctx_->SetAntialiasMode(D2D1_ANTIALIAS_MODE_PER_PRIMITIVE);
        d2d_ctx_->SetTextAntialiasMode(D2D1_TEXT_ANTIALIAS_MODE_GRAYSCALE);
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
        return true;
    }

    void Release() {
        if (d2d_ctx_ != nullptr) {
            d2d_ctx_->SetTarget(nullptr);
        }
        formats_.clear();
        solid_.Reset();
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

    void Render(const std::vector<uint8_t>& bytes, std::string& error) {
        if (!d2d_ctx_ || !solid_) {
            error = "渲染器未初始化";
            return;
        }
        Reader r(bytes.data(), bytes.size());
        const uint8_t m0 = r.u8();
        const uint8_t m1 = r.u8();
        const uint8_t m2 = r.u8();
        const uint8_t m3 = r.u8();
        const uint16_t version = r.u16();
        (void)r.u16();
        const float width = r.f32();
        const float height = r.f32();
        const uint32_t background = r.u32();
        const uint32_t count = r.u32();
        if (!r.ok() || m0 != 'K' || m1 != 'X' || m2 != 'D' || m3 != 'L' || version != 1 || width <= 0.0f ||
            height <= 0.0f || count > 200000) {
            error = "DisplayList 头无效";
            return;
        }
        (void)width;
        (void)height;

        d2d_ctx_->BeginDraw();
        d2d_ctx_->SetTransform(D2D1::Matrix3x2F::Identity());
        d2d_ctx_->Clear(ArgbToColor(background));
        int clip_depth = 0;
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
                d2d_ctx_->PushAxisAlignedClip(D2D1::RectF(x, y, x + std::max(0.0f, w), y + std::max(0.0f, h)),
                                             D2D1_ANTIALIAS_MODE_PER_PRIMITIVE);
                ++clip_depth;
            } else if (op == 6) {
                if (clip_depth > 0) {
                    d2d_ctx_->PopAxisAlignedClip();
                    --clip_depth;
                }
            } else {
                error = "DisplayList 含未知指令";
                break;
            }
        }
        while (clip_depth-- > 0) d2d_ctx_->PopAxisAlignedClip();
        const HRESULT hr = d2d_ctx_->EndDraw();
        if (FAILED(hr)) {
            error = "Direct2D 绘制失败";
            return;
        }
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
            for (int layer = 0; layer < kMaxBlurLayers; ++layer) {
                const float spread = shadow_blur * static_cast<float>(layer + 1) / kMaxBlurLayers;
                const float alpha = (static_cast<float>((shadow >> 24) & 0xFF) / 255.0f) * 0.22f *
                                    (1.0f - static_cast<float>(layer) * 0.18f);
                SetColor(WithAlpha(shadow, alpha));
                const float lx = x - spread / 2.0f;
                const float ly = y + shadow_offset_y - spread / 2.0f;
                const float lw = w + spread;
                const float lh = h + spread;
                const float lr = std::min(rx + spread / 2.0f, std::min(lw, lh) / 2.0f);
                d2d_ctx_->FillRoundedRectangle(D2D1::RoundedRect(D2D1::RectF(lx, ly, lx + lw, ly + lh), lr, lr),
                                               solid_.Get());
            }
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
        if (!r.ok() || text.empty() || font_size <= 0.0f || !HasColor(color) || !dwrite_) return;
        IDWriteTextFormat* format = TextFormat(font_size, weight, max_width > 0.0f);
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

    void SetColor(uint32_t argb) {
        if (solid_) solid_->SetColor(ArgbToColor(argb));
    }

    IDWriteTextFormat* TextFormat(float font_size, int32_t weight, bool wrap) {
        const int size_key = static_cast<int>(font_size * 10.0f + 0.5f);
        const int key = (size_key * 1000) + (std::clamp(weight, 100, 999)) + (wrap ? 1000000 : 0);
        auto it = formats_.find(key);
        if (it != formats_.end()) return it->second.Get();
        DWRITE_FONT_WEIGHT dw_weight = DWRITE_FONT_WEIGHT_NORMAL;
        if (weight >= 600) {
            dw_weight = DWRITE_FONT_WEIGHT_SEMI_BOLD;
        } else if (weight >= 500) {
            dw_weight = DWRITE_FONT_WEIGHT_MEDIUM;
        }
        ComPtr<IDWriteTextFormat> format;
        HRESULT hr = dwrite_->CreateTextFormat(L"Microsoft YaHei UI", nullptr, dw_weight, DWRITE_FONT_STYLE_NORMAL,
                                               DWRITE_FONT_STRETCH_NORMAL, font_size, L"zh-CN", &format);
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
    ComPtr<ID3D11Device> device_;
    ComPtr<ID3D11DeviceContext> d3d_ctx_;
    ComPtr<ID2D1Factory1> d2d_factory_;
    ComPtr<ID2D1Device> d2d_device_;
    ComPtr<ID2D1DeviceContext> d2d_ctx_;
    ComPtr<ID2D1Bitmap1> target_;
    ComPtr<ID2D1SolidColorBrush> solid_;
    ComPtr<IDWriteFactory> dwrite_;
    ComPtr<ID3D11Texture2D> texture_;
    ComPtr<ID3D11Texture2D> submit_texture_;
    ComPtr<ID3D11ShaderResourceView> submit_srv_;
    std::unordered_map<int, ComPtr<IDWriteTextFormat>> formats_;
};

struct UiEngine {
    std::mutex mutex;
    std::condition_variable cv;
    std::thread thread;
    std::atomic<bool> running{false};
    bool init_done = false;
    int32_t init_result = KEEL_XR_E_INIT;
    std::string last_error;

    std::vector<uint8_t> pending_bytes;
    uint32_t pending_revision = 0;
    bool pending_has = false;

    std::deque<keel_xr_ui_event> events;

    std::atomic<bool> show_request{false};
    std::atomic<int32_t> visible_request{0};

    std::string dump_path;
    bool dump_requested = false;
    bool dump_done = false;
    int32_t dump_result = KEEL_XR_OK;
};

UiEngine& State() {
    static UiEngine engine;
    return engine;
}

void SetError(UiEngine& engine, const std::string& message) {
    std::lock_guard<std::mutex> lock(engine.mutex);
    engine.last_error = message;
}

struct OverlaySession {
    vr::IVROverlay* overlay = nullptr;
    vr::VROverlayHandle_t handle = vr::k_ulOverlayHandleInvalid;
    uint32_t generation = 0;
    bool is_dashboard = false;
    std::string key;
    uint32_t width_px = kDefaultWidth;
    uint32_t height_px = kDefaultHeight;

    bool Create(const keel_xr_ui_config& config, std::string& error) {
        keel_xr_native_context native = {};
        if (keel_xr_get_native_context(&native) != KEEL_XR_OK || native.vr_overlay == nullptr) {
            error = "OpenVR 会话未启动（请先 keel_xr_session_start）";
            return false;
        }
        overlay = static_cast<vr::IVROverlay*>(native.vr_overlay);
        generation = native.generation;
        width_px = std::max(1u, config.width_px ? config.width_px : kDefaultWidth);
        height_px = std::max(1u, config.height_px ? config.height_px : kDefaultHeight);
        key = CopyField(config.overlay_key, sizeof(config.overlay_key));
        if (key.empty()) key = "keel-xr.ui.gallery";
        std::string title = CopyField(config.overlay_title, sizeof(config.overlay_title));
        if (title.empty()) title = "Keel XR UI";
        is_dashboard = config.dashboard != 0;

        vr::EVROverlayError overlay_error = vr::VROverlayError_None;
        if (is_dashboard) {
            vr::VROverlayHandle_t thumb = vr::k_ulOverlayHandleInvalid;
            overlay_error = overlay->CreateDashboardOverlay(key.c_str(), title.c_str(), &handle, &thumb);
        } else {
            overlay_error = overlay->CreateOverlay(key.c_str(), title.c_str(), &handle);
        }
        if (overlay_error != vr::VROverlayError_None || handle == vr::k_ulOverlayHandleInvalid) {
            error = "创建 Overlay 失败：" + std::string(overlay->GetOverlayErrorNameFromEnum(overlay_error));
            handle = vr::k_ulOverlayHandleInvalid;
            return false;
        }
        overlay->SetOverlayInputMethod(handle, vr::VROverlayInputMethod_Mouse);
        vr::HmdVector2_t mouse_scale = {};
        mouse_scale.v[0] = static_cast<float>(width_px);
        mouse_scale.v[1] = static_cast<float>(height_px);
        overlay->SetOverlayMouseScale(handle, &mouse_scale);
        overlay->SetOverlayFlag(handle, vr::VROverlayFlags_IsPremultiplied, true);
        overlay->SetOverlayFlag(handle, vr::VROverlayFlags_SendVRDiscreteScrollEvents, true);
        const float width_meters = config.width_meters > 0.05f ? config.width_meters : 0.9f;
        overlay->SetOverlayWidthInMeters(handle, width_meters);
        if (!is_dashboard) {
            overlay->SetOverlayFlag(handle, vr::VROverlayFlags_MakeOverlaysInteractiveIfVisible, true);
            vr::HmdMatrix34_t transform = {};
            transform.m[0][0] = 1.0f;
            transform.m[1][1] = 1.0f;
            transform.m[2][2] = 1.0f;
            const float distance = config.hmd_distance_meters > 0.2f ? config.hmd_distance_meters : 1.2f;
            transform.m[2][3] = -distance;
            overlay->SetOverlayTransformTrackedDeviceRelative(handle, vr::k_unTrackedDeviceIndex_Hmd, &transform);
        }
        if (config.auto_show != 0) {
            if (is_dashboard) {
                overlay->ShowDashboard(key.c_str());
            } else {
                overlay->ShowOverlay(handle);
            }
        }
        return true;
    }

    void Destroy() {
        if (overlay != nullptr && handle != vr::k_ulOverlayHandleInvalid) {
            overlay->DestroyOverlay(handle);
        }
        handle = vr::k_ulOverlayHandleInvalid;
        overlay = nullptr;
    }
};

void PushEvent(UiEngine& engine, const keel_xr_ui_event& event) {
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (static_cast<int>(engine.events.size()) >= kMaxEvents) engine.events.pop_front();
    engine.events.push_back(event);
}

void PollOverlayEvents(UiEngine& engine, OverlaySession& session) {
    if (session.overlay == nullptr || session.handle == vr::k_ulOverlayHandleInvalid) return;
    vr::VREvent_t event = {};
    while (session.overlay->PollNextOverlayEvent(session.handle, &event, sizeof(event))) {
        keel_xr_ui_event out = {};
        switch (event.eventType) {
            case vr::VREvent_MouseMove:
            case vr::VREvent_MouseButtonDown:
            case vr::VREvent_MouseButtonUp: {
                const float x = std::clamp(event.data.mouse.x / static_cast<float>(session.width_px), 0.0f, 1.0f);
                const float y =
                    1.0f - std::clamp(event.data.mouse.y / static_cast<float>(session.height_px), 0.0f, 1.0f);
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
            case vr::VREvent_ScrollDiscrete:
            case vr::VREvent_ScrollSmooth: {
                out.type = KEEL_XR_UI_EVENT_WHEEL;
                out.wheel = -event.data.scroll.ydelta;
                PushEvent(engine, out);
                break;
            }
            default:
                break;
        }
    }
}

void EngineThreadMain(keel_xr_ui_config config) {
    UiEngine& engine = State();
    D2dSurface surface;
    OverlaySession session;
    std::string error;

    auto fail = [&](const std::string& message) {
        {
            std::lock_guard<std::mutex> lock(engine.mutex);
            engine.last_error = message;
            engine.init_result = KEEL_XR_E_INIT;
            engine.init_done = true;
            engine.running.store(false);
        }
        engine.cv.notify_all();
    };

    if (!surface.Init(std::max(1u, config.width_px), std::max(1u, config.height_px), error)) {
        fail(error);
        surface.Release();
        return;
    }
    if (!session.Create(config, error)) {
        fail(error);
        surface.Release();
        return;
    }
    {
        std::lock_guard<std::mutex> lock(engine.mutex);
        engine.last_error.clear();
        engine.init_result = KEEL_XR_OK;
        engine.init_done = true;
    }
    engine.cv.notify_all();

    while (engine.running.load()) {
        // 会话换代（SteamVR 重启 / 设备重建）时重建 overlay handle
        keel_xr_native_context native = {};
        if (keel_xr_get_native_context(&native) == KEEL_XR_OK && native.generation != session.generation) {
            session.Destroy();
            std::string recreate_error;
            if (!session.Create(config, recreate_error)) {
                SetError(engine, recreate_error);
            } else {
                SetError(engine, "");
            }
        }

        PollOverlayEvents(engine, session);

        if (engine.show_request.exchange(false) && session.overlay != nullptr &&
            session.handle != vr::k_ulOverlayHandleInvalid) {
            if (session.is_dashboard) {
                session.overlay->ShowDashboard(session.key.c_str());
            } else {
                session.overlay->ShowOverlay(session.handle);
            }
        }
        const int32_t visible_request = engine.visible_request.exchange(0);
        if (visible_request != 0 && session.overlay != nullptr && session.handle != vr::k_ulOverlayHandleInvalid) {
            if (visible_request > 0) {
                if (session.is_dashboard) {
                    session.overlay->ShowDashboard(session.key.c_str());
                } else {
                    session.overlay->ShowOverlay(session.handle);
                }
            } else {
                session.overlay->HideOverlay(session.handle);
            }
        }

        std::vector<uint8_t> frame;
        uint32_t revision = 0;
        bool has_frame = false;
        {
            std::lock_guard<std::mutex> lock(engine.mutex);
            if (engine.pending_has) {
                frame.swap(engine.pending_bytes);
                revision = engine.pending_revision;
                engine.pending_has = false;
                has_frame = true;
            }
        }
        if (has_frame) {
            std::string render_error;
            surface.Render(frame, render_error);
            if (!render_error.empty()) {
                SetError(engine, render_error);
            } else if (session.overlay != nullptr && session.handle != vr::k_ulOverlayHandleInvalid &&
                       surface.texture() != nullptr) {
                vr::Texture_t texture = {};
                texture.handle = surface.texture();
                texture.eType = vr::TextureType_DirectX;
                texture.eColorSpace = vr::ColorSpace_Auto;
                const vr::EVROverlayError overlay_error = session.overlay->SetOverlayTexture(session.handle, &texture);
                if (overlay_error != vr::VROverlayError_None) {
                    SetError(engine, std::string("SetOverlayTexture 失败：") +
                                         session.overlay->GetOverlayErrorNameFromEnum(overlay_error));
                } else {
                    SetError(engine, "");
                }
            }
            (void)revision;
        }

        bool do_dump = false;
        std::string dump_path;
        {
            std::lock_guard<std::mutex> lock(engine.mutex);
            if (engine.dump_requested) {
                engine.dump_requested = false;
                dump_path = engine.dump_path;
                do_dump = true;
            }
        }
        if (do_dump) {
            std::string dump_error;
            const bool ok = surface.DumpBmp(dump_path, dump_error);
            {
                std::lock_guard<std::mutex> lock(engine.mutex);
                engine.dump_result = ok ? KEEL_XR_OK : KEEL_XR_E_IO;
                if (!ok) engine.last_error = dump_error;
                engine.dump_done = true;
            }
            engine.cv.notify_all();
        }

        std::this_thread::sleep_for(std::chrono::milliseconds(8));
    }

    session.Destroy();
    surface.Release();
    {
        std::lock_guard<std::mutex> lock(engine.mutex);
        engine.init_done = false;
        engine.pending_has = false;
        engine.pending_bytes.clear();
        engine.events.clear();
    }
}

}  // namespace

extern "C" {

int32_t keel_xr_ui_start(const keel_xr_ui_config* config) {
    UiEngine& engine = State();
    const keel_xr_ui_config empty = {};
    const keel_xr_ui_config source = config != nullptr ? *config : empty;
    if (source.abi_version != 0 && source.abi_version != KEEL_XR_UI_ABI_VERSION) {
        SetError(engine, "keel_xr_ui_config.abi_version 不匹配");
        return KEEL_XR_E_INVALID_ARG;
    }
    std::thread old_thread;
    {
        std::lock_guard<std::mutex> lock(engine.mutex);
        if (engine.running.load()) return KEEL_XR_E_ALREADY_RUNNING;
        if (engine.thread.joinable()) old_thread = std::move(engine.thread);
    }
    if (old_thread.joinable()) old_thread.join();

    keel_xr_ui_config normalized = source;
    normalized.abi_version = KEEL_XR_UI_ABI_VERSION;
    if (normalized.width_px == 0) normalized.width_px = kDefaultWidth;
    if (normalized.height_px == 0) normalized.height_px = kDefaultHeight;
    if (normalized.width_meters <= 0.0f) normalized.width_meters = 0.9f;
    if (normalized.hmd_distance_meters <= 0.0f) normalized.hmd_distance_meters = 1.2f;
    if (normalized.overlay_title[0] == '\0') {
        std::snprintf(normalized.overlay_title, sizeof(normalized.overlay_title), "%s", "Keel XR UI");
    }

    {
        std::lock_guard<std::mutex> lock(engine.mutex);
        engine.init_done = false;
        engine.init_result = KEEL_XR_E_INIT;
        engine.running.store(true);
        engine.thread = std::thread(EngineThreadMain, normalized);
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

int32_t keel_xr_ui_submit(const uint8_t* data, uint32_t length, uint32_t revision) {
    if (data == nullptr || length == 0) return KEEL_XR_E_INVALID_ARG;
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    engine.pending_bytes.assign(data, data + length);
    engine.pending_revision = revision;
    engine.pending_has = true;
    return KEEL_XR_OK;
}

int32_t keel_xr_ui_poll_event(keel_xr_ui_event* out) {
    if (out == nullptr) return KEEL_XR_E_INVALID_ARG;
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    if (engine.events.empty()) return KEEL_XR_E_NOT_FOUND;
    *out = engine.events.front();
    engine.events.pop_front();
    return KEEL_XR_OK;
}

int32_t keel_xr_ui_show_dashboard(void) {
    UiEngine& engine = State();
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    engine.show_request.store(true);
    return KEEL_XR_OK;
}

int32_t keel_xr_ui_set_visible(int32_t visible) {
    UiEngine& engine = State();
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    engine.visible_request.store(visible != 0 ? 1 : 2);
    return KEEL_XR_OK;
}

int32_t keel_xr_ui_save_frame_bmp(const char* path_utf8) {
    if (path_utf8 == nullptr || path_utf8[0] == '\0') return KEEL_XR_E_INVALID_ARG;
    UiEngine& engine = State();
    std::unique_lock<std::mutex> lock(engine.mutex);
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    engine.dump_path = path_utf8;
    engine.dump_requested = true;
    engine.dump_done = false;
    engine.cv.notify_all();
    const bool done = engine.cv.wait_for(lock, std::chrono::seconds(3), [&engine] { return engine.dump_done; });
    if (!done) return KEEL_XR_E_IO;
    return engine.dump_result;
}

const char* keel_xr_ui_last_error(void) {
    UiEngine& engine = State();
    std::lock_guard<std::mutex> lock(engine.mutex);
    thread_local std::string buffer;
    buffer = engine.last_error;
    return buffer.c_str();
}

}  // extern "C"
