// DisplayList 执行层：D3D11 + Direct2D + DirectWrite 渲染，OpenVR Overlay 提交与输入事件泵。
#include "keel_xr_ui.h"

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

private:
    const uint8_t* data_;
    size_t size_;
    size_t pos_ = 0;
    bool ok_ = true;
};

/** Direct2D 离屏渲染目标；纹理带 Mip 链并在每次提交前 GenerateMips。 */
class D2dSurface {
public:
    /** width/height 为逻辑尺寸；stereo=true 时纹理宽加倍（左右眼各半，SBS 平行）。 */
    bool Init(uint32_t width, uint32_t height, bool stereo, std::string& error) {
        width_ = std::max(1u, width);
        height_ = std::max(1u, height);
        stereo_ = stereo;
        texture_width_ = stereo_ ? width_ * 2 : width_;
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
        desc.Width = texture_width_;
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
        clip_stack_.clear();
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
        if (!header.ok() || m0 != 'K' || m1 != 'X' || m2 != 'D' || m3 != 'L' || version != 1 || width <= 0.0f ||
            height <= 0.0f || count > 200000) {
            error = "DisplayList 头无效";
            return;
        }
        const float logical_width = width;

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
            Reader r(bytes.data(), bytes.size());
            // 重新读取并跳过 24 字节头（magic/version/reserved/width/height/background/count）
            r.u8();
            r.u8();
            r.u8();
            r.u8();
            r.u16();
            r.u16();
            r.f32();
            r.f32();
            r.u32();
            r.u32();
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
        const D2D1_BITMAP_PROPERTIES1 props = D2D1::BitmapProperties1(
            D2D1_BITMAP_OPTIONS_TARGET,
            D2D1::PixelFormat(DXGI_FORMAT_R8G8B8A8_UNORM, D2D1_ALPHA_MODE_PREMULTIPLIED), 96.0f, 96.0f);
        return SUCCEEDED(d2d_ctx_->CreateBitmap(D2D1::SizeU(width_, height_), nullptr, 0, &props, &shadow_bitmap_)) &&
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
    uint32_t texture_width_ = 0;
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
    /* 0 = 无请求，1 = 显示虚拟键盘，2 = 隐藏 */
    std::atomic<int32_t> keyboard_request{0};
    /* -1 = 无请求，1 = Dashboard，2 = HMD 跟随 */
    std::atomic<int32_t> mode_request{-1};
    std::atomic<float> mode_distance{0.0f};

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
    bool keyboard_open = false;
    std::string key;
    uint32_t width_px = kDefaultWidth;
    uint32_t height_px = kDefaultHeight;
    bool world_anchor = false;
    bool stereo = false;
    float width_meters = 0.9f;
    // 世界固定时为 Standing 空间绝对矩阵；否则为相对 HMD 的局部位姿
    vr::HmdMatrix34_t local_transform = {};
    // 自行射线拾取的状态（不开启 SteamVR 全局 laser mouse，避免抢占其它应用的手柄输入）
    vr::TrackedDeviceIndex_t pointer_hand = vr::k_unTrackedDeviceIndexInvalid;
    bool pointer_down = false;
    bool pointer_inside = false;
    float pointer_x = 0.0f;
    float pointer_y = 0.0f;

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
        world_anchor = config.world_anchor != 0;
        stereo = config.stereo != 0;
        const bool world_anchor_flag = world_anchor;
        is_dashboard = !world_anchor && config.dashboard != 0;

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
        if (config.stereo != 0) {
            overlay->SetOverlayFlag(handle, vr::VROverlayFlags_SideBySide_Parallel, true);
        }
        width_meters = config.width_meters > 0.05f ? config.width_meters : 0.9f;
        overlay->SetOverlayWidthInMeters(handle, width_meters);
        if (!is_dashboard) {
            // 注意：不要设置 VROverlayFlags_MakeOverlaysInteractiveIfVisible。
            // 该标志配合 Mouse 输入方式会在 overlay 可见期间开启 SteamVR 全局 laser mouse，
            // 抢占所有手柄事件（其它应用/游戏收不到输入）；改为由本引擎自行射线拾取并注入 UI 事件。
            if (world_anchor_flag) {
                // 世界固定：按启动时 HMD 的站立空间位姿，把面板摆到面前一定距离、离地一定高度的固定位置，
                // 朝向使用者；之后不随头显移动/转向，避免遮挡视野或“永远在眼前点不到”。
                float base_x = 0.0f;
                float base_y = 1.6f;
                float base_z = 0.0f;
                float forward_x = 0.0f;
                float forward_z = -1.0f;
                if (native.vr_system != nullptr) {
                    auto* system = static_cast<vr::IVRSystem*>(native.vr_system);
                    vr::TrackedDevicePose_t poses[vr::k_unMaxTrackedDeviceCount] = {};
                    system->GetDeviceToAbsoluteTrackingPose(vr::TrackingUniverseStanding, 0.0f, poses,
                                                            vr::k_unMaxTrackedDeviceCount);
                    const vr::TrackedDevicePose_t& hmd = poses[vr::k_unTrackedDeviceIndex_Hmd];
                    if (hmd.bPoseIsValid) {
                        const auto& m = hmd.mDeviceToAbsoluteTracking;
                        base_x = m.m[0][3];
                        base_y = m.m[1][3];
                        base_z = m.m[2][3];
                        // 设备局部 -Z 为视线方向；取水平投影作为面板摆放朝向
                        const float fx = -m.m[0][2];
                        const float fz = -m.m[2][2];
                        const float length = std::sqrt(fx * fx + fz * fz);
                        if (length > 1e-4f) {
                            forward_x = fx / length;
                            forward_z = fz / length;
                        }
                    }
                }
                const float distance = config.anchor_distance_meters > 0.2f ? config.anchor_distance_meters : 1.6f;
                const float lateral = config.anchor_lateral_meters;
                const float height =
                    config.anchor_height_meters > 0.1f ? config.anchor_height_meters : 1.15f;
                // 水平右向量 = cross(forward, up) = (-fz, 0, fx)
                const float right_x = -forward_z;
                const float right_z = forward_x;
                const float center_x = base_x + forward_x * distance + right_x * lateral;
                const float center_z = base_z + forward_z * distance + right_z * lateral;
                const float center_y = height;
                vr::HmdMatrix34_t transform = {};
                transform.m[0][0] = right_x;
                transform.m[1][0] = 0.0f;
                transform.m[2][0] = right_z;
                transform.m[0][1] = 0.0f;
                transform.m[1][1] = 1.0f;
                transform.m[2][1] = 0.0f;
                transform.m[0][2] = -forward_x;
                transform.m[1][2] = 0.0f;
                transform.m[2][2] = -forward_z;
                transform.m[0][3] = center_x;
                transform.m[1][3] = center_y;
                transform.m[2][3] = center_z;
                // 若眼高低于设定的面板中心高度，把面板夹到眼高以下，避免顶在视线正前方
                if (base_y > 0.2f && center_y > base_y - 0.15f) {
                    transform.m[1][3] = std::max(0.35f, base_y - 0.25f);
                }
                local_transform = transform;
                overlay->SetOverlayTransformAbsolute(handle, vr::TrackingUniverseStanding, &transform);
            } else {
                vr::HmdMatrix34_t transform = {};
                transform.m[0][0] = 1.0f;
                transform.m[1][1] = 1.0f;
                transform.m[2][2] = 1.0f;
                const float distance = config.hmd_distance_meters > 0.2f ? config.hmd_distance_meters : 1.2f;
                transform.m[2][3] = -distance;
                local_transform = transform;
                overlay->SetOverlayTransformTrackedDeviceRelative(handle, vr::k_unTrackedDeviceIndex_Hmd, &transform);
            }
            pointer_hand = vr::k_unTrackedDeviceIndexInvalid;
            pointer_down = false;
            pointer_inside = false;
            pointer_x = 0.0f;
            pointer_y = 0.0f;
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

    void ShowKeyboard() {
        if (overlay == nullptr || handle == vr::k_ulOverlayHandleInvalid) return;
        overlay->ShowKeyboardForOverlay(handle, vr::k_EGamepadTextInputModeNormal,
                                        vr::k_EGamepadTextInputLineModeSingleLine, vr::KeyboardFlag_Modal, "输入", 128,
                                        "", 0);
        keyboard_open = true;
    }

    void HideKeyboard() {
        if (keyboard_open && overlay != nullptr) overlay->HideKeyboard();
        keyboard_open = false;
    }

    void Destroy() {
        HideKeyboard();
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
            case vr::VREvent_KeyboardCharInput: {
                // SteamVR 键盘把输入以 UTF-8 片段（最多 7 字节）送来，退格通常是单个 0x08
                std::vector<uint32_t> codes;
                AppendUtf8Codepoints(event.data.keyboard.cNewInput, codes);
                for (uint32_t code : codes) {
                    out = {};
                    if (code == 0x08 || code == 0x7F) {
                        out.type = KEEL_XR_UI_EVENT_KEY_BACKSPACE;
                    } else if (code == '\n' || code == '\r') {
                        out.type = KEEL_XR_UI_EVENT_KEY_ENTER;
                    } else {
                        out.type = KEEL_XR_UI_EVENT_KEY_CHAR;
                        out.codepoint = code;
                    }
                    PushEvent(engine, out);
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
                break;
            }
            default:
                break;
        }
    }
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

/** 控制器射线与面板求交；面板局部 +X 右、+Y 上、+Z 朝观察者，uv 左上原点。 */
bool IntersectOverlayRay(const OverlaySession& session, const vr::HmdMatrix34_t& panel,
                         const vr::HmdMatrix34_t& device, float& out_x, float& out_y) {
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
    // 控制器指向：设备局部 -Z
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
    const float half_w = session.width_meters * 0.5f;
    const float aspect = static_cast<float>(session.width_px) / static_cast<float>(std::max(1u, session.height_px));
    const float half_h = half_w / std::max(aspect, 0.05f);
    const float s = (hx * rx + hy * ry + hz * rz) / half_w;
    const float u = (hx * ux + hy * uy + hz * uz) / half_h;
    if (std::fabs(s) > 1.0f || std::fabs(u) > 1.0f) return false;
    out_x = (s + 1.0f) * 0.5f;
    out_y = (1.0f - u) * 0.5f;
    return true;
}

/**
 * 自行射线拾取控制器：不开启 SteamVR 全局 laser mouse，只读取手柄位姿与扳机状态；
 * 命中面板时向 UI 事件队列注入 POINTER_MOVE/DOWN/UP，避免抢占游戏/其它插件的手柄输入。
 * 按下后锁定该手直到松开，避免双手同时指向时指针跳动。
 */
void PollControllerPointer(UiEngine& engine, OverlaySession& session) {
    if (session.is_dashboard || session.overlay == nullptr || session.handle == vr::k_ulOverlayHandleInvalid) return;
    keel_xr_native_context native = {};
    if (keel_xr_get_native_context(&native) != KEEL_XR_OK || native.vr_system == nullptr) return;
    auto* system = static_cast<vr::IVRSystem*>(native.vr_system);
    if (system == nullptr) return;

    vr::HmdMatrix34_t panel = session.local_transform;
    if (!session.world_anchor) {
        vr::TrackedDevicePose_t hmd_pose = {};
        system->GetDeviceToAbsoluteTrackingPose(vr::TrackingUniverseStanding, 0.0f, &hmd_pose, 1);
        if (!hmd_pose.bPoseIsValid) return;
        panel = MultiplyMat34(hmd_pose.mDeviceToAbsoluteTracking, session.local_transform);
    }

    vr::TrackedDeviceIndex_t candidates[2] = {vr::k_unTrackedDeviceIndexInvalid, vr::k_unTrackedDeviceIndexInvalid};
    int candidate_count = 0;
    if (session.pointer_down && session.pointer_hand != vr::k_unTrackedDeviceIndexInvalid) {
        candidates[candidate_count++] = session.pointer_hand;
    } else {
        const vr::TrackedDeviceIndex_t right =
            system->GetTrackedDeviceIndexForControllerRole(vr::TrackedControllerRole_RightHand);
        const vr::TrackedDeviceIndex_t left =
            system->GetTrackedDeviceIndexForControllerRole(vr::TrackedControllerRole_LeftHand);
        if (right != vr::k_unTrackedDeviceIndexInvalid) candidates[candidate_count++] = right;
        if (left != vr::k_unTrackedDeviceIndexInvalid) candidates[candidate_count++] = left;
    }

    bool any_inside = false;
    for (int i = 0; i < candidate_count && !any_inside; ++i) {
        const vr::TrackedDeviceIndex_t index = candidates[i];
        vr::VRControllerState_t state = {};
        vr::TrackedDevicePose_t pose = {};
        if (!system->GetControllerStateWithPose(vr::TrackingUniverseStanding, index, &state, sizeof(state), &pose)) {
            continue;
        }
        if (!pose.bPoseIsValid) continue;
        const bool pressed = (state.ulButtonPressed & vr::ButtonMaskFromId(vr::k_EButton_SteamVR_Trigger)) != 0;
        float x = 0.0f;
        float y = 0.0f;
        const bool inside = IntersectOverlayRay(session, panel, pose.mDeviceToAbsoluteTracking, x, y);
        if (!inside) {
            if (session.pointer_down && index == session.pointer_hand && !pressed) {
                // 按下中移出面板后松开：在最后位置补一次抬起
                keel_xr_ui_event up = {};
                up.type = KEEL_XR_UI_EVENT_POINTER_UP;
                up.x = session.pointer_x;
                up.y = session.pointer_y;
                up.button = 0;
                PushEvent(engine, up);
                session.pointer_down = false;
                session.pointer_hand = vr::k_unTrackedDeviceIndexInvalid;
            }
            continue;
        }
        any_inside = true;
        const bool moved = !session.pointer_inside || std::fabs(x - session.pointer_x) > 1e-4f ||
                           std::fabs(y - session.pointer_y) > 1e-4f;
        session.pointer_inside = true;
        session.pointer_x = x;
        session.pointer_y = y;
        if (moved) {
            keel_xr_ui_event move = {};
            move.type = KEEL_XR_UI_EVENT_POINTER_MOVE;
            move.x = x;
            move.y = y;
            PushEvent(engine, move);
        }
        if (pressed && !session.pointer_down) {
            session.pointer_down = true;
            session.pointer_hand = index;
            keel_xr_ui_event down = {};
            down.type = KEEL_XR_UI_EVENT_POINTER_DOWN;
            down.x = x;
            down.y = y;
            down.button = 0;
            PushEvent(engine, down);
            system->TriggerHapticPulse(index, 0, 1200);
        } else if (!pressed && session.pointer_down && index == session.pointer_hand) {
            session.pointer_down = false;
            session.pointer_hand = vr::k_unTrackedDeviceIndexInvalid;
            keel_xr_ui_event up = {};
            up.type = KEEL_XR_UI_EVENT_POINTER_UP;
            up.x = x;
            up.y = y;
            up.button = 0;
            PushEvent(engine, up);
        }
    }
    if (!any_inside && session.pointer_inside && !session.pointer_down) {
        // 指向离开面板：发一次面板外坐标，让 UI 清除悬停态
        session.pointer_inside = false;
        keel_xr_ui_event move = {};
        move.type = KEEL_XR_UI_EVENT_POINTER_MOVE;
        move.x = -1.0f;
        move.y = -1.0f;
        PushEvent(engine, move);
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

    if (!surface.Init(std::max(1u, config.width_px), std::max(1u, config.height_px), config.stereo != 0, error)) {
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
        // 普通 overlay 自行做控制器射线拾取（不走 SteamVR 全局 laser mouse，避免抢占手柄输入）
        PollControllerPointer(engine, session);

        const int32_t mode_request = engine.mode_request.exchange(-1);
        if (mode_request != -1) {
            keel_xr_ui_config updated = config;
            updated.world_anchor = 0;  // 显式切换 Dashboard / HMD 跟随时退出世界固定模式
            updated.dashboard = mode_request == 1 ? 1u : 0u;
            if (mode_request != 1 && engine.mode_distance.load() > 0.2f) {
                updated.hmd_distance_meters = engine.mode_distance.load();
            }
            session.Destroy();
            std::string mode_error;
            if (!session.Create(updated, mode_error)) {
                SetError(engine, mode_error);
            } else {
                config = updated;
                SetError(engine, "");
            }
        }

        const int32_t keyboard_request = engine.keyboard_request.exchange(0);
        if (keyboard_request != 0) {
            if (keyboard_request == 1) {
                session.ShowKeyboard();
            } else {
                session.HideKeyboard();
            }
        }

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
        engine.keyboard_request.store(0);
        engine.mode_request.store(-1);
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

int32_t keel_xr_ui_show_keyboard(int32_t show) {
    UiEngine& engine = State();
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    engine.keyboard_request.store(show != 0 ? 1 : 2);
    return KEEL_XR_OK;
}

int32_t keel_xr_ui_set_overlay_mode(int32_t dashboard, float hmd_distance_meters) {
    UiEngine& engine = State();
    if (!engine.running.load()) return KEEL_XR_E_NOT_RUNNING;
    engine.mode_distance.store(hmd_distance_meters);
    engine.mode_request.store(dashboard != 0 ? 1 : 2);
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
