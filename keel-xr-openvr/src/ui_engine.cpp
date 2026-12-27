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

void PushPointerEvent(UiEngine& engine, uint32_t type, const std::string& key, float x, float y, int32_t button) {
    keel_xr_window_event out = {};
    out.type = type;
    SetEventKey(out, key);
    out.x = x;
    out.y = y;
    out.button = button;
    PushEvent(engine, out);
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

    float card_physical_width_meters() const { return std::max(0.05f, width_meters_at_dpi1 * dpi); }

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

    void ApplyTransform() {
        if (overlay == nullptr || handle == vr::k_ulOverlayHandleInvalid) return;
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

    bool CreateOverlay(const keel_xr_native_context& native, std::string& error) {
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
        overlay->SetOverlayInputMethod(handle, vr::VROverlayInputMethod_Mouse);
        vr::HmdVector2_t mouse_scale = {};
        mouse_scale.v[0] = static_cast<float>(std::max(1u, surface.per_eye_width_px()));
        mouse_scale.v[1] = static_cast<float>(std::max(1u, surface.per_eye_height_px()));
        overlay->SetOverlayMouseScale(handle, &mouse_scale);
        overlay->SetOverlayFlag(handle, vr::VROverlayFlags_IsPremultiplied, true);
        overlay->SetOverlayFlag(handle, vr::VROverlayFlags_SendVRDiscreteScrollEvents, true);
        if (stereo) overlay->SetOverlayFlag(handle, vr::VROverlayFlags_SideBySide_Parallel, true);
        overlay->SetOverlayAlpha(handle, std::clamp(opacity, 0.0f, 1.0f));
        UpdateOverlayWidth();
        ApplyTransform();
        if (auto_show && visible) {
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

void PollWindowOverlayEvents(UiEngine& engine, EngineWindow& window) {
    if (window.overlay == nullptr || window.handle == vr::k_ulOverlayHandleInvalid) return;
    vr::VREvent_t event = {};
    while (window.overlay->PollNextOverlayEvent(window.handle, &event, sizeof(event))) {
        keel_xr_window_event out = {};
        SetEventKey(out, window.key);
        switch (event.eventType) {
            case vr::VREvent_MouseMove:
            case vr::VREvent_MouseButtonDown:
            case vr::VREvent_MouseButtonUp: {
                const float pw = static_cast<float>(std::max(1u, window.surface.per_eye_width_px()));
                const float ph = static_cast<float>(std::max(1u, window.surface.per_eye_height_px()));
                const float x = std::clamp(event.data.mouse.x / pw, 0.0f, 1.0f);
                const float y = 1.0f - std::clamp(event.data.mouse.y / ph, 0.0f, 1.0f);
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
    vr::TrackedDeviceIndex_t hand = vr::k_unTrackedDeviceIndexInvalid;
    bool down = false;
    std::string key;
    float x = 0.0f;
    float y = 0.0f;
    bool outside_down = false;
    std::string hover_key;
    float last_move_x = 0.0f;
    float last_move_y = 0.0f;
    bool has_last_move = false;
};

void SendMoveDedup(UiEngine& engine, PointerPumpState& state, const std::string& key, float x, float y) {
    if (state.has_last_move && state.hover_key == key && std::fabs(state.last_move_x - x) < 1e-4f &&
        std::fabs(state.last_move_y - y) < 1e-4f) {
        return;
    }
    state.hover_key = key;
    state.last_move_x = x;
    state.last_move_y = y;
    state.has_last_move = true;
    PushPointerEvent(engine, KEEL_XR_UI_EVENT_POINTER_MOVE, key, x, y, 0);
}

void PollWindowsPointer(UiEngine& engine, std::vector<std::unique_ptr<EngineWindow>>& windows,
                        vr::IVRSystem* system, const vr::TrackedDevicePose_t& hmd_pose, bool hmd_valid,
                        PointerPumpState& state) {
    if (system == nullptr) return;
    auto panelFor = [&](const EngineWindow& window, vr::HmdMatrix34_t& panel) -> bool {
        if (window.follow_head) {
            if (!hmd_valid) return false;
            panel = MultiplyMat34(hmd_pose.mDeviceToAbsoluteTracking, window.local_transform);
            return true;
        }
        panel = window.world_transform;
        return true;
    };

    vr::TrackedDeviceIndex_t candidates[2] = {vr::k_unTrackedDeviceIndexInvalid, vr::k_unTrackedDeviceIndexInvalid};
    int candidate_count = 0;
    if (state.down && state.hand != vr::k_unTrackedDeviceIndexInvalid) {
        candidates[candidate_count++] = state.hand;
    } else if (state.outside_down && state.hand != vr::k_unTrackedDeviceIndexInvalid) {
        candidates[candidate_count++] = state.hand;
    } else {
        const vr::TrackedDeviceIndex_t right =
            system->GetTrackedDeviceIndexForControllerRole(vr::TrackedControllerRole_RightHand);
        const vr::TrackedDeviceIndex_t left =
            system->GetTrackedDeviceIndexForControllerRole(vr::TrackedControllerRole_LeftHand);
        if (right != vr::k_unTrackedDeviceIndexInvalid) candidates[candidate_count++] = right;
        if (left != vr::k_unTrackedDeviceIndexInvalid) candidates[candidate_count++] = left;
    }

    bool hit_any = false;
    for (int i = 0; i < candidate_count && !hit_any; ++i) {
        const vr::TrackedDeviceIndex_t index = candidates[i];
        vr::VRControllerState_t controller_state = {};
        vr::TrackedDevicePose_t pose = {};
        if (!system->GetControllerStateWithPose(vr::TrackingUniverseStanding, index, &controller_state,
                                                sizeof(controller_state), &pose)) {
            continue;
        }
        if (!pose.bPoseIsValid) continue;
        const bool pressed =
            (controller_state.ulButtonPressed & vr::ButtonMaskFromId(vr::k_EButton_SteamVR_Trigger)) != 0;

        if (state.down && index == state.hand) {
            hit_any = true;
            EngineWindow* window = FindWindow(windows, state.key);
            float t = 0.0f;
            float nx = 0.0f;
            float ny = 0.0f;
            bool inside = false;
            vr::HmdMatrix34_t panel = {};
            if (window != nullptr && window->visible && window->surface_ready && window->handle != vr::k_ulOverlayHandleInvalid &&
                panelFor(*window, panel)) {
                // 按下后锁定窗口并允许指针移出面板边界（缩放/DPI/移动拖拽需要越界坐标）
                inside = IntersectWindowRay(*window, panel, pose.mDeviceToAbsoluteTracking, false, t, nx, ny);
            }
            if (inside) {
                state.x = nx;
                state.y = ny;
                PushPointerEvent(engine, KEEL_XR_UI_EVENT_POINTER_MOVE, state.key, nx, ny, 0);
                state.hover_key = state.key;
                state.last_move_x = nx;
                state.last_move_y = ny;
                state.has_last_move = true;
                if (!pressed) {
                    PushPointerEvent(engine, KEEL_XR_UI_EVENT_POINTER_UP, state.key, nx, ny, 0);
                    state.down = false;
                    state.hand = vr::k_unTrackedDeviceIndexInvalid;
                    state.key.clear();
                }
            } else if (!pressed) {
                PushPointerEvent(engine, KEEL_XR_UI_EVENT_POINTER_UP, state.key, state.x, state.y, 0);
                state.down = false;
                state.hand = vr::k_unTrackedDeviceIndexInvalid;
                state.key.clear();
            }
            continue;
        }
        if (state.outside_down && index == state.hand) {
            hit_any = true;
            if (!pressed) {
                PushPointerEvent(engine, KEEL_XR_UI_EVENT_POINTER_UP, "", -1.0f, -1.0f, 0);
                state.outside_down = false;
                state.hand = vr::k_unTrackedDeviceIndexInvalid;
            }
            continue;
        }

        // 未按下：从近到远找命中窗口
        EngineWindow* best_window = nullptr;
        float best_t = 1e9f;
        float best_x = 0.0f;
        float best_y = 0.0f;
        bool best_found = false;
        for (auto& item : windows) {
            if (item == nullptr || !item->visible || !item->surface_ready ||
                item->handle == vr::k_ulOverlayHandleInvalid) {
                continue;
            }
            // 声明不接收指针的 3D Surface 不参与拾取
            if (item->scene3d && !item->receives_pointer) continue;
            vr::HmdMatrix34_t panel = {};
            if (!panelFor(*item, panel)) continue;
            float t = 0.0f;
            float nx = 0.0f;
            float ny = 0.0f;
            if (!IntersectWindowRay(*item, panel, pose.mDeviceToAbsoluteTracking, true, t, nx, ny)) continue;
            if (t < best_t) {
                best_t = t;
                best_x = nx;
                best_y = ny;
                best_window = item.get();
                best_found = true;
            }
        }
        if (best_found && best_window != nullptr) {
            hit_any = true;
            if (pressed) {
                state.down = true;
                state.hand = index;
                state.key = best_window->key;
                state.x = best_x;
                state.y = best_y;
                state.hover_key = best_window->key;
                state.last_move_x = best_x;
                state.last_move_y = best_y;
                state.has_last_move = true;
                PushPointerEvent(engine, KEEL_XR_UI_EVENT_POINTER_DOWN, best_window->key, best_x, best_y, 0);
                system->TriggerHapticPulse(index, 0, 1200);
            } else {
                SendMoveDedup(engine, state, best_window->key, best_x, best_y);
            }
        } else if (pressed) {
            hit_any = true;
            state.outside_down = true;
            state.hand = index;
            PushPointerEvent(engine, KEEL_XR_UI_EVENT_POINTER_DOWN, "", -1.0f, -1.0f, 0);
        }
    }
    if (!hit_any && state.hover_key.size() > 0) {
        SendMoveDedup(engine, state, "", -1.0f, -1.0f);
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
    {"controller_type": "htc_vive", "binding_url": "keelxr_bindings_vive.json"}
  ],
  "actions": [
    {"name": "/actions/keelxr/in/Wheel", "type": "boolean", "requirement": "optional"},
    {"name": "/actions/keelxr/in/Confirm", "type": "boolean", "requirement": "optional"},
    {"name": "/actions/keelxr/in/Modifier", "type": "boolean", "requirement": "optional"}
  ],
  "action_sets": [
    {"name": "/actions/keelxr", "usage": "leftright"}
  ],
  "localization": [
    {"language_tag": "en_US", "/actions/keelxr": "Keel XR",
     "/actions/keelxr/in/Wheel": "轮盘", "/actions/keelxr/in/Confirm": "操作模式确认",
     "/actions/keelxr/in/Modifier": "握持修饰键"}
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
         "inputs": {"click": {"output": "/actions/keelxr/in/Modifier"}}}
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
         "inputs": {"click": {"output": "/actions/keelxr/in/Modifier"}}}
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
         "inputs": {"click": {"output": "/actions/keelxr/in/Modifier"}}}
      ]
    }
  },
  "controller_type": "htc_vive"
})JSON";
    const std::wstring manifest_path = openvr_dir + L"\\keelxr_actions.json";
    WriteTextFile(manifest_path, manifest);
    WriteTextFile(openvr_dir + L"\\keelxr_bindings_oculus_touch.json", bindings_oculus);
    WriteTextFile(openvr_dir + L"\\keelxr_bindings_knuckles.json", bindings_knuckles);
    WriteTextFile(openvr_dir + L"\\keelxr_bindings_vive.json", bindings_vive);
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
    vr::VRInputValueHandle_t devices[2] = {vr::k_ulInvalidInputValueHandle, vr::k_ulInvalidInputValueHandle};
    keel_xr::HandActionBinding hands[2] = {};
    bool bindings_ready = false;
    bool held_prev = false;
    bool confirm_prev = false;
    bool modifier_prev = false;
};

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
        input->GetInputSourceHandle("/user/hand/left", &state.devices[0]);
        input->GetInputSourceHandle("/user/hand/right", &state.devices[1]);
        state.bindings_ready = state.action_set != vr::k_ulInvalidActionSetHandle &&
                               state.wheel_action != vr::k_ulInvalidActionHandle;
        for (int i = 0; i < 2; ++i) {
            state.hands[i].action_set = state.action_set;
            state.hands[i].digital_action = state.wheel_action;
            state.hands[i].device = state.devices[i];
        }
        state.held_prev = false;
        state.confirm_prev = false;
        state.modifier_prev = false;
    }

    bool held = false;
    bool confirm = false;
    bool modifier = false;
    if (input != nullptr && state.bindings_ready) {
        const int32_t mask = engine.wheel_active_mask.load();
        const bool active[2] = {(mask & 1) != 0, (mask & 2) != 0};
        // 轮盘展开期间把对应手的 action set 优先级提到全局最大（关闭即回到 0）
        keel_xr::SubmitHandActionStates(input, state.hands, 2, active, vr::k_ulInvalidActionSetHandle);
        for (int i = 0; i < 2; ++i) {
            bool hand_held = false;
            if (keel_xr::ReadHandDigitalAction(input, state.hands[i], &hand_held, nullptr) && hand_held) held = true;
            if (state.confirm_action != vr::k_ulInvalidActionHandle) {
                vr::InputDigitalActionData_t data = {};
                if (input->GetDigitalActionData(state.confirm_action, &data, sizeof(data), state.devices[i]) ==
                        vr::VRInputError_None &&
                    data.bActive && data.bState) {
                    confirm = true;
                }
            }
            if (state.modifier_action != vr::k_ulInvalidActionHandle) {
                vr::InputDigitalActionData_t data = {};
                if (input->GetDigitalActionData(state.modifier_action, &data, sizeof(data), state.devices[i]) ==
                        vr::VRInputError_None &&
                    data.bActive && data.bState) {
                    modifier = true;
                }
            }
        }
    } else if (system != nullptr) {
        // 未加载 action 清单的旧运行时：回退到传统按键（菜单键按住 = 轮盘，左手 A/X = 确认）
        const vr::ETrackedControllerRole roles[2] = {vr::TrackedControllerRole_LeftHand,
                                                     vr::TrackedControllerRole_RightHand};
        for (int i = 0; i < 2; ++i) {
            const vr::TrackedDeviceIndex_t index = system->GetTrackedDeviceIndexForControllerRole(roles[i]);
            if (index == vr::k_unTrackedDeviceIndexInvalid) continue;
            vr::VRControllerState_t cs = {};
            if (!system->GetControllerState(index, &cs, sizeof(cs))) continue;
            if ((cs.ulButtonPressed & vr::ButtonMaskFromId(vr::k_EButton_ApplicationMenu)) != 0) held = true;
            if (i == 0 && (cs.ulButtonPressed & vr::ButtonMaskFromId(vr::k_EButton_A)) != 0) confirm = true;
        }
    }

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
    WheelInputState wheel_state;
    bool wheel_key_down = false;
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
        }

        keel_xr_native_context native = {};
        const bool native_ok = keel_xr_get_native_context(&native) == KEEL_XR_OK && native.vr_overlay != nullptr;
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
            window->follow_head = config.world_anchor == 0;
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
                if (!window->CreateOverlay(native, error)) SetError(engine, error);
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
                if (!window->CreateOverlay(native, error)) SetError(engine, error);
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
                    if (!item->CreateOverlay(native, error)) SetError(engine, error);
                    if (item->visible && item->auto_show && item->handle != vr::k_ulOverlayHandleInvalid) {
                        item->overlay->ShowOverlay(item->handle);
                    }
                    item->dirty = true;
                } else if (item->overlay == nullptr) {
                    if (!item->CreateOverlay(native, error)) SetError(engine, error);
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
        // 3D Surface 每帧按 HMD 位姿更新 billboard 变换（贴窗锚点 + 正对眼睛）
        for (auto& item : windows) {
            if (item == nullptr || !item->scene3d) continue;
            if (item->overlay != nullptr && item->handle != vr::k_ulOverlayHandleInvalid) {
                UpdateScene3dTransform(*item, hmd_pose, hmd_valid, windows);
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

        // ---- 事件泵 ----
        for (auto& item : windows) {
            if (item != nullptr) PollWindowOverlayEvents(engine, *item);
        }
        PollWindowsPointer(engine, windows, system, hmd_pose, hmd_valid, pointer_state);
        PollWheelInput(engine, system, input, native_ok ? native.generation : 0, wheel_state, wheel_key_down,
                       mock_take_wheel);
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
