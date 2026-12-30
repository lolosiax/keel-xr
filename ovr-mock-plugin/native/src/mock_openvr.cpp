// ovr-mock-plugin 内嵌的最小 OpenVR 运行时（mock openvr_api.dll 子集）。
// 提供 IVRSystem / IVROverlay / IVRInput 的最小实现 + 桌面预览窗口 + FPS 风格键鼠虚拟手柄
// + 本地 HTTP 调试接口（场景截图 / 鼠标注入 / Overlay 调整 / 手柄位姿与 Action 注入）。
#include <winsock2.h>
#include <ws2tcpip.h>

#define VR_API_EXPORT
#include "mock_defaults.h"

#include <windows.h>
#include <d3d11.h>

#include <algorithm>
#include <atomic>
#include <cctype>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <map>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

namespace {

constexpr UINT kMsgTextureUpdated = WM_APP + 0x71;
constexpr int kTimerId = 1;
constexpr float kDefaultSensitivity = 0.00045f;  // 米 / 像素；400px ≈ 0.18m，可覆盖 0.15m 轮盘半径
constexpr float kDefaultLookDegPerPixel = 0.12f; // 鼠标转视角灵敏度
constexpr float kMaxLookPitchDeg = 80.0f;        // 俯仰限幅，避免抬头/低头到极点产生万向锁
constexpr float kMaxLookPitchRad = kMaxLookPitchDeg * 3.14159265358979323846f / 180.0f;
constexpr float kMoveSpeedMetersPerSecond = 2.2f;
constexpr float kPi = 3.14159265358979323846f;
constexpr float kTwoPi = 6.28318530717958647692f;

struct MockOverlay {
    uint32_t handle = 0;
    std::string key;
    std::string name;
    bool visible = false;
    bool is_thumbnail = false;
    bool is_dashboard = false;
    vr::VROverlayInputMethod input_method = vr::VROverlayInputMethod_None;
    float width_meters = 1.0f;
    float alpha = 1.0f;
    uint32_t sort_order = 0;
    float mouse_scale_x = 0.0f;
    float mouse_scale_y = 0.0f;
    vr::HmdMatrix34_t transform = {};
    int transform_kind = 0;       // 0=未设置（Dashboard 隐式摆放），1=绝对空间，2=相对 HMD
    std::map<int, bool> flags;    // VROverlayFlags -> enabled（IsPremultiplied 等参与合成）
    std::vector<uint8_t> pixels;  // RGBA，top-down
    int pixel_width = 0;
    int pixel_height = 0;
    // 毛玻璃模拟：合成时把该 overlay 未完全覆盖处的背景先做高斯模糊（等价平台 supported backdrop blur）
    float backdrop_blur = 16.0f;
    bool has_transparency = false;
    std::deque<vr::VREvent_t> events;
};

struct MockRuntime {
    std::mutex mutex;
    std::map<uint32_t, MockOverlay> overlays;
    uint32_t next_handle = 1;
    std::atomic<bool> action_state{false};
    std::atomic<float> controller_dx{0.0f};
    std::atomic<float> controller_dy{0.0f};
    std::atomic<bool> wheel_visible{false};
    std::atomic<int> operate_request{0};  // 0 无；1 toggle；2 enter；3 exit（供 keel_xr_openvr 窗口宿主轮询）
    // 轮盘输入注入：0 无；1 open；2 close；3 toggle；4 confirm(x)；5 cancel；6..13 select RIGHT..UP_RIGHT
    std::atomic<int> wheel_request{0};
    std::atomic<int> key_esc_request{0};
    std::atomic<bool> wheel_key_down{false};
    std::atomic<bool> texture_dirty{true};
    std::atomic<unsigned long long> haptic_until_ms{0};
    std::atomic<int> haptic_count{0};
    std::atomic<float> sensitivity{kDefaultSensitivity};
    std::atomic<float> cam_x{0.0f};
    std::atomic<float> cam_y{1.60f};
    std::atomic<float> cam_z{0.0f};
    std::atomic<float> cam_yaw{0.0f};
    std::atomic<float> cam_pitch{0.0f};
    struct HandPoseOverride {
        bool enabled = false;
        float x = 0.0f;
        float y = 0.0f;
        float z = 0.0f;
        float yaw = 0.0f;   // 弧度
        float pitch = 0.0f;
        float roll = 0.0f;
    };
    HandPoseOverride hand_left_override;
    HandPoseOverride hand_right_override;
    // 虚拟系统键盘（ShowKeyboardForOverlay / HideKeyboard / GetKeyboardText）
    bool keyboard_open = false;
    uint32_t keyboard_overlay = 0;
    std::string keyboard_text;
    // 预览视图模式：false = 单目，true = 双目 SBS 调试视图（左眼 | 右眼 并排，B 键切换）
    std::atomic<bool> preview_stereo{false};
    bool vr_started = false;
    HWND hwnd = nullptr;
    std::thread window_thread;
    std::mutex window_mutex;
    std::condition_variable window_cv;
};

MockRuntime g_rt;

// 预览窗口最近一帧（BGRA，top-down），供 HTTP /screenshot 导出
std::mutex g_frame_mutex;
std::vector<uint8_t> g_last_frame_bgra;
int g_last_frame_width = 0;
int g_last_frame_height = 0;

std::string EscapeJson(const std::string& text) {
    std::string out;
    out.reserve(text.size() + 8);
    for (char c : text) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default: out.push_back(c); break;
        }
    }
    return out;
}

bool HasOverlayFlag(const MockOverlay& overlay, vr::VROverlayFlags flag) {
    const auto it = overlay.flags.find(static_cast<int>(flag));
    return it != overlay.flags.end() && it->second;
}

// 与预览相机一致的朝向约定：yaw 绕 Y、pitch 正向上、roll 绕视线轴；angles 为角度。
vr::HmdMatrix34_t MatrixFromEulerDegrees(float x, float y, float z, float yaw_deg, float pitch_deg, float roll_deg) {
    const float yaw = yaw_deg * kPi / 180.0f;
    const float pitch = pitch_deg * kPi / 180.0f;
    const float roll = roll_deg * kPi / 180.0f;
    const float cy = std::cos(yaw);
    const float sy = -std::sin(yaw);
    const float cp = std::cos(pitch);
    const float sp = std::sin(pitch);
    const float cr = std::cos(roll);
    const float sr = std::sin(roll);
    vr::HmdMatrix34_t m = {};
    m.m[0][0] = cy * cr + sy * sp * sr;
    m.m[0][1] = -cy * sr + sy * sp * cr;
    m.m[0][2] = sy * cp;
    m.m[1][0] = cp * sr;
    m.m[1][1] = cp * cr;
    m.m[1][2] = -sp;
    m.m[2][0] = -sy * cr + cy * sp * sr;
    m.m[2][1] = sy * sr + cy * sp * cr;
    m.m[2][2] = cy * cp;
    m.m[0][3] = x;
    m.m[1][3] = y;
    m.m[2][3] = z;
    return m;
}
vr::MockSystemBase* g_system = nullptr;
vr::MockOverlayBase* g_overlay = nullptr;
vr::MockInputBase* g_input = nullptr;

bool IsWheelOverlay(const MockOverlay& overlay) {
    return overlay.key.find("wheel") != std::string::npos || overlay.name.find("轮盘") != std::string::npos;
}

void CopyTextureToOverlay(MockOverlay& overlay, const vr::Texture_t* texture) {
    if (texture == nullptr || texture->handle == nullptr) return;
    if (texture->eType != vr::TextureType_DirectX) return;
    auto* source = static_cast<ID3D11Texture2D*>(texture->handle);
    D3D11_TEXTURE2D_DESC desc = {};
    source->GetDesc(&desc);
    if (desc.Width == 0 || desc.Height == 0) return;
    ID3D11Device* device = nullptr;
    source->GetDevice(&device);
    if (device == nullptr) return;
    ID3D11DeviceContext* device_context = nullptr;
    device->GetImmediateContext(&device_context);
    if (device_context == nullptr) {
        device->Release();
        return;
    }
    D3D11_TEXTURE2D_DESC staging_desc = desc;
    staging_desc.MipLevels = 1;
    staging_desc.ArraySize = 1;
    staging_desc.Usage = D3D11_USAGE_STAGING;
    staging_desc.BindFlags = 0;
    staging_desc.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
    staging_desc.MiscFlags = 0;
    ID3D11Texture2D* staging = nullptr;
    if (FAILED(device->CreateTexture2D(&staging_desc, nullptr, &staging)) || staging == nullptr) {
        device_context->Release();
        device->Release();
        return;
    }
    device_context->CopySubresourceRegion(staging, 0, 0, 0, 0, source, 0, nullptr);
    D3D11_MAPPED_SUBRESOURCE mapped = {};
    if (SUCCEEDED(device_context->Map(staging, 0, D3D11_MAP_READ, 0, &mapped))) {
        const int width = static_cast<int>(desc.Width);
        const int height = static_cast<int>(desc.Height);
        std::vector<uint8_t> pixels(static_cast<size_t>(width) * height * 4);
        const auto* base = static_cast<const uint8_t*>(mapped.pData);
        for (int y = 0; y < height; ++y) {
            memcpy(pixels.data() + static_cast<size_t>(y) * width * 4,
                   base + static_cast<size_t>(y) * mapped.RowPitch,
                   static_cast<size_t>(width) * 4);
        }
        device_context->Unmap(staging, 0);
        bool has_transparency = false;
        for (size_t i = 3; i < pixels.size(); i += 4) {
            if (pixels[i] < 250) {
                has_transparency = true;
                break;
            }
        }
        {
            std::lock_guard<std::mutex> lock(g_rt.mutex);
            overlay.pixels = std::move(pixels);
            overlay.pixel_width = width;
            overlay.pixel_height = height;
            overlay.has_transparency = has_transparency;
        }
        g_rt.texture_dirty.store(true);
    }
    staging->Release();
    device_context->Release();
    device->Release();
}

MockOverlay* FindOverlayLocked(uint32_t handle) {
    auto it = g_rt.overlays.find(handle);
    return it == g_rt.overlays.end() ? nullptr : &it->second;
}

// 预览窗口优先展示轮盘；否则展示 sort_order 最高的可见 overlay。
bool CopyActiveOverlay(MockOverlay& out) {
    std::lock_guard<std::mutex> lock(g_rt.mutex);
    const MockOverlay* best = nullptr;
    for (const auto& item : g_rt.overlays) {
        const MockOverlay& overlay = item.second;
        if (!overlay.visible || overlay.is_thumbnail || overlay.pixels.empty()) continue;
        if (IsWheelOverlay(overlay)) {
            best = &overlay;
            break;
        }
        if (best == nullptr || overlay.sort_order >= best->sort_order || overlay.handle > best->handle) {
            best = &overlay;
        }
    }
    if (best == nullptr) return false;
    out.key = best->key;
    out.name = best->name;
    out.input_method = best->input_method;
    out.sort_order = best->sort_order;
    out.width_meters = best->width_meters;
    out.alpha = best->alpha;
    out.pixel_width = best->pixel_width;
    out.pixel_height = best->pixel_height;
    out.pixels = best->pixels;
    return true;
}

RECT FitRect(const RECT& client, int width, int height) {
    RECT result = {};
    const float client_w = static_cast<float>(std::max<LONG>(client.right - client.left, 1));
    const float client_h = static_cast<float>(std::max<LONG>(client.bottom - client.top, 1));
    const float scale = std::min(client_w / static_cast<float>(std::max(width, 1)),
                                 client_h / static_cast<float>(std::max(height, 1)));
    const int draw_w = static_cast<int>(width * scale);
    const int draw_h = static_cast<int>(height * scale);
    result.left = (client.right - client.left - draw_w) / 2;
    result.top = (client.bottom - client.top - draw_h) / 2;
    result.right = result.left + draw_w;
    result.bottom = result.top + draw_h;
    return result;
}

// ===========================================================================
// 程序化 3D 场景 + 软件光栅化（模拟 HMD 视角；支持单目与双目 SBS 调试视图，不依赖外部资源）
// ===========================================================================
// 预览默认 2:1（1280x640），方便在单目视图与左右眼并排的双目调试视图之间切换
constexpr int kDefaultSceneWidth = 1280;
constexpr int kDefaultSceneHeight = 640;
// 输出/场景上限按物理像素放宽，高 DPI（150%/200%）下客户端物理像素与缓冲保持 1:1，不做二次缩放。
constexpr int kMaxSceneWidth = 3840;
constexpr int kMaxSceneHeight = 2400;
constexpr int kMaxOutputWidth = 3840;
constexpr int kMaxOutputHeight = 2400;
int g_scene_width = kDefaultSceneWidth;
int g_scene_height = kDefaultSceneHeight;
int g_output_width = kDefaultSceneWidth;
int g_output_height = kDefaultSceneHeight;
constexpr float kSceneFovYDeg = 70.0f;
constexpr float kIpdMeters = 0.064f;
constexpr float kHmdEyeX = 0.0f;
constexpr float kHmdEyeY = 1.60f;
constexpr float kHmdEyeZ = 0.0f;

struct Vec3 {
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;
};

Vec3 operator+(const Vec3& a, const Vec3& b) { return {a.x + b.x, a.y + b.y, a.z + b.z}; }
Vec3 operator-(const Vec3& a, const Vec3& b) { return {a.x - b.x, a.y - b.y, a.z - b.z}; }
Vec3 operator*(const Vec3& a, float s) { return {a.x * s, a.y * s, a.z * s}; }
float Dot3(const Vec3& a, const Vec3& b) { return a.x * b.x + a.y * b.y + a.z * b.z; }
Vec3 Cross3(const Vec3& a, const Vec3& b) { return {a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x}; }
float Length3(const Vec3& v) { return std::sqrt(v.x * v.x + v.y * v.y + v.z * v.z); }
Vec3 Normalize3(const Vec3& v) {
    const float length = Length3(v);
    if (length < 1e-6f) return {0.0f, 0.0f, -1.0f};
    return {v.x / length, v.y / length, v.z / length};
}

struct SceneCamera {
    Vec3 origin = {kHmdEyeX, kHmdEyeY, kHmdEyeZ};
    Vec3 right = {1.0f, 0.0f, 0.0f};
    Vec3 up = {0.0f, 1.0f, 0.0f};
    Vec3 forward = {0.0f, 0.0f, -1.0f};
    float tan_half_y = 0.7f;
    float aspect = 1.6f;
};

void CurrentCameraPose(Vec3& origin, Vec3& right, Vec3& up, Vec3& forward) {
    const float yaw = g_rt.cam_yaw.load();
    const float pitch = std::clamp(g_rt.cam_pitch.load(), -kMaxLookPitchRad, kMaxLookPitchRad);
    origin = {g_rt.cam_x.load(), g_rt.cam_y.load(), g_rt.cam_z.load()};
    const float cy = std::cos(yaw);
    const float sy = std::sin(yaw);
    const float cp = std::cos(pitch);
    const float sp = std::sin(pitch);
    right = {cy, 0.0f, sy};
    forward = {sy * cp, sp, -cy * cp};
    up = Normalize3(Cross3(right, forward));
}

vr::HmdMatrix34_t BuildHmdMatrix34() {
    Vec3 origin;
    Vec3 right;
    Vec3 up;
    Vec3 forward;
    CurrentCameraPose(origin, right, up, forward);
    vr::HmdMatrix34_t matrix = {};
    matrix.m[0][0] = right.x;
    matrix.m[1][0] = right.y;
    matrix.m[2][0] = right.z;
    matrix.m[0][1] = up.x;
    matrix.m[1][1] = up.y;
    matrix.m[2][1] = up.z;
    matrix.m[0][2] = -forward.x;
    matrix.m[1][2] = -forward.y;
    matrix.m[2][2] = -forward.z;
    matrix.m[0][3] = origin.x;
    matrix.m[1][3] = origin.y;
    matrix.m[2][3] = origin.z;
    return matrix;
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

/**
 * 构造某一视角相机；eye：-1 = 单目居中，0 = 左眼（-IPD/2），1 = 右眼（+IPD/2）。
 * 双目平行投影：左右眼只做水平偏移，朝向一致，对应 VROverlayFlags_SideBySide_Parallel。
 */
SceneCamera MakeSceneCamera(int view_w, int view_h, int eye) {
    SceneCamera camera;
    CurrentCameraPose(camera.origin, camera.right, camera.up, camera.forward);
    if (eye == 0) camera.origin = camera.origin + camera.right * (-kIpdMeters * 0.5f);
    else if (eye == 1) camera.origin = camera.origin + camera.right * (kIpdMeters * 0.5f);
    const float fov_rad = kSceneFovYDeg * kPi / 180.0f;
    camera.tan_half_y = std::tan(fov_rad * 0.5f);
    camera.aspect = static_cast<float>(view_w) / static_cast<float>(std::max(view_h, 1));
    return camera;
}

bool ProjectToViewport(const SceneCamera& camera, const Vec3& world, int view_w, int view_h, float& sx, float& sy,
                       float& z_cam) {
    const Vec3 rel = world - camera.origin;
    const float x_cam = Dot3(rel, camera.right);
    const float y_cam = Dot3(rel, camera.up);
    const float depth = Dot3(rel, camera.forward);
    if (depth <= 0.05f) return false;
    z_cam = depth;
    const float aspect = static_cast<float>(view_w) / static_cast<float>(std::max(view_h, 1));
    sx = (x_cam / (depth * camera.tan_half_y * aspect) * 0.5f + 0.5f) * view_w;
    sy = (0.5f - y_cam / (depth * camera.tan_half_y) * 0.5f) * view_h;
    return true;
}

bool ProjectToScene(const SceneCamera& camera, int scene_w, int scene_h, const Vec3& world, float& sx, float& sy,
                    float& z_cam) {
    return ProjectToViewport(camera, world, scene_w, scene_h, sx, sy, z_cam);
}

Vec3 RayDirection(const SceneCamera& camera, int view_w, int view_h, float sx, float sy) {
    const float nx = (sx / static_cast<float>(std::max(view_w, 1))) * 2.0f - 1.0f;
    const float ny = 1.0f - (sy / static_cast<float>(std::max(view_h, 1))) * 2.0f;
    const float aspect = static_cast<float>(std::max(view_w, 1)) / static_cast<float>(std::max(view_h, 1));
    const Vec3 direction = camera.forward + camera.right * (nx * camera.tan_half_y * aspect) +
                           camera.up * (ny * camera.tan_half_y);
    return Normalize3(direction);
}

struct OverlayPlacement {
    Vec3 center;
    Vec3 right;
    Vec3 up;
    float half_w = 0.5f;
    float half_h = 0.5f;
};

void ComputeOverlayWorldMatrix(const MockOverlay& overlay, vr::HmdMatrix34_t& out) {
    if (overlay.transform_kind == 2) {
        out = MultiplyMat34(BuildHmdMatrix34(), overlay.transform);
    } else {
        out = overlay.transform;
    }
}

bool ComputeOverlayPlacement(const MockOverlay& overlay, OverlayPlacement& out, float view_aspect = 0.0f) {
    if (overlay.pixel_width <= 0 || overlay.pixel_height <= 0 || overlay.pixels.empty()) return false;
    float width = overlay.width_meters > 0.05f ? overlay.width_meters : 1.0f;
    if (overlay.transform_kind == 0) {
        if (!overlay.is_dashboard) return false;
        // Dashboard 没有应用设置的变换：隐式摆在 HMD 右前方，像 SteamVR 侧边面板。
        // 偏移按当前视图水平可视半宽收敛，双目每眼方形视图时也不会被右边缘裁掉。
        Vec3 cam_origin;
        Vec3 cam_right;
        Vec3 cam_up;
        Vec3 cam_forward;
        CurrentCameraPose(cam_origin, cam_right, cam_up, cam_forward);
        const float aspect = view_aspect > 0.05f
                                 ? view_aspect
                                 : static_cast<float>(g_scene_width) / static_cast<float>(std::max(g_scene_height, 1));
        const float tan_half = std::tan(kSceneFovYDeg * kPi / 360.0f);
        const float visible_half_w = 1.75f * tan_half * aspect;
        const float offset_right = std::min(0.82f, visible_half_w * 0.52f);
        out.center = cam_origin + cam_forward * 1.75f + cam_right * offset_right - cam_up * 0.10f;
        out.right = cam_right;
        out.up = cam_up;
        width = std::min(width, 1.45f);
    } else {
        vr::HmdMatrix34_t matrix = {};
        ComputeOverlayWorldMatrix(overlay, matrix);
        out.center = {matrix.m[0][3], matrix.m[1][3], matrix.m[2][3]};
        const Vec3 right_raw = {matrix.m[0][0], matrix.m[1][0], matrix.m[2][0]};
        const Vec3 up_raw = {matrix.m[0][1], matrix.m[1][1], matrix.m[2][1]};
        out.right = Length3(right_raw) > 1e-4f ? Normalize3(right_raw) : Vec3{1.0f, 0.0f, 0.0f};
        out.up = Length3(up_raw) > 1e-4f ? Normalize3(up_raw) : Vec3{0.0f, 1.0f, 0.0f};
    }
    out.half_w = width * 0.5f;
    // 双目 SBS 贴图左右各半为每眼逻辑画面，物理宽高比按单眼内容尺寸计算
    const bool sbs = HasOverlayFlag(overlay, vr::VROverlayFlags_SideBySide_Parallel) ||
                     HasOverlayFlag(overlay, vr::VROverlayFlags_SideBySide_Crossed);
    const float content_width = static_cast<float>(std::max(1, sbs ? overlay.pixel_width / 2 : overlay.pixel_width));
    out.half_h = out.half_w * static_cast<float>(overlay.pixel_height) / content_width;
    return true;
}

uint8_t ClampByte(float value) {
    if (value <= 0.0f) return 0;
    if (value >= 255.0f) return 255;
    return static_cast<uint8_t>(value + 0.5f);
}

inline void WriteBgPixel(std::vector<uint8_t>& pixels, size_t index, float r, float g, float b) {
    uint8_t* dst = &pixels[index * 4];
    dst[0] = ClampByte(b);
    dst[1] = ClampByte(g);
    dst[2] = ClampByte(r);
    dst[3] = 255;
}

/** 一只眼（或单目）的场景渲染缓冲；双目调试时左右眼各一份。 */
struct SceneTarget {
    std::vector<uint8_t> pixels;  // BGRA，top-down
    std::vector<float> depth;
    int width = 0;
    int height = 0;

    void Ensure(int w, int h) {
        width = std::max(1, w);
        height = std::max(1, h);
        const size_t count = static_cast<size_t>(width) * height;
        if (pixels.size() != count * 4) pixels.assign(count * 4, 0);
        if (depth.size() != count) depth.assign(count, 1e9f);
        else std::fill(depth.begin(), depth.end(), 1e9f);
    }
};

void RenderSceneBackground(SceneTarget& scene, const SceneCamera& camera) {
    const int scene_w = scene.width;
    const int scene_h = scene.height;
    const Vec3 sun = Normalize3({0.32f, 0.20f, -0.92f});
    for (int y = 0; y < scene_h; ++y) {
        const float ny = 1.0f - ((static_cast<float>(y) + 0.5f) / scene_h) * 2.0f;
        for (int x = 0; x < scene_w; ++x) {
            const float nx = ((static_cast<float>(x) + 0.5f) / scene_w) * 2.0f - 1.0f;
            const Vec3 direction = Normalize3(camera.forward +
                                              camera.right * (nx * camera.tan_half_y * camera.aspect) +
                                              camera.up * (ny * camera.tan_half_y));
            float r = 0.0f;
            float g = 0.0f;
            float b = 0.0f;
            if (direction.y < -0.002f) {
                const float t = std::min(-camera.origin.y / direction.y, 1200.0f);
                const Vec3 hit = camera.origin + direction * t;
                constexpr float tile = 1.25f;
                const float tx = hit.x / tile;
                const float tz = hit.z / tile;
                const int ix = static_cast<int>(std::floor(tx));
                const int iz = static_cast<int>(std::floor(tz));
                const bool even = ((ix + iz) & 1) == 0;
                float fr = even ? 25.0f : 18.0f;
                float fg = even ? 41.0f : 30.0f;
                float fb = even ? 58.0f : 44.0f;
                const float fx = tx - std::floor(tx);
                const float fz = tz - std::floor(tz);
                const float line = std::min(std::min(fx, 1.0f - fx), std::min(fz, 1.0f - fz));
                const float line_width = std::clamp(0.018f * (1.0f + t * 0.05f), 0.018f, 0.10f);
                const float grid = std::clamp(1.0f - line / line_width, 0.0f, 1.0f);
                fr += 24.0f * grid;
                fg += 52.0f * grid;
                fb += 68.0f * grid;
                // 中央底座附近的冷色地灯与光环
                const float dx = hit.x;
                const float dz = hit.z + 4.5f;
                const float radial = std::sqrt(dx * dx + dz * dz);
                if (radial < 1.9f) {
                    const float glow = 1.0f - radial / 1.9f;
                    fr += 8.0f * glow;
                    fg += 28.0f * glow;
                    fb += 36.0f * glow;
                }
                if (std::fabs(radial - 1.65f) < 0.05f) {
                    const float ring = 1.0f - std::fabs(radial - 1.65f) / 0.05f;
                    fr += 28.0f * ring;
                    fg += 120.0f * ring;
                    fb += 140.0f * ring;
                }
                const float fog = 1.0f - std::exp(-t * 0.045f);
                r = fr * (1.0f - fog) + 38.0f * fog;
                g = fg * (1.0f - fog) + 58.0f * fog;
                b = fb * (1.0f - fog) + 92.0f * fog;
            } else {
                const float h = std::clamp(direction.y, 0.0f, 1.0f);
                const float k = std::pow(1.0f - h, 2.4f);
                r = 7.0f + (44.0f - 7.0f) * k;
                g = 12.0f + (64.0f - 12.0f) * k;
                b = 28.0f + (104.0f - 28.0f) * k;
                const float band = std::exp(-h * 10.0f);
                r += 14.0f * band;
                g += 22.0f * band;
                b += 36.0f * band;
                const float sd = Dot3(direction, sun);
                if (sd > 0.985f) {
                    const float s = std::clamp((sd - 0.985f) / 0.015f, 0.0f, 1.0f);
                    r += 190.0f * s;
                    g += 175.0f * s;
                    b += 135.0f * s;
                }
            }
            WriteBgPixel(scene.pixels, static_cast<size_t>(y) * scene_w + x, r, g, b);
        }
    }
}

struct Vertex2D {
    float x = 0.0f;
    float y = 0.0f;
    float z = 1.0f;
    float inv_z = 1.0f;
    float u = 0.0f;
    float v = 0.0f;
};

float EdgeFunction(float ax, float ay, float bx, float by, float px, float py) {
    return (px - ax) * (by - ay) - (py - ay) * (bx - ax);
}

void DrawFlatTriangle(SceneTarget& scene, const Vertex2D& a, const Vertex2D& b, const Vertex2D& c, float r, float g,
                      float bl) {
    const float area = EdgeFunction(a.x, a.y, b.x, b.y, c.x, c.y);
    if (std::fabs(area) < 1e-5f) return;
    const int min_x = std::max(0, static_cast<int>(std::floor(std::min({a.x, b.x, c.x}))));
    const int max_x = std::min(scene.width - 1, static_cast<int>(std::ceil(std::max({a.x, b.x, c.x}))));
    const int min_y = std::max(0, static_cast<int>(std::floor(std::min({a.y, b.y, c.y}))));
    const int max_y = std::min(scene.height - 1, static_cast<int>(std::ceil(std::max({a.y, b.y, c.y}))));
    if (min_x > max_x || min_y > max_y) return;
    for (int y = min_y; y <= max_y; ++y) {
        const float py = static_cast<float>(y) + 0.5f;
        for (int x = min_x; x <= max_x; ++x) {
            const float px = static_cast<float>(x) + 0.5f;
            const float w0 = EdgeFunction(b.x, b.y, c.x, c.y, px, py) / area;
            const float w1 = EdgeFunction(c.x, c.y, a.x, a.y, px, py) / area;
            const float w2 = EdgeFunction(a.x, a.y, b.x, b.y, px, py) / area;
            if (w0 < -1e-4f || w1 < -1e-4f || w2 < -1e-4f) continue;
            const float inv_z = w0 * a.inv_z + w1 * b.inv_z + w2 * c.inv_z;
            if (inv_z <= 1e-6f) continue;
            const float z = 1.0f / inv_z;
            const size_t index = static_cast<size_t>(y) * scene.width + x;
            if (z >= scene.depth[index]) continue;
            scene.depth[index] = z;
            WriteBgPixel(scene.pixels, index, r, g, bl);
        }
    }
}

void DrawBox(SceneTarget& scene, const SceneCamera& camera, const Vec3& center, float hx, float hy, float hz, float yaw,
             float base_r, float base_g, float base_b, float emissive) {
    const float cs = std::cos(yaw);
    const float sn = std::sin(yaw);
    auto rotate = [&](const Vec3& local) -> Vec3 {
        return {local.x * cs + local.z * sn, local.y, -local.x * sn + local.z * cs};
    };
    Vec3 corners[8];
    for (int i = 0; i < 8; ++i) {
        const Vec3 local = {(i & 1) ? hx : -hx, (i & 2) ? hy : -hy, (i & 4) ? hz : -hz};
        corners[i] = center + rotate(local);
    }
    struct Face {
        int a, b, c, d;
        Vec3 normal;
    };
    const Face faces[6] = {
        {4, 5, 7, 6, {0, 0, 1}},
        {1, 0, 2, 3, {0, 0, -1}},
        {5, 1, 3, 7, {1, 0, 0}},
        {0, 4, 6, 2, {-1, 0, 0}},
        {6, 7, 3, 2, {0, 1, 0}},
        {0, 1, 5, 4, {0, -1, 0}},
    };
    const Vec3 light = Normalize3({0.35f, 0.85f, 0.40f});
    for (const Face& face : faces) {
        const Vec3 normal = Normalize3(rotate(face.normal));
        const float ndl = std::max(0.0f, Dot3(normal, light));
        const float intensity = emissive >= 0.99f ? 0.92f : (0.42f + 0.58f * ndl) * (0.55f + 0.45f * emissive);
        const float r = base_r * intensity;
        const float g = base_g * intensity;
        const float b = base_b * intensity;
        Vertex2D v[4];
        float sx[4];
        float sy[4];
        float z[4];
        const int indices[4] = {face.a, face.b, face.c, face.d};
        bool visible = true;
        for (int i = 0; i < 4; ++i) {
            if (!ProjectToScene(camera, scene.width, scene.height, corners[indices[i]], sx[i], sy[i], z[i])) {
                visible = false;
                break;
            }
            v[i].x = sx[i];
            v[i].y = sy[i];
            v[i].z = z[i];
            v[i].inv_z = 1.0f / z[i];
        }
        if (!visible) continue;
        DrawFlatTriangle(scene, v[0], v[1], v[2], r, g, b);
        DrawFlatTriangle(scene, v[0], v[2], v[3], r, g, b);
    }
}

/** color_eye：0 = 左眼配色（天蓝），1 = 右眼配色（淡紫）；单目视图使用左眼配色。 */
void RenderSceneObjects(SceneTarget& scene, const SceneCamera& camera, float time, int color_eye) {
    // 中央底座 + 外层发光环
    DrawBox(scene, camera, {0.0f, 0.18f, -4.5f}, 0.95f, 0.18f, 0.95f, 0.0f, 54.0f, 78.0f, 102.0f, 0.0f);
    DrawBox(scene, camera, {0.0f, 0.42f, -4.5f}, 0.72f, 0.06f, 0.72f, 0.0f, 90.0f, 150.0f, 170.0f, 0.55f);
    // 悬浮旋转能量方块
    const float bob = std::sin(time * 1.3f) * 0.12f;
    DrawBox(scene, camera, {0.0f, 1.42f + bob, -4.5f}, 0.34f, 0.34f, 0.34f, time * 0.75f,
            70.0f, 210.0f, 225.0f, 1.0f);
    DrawBox(scene, camera, {0.0f, 1.42f + bob, -4.5f}, 0.18f, 0.18f, 0.18f, -time * 1.1f + 0.7f,
            255.0f, 190.0f, 90.0f, 1.0f);
    // 两侧立柱与顶灯
    for (int side = -1; side <= 1; side += 2) {
        const float px = 3.3f * side;
        DrawBox(scene, camera, {px, 1.6f, -3.6f}, 0.32f, 1.6f, 0.32f, 0.0f, 58.0f, 72.0f, 110.0f, 0.15f);
        DrawBox(scene, camera, {px, 3.35f, -3.6f}, 0.40f, 0.14f, 0.40f, 0.0f, 80.0f, 200.0f, 215.0f, 0.85f);
        DrawBox(scene, camera, {4.0f * side, 1.9f, -8.5f}, 0.50f, 1.9f, 0.50f, 0.55f * side,
                48.0f, 58.0f, 90.0f, 0.10f);
        DrawBox(scene, camera, {2.9f * side, 0.4f, -5.0f}, 0.55f, 0.4f, 0.55f, -0.3f * side,
                40.0f, 56.0f, 78.0f, 0.0f);
    }
    // 漂浮的暖色 / 冷色小方块
    DrawBox(scene, camera, {-2.35f, 1.05f + std::sin(time * 0.9f) * 0.10f, -5.6f}, 0.26f, 0.26f, 0.26f,
            time * 0.6f, 245.0f, 145.0f, 70.0f, 0.9f);
    DrawBox(scene, camera, {2.55f, 1.85f + std::sin(time * 1.1f + 1.4f) * 0.12f, -6.2f}, 0.24f, 0.24f, 0.24f,
            -time * 0.8f, 110.0f, 150.0f, 255.0f, 0.9f);
    // 双目调试标记：等价 shader 里按 eye uniform 着色，左眼天蓝、右眼淡紫；近处便于观察 IPD 视差
    const float eye_r = color_eye == 1 ? 216.0f : 132.0f;
    const float eye_g = color_eye == 1 ? 184.0f : 214.0f;
    const float eye_b = color_eye == 1 ? 255.0f : 255.0f;
    DrawBox(scene, camera, {0.0f, 1.66f, -2.6f}, 0.25f, 0.25f, 0.25f, time * 0.35f, eye_r, eye_g, eye_b, 1.0f);
}

/** 一次预览绘制的视图：单目 1 个；双目 SBS 调试 2 个（左眼 | 右眼 并排）。 */
struct PreviewView {
    int out_x = 0;
    int out_y = 0;
    int out_w = 0;
    int out_h = 0;  // 输出缓冲内的矩形（像素）
    int scene_w = 0;
    int scene_h = 0;      // 对应场景目标尺寸
    int content_eye = 0;  // SBS 纹理采样与着色用的眼（0 左 / 1 右）；单目取左眼内容
    bool stereo_pair = false;
    SceneCamera camera;
};

int BuildPreviewViews(PreviewView views[2]) {
    if (g_rt.preview_stereo.load()) {
        const int half_out = std::max(1, g_output_width / 2);
        const int half_scene = std::max(1, g_scene_width / 2);
        for (int eye = 0; eye < 2; ++eye) {
            PreviewView& view = views[eye];
            view.out_x = eye == 0 ? 0 : half_out;
            view.out_y = 0;
            view.out_w = eye == 0 ? half_out : std::max(1, g_output_width - half_out);
            view.out_h = g_output_height;
            view.scene_w = half_scene;
            view.scene_h = g_scene_height;
            view.content_eye = eye;
            view.stereo_pair = true;
            view.camera = MakeSceneCamera(view.scene_w, view.scene_h, eye);
        }
        return 2;
    }
    PreviewView& view = views[0];
    view.out_x = 0;
    view.out_y = 0;
    view.out_w = g_output_width;
    view.out_h = g_output_height;
    view.scene_w = g_scene_width;
    view.scene_h = g_scene_height;
    view.content_eye = 0;
    view.stereo_pair = false;
    view.camera = MakeSceneCamera(view.scene_w, view.scene_h, -1);
    return 1;
}

/** 毛玻璃模拟：对输出区域做可分离盒式模糊（两遍近似高斯）；仅覆盖单个视图矩形。 */
struct BlurredBackdrop {
    int x = 0;
    int y = 0;
    int w = 0;
    int h = 0;
    std::vector<uint8_t> pixels;  // BGRA，w*h*4

    bool valid() const { return !pixels.empty(); }

    const uint8_t* At(int target_x, int target_y) const {
        const int lx = target_x - x;
        const int ly = target_y - y;
        if (lx < 0 || ly < 0 || lx >= w || ly >= h) return nullptr;
        return &pixels[(static_cast<size_t>(ly) * w + lx) * 4];
    }
};

void BoxBlurHorizontalBgra(const uint8_t* src, uint8_t* dst, int w, int h, int radius) {
    const int window = radius * 2 + 1;
    for (int y = 0; y < h; ++y) {
        const uint8_t* row = src + static_cast<size_t>(y) * w * 4;
        uint8_t* out = dst + static_cast<size_t>(y) * w * 4;
        int sum[4] = {0, 0, 0, 0};
        for (int i = -radius; i <= radius; ++i) {
            const int sx = std::clamp(i, 0, w - 1);
            for (int c = 0; c < 4; ++c) sum[c] += row[sx * 4 + c];
        }
        for (int x = 0; x < w; ++x) {
            for (int c = 0; c < 4; ++c) out[x * 4 + c] = static_cast<uint8_t>((sum[c] + window / 2) / window);
            const int add_x = std::clamp(x + radius + 1, 0, w - 1);
            const int sub_x = std::clamp(x - radius, 0, w - 1);
            for (int c = 0; c < 4; ++c) sum[c] += row[add_x * 4 + c] - row[sub_x * 4 + c];
        }
    }
}

void BoxBlurVerticalBgra(const uint8_t* src, uint8_t* dst, int w, int h, int radius) {
    const int window = radius * 2 + 1;
    for (int x = 0; x < w; ++x) {
        int sum[4] = {0, 0, 0, 0};
        for (int i = -radius; i <= radius; ++i) {
            const int sy = std::clamp(i, 0, h - 1);
            const uint8_t* p = src + (static_cast<size_t>(sy) * w + x) * 4;
            for (int c = 0; c < 4; ++c) sum[c] += p[c];
        }
        for (int y = 0; y < h; ++y) {
            uint8_t* p = dst + (static_cast<size_t>(y) * w + x) * 4;
            for (int c = 0; c < 4; ++c) p[c] = static_cast<uint8_t>((sum[c] + window / 2) / window);
            const int add_y = std::clamp(y + radius + 1, 0, h - 1);
            const int sub_y = std::clamp(y - radius, 0, h - 1);
            const uint8_t* pa = src + (static_cast<size_t>(add_y) * w + x) * 4;
            const uint8_t* ps = src + (static_cast<size_t>(sub_y) * w + x) * 4;
            for (int c = 0; c < 4; ++c) sum[c] += pa[c] - ps[c];
        }
    }
}

BlurredBackdrop BlurBackdropRegion(const uint8_t* target, int target_w, int target_h, int x0, int y0, int w, int h,
                                   int radius) {
    BlurredBackdrop out;
    x0 = std::clamp(x0, 0, std::max(0, target_w - 1));
    y0 = std::clamp(y0, 0, std::max(0, target_h - 1));
    w = std::clamp(w, 0, target_w - x0);
    h = std::clamp(h, 0, target_h - y0);
    radius = std::clamp(radius, 1, 64);
    if (w <= 0 || h <= 0) return out;
    out.x = x0;
    out.y = y0;
    out.w = w;
    out.h = h;
    std::vector<uint8_t> src(static_cast<size_t>(w) * h * 4);
    for (int y = 0; y < h; ++y) {
        memcpy(src.data() + static_cast<size_t>(y) * w * 4,
               target + (static_cast<size_t>(y0 + y) * target_w + x0) * 4, static_cast<size_t>(w) * 4);
    }
    std::vector<uint8_t> tmp(src.size());
    // 两轮分离盒式模糊逼近高斯，毛玻璃过渡更柔和
    for (int pass = 0; pass < 2; ++pass) {
        BoxBlurHorizontalBgra(src.data(), tmp.data(), w, h, radius);
        BoxBlurVerticalBgra(tmp.data(), src.data(), w, h, radius);
    }
    out.pixels = std::move(src);
    return out;
}

void DrawTexturedTriangle(uint8_t* target, int target_w, int target_h, const PreviewView& view,
                          const std::vector<float>& scene_depth, const BlurredBackdrop* blurred, const Vertex2D& a,
                          const Vertex2D& b, const Vertex2D& c, const MockOverlay& overlay, float alpha_mult, float u_min,
                          float u_max) {
    const float area = EdgeFunction(a.x, a.y, b.x, b.y, c.x, c.y);
    if (std::fabs(area) < 1e-5f) return;
    const int min_x = std::clamp(static_cast<int>(std::floor(std::min({a.x, b.x, c.x}))), view.out_x,
                                 std::max(view.out_x, view.out_x + view.out_w - 1));
    const int max_x = std::clamp(static_cast<int>(std::ceil(std::max({a.x, b.x, c.x}))), view.out_x,
                                 std::max(view.out_x, view.out_x + view.out_w - 1));
    const int min_y = std::clamp(static_cast<int>(std::floor(std::min({a.y, b.y, c.y}))), view.out_y,
                                 std::max(view.out_y, view.out_y + view.out_h - 1));
    const int max_y = std::clamp(static_cast<int>(std::ceil(std::max({a.y, b.y, c.y}))), view.out_y,
                                 std::max(view.out_y, view.out_y + view.out_h - 1));
    if (min_x > max_x || min_y > max_y) return;
    const int tex_w = overlay.pixel_width;
    const int tex_h = overlay.pixel_height;
    const bool has_scene_depth = !scene_depth.empty() && view.scene_w > 0 && view.scene_h > 0;
    const bool premultiplied = HasOverlayFlag(overlay, vr::VROverlayFlags_IsPremultiplied);
    for (int y = min_y; y <= max_y; ++y) {
        const float py = static_cast<float>(y) + 0.5f;
        for (int x = min_x; x <= max_x; ++x) {
            const float px = static_cast<float>(x) + 0.5f;
            const float w0 = EdgeFunction(b.x, b.y, c.x, c.y, px, py) / area;
            const float w1 = EdgeFunction(c.x, c.y, a.x, a.y, px, py) / area;
            const float w2 = EdgeFunction(a.x, a.y, b.x, b.y, px, py) / area;
            if (w0 < -1e-4f || w1 < -1e-4f || w2 < -1e-4f) continue;
            const float inv_z = w0 * a.inv_z + w1 * b.inv_z + w2 * c.inv_z;
            if (inv_z <= 1e-6f) continue;
            const float z = 1.0f / inv_z;
            if (has_scene_depth) {
                const int depth_x = std::clamp((x - view.out_x) * view.scene_w / std::max(view.out_w, 1), 0,
                                               view.scene_w - 1);
                const int depth_y = std::clamp((y - view.out_y) * view.scene_h / std::max(view.out_h, 1), 0,
                                               view.scene_h - 1);
                if (z > scene_depth[static_cast<size_t>(depth_y) * view.scene_w + depth_x] + 0.002f) continue;
            }
            const float u_raw = (w0 * a.u * a.inv_z + w1 * b.u * b.inv_z + w2 * c.u * c.inv_z) / inv_z;
            const float u = std::clamp(u_min + (u_max - u_min) * u_raw, 0.0f, 1.0f);
            const float v = (w0 * a.v * a.inv_z + w1 * b.v * b.inv_z + w2 * c.v * c.inv_z) / inv_z;
            // 双线性采样：全屏/最大化时悬浮窗文字保持平滑可读
            const float sx = u * tex_w - 0.5f;
            const float sy = std::clamp(v, 0.0f, 1.0f) * tex_h - 0.5f;
            const int x0 = static_cast<int>(std::floor(sx));
            const int y0 = static_cast<int>(std::floor(sy));
            const float fx = sx - static_cast<float>(x0);
            const float fy = sy - static_cast<float>(y0);
            const int cx0 = std::clamp(x0, 0, tex_w - 1);
            const int cx1 = std::clamp(x0 + 1, 0, tex_w - 1);
            const int cy0 = std::clamp(y0, 0, tex_h - 1);
            const int cy1 = std::clamp(y0 + 1, 0, tex_h - 1);
            const uint8_t* t00 = &overlay.pixels[(static_cast<size_t>(cy0) * tex_w + cx0) * 4];
            const uint8_t* t10 = &overlay.pixels[(static_cast<size_t>(cy0) * tex_w + cx1) * 4];
            const uint8_t* t01 = &overlay.pixels[(static_cast<size_t>(cy1) * tex_w + cx0) * 4];
            const uint8_t* t11 = &overlay.pixels[(static_cast<size_t>(cy1) * tex_w + cx1) * 4];
            const float w00 = (1.0f - fx) * (1.0f - fy);
            const float w10 = fx * (1.0f - fy);
            const float w01 = (1.0f - fx) * fy;
            const float w11 = fx * fy;
            const float src_r = t00[0] * w00 + t10[0] * w10 + t01[0] * w01 + t11[0] * w11;
            const float src_g = t00[1] * w00 + t10[1] * w10 + t01[1] * w01 + t11[1] * w11;
            const float src_b = t00[2] * w00 + t10[2] * w10 + t01[2] * w01 + t11[2] * w11;
            const float src_a = t00[3] * w00 + t10[3] * w10 + t01[3] * w01 + t11[3] * w11;
            const float alpha = (src_a / 255.0f) * alpha_mult;
            if (alpha <= 0.002f) continue;
            uint8_t* dst = &target[(static_cast<size_t>(y) * target_w + x) * 4];
            const float inv_alpha = 1.0f - alpha;
            // D2D 输出为预乘 alpha，不能再次乘 src_a
            float out_r = src_r;
            float out_g = src_g;
            float out_b = src_b;
            if (premultiplied) {
                out_r *= alpha_mult;
                out_g *= alpha_mult;
                out_b *= alpha_mult;
            } else {
                out_r *= alpha;
                out_g *= alpha;
                out_b *= alpha;
            }
            // 毛玻璃：半透明处用模糊后的场景作背景，而不是清晰背景
            const uint8_t* bg = dst;
            if (blurred != nullptr) {
                const uint8_t* blurred_px = blurred->At(x, y);
                if (blurred_px != nullptr) bg = blurred_px;
            }
            dst[0] = ClampByte(out_b + bg[0] * inv_alpha);
            dst[1] = ClampByte(out_g + bg[1] * inv_alpha);
            dst[2] = ClampByte(out_r + bg[2] * inv_alpha);
            dst[3] = 255;
        }
    }
}

void DrawTexturedOverlay(uint8_t* target, int target_w, int target_h, const PreviewView& view,
                         const std::vector<float>& scene_depth, const MockOverlay& overlay,
                         const OverlayPlacement& placement, const BlurredBackdrop* blurred) {
    const Vec3 tl = placement.center - placement.right * placement.half_w + placement.up * placement.half_h;
    const Vec3 tr = placement.center + placement.right * placement.half_w + placement.up * placement.half_h;
    const Vec3 br = placement.center + placement.right * placement.half_w - placement.up * placement.half_h;
    const Vec3 bl = placement.center - placement.right * placement.half_w - placement.up * placement.half_h;
    const Vec3 points[4] = {tl, tr, br, bl};
    const float us[4] = {0.0f, 1.0f, 1.0f, 0.0f};
    const float vs[4] = {0.0f, 0.0f, 1.0f, 1.0f};
    Vertex2D vertices[4];
    for (int i = 0; i < 4; ++i) {
        float sx = 0.0f;
        float sy = 0.0f;
        float z = 0.0f;
        if (!ProjectToViewport(view.camera, points[i], view.out_w, view.out_h, sx, sy, z)) return;
        vertices[i] = {sx + static_cast<float>(view.out_x), sy + static_cast<float>(view.out_y), z, 1.0f / z, us[i],
                       vs[i]};
    }
    // 双目 SBS 贴图：按当前视图的眼采样对应半边；单目视图取左半内容；Crossed 交换左右
    float u_min = 0.0f;
    float u_max = 1.0f;
    const bool parallel = HasOverlayFlag(overlay, vr::VROverlayFlags_SideBySide_Parallel);
    const bool crossed = HasOverlayFlag(overlay, vr::VROverlayFlags_SideBySide_Crossed);
    if (parallel || crossed) {
        int eye = view.content_eye == 1 ? 1 : 0;
        if (crossed) eye = 1 - eye;
        u_min = eye == 0 ? 0.0f : 0.5f;
        u_max = u_min + 0.5f;
    }
    const float alpha = std::clamp(overlay.alpha, 0.05f, 1.0f);
    DrawTexturedTriangle(target, target_w, target_h, view, scene_depth, blurred, vertices[0], vertices[1], vertices[2],
                         overlay, alpha, u_min, u_max);
    DrawTexturedTriangle(target, target_w, target_h, view, scene_depth, blurred, vertices[0], vertices[2], vertices[3],
                         overlay, alpha, u_min, u_max);
}

// 在输出分辨率（客户端像素）上直接合成悬浮窗，避免先降采样到场景缓冲再放大导致文字发糊
void CompositeOverlaysToBuffer(uint8_t* target, int target_w, int target_h, const PreviewView& view,
                               const std::vector<float>& scene_depth) {
    struct RenderItem {
        const MockOverlay* overlay;
        OverlayPlacement placement;
        float distance;
    };
    std::lock_guard<std::mutex> lock(g_rt.mutex);
    const float view_aspect = static_cast<float>(view.scene_w) / static_cast<float>(std::max(view.scene_h, 1));
    std::vector<RenderItem> items;
    for (const auto& entry : g_rt.overlays) {
        const MockOverlay& overlay = entry.second;
        if (!overlay.visible || overlay.is_thumbnail || overlay.is_dashboard || overlay.pixels.empty()) continue;
        OverlayPlacement placement;
        if (!ComputeOverlayPlacement(overlay, placement, view_aspect)) continue;
        const float distance = Dot3(placement.center - view.camera.origin, view.camera.forward);
        if (distance <= 0.05f) continue;
        items.push_back({&overlay, placement, distance});
    }
    if (items.empty()) {
        // 只有 Dashboard 可见时（例如关闭了 HMD 跟随面板），把它当作隐式侧边悬浮窗渲染出来
        for (const auto& entry : g_rt.overlays) {
            const MockOverlay& overlay = entry.second;
            if (!overlay.visible || !overlay.is_dashboard || overlay.is_thumbnail || overlay.pixels.empty()) continue;
            OverlayPlacement placement;
            if (!ComputeOverlayPlacement(overlay, placement, view_aspect)) continue;
            items.push_back({&overlay, placement, 1.75f});
            break;
        }
    }
    if (items.empty()) return;
    std::sort(items.begin(), items.end(), [](const RenderItem& a, const RenderItem& b) { return a.distance > b.distance; });
    int blurred_radius = -1;
    BlurredBackdrop blurred;
    for (const RenderItem& item : items) {
        const MockOverlay& overlay = *item.overlay;
        const BlurredBackdrop* backdrop = nullptr;
        if (overlay.backdrop_blur >= 1.0f && overlay.has_transparency) {
            const int radius = std::clamp(static_cast<int>(std::lround(overlay.backdrop_blur)), 1, 64);
            if (radius != blurred_radius) {
                blurred = BlurBackdropRegion(target, target_w, target_h, view.out_x, view.out_y, view.out_w, view.out_h,
                                             radius);
                blurred_radius = radius;
            }
            if (blurred.valid()) backdrop = &blurred;
        }
        DrawTexturedOverlay(target, target_w, target_h, view, scene_depth, overlay, item.placement, backdrop);
    }
}

void PushOverlayMouseEvent(uint32_t handle, vr::EVREventType type, int x, int y_top, uint32_t button,
                           int image_height, int32_t device_index = 0) {
    vr::VREvent_t event = {};
    event.eventType = type;
    event.eventAgeSeconds = 0.0f;
    // 追踪设备索引映射指针身份：0=默认鼠标，1=左手，2=右手（与 GetControllerRoleForTrackedDeviceIndex 一致）
    event.trackedDeviceIndex = static_cast<vr::TrackedDeviceIndex_t>(device_index);
    event.data.mouse.x = static_cast<float>(x);
    // OpenVR 鼠标坐标左下原点；vrc-panel 再翻回 RmlUi 左上原点
    event.data.mouse.y = static_cast<float>(std::max(image_height - 1 - y_top, 0));
    event.data.mouse.button = button;
    std::lock_guard<std::mutex> lock(g_rt.mutex);
    MockOverlay* target = FindOverlayLocked(handle);
    if (target != nullptr) target->events.push_back(event);
}

// SteamVR 键盘事件走 PollNextOverlayEvent：CharInput 每次最多 7 字节 UTF-8，退格为 "\b"
void PushOverlayKeyboardEvent(uint32_t handle, vr::EVREventType type, const char* utf8) {
    vr::VREvent_t event = {};
    event.eventType = type;
    event.eventAgeSeconds = 0.0f;
    event.data.keyboard.uUserValue = 0;
    event.data.keyboard.overlayHandle = handle;
    if (utf8 != nullptr) {
        const size_t length = std::min<size_t>(std::strlen(utf8), 7);
        memcpy(event.data.keyboard.cNewInput, utf8, length);
        event.data.keyboard.cNewInput[length] = '\0';
    }
    std::lock_guard<std::mutex> lock(g_rt.mutex);
    MockOverlay* target = FindOverlayLocked(handle);
    if (target != nullptr) target->events.push_back(event);
}

void UpdateSceneViewport(HWND hwnd) {
    RECT client = {};
    GetClientRect(hwnd, &client);
    const int client_w = static_cast<int>(client.right - client.left);
    const int client_h = static_cast<int>(client.bottom - client.top);
    if (client_w <= 0 || client_h <= 0) return;
    const float output_scale = std::min({1.0f,
                                         static_cast<float>(kMaxOutputWidth) / static_cast<float>(client_w),
                                         static_cast<float>(kMaxOutputHeight) / static_cast<float>(client_h)});
    g_output_width = std::max(1, static_cast<int>(std::lround(client_w * output_scale)));
    g_output_height = std::max(1, static_cast<int>(std::lround(client_h * output_scale)));
    const float scene_scale = std::min({1.0f,
                                        static_cast<float>(kMaxSceneWidth) / static_cast<float>(g_output_width),
                                        static_cast<float>(kMaxSceneHeight) / static_cast<float>(g_output_height)});
    g_scene_width = std::max(1, static_cast<int>(std::lround(g_output_width * scene_scale)));
    g_scene_height = std::max(1, static_cast<int>(std::lround(g_output_height * scene_scale)));
}

bool MapClientToScene(HWND hwnd, int client_x, int client_y, float& scene_x, float& scene_y) {
    UpdateSceneViewport(hwnd);
    RECT client = {};
    GetClientRect(hwnd, &client);
    const RECT draw = FitRect(client, g_scene_width, g_scene_height);
    if (client_x < draw.left || client_x >= draw.right || client_y < draw.top || client_y >= draw.bottom) return false;
    const float u = static_cast<float>(client_x - draw.left) / static_cast<float>(std::max<int>(draw.right - draw.left, 1));
    const float v = static_cast<float>(client_y - draw.top) / static_cast<float>(std::max<int>(draw.bottom - draw.top, 1));
    scene_x = std::clamp(u, 0.0f, 0.9999f) * g_scene_width;
    scene_y = std::clamp(v, 0.0f, 0.9999f) * g_scene_height;
    return true;
}

struct PickHit {
    uint32_t handle = 0;
    int px = 0;
    int py = 0;
    int image_height = 0;
};

bool PickOverlayAt(HWND hwnd, int client_x, int client_y, PickHit& hit) {
    float scene_x = 0.0f;
    float scene_y = 0.0f;
    if (!MapClientToScene(hwnd, client_x, client_y, scene_x, scene_y)) return false;
    // 光标所在视图：单目整屏；双目调试左半=左眼、右半=右眼
    PreviewView views[2];
    const int view_count = BuildPreviewViews(views);
    const int view_index = view_count == 2 && scene_x >= g_scene_width * 0.5f ? 1 : 0;
    const PreviewView& view = views[view_index];
    const float local_x = scene_x - (view_count == 2 ? static_cast<float>(view.scene_w * view_index) : 0.0f);
    const Vec3 origin = view.camera.origin;
    const Vec3 direction = RayDirection(view.camera, view.scene_w, view.scene_h, local_x, scene_y);
    std::lock_guard<std::mutex> lock(g_rt.mutex);
    // 预览只在没有普通悬浮窗时把 Dashboard 隐式画出来（见 CompositeOverlaysToBuffer），
    // 因此也只有这种情况下才允许命中它。
    bool has_regular_overlay = false;
    for (const auto& entry : g_rt.overlays) {
        const MockOverlay& overlay = entry.second;
        if (!overlay.visible || overlay.is_thumbnail || overlay.is_dashboard || overlay.pixels.empty()) continue;
        has_regular_overlay = true;
        break;
    }
    float best_t = 1e9f;
    bool found = false;
    for (const auto& entry : g_rt.overlays) {
        const MockOverlay& overlay = entry.second;
        if (!overlay.visible || overlay.is_thumbnail || overlay.pixels.empty() ||
            overlay.input_method != vr::VROverlayInputMethod_Mouse) {
            continue;
        }
        if (overlay.is_dashboard && has_regular_overlay) continue;
        OverlayPlacement placement;
        if (!ComputeOverlayPlacement(overlay, placement,
                                     static_cast<float>(view.scene_w) / static_cast<float>(std::max(view.scene_h, 1)))) {
            continue;
        }
        const Vec3 normal = Normalize3(Cross3(placement.right, placement.up));
        const float denom = Dot3(normal, direction);
        if (std::fabs(denom) < 1e-6f) continue;
        const float t = Dot3(placement.center - origin, normal) / denom;
        if (t <= 0.05f || t >= best_t) continue;
        const Vec3 hit_point = origin + direction * t;
        const Vec3 local = hit_point - placement.center;
        const float s = Dot3(local, placement.right) / placement.half_w;
        const float u_up = Dot3(local, placement.up) / placement.half_h;
        if (std::fabs(s) > 1.0f || std::fabs(u_up) > 1.0f) continue;
        const float u = (s + 1.0f) * 0.5f;
        const float v = (1.0f - u_up) * 0.5f;
        best_t = t;
        found = true;
        hit.handle = overlay.handle;
        // 鼠标事件坐标与 SetOverlayMouseScale 对齐：SBS 贴图按单眼逻辑宽度（pixel_width/2）映射
        const bool sbs = HasOverlayFlag(overlay, vr::VROverlayFlags_SideBySide_Parallel) ||
                         HasOverlayFlag(overlay, vr::VROverlayFlags_SideBySide_Crossed);
        const int content_w = std::max(1, sbs ? overlay.pixel_width / 2 : overlay.pixel_width);
        hit.px = std::clamp(static_cast<int>(u * content_w), 0, content_w - 1);
        hit.py = std::clamp(static_cast<int>(v * overlay.pixel_height), 0, overlay.pixel_height - 1);
        hit.image_height = overlay.pixel_height;
    }
    return found;
}

struct WindowState {
    bool running = true;
    bool captured = false;
    bool explicit_lock = false;          // 左键点击空白处后显式锁定鼠标；Esc 解除
    bool suppress_wheel_capture = false; // Esc 解锁后直到轮盘关闭前不再自动捕获
    bool cursor_hidden = false;
    bool prev_action = false;
    bool suppress_until_keys_up = false;
    float root_origin_dx = 0.0f;
    float root_origin_dy = 0.0f;
    float last_release_dx = 0.0f;
    float last_release_dy = 0.0f;
    unsigned long long cancel_release_at = 0;
    int last_haptic_count = 0;
    ULONGLONG last_title_update = 0;
    ULONGLONG last_animate_ms = 0;
    ULONGLONG last_move_tick = 0;
    SceneTarget scene_targets[2];
    HDC back_dc = nullptr;
    HBITMAP back_bitmap = nullptr;
    uint8_t* back_bits = nullptr;
    int back_width = 0;
    int back_height = 0;
};

void ReleaseBackBuffer(WindowState& state) {
    if (state.back_dc != nullptr) {
        if (state.back_bitmap != nullptr) {
            SelectObject(state.back_dc, state.back_bitmap);
            DeleteObject(state.back_bitmap);
            state.back_bitmap = nullptr;
        }
        DeleteDC(state.back_dc);
        state.back_dc = nullptr;
    }
    state.back_bits = nullptr;
    state.back_width = 0;
    state.back_height = 0;
}

void EnsureBackBuffer(WindowState& state, HDC reference_dc, int width, int height) {
    if (width <= 0 || height <= 0) return;
    if (state.back_dc != nullptr && state.back_bits != nullptr && state.back_width == width && state.back_height == height) {
        return;
    }
    ReleaseBackBuffer(state);
    BITMAPINFO info = {};
    info.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
    info.bmiHeader.biWidth = width;
    info.bmiHeader.biHeight = -height;
    info.bmiHeader.biPlanes = 1;
    info.bmiHeader.biBitCount = 32;
    info.bmiHeader.biCompression = BI_RGB;
    void* bits = nullptr;
    state.back_bitmap = CreateDIBSection(reference_dc, &info, DIB_RGB_COLORS, &bits, nullptr, 0);
    state.back_dc = CreateCompatibleDC(reference_dc);
    if (state.back_dc == nullptr || state.back_bitmap == nullptr || bits == nullptr) {
        ReleaseBackBuffer(state);
        return;
    }
    SelectObject(state.back_dc, state.back_bitmap);
    state.back_bits = static_cast<uint8_t*>(bits);
    state.back_width = width;
    state.back_height = height;
}

void SetCaptured(HWND hwnd, WindowState& state, bool capture) {
    if (state.captured == capture) return;
    state.captured = capture;
    if (capture) {
        SetCapture(hwnd);
        SetCursor(nullptr);
        if (!state.cursor_hidden) {
            ShowCursor(FALSE);
            state.cursor_hidden = true;
        }
        RECT client = {};
        GetClientRect(hwnd, &client);
        POINT center = {(client.right - client.left) / 2, (client.bottom - client.top) / 2};
        ClientToScreen(hwnd, &center);
        SetCursorPos(center.x, center.y);
        POINT top_left = {client.left, client.top};
        POINT bottom_right = {client.right, client.bottom};
        ClientToScreen(hwnd, &top_left);
        ClientToScreen(hwnd, &bottom_right);
        RECT clip = {top_left.x, top_left.y, bottom_right.x, bottom_right.y};
        ClipCursor(&clip);
    } else {
        if (GetCapture() == hwnd) ReleaseCapture();
        ClipCursor(nullptr);
        if (state.cursor_hidden) {
            ShowCursor(TRUE);
            state.cursor_hidden = false;
        }
        SetCursor(LoadCursorW(nullptr, IDC_ARROW));
    }
}

void UpdateTitle(HWND hwnd, WindowState& state) {
    const unsigned long long now = GetTickCount64();
    if (now - state.last_title_update < 80) return;
    state.last_title_update = now;
    const int haptic_count = g_rt.haptic_count.load();
    if (haptic_count != state.last_haptic_count) {
        state.last_haptic_count = haptic_count;
        InvalidateRect(hwnd, nullptr, FALSE);
    }
    const bool held = g_rt.action_state.load();
    const bool stereo = g_rt.preview_stereo.load();
    char title[320] = {};
    snprintf(title, sizeof(title),
             "OVR Mock 预览 | %s | X键: %s | 鼠标: %s | 视角: %.0f°, %.0f° | 位移: %.2f, %.2f m | 触觉: %d",
             stereo ? "双目SBS(B切单目)" : "单目(B切双目)",
             held ? "按住" : "松开",
             state.captured ? "已锁定(Esc 解除)" : "自由",
             g_rt.cam_yaw.load() * 180.0f / kPi,
             g_rt.cam_pitch.load() * 180.0f / kPi,
             g_rt.controller_dx.load(),
             g_rt.controller_dy.load(),
             haptic_count);
    wchar_t wide[256] = {};
    MultiByteToWideChar(CP_UTF8, 0, title, -1, wide, 256);
    SetWindowTextW(hwnd, wide);
}

void TriggerCancel(HWND hwnd, WindowState& state) {
    const bool held = g_rt.action_state.load() || state.prev_action;
    if (held) {
        // 主轮盘按住中：先把手柄移回按下原点，再合成抬起 → 死区取消
        g_rt.controller_dx.store(state.root_origin_dx);
        g_rt.controller_dy.store(state.root_origin_dy);
        g_rt.action_state.store(false);
        state.prev_action = false;
        state.suppress_until_keys_up = true;
        InvalidateRect(hwnd, nullptr, FALSE);
    }
}

LRESULT CALLBACK PreviewWndProc(HWND hwnd, UINT message, WPARAM wparam, LPARAM lparam) {
    auto* state = reinterpret_cast<WindowState*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
    switch (message) {
        case WM_CREATE: {
            auto* created = new WindowState();
            created->last_move_tick = GetTickCount64();
            SetWindowLongPtrW(hwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(created));
            SetTimer(hwnd, kTimerId, 8, nullptr);
            return 0;
        }
        case WM_CLOSE: {
            if (state != nullptr) {
                state->explicit_lock = false;
                SetCaptured(hwnd, *state, false);
                state->running = false;
            }
            DestroyWindow(hwnd);
            return 0;
        }
        case WM_DESTROY: {
            KillTimer(hwnd, kTimerId);
            if (state != nullptr) {
                SetCaptured(hwnd, *state, false);
                ReleaseBackBuffer(*state);
                SetWindowLongPtrW(hwnd, GWLP_USERDATA, 0);
                delete state;
            }
            PostQuitMessage(0);
            return 0;
        }
        case WM_ERASEBKGND: {
            return 1;
        }
        case WM_SETCURSOR: {
            if (state != nullptr && state->captured) {
                SetCursor(nullptr);
                return TRUE;
            }
            break;
        }
        case WM_KILLFOCUS: {
            if (state != nullptr && state->captured) {
                TriggerCancel(hwnd, *state);
                state->explicit_lock = false;
                state->suppress_wheel_capture = true;
                SetCaptured(hwnd, *state, false);
            }
            return 0;
        }
        case WM_DPICHANGED: {
            const RECT* suggested = reinterpret_cast<const RECT*>(lparam);
            if (suggested != nullptr) {
                SetWindowPos(hwnd, nullptr, suggested->left, suggested->top, suggested->right - suggested->left,
                             suggested->bottom - suggested->top, SWP_NOZORDER | SWP_NOACTIVATE);
            }
            if (state != nullptr) ReleaseBackBuffer(*state);
            InvalidateRect(hwnd, nullptr, FALSE);
            return 0;
        }
        case WM_CAPTURECHANGED: {
            if (state != nullptr && state->captured && reinterpret_cast<HWND>(lparam) != hwnd) {
                state->captured = false;
                state->explicit_lock = false;
                ClipCursor(nullptr);
                if (state->cursor_hidden) {
                    ShowCursor(TRUE);
                    state->cursor_hidden = false;
                }
            }
            return 0;
        }
        case WM_TIMER: {
            if (state == nullptr) return 0;
            const unsigned long long now = GetTickCount64();
            const bool focused = GetForegroundWindow() == hwnd;
            const bool physical = focused && ((GetAsyncKeyState('R') & 0x8000) != 0 || (GetAsyncKeyState(VK_MENU) & 0x8000) != 0);
            if (state->suppress_until_keys_up && !physical) state->suppress_until_keys_up = false;
            bool next_action = state->suppress_until_keys_up ? false : physical;
            if (state->cancel_release_at != 0 && now >= state->cancel_release_at) {
                state->cancel_release_at = 0;
                next_action = false;
            }
            if (next_action != state->prev_action) {
                state->prev_action = next_action;
                g_rt.action_state.store(next_action);
                if (next_action) {
                    state->root_origin_dx = g_rt.controller_dx.load();
                    state->root_origin_dy = g_rt.controller_dy.load();
                } else {
                    state->last_release_dx = g_rt.controller_dx.load();
                    state->last_release_dy = g_rt.controller_dy.load();
                }
            }
            const bool wheel_visible = g_rt.wheel_visible.load();
            const ULONGLONG move_now = GetTickCount64();
            const float dt = std::clamp(static_cast<float>(move_now - state->last_move_tick) / 1000.0f, 0.0f, 0.1f);
            state->last_move_tick = move_now;
            if (focused && !wheel_visible && !state->prev_action && !g_rt.action_state.load()) {
                const float forward_input = ((GetAsyncKeyState('W') & 0x8000) ? 1.0f : 0.0f) -
                                            ((GetAsyncKeyState('S') & 0x8000) ? 1.0f : 0.0f);
                const float strafe_input = ((GetAsyncKeyState('D') & 0x8000) ? 1.0f : 0.0f) -
                                           ((GetAsyncKeyState('A') & 0x8000) ? 1.0f : 0.0f);
                if (forward_input != 0.0f || strafe_input != 0.0f) {
                    const float input_length = std::sqrt(forward_input * forward_input + strafe_input * strafe_input);
                    const float forward_n = forward_input / input_length;
                    const float strafe_n = strafe_input / input_length;
                    const float yaw = g_rt.cam_yaw.load();
                    const float step = kMoveSpeedMetersPerSecond * dt;
                    float px = g_rt.cam_x.load();
                    float pz = g_rt.cam_z.load();
                    px += (std::sin(yaw) * forward_n + std::cos(yaw) * strafe_n) * step;
                    pz += (-std::cos(yaw) * forward_n + std::sin(yaw) * strafe_n) * step;
                    px = std::clamp(px, -14.0f, 14.0f);
                    pz = std::clamp(pz, -14.0f, 14.0f);
                    g_rt.cam_x.store(px);
                    g_rt.cam_z.store(pz);
                    InvalidateRect(hwnd, nullptr, FALSE);
                }
            }
            if (!wheel_visible) state->suppress_wheel_capture = false;
            const bool want_capture = state->explicit_lock || (wheel_visible && !state->suppress_wheel_capture);
            if (state->captured != want_capture) {
                SetCaptured(hwnd, *state, want_capture);
            }
            if (state->captured && GetForegroundWindow() != hwnd) {
                // 失去前台时释放锁定，避免抢焦点
                state->explicit_lock = false;
                state->suppress_wheel_capture = true;
                SetCaptured(hwnd, *state, false);
            }
            UpdateTitle(hwnd, *state);
            const bool dirty = g_rt.texture_dirty.exchange(false);
            const bool animate = (now - state->last_animate_ms >= 33) && IsWindowVisible(hwnd) && !IsIconic(hwnd);
            if (animate) state->last_animate_ms = now;
            if (dirty || animate || now < g_rt.haptic_until_ms.load()) {
                InvalidateRect(hwnd, nullptr, FALSE);
            }
            return 0;
        }
        case WM_KEYDOWN:
        case WM_SYSKEYDOWN: {
            if (wparam == VK_ESCAPE && state != nullptr) {
                TriggerCancel(hwnd, *state);
                state->explicit_lock = false;
                if (g_rt.wheel_visible.load()) state->suppress_wheel_capture = true;
                SetCaptured(hwnd, *state, false);
                return 0;
            }
            if (wparam == 'B') {
                // 快捷键切换预览渲染模式：单目 ↔ 双目 SBS 调试视图
                g_rt.preview_stereo.store(!g_rt.preview_stereo.load());
                g_rt.texture_dirty.store(true);
                InvalidateRect(hwnd, nullptr, FALSE);
                return 0;
            }
            if (wparam == 'X') {
                // 预览窗口 X 键：确认当前轮盘扇区 / 在操作模式内退出
                g_rt.wheel_request.store(4);
                return 0;
            }
            break;
        }
        case WM_RBUTTONDOWN: {
            if (state != nullptr) {
                TriggerCancel(hwnd, *state);
                return 0;
            }
            break;
        }
        case WM_MOUSEMOVE: {
            if (state == nullptr || !state->captured) {
                const int x = static_cast<int>(lparam & 0xFFFF);
                const int y = static_cast<int>((lparam >> 16) & 0xFFFF);
                PickHit hit;
                if (PickOverlayAt(hwnd, x, y, hit)) {
                    PushOverlayMouseEvent(hit.handle, vr::VREvent_MouseMove, hit.px, hit.py, 0, hit.image_height);
                }
                return 0;
            }
            RECT client = {};
            GetClientRect(hwnd, &client);
            const int cx = (client.right - client.left) / 2;
            const int cy = (client.bottom - client.top) / 2;
            const int x = static_cast<int>(lparam & 0xFFFF);
            const int y = static_cast<int>((lparam >> 16) & 0xFFFF);
            const int dx = x - cx;
            const int dy = y - cy;
            if (dx != 0 || dy != 0) {
                const bool wheel_control = g_rt.wheel_visible.load() || g_rt.action_state.load() || state->prev_action;
                if (wheel_control) {
                    const float sensitivity = g_rt.sensitivity.load();
                    float next_dx = g_rt.controller_dx.load() + dx * sensitivity;
                    float next_dy = g_rt.controller_dy.load() - dy * sensitivity;
                    next_dx = std::clamp(next_dx, -1.5f, 1.5f);
                    next_dy = std::clamp(next_dy, -1.5f, 1.5f);
                    g_rt.controller_dx.store(next_dx);
                    g_rt.controller_dy.store(next_dy);
                } else {
                    const float delta_yaw = static_cast<float>(dx) * kDefaultLookDegPerPixel * kPi / 180.0f;
                    const float delta_pitch = static_cast<float>(dy) * kDefaultLookDegPerPixel * kPi / 180.0f;
                    float yaw = g_rt.cam_yaw.load() + delta_yaw;
                    yaw = std::fmod(yaw + kPi, kTwoPi);
                    if (yaw < 0.0f) yaw += kTwoPi;
                    yaw -= kPi;
                    const float pitch = std::clamp(g_rt.cam_pitch.load() - delta_pitch, -kMaxLookPitchRad, kMaxLookPitchRad);
                    g_rt.cam_yaw.store(yaw);
                    g_rt.cam_pitch.store(pitch);
                }
                POINT center = {cx, cy};
                ClientToScreen(hwnd, &center);
                SetCursorPos(center.x, center.y);
            }
            return 0;
        }
        case WM_LBUTTONDOWN:
        case WM_LBUTTONUP: {
            if (state != nullptr && state->captured) return 0;
            const int x = static_cast<int>(lparam & 0xFFFF);
            const int y = static_cast<int>((lparam >> 16) & 0xFFFF);
            PickHit hit;
            if (PickOverlayAt(hwnd, x, y, hit)) {
                PushOverlayMouseEvent(hit.handle,
                                      message == WM_LBUTTONDOWN ? vr::VREvent_MouseButtonDown : vr::VREvent_MouseButtonUp,
                                      hit.px, hit.py, vr::VRMouseButton_Left, hit.image_height);
                return 0;
            }
            if (state != nullptr && message == WM_LBUTTONDOWN) {
                // 点击场景空白处：锁定鼠标（FPS 风格），Esc 解除锁定
                state->explicit_lock = true;
                state->suppress_wheel_capture = false;
                SetCaptured(hwnd, *state, true);
            }
            return 0;
        }
        case WM_PAINT: {
            PAINTSTRUCT paint = {};
            HDC dc = BeginPaint(hwnd, &paint);
            RECT client = {};
            GetClientRect(hwnd, &client);
            const int client_w = static_cast<int>(client.right - client.left);
            const int client_h = static_cast<int>(client.bottom - client.top);
            if (state != nullptr && client_w > 0 && client_h > 0) {
                UpdateSceneViewport(hwnd);
                const float time = static_cast<float>(GetTickCount64() % 1000000ULL) / 1000.0f;
                PreviewView views[2];
                const int view_count = BuildPreviewViews(views);
                // 每只眼独立渲染场景：双目时相机按 IPD 水平偏移，调试物体按眼着色（左眼天蓝 / 右眼淡紫）
                for (int i = 0; i < view_count; ++i) {
                    SceneTarget& target = state->scene_targets[i];
                    target.Ensure(views[i].scene_w, views[i].scene_h);
                    RenderSceneBackground(target, views[i].camera);
                    RenderSceneObjects(target, views[i].camera, time, views[i].content_eye);
                }
                EnsureBackBuffer(*state, dc, g_output_width, g_output_height);
                if (state->back_dc != nullptr && state->back_bits != nullptr) {
                    RECT output_rect = {0, 0, g_output_width, g_output_height};
                    HBRUSH background = CreateSolidBrush(RGB(8, 10, 16));
                    FillRect(state->back_dc, &output_rect, background);
                    DeleteObject(background);
                    for (int i = 0; i < view_count; ++i) {
                        const PreviewView& view = views[i];
                        const SceneTarget& target = state->scene_targets[i];
                        BITMAPINFO scene_info = {};
                        scene_info.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
                        scene_info.bmiHeader.biWidth = target.width;
                        scene_info.bmiHeader.biHeight = -target.height;
                        scene_info.bmiHeader.biPlanes = 1;
                        scene_info.bmiHeader.biBitCount = 32;
                        scene_info.bmiHeader.biCompression = BI_RGB;
                        const bool scene_one_to_one = view.out_w == target.width && view.out_h == target.height;
                        SetStretchBltMode(state->back_dc, scene_one_to_one ? COLORONCOLOR : HALFTONE);
                        StretchDIBits(state->back_dc, view.out_x, view.out_y, view.out_w, view.out_h, 0, 0, target.width,
                                      target.height, target.pixels.data(), &scene_info, DIB_RGB_COLORS, SRCCOPY);
                    }
                    GdiFlush();
                    // 悬浮窗按客户端分辨率原样合成，保证文字清晰；双目时按每眼投影与 SBS 半边采样
                    for (int i = 0; i < view_count; ++i) {
                        CompositeOverlaysToBuffer(state->back_bits, g_output_width, g_output_height, views[i],
                                                  state->scene_targets[i].depth);
                    }
                    {
                        std::lock_guard<std::mutex> frame_lock(g_frame_mutex);
                        g_last_frame_width = g_output_width;
                        g_last_frame_height = g_output_height;
                        g_last_frame_bgra.assign(
                            state->back_bits,
                            state->back_bits + static_cast<size_t>(g_output_width) * g_output_height * 4);
                    }

                    SetBkMode(state->back_dc, TRANSPARENT);
                    SetTextColor(state->back_dc, RGB(196, 216, 232));
                    // 提示文字和标注随物理像素密度缩放，避免高 DPI 下显得过小。
                    const float ui_scale = std::max(1.0f, static_cast<float>(g_output_height) / 640.0f);
                    const int hint_font_px = std::max(12, static_cast<int>(std::lround(20.0f * ui_scale)));
                    const int margin = static_cast<int>(std::lround(12.0f * ui_scale));
                    HFONT hint_font = CreateFontW(-hint_font_px, 0, 0, 0, FW_NORMAL, FALSE, FALSE, FALSE, DEFAULT_CHARSET,
                                                  OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY,
                                                  DEFAULT_PITCH | FF_DONTCARE, L"Microsoft YaHei UI");
                    HGDIOBJ old_font = hint_font != nullptr ? SelectObject(state->back_dc, hint_font) : nullptr;
                    if (view_count == 2) {
                        // 双目调试：中缝 + 左右眼标注
                        HPEN divider = CreatePen(PS_SOLID, std::max(1, static_cast<int>(std::lround(2.0f * ui_scale))),
                                                 RGB(90, 112, 144));
                        HGDIOBJ old_pen = SelectObject(state->back_dc, divider);
                        MoveToEx(state->back_dc, g_output_width / 2, 0, nullptr);
                        LineTo(state->back_dc, g_output_width / 2, g_output_height);
                        SelectObject(state->back_dc, old_pen);
                        DeleteObject(divider);
                        const int label_h = static_cast<int>(std::lround(36.0f * ui_scale));
                        RECT left_label = {margin, 8, g_output_width / 2 - margin, label_h};
                        RECT right_label = {g_output_width / 2 + margin, 8, g_output_width - margin, label_h};
                        DrawTextW(state->back_dc, L"左眼 · 天蓝物体 · 按 B 切单目", -1, &left_label,
                                  DT_LEFT | DT_SINGLELINE | DT_END_ELLIPSIS);
                        DrawTextW(state->back_dc, L"右眼 · 淡紫物体 · 按 B 切单目", -1, &right_label,
                                  DT_LEFT | DT_SINGLELINE | DT_END_ELLIPSIS);
                    }
                    const int hint_h = static_cast<int>(std::lround(34.0f * ui_scale));
                    RECT hint_rect = {margin, g_output_height - hint_h, g_output_width - margin,
                                      g_output_height - static_cast<int>(std::lround(8.0f * ui_scale))};
                    DrawTextW(state->back_dc,
                              view_count == 2
                                  ? L"双目调试视图（左右眼并排） · B 切单目 · WASD 移动 · 左键空白处锁定鼠标后移动鼠标转视角 · Esc 解除锁定/取消 · 按住 R/Alt 打开轮盘"
                                  : L"HMD 视角（单目，左眼内容） · B 切双目调试 · WASD 移动 · 左键空白处锁定鼠标后移动鼠标转视角 · Esc 解除锁定/取消 · 按住 R/Alt 打开轮盘",
                              -1, &hint_rect, DT_LEFT | DT_SINGLELINE | DT_END_ELLIPSIS);
                    if (old_font != nullptr) SelectObject(state->back_dc, old_font);
                    if (hint_font != nullptr) DeleteObject(hint_font);
                    if (GetTickCount64() < g_rt.haptic_until_ms.load()) {
                        HBRUSH haptic_brush = CreateSolidBrush(RGB(255, 180, 60));
                        RECT bar = {0, 0, g_output_width, std::max(3, static_cast<int>(std::lround(6.0f * ui_scale)))};
                        FillRect(state->back_dc, &bar, haptic_brush);
                        DeleteObject(haptic_brush);
                    }
                    if (g_output_width == client_w && g_output_height == client_h) {
                        BitBlt(dc, 0, 0, client_w, client_h, state->back_dc, 0, 0, SRCCOPY);
                    } else {
                        SetStretchBltMode(dc, HALFTONE);
                        StretchBlt(dc, 0, 0, client_w, client_h, state->back_dc, 0, 0, g_output_width, g_output_height, SRCCOPY);
                    }
                }
            }
            EndPaint(hwnd, &paint);
            return 0;
        }
        default:
            break;
    }
    return DefWindowProcW(hwnd, message, wparam, lparam);
}

// ---- 预览窗口 DPI 感知：按物理像素 1:1 渲染与呈现，避免 Windows 对 DPI 虚拟化位图做二次拉伸 ----
// 通过动态 GetProcAddress 兼容不同 Windows SDK / MinGW 头文件，仅对预览窗口线程启用 Per-Monitor V2。
constexpr LONG_PTR kPreviewDpiAwareV2 = -4;
constexpr LONG_PTR kPreviewDpiAwareV1 = -3;

void EnablePreviewThreadDpiAwareness() {
    HMODULE user32 = GetModuleHandleW(L"user32.dll");
    if (user32 == nullptr) return;
    using SetThreadDpiAwarenessContextFn = HANDLE(WINAPI*)(HANDLE);
    auto set_context = reinterpret_cast<SetThreadDpiAwarenessContextFn>(
        GetProcAddress(user32, "SetThreadDpiAwarenessContext"));
    if (set_context == nullptr) return;
    if (set_context(reinterpret_cast<HANDLE>(kPreviewDpiAwareV2)) == nullptr) {
        set_context(reinterpret_cast<HANDLE>(kPreviewDpiAwareV1));
    }
}

UINT QueryPreviewSystemDpi() {
    HMODULE user32 = GetModuleHandleW(L"user32.dll");
    if (user32 != nullptr) {
        using GetDpiForSystemFn = UINT(WINAPI*)();
        auto get_dpi = reinterpret_cast<GetDpiForSystemFn>(GetProcAddress(user32, "GetDpiForSystem"));
        if (get_dpi != nullptr) {
            const UINT dpi = get_dpi();
            if (dpi >= 96) return dpi;
        }
    }
    HDC dc = GetDC(nullptr);
    if (dc == nullptr) return 96;
    const int dpi = GetDeviceCaps(dc, LOGPIXELSX);
    ReleaseDC(nullptr, dc);
    return dpi >= 96 ? static_cast<UINT>(dpi) : 96;
}

void AdjustPreviewWindowRect(RECT* rect, UINT dpi) {
    HMODULE user32 = GetModuleHandleW(L"user32.dll");
    if (user32 != nullptr) {
        using AdjustWindowRectExForDpiFn = BOOL(WINAPI*)(LPRECT, DWORD, BOOL, DWORD, UINT);
        auto adjust = reinterpret_cast<AdjustWindowRectExForDpiFn>(
            GetProcAddress(user32, "AdjustWindowRectExForDpi"));
        if (adjust != nullptr && adjust(rect, WS_OVERLAPPEDWINDOW, FALSE, 0, dpi)) return;
    }
    AdjustWindowRect(rect, WS_OVERLAPPEDWINDOW, FALSE);
}

void PreviewWindowThreadMain() {
    EnablePreviewThreadDpiAwareness();
    HINSTANCE instance = GetModuleHandleW(nullptr);
    WNDCLASSEXW wc = {};
    wc.cbSize = sizeof(wc);
    wc.lpfnWndProc = &PreviewWndProc;
    wc.hInstance = instance;
    wc.hCursor = LoadCursorW(nullptr, IDC_ARROW);
    wc.lpszClassName = L"OvrMockPreviewWindow";
    RegisterClassExW(&wc);
    // 默认 2:1（1280×640 逻辑像素），按系统 DPI 换算为物理像素客户区，保证 1 逻辑像素 = 1/96 英寸、1 缓冲像素 = 1 物理像素。
    const UINT system_dpi = QueryPreviewSystemDpi();
    const float dpi_scale = static_cast<float>(system_dpi) / 96.0f;
    const int initial_client_w = std::max(1, static_cast<int>(std::lround(1280.0f * dpi_scale)));
    const int initial_client_h = std::max(1, static_cast<int>(std::lround(640.0f * dpi_scale)));
    RECT window_rect = {0, 0, initial_client_w, initial_client_h};
    AdjustPreviewWindowRect(&window_rect, system_dpi);
    HWND hwnd = CreateWindowExW(0, L"OvrMockPreviewWindow", L"OVR Mock 预览", WS_OVERLAPPEDWINDOW | WS_VISIBLE,
                                CW_USEDEFAULT, CW_USEDEFAULT, window_rect.right - window_rect.left,
                                window_rect.bottom - window_rect.top, nullptr, nullptr, instance, nullptr);
    {
        std::lock_guard<std::mutex> lock(g_rt.window_mutex);
        g_rt.hwnd = hwnd;
        g_rt.window_cv.notify_all();
    }
    if (hwnd != nullptr) {
        SetForegroundWindow(hwnd);
        SetFocus(hwnd);
    }
    MSG msg = {};
    while (GetMessageW(&msg, nullptr, 0, 0) > 0) {
        TranslateMessage(&msg);
        DispatchMessageW(&msg);
    }
    {
        std::lock_guard<std::mutex> lock(g_rt.window_mutex);
        g_rt.hwnd = nullptr;
        g_rt.window_cv.notify_all();
    }
}

void StartPreviewWindow() {
    if (g_rt.window_thread.joinable()) return;
    std::unique_lock<std::mutex> lock(g_rt.window_mutex);
    g_rt.window_thread = std::thread(PreviewWindowThreadMain);
    g_rt.window_cv.wait_for(lock, std::chrono::seconds(5), [] { return g_rt.hwnd != nullptr; });
}

void StopPreviewWindow() {
    HWND hwnd = nullptr;
    {
        std::lock_guard<std::mutex> lock(g_rt.window_mutex);
        hwnd = g_rt.hwnd;
    }
    if (hwnd != nullptr) PostMessageW(hwnd, WM_CLOSE, 0, 0);
    if (g_rt.window_thread.joinable()) g_rt.window_thread.join();
    std::lock_guard<std::mutex> lock(g_rt.mutex);
    g_rt.overlays.clear();
    g_rt.wheel_visible.store(false);
    g_rt.action_state.store(false);
    g_rt.controller_dx.store(0.0f);
    g_rt.controller_dy.store(0.0f);
}

const char* OverlayErrorName(vr::EVROverlayError error) {
    switch (error) {
        case vr::VROverlayError_None: return "VROverlayError_None";
        case vr::VROverlayError_UnknownOverlay: return "VROverlayError_UnknownOverlay";
        case vr::VROverlayError_InvalidHandle: return "VROverlayError_InvalidHandle";
        case vr::VROverlayError_PermissionDenied: return "VROverlayError_PermissionDenied";
        case vr::VROverlayError_OverlayLimitExceeded: return "VROverlayError_OverlayLimitExceeded";
        case vr::VROverlayError_WrongVisibilityType: return "VROverlayError_WrongVisibilityType";
        case vr::VROverlayError_KeyTooLong: return "VROverlayError_KeyTooLong";
        case vr::VROverlayError_NameTooLong: return "VROverlayError_NameTooLong";
        case vr::VROverlayError_KeyInUse: return "VROverlayError_KeyInUse";
        case vr::VROverlayError_WrongTransformType: return "VROverlayError_WrongTransformType";
        case vr::VROverlayError_InvalidParameter: return "VROverlayError_InvalidParameter";
        case vr::VROverlayError_ArrayTooSmall: return "VROverlayError_ArrayTooSmall";
        default: return "VROverlayError_UnknownOverlay";
    }
}

class MockSystem final : public vr::MockSystemBase {
public:
    void GetDeviceToAbsoluteTrackingPose(vr::ETrackingUniverseOrigin, float, vr::TrackedDevicePose_t* poses,
                                         uint32_t count) override {
        if (poses == nullptr) return;
        for (uint32_t i = 0; i < count; ++i) memset(&poses[i], 0, sizeof(poses[i]));
        auto set_pose = [&](uint32_t index, float x, float y, float z) {
            if (index >= count) return;
            vr::TrackedDevicePose_t& pose = poses[index];
            memset(&pose, 0, sizeof(pose));
            pose.mDeviceToAbsoluteTracking.m[0][0] = 1.0f;
            pose.mDeviceToAbsoluteTracking.m[1][1] = 1.0f;
            pose.mDeviceToAbsoluteTracking.m[2][2] = 1.0f;
            pose.mDeviceToAbsoluteTracking.m[0][3] = x;
            pose.mDeviceToAbsoluteTracking.m[1][3] = y;
            pose.mDeviceToAbsoluteTracking.m[2][3] = z;
            pose.bPoseIsValid = true;
            pose.bDeviceIsConnected = true;
        };
        const vr::HmdMatrix34_t hmd = BuildHmdMatrix34();
        auto set_matrix_pose = [&](uint32_t index, const Vec3& position, const vr::HmdMatrix34_t& rotation) {
            if (index >= count) return;
            vr::TrackedDevicePose_t& pose = poses[index];
            memset(&pose, 0, sizeof(pose));
            for (int row = 0; row < 3; ++row) {
                pose.mDeviceToAbsoluteTracking.m[row][0] = rotation.m[row][0];
                pose.mDeviceToAbsoluteTracking.m[row][1] = rotation.m[row][1];
                pose.mDeviceToAbsoluteTracking.m[row][2] = rotation.m[row][2];
            }
            pose.mDeviceToAbsoluteTracking.m[0][3] = position.x;
            pose.mDeviceToAbsoluteTracking.m[1][3] = position.y;
            pose.mDeviceToAbsoluteTracking.m[2][3] = position.z;
            pose.bPoseIsValid = true;
            pose.bDeviceIsConnected = true;
        };
        (void)set_pose;
        const Vec3 eye = {hmd.m[0][3], hmd.m[1][3], hmd.m[2][3]};
        set_matrix_pose(vr::k_unTrackedDeviceIndex_Hmd, eye, hmd);
        const float yaw = g_rt.cam_yaw.load();
        const Vec3 yaw_right = {std::cos(yaw), 0.0f, std::sin(yaw)};
        const Vec3 yaw_forward = {std::sin(yaw), 0.0f, -std::cos(yaw)};
        const float dx = g_rt.controller_dx.load();
        const float dy = g_rt.controller_dy.load();
        const Vec3 hand_up = {0.0f, dy, 0.0f};
        const Vec3 left = eye + yaw_right * (0.12f + dx) + Vec3{0.0f, -0.35f, 0.0f} + yaw_forward * 0.32f + hand_up;
        const Vec3 right = eye + yaw_right * (-0.12f - dx) + Vec3{0.0f, -0.35f, 0.0f} + yaw_forward * 0.32f + hand_up;
        set_matrix_pose(1, left, hmd);
        set_matrix_pose(2, right, hmd);
        // 测试用：HTTP /pose 注入的手柄绝对位姿覆盖默认计算值
        {
            std::lock_guard<std::mutex> lock(g_rt.mutex);
            if (g_rt.hand_left_override.enabled) {
                const auto& o = g_rt.hand_left_override;
                set_matrix_pose(1, {o.x, o.y, o.z}, MatrixFromEulerDegrees(o.x, o.y, o.z, o.yaw, o.pitch, o.roll));
            }
            if (g_rt.hand_right_override.enabled) {
                const auto& o = g_rt.hand_right_override;
                set_matrix_pose(2, {o.x, o.y, o.z}, MatrixFromEulerDegrees(o.x, o.y, o.z, o.yaw, o.pitch, o.roll));
            }
        }
    }

    vr::TrackedDeviceIndex_t GetTrackedDeviceIndexForControllerRole(vr::ETrackedControllerRole role) override {
        if (role == vr::TrackedControllerRole_LeftHand) return 1;
        if (role == vr::TrackedControllerRole_RightHand) return 2;
        return vr::k_unTrackedDeviceIndexInvalid;
    }

    vr::ETrackedControllerRole GetControllerRoleForTrackedDeviceIndex(vr::TrackedDeviceIndex_t index) override {
        if (index == 1) return vr::TrackedControllerRole_LeftHand;
        if (index == 2) return vr::TrackedControllerRole_RightHand;
        return vr::TrackedControllerRole_Invalid;
    }

    vr::ETrackedDeviceClass GetTrackedDeviceClass(vr::TrackedDeviceIndex_t index) override {
        if (index == vr::k_unTrackedDeviceIndex_Hmd) return vr::TrackedDeviceClass_HMD;
        if (index == 1 || index == 2) return vr::TrackedDeviceClass_Controller;
        return vr::TrackedDeviceClass_Invalid;
    }

    bool IsTrackedDeviceConnected(vr::TrackedDeviceIndex_t index) override {
        return index == vr::k_unTrackedDeviceIndex_Hmd || index == 1 || index == 2;
    }

    void TriggerHapticPulse(vr::TrackedDeviceIndex_t, uint32_t, unsigned short duration_microseconds) override {
        const unsigned long long now = GetTickCount64();
        const unsigned long long duration_ms = std::max<unsigned int>(duration_microseconds / 1000, 40);
        g_rt.haptic_until_ms.store(now + duration_ms);
        g_rt.haptic_count.fetch_add(1);
        HWND hwnd = g_rt.hwnd;
        if (hwnd != nullptr) PostMessageW(hwnd, WM_TIMER, kTimerId, 0);
    }

    bool PollNextEvent(vr::VREvent_t*, uint32_t) override { return false; }
};

class MockOverlayImpl final : public vr::MockOverlayBase {
public:
    vr::EVROverlayError FindOverlay(const char* key, vr::VROverlayHandle_t* handle) override {
        if (key == nullptr || handle == nullptr) return vr::VROverlayError_InvalidParameter;
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        for (const auto& item : g_rt.overlays) {
            if (item.second.key == key) {
                *handle = item.second.handle;
                return vr::VROverlayError_None;
            }
        }
        return vr::VROverlayError_UnknownOverlay;
    }

    vr::EVROverlayError CreateOverlay(const char* key, const char* name, vr::VROverlayHandle_t* handle) override {
        if (key == nullptr || handle == nullptr) return vr::VROverlayError_InvalidParameter;
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        for (const auto& item : g_rt.overlays) {
            if (item.second.key == key) return vr::VROverlayError_KeyInUse;
        }
        MockOverlay overlay;
        overlay.handle = g_rt.next_handle++;
        overlay.key = key;
        overlay.name = name != nullptr ? name : key;
        // 3D Surface / 坐标轴等纯矢量叠加层不请求背景模糊：细线像素保持透明混合，底下的窗口内容保持清晰
        if (overlay.key.find("gizmo") != std::string::npos || overlay.key.find("scene3d") != std::string::npos) {
            overlay.backdrop_blur = 0.0f;
        }
        overlay.visible = false;
        overlay.transform.m[0][0] = 1.0f;
        overlay.transform.m[1][1] = 1.0f;
        overlay.transform.m[2][2] = 1.0f;
        *handle = overlay.handle;
        g_rt.overlays[overlay.handle] = std::move(overlay);
        return vr::VROverlayError_None;
    }

    vr::EVROverlayError CreateDashboardOverlay(const char* key, const char* name, vr::VROverlayHandle_t* main_handle,
                                               vr::VROverlayHandle_t* thumb_handle) override {
        if (key == nullptr || main_handle == nullptr || thumb_handle == nullptr) return vr::VROverlayError_InvalidParameter;
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        MockOverlay main_overlay;
        main_overlay.handle = g_rt.next_handle++;
        main_overlay.key = key;
        main_overlay.name = name != nullptr ? name : key;
        main_overlay.visible = true;
        main_overlay.is_dashboard = true;
        main_overlay.transform.m[0][0] = 1.0f;
        main_overlay.transform.m[1][1] = 1.0f;
        main_overlay.transform.m[2][2] = 1.0f;
        MockOverlay thumb_overlay;
        thumb_overlay.handle = g_rt.next_handle++;
        thumb_overlay.key = std::string(key) + ".thumbnail";
        thumb_overlay.name = main_overlay.name + " thumbnail";
        thumb_overlay.is_thumbnail = true;
        *main_handle = main_overlay.handle;
        *thumb_handle = thumb_overlay.handle;
        g_rt.overlays[main_overlay.handle] = std::move(main_overlay);
        g_rt.overlays[thumb_overlay.handle] = std::move(thumb_overlay);
        return vr::VROverlayError_None;
    }

    vr::EVROverlayError DestroyOverlay(vr::VROverlayHandle_t handle) override {
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        auto it = g_rt.overlays.find(handle);
        if (it == g_rt.overlays.end()) return vr::VROverlayError_InvalidHandle;
        if (IsWheelOverlay(it->second)) g_rt.wheel_visible.store(false);
        g_rt.overlays.erase(it);
        return vr::VROverlayError_None;
    }

    const char* GetOverlayErrorNameFromEnum(vr::EVROverlayError error) override {
        return OverlayErrorName(error);
    }

    vr::EVROverlayError SetOverlayName(vr::VROverlayHandle_t handle, const char* name) override {
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        MockOverlay* overlay = FindOverlayLocked(handle);
        if (overlay == nullptr) return vr::VROverlayError_InvalidHandle;
        overlay->name = name != nullptr ? name : "";
        return vr::VROverlayError_None;
    }

    vr::EVROverlayError SetOverlayFlag(vr::VROverlayHandle_t handle, vr::VROverlayFlags flag, bool enabled) override {
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        MockOverlay* overlay = FindOverlayLocked(handle);
        if (overlay == nullptr) return vr::VROverlayError_InvalidHandle;
        overlay->flags[static_cast<int>(flag)] = enabled;
        g_rt.texture_dirty.store(true);
        return vr::VROverlayError_None;
    }

    vr::EVROverlayError GetOverlayFlag(vr::VROverlayHandle_t handle, vr::VROverlayFlags flag, bool* enabled) override {
        if (enabled == nullptr) return vr::VROverlayError_InvalidParameter;
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        MockOverlay* overlay = FindOverlayLocked(handle);
        if (overlay == nullptr) return vr::VROverlayError_InvalidHandle;
        *enabled = HasOverlayFlag(*overlay, flag);
        return vr::VROverlayError_None;
    }

    vr::EVROverlayError SetOverlayAlpha(vr::VROverlayHandle_t handle, float alpha) override {
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        MockOverlay* overlay = FindOverlayLocked(handle);
        if (overlay == nullptr) return vr::VROverlayError_InvalidHandle;
        overlay->alpha = alpha;
        return vr::VROverlayError_None;
    }

    vr::EVROverlayError SetOverlaySortOrder(vr::VROverlayHandle_t handle, uint32_t sort_order) override {
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        MockOverlay* overlay = FindOverlayLocked(handle);
        if (overlay == nullptr) return vr::VROverlayError_InvalidHandle;
        overlay->sort_order = sort_order;
        g_rt.texture_dirty.store(true);
        return vr::VROverlayError_None;
    }

    vr::EVROverlayError SetOverlayWidthInMeters(vr::VROverlayHandle_t handle, float width) override {
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        MockOverlay* overlay = FindOverlayLocked(handle);
        if (overlay == nullptr) return vr::VROverlayError_InvalidHandle;
        overlay->width_meters = width;
        return vr::VROverlayError_None;
    }

    vr::EVROverlayError SetOverlayTexture(vr::VROverlayHandle_t handle, const vr::Texture_t* texture) override {
        {
            std::lock_guard<std::mutex> lock(g_rt.mutex);
            if (FindOverlayLocked(handle) == nullptr) return vr::VROverlayError_InvalidHandle;
        }
        // 持锁外做 D3D 读回，避免阻塞预览窗口
        MockOverlay temp;
        temp.handle = handle;
        CopyTextureToOverlay(temp, texture);
        if (!temp.pixels.empty()) {
            std::lock_guard<std::mutex> lock(g_rt.mutex);
            MockOverlay* overlay = FindOverlayLocked(handle);
            if (overlay == nullptr) return vr::VROverlayError_InvalidHandle;
            overlay->pixels = std::move(temp.pixels);
            overlay->pixel_width = temp.pixel_width;
            overlay->pixel_height = temp.pixel_height;
            overlay->has_transparency = temp.has_transparency;
        }
        g_rt.texture_dirty.store(true);
        return vr::VROverlayError_None;
    }

    vr::EVROverlayError SetOverlayFromFile(vr::VROverlayHandle_t handle, const char*) override {
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        return FindOverlayLocked(handle) != nullptr ? vr::VROverlayError_None : vr::VROverlayError_InvalidHandle;
    }

    vr::EVROverlayError SetOverlayTextureBounds(vr::VROverlayHandle_t handle, const vr::VRTextureBounds_t*) override {
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        return FindOverlayLocked(handle) != nullptr ? vr::VROverlayError_None : vr::VROverlayError_InvalidHandle;
    }

    vr::EVROverlayError SetOverlayInputMethod(vr::VROverlayHandle_t handle, vr::VROverlayInputMethod method) override {
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        MockOverlay* overlay = FindOverlayLocked(handle);
        if (overlay == nullptr) return vr::VROverlayError_InvalidHandle;
        overlay->input_method = method;
        return vr::VROverlayError_None;
    }

    vr::EVROverlayError SetOverlayMouseScale(vr::VROverlayHandle_t handle, const vr::HmdVector2_t* scale) override {
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        MockOverlay* overlay = FindOverlayLocked(handle);
        if (overlay == nullptr) return vr::VROverlayError_InvalidHandle;
        if (scale != nullptr) {
            overlay->mouse_scale_x = scale->v[0];
            overlay->mouse_scale_y = scale->v[1];
        }
        return vr::VROverlayError_None;
    }

    vr::EVROverlayError SetOverlayTransformAbsolute(vr::VROverlayHandle_t handle, vr::ETrackingUniverseOrigin,
                                                    const vr::HmdMatrix34_t* transform) override {
        return SetTransform(handle, transform, 1);
    }

    vr::EVROverlayError SetOverlayTransformTrackedDeviceRelative(vr::VROverlayHandle_t handle, vr::TrackedDeviceIndex_t,
                                                                 const vr::HmdMatrix34_t* transform) override {
        return SetTransform(handle, transform, 2);
    }

    vr::EVROverlayError SetOverlayTransformTrackedDeviceComponent(vr::VROverlayHandle_t handle, vr::TrackedDeviceIndex_t,
                                                                  const char*) override {
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        return FindOverlayLocked(handle) != nullptr ? vr::VROverlayError_None : vr::VROverlayError_InvalidHandle;
    }

    vr::EVROverlayError ShowOverlay(vr::VROverlayHandle_t handle) override {
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        MockOverlay* overlay = FindOverlayLocked(handle);
        if (overlay == nullptr) return vr::VROverlayError_InvalidHandle;
        overlay->visible = true;
        if (IsWheelOverlay(*overlay)) g_rt.wheel_visible.store(true);
        g_rt.texture_dirty.store(true);
        return vr::VROverlayError_None;
    }

    vr::EVROverlayError HideOverlay(vr::VROverlayHandle_t handle) override {
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        MockOverlay* overlay = FindOverlayLocked(handle);
        if (overlay == nullptr) return vr::VROverlayError_InvalidHandle;
        overlay->visible = false;
        if (IsWheelOverlay(*overlay)) g_rt.wheel_visible.store(false);
        g_rt.texture_dirty.store(true);
        return vr::VROverlayError_None;
    }

    bool IsOverlayVisible(vr::VROverlayHandle_t handle) override {
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        MockOverlay* overlay = FindOverlayLocked(handle);
        return overlay != nullptr && overlay->visible;
    }

    bool PollNextOverlayEvent(vr::VROverlayHandle_t handle, vr::VREvent_t* event, uint32_t size) override {
        if (event == nullptr) return false;
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        MockOverlay* overlay = FindOverlayLocked(handle);
        if (overlay == nullptr || overlay->events.empty()) return false;
        vr::VREvent_t next = overlay->events.front();
        overlay->events.pop_front();
        memcpy(event, &next, std::min<uint32_t>(size, sizeof(next)));
        return true;
    }

    void ShowDashboard(const char* pchOverlayToShow) override {
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        for (auto& entry : g_rt.overlays) {
            MockOverlay& overlay = entry.second;
            if (!overlay.is_dashboard || overlay.is_thumbnail) continue;
            if (pchOverlayToShow != nullptr && overlay.key != pchOverlayToShow) continue;
            overlay.visible = true;
            g_rt.texture_dirty.store(true);
            return;
        }
    }

    bool IsDashboardVisible() override {
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        for (const auto& entry : g_rt.overlays) {
            const MockOverlay& overlay = entry.second;
            if (overlay.is_dashboard && !overlay.is_thumbnail && overlay.visible) return true;
        }
        return false;
    }

    vr::EVROverlayError ShowKeyboard(vr::EGamepadTextInputMode, vr::EGamepadTextInputLineMode, uint32_t, const char*,
                                     uint32_t, const char* existing_text, uint64_t) override {
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        g_rt.keyboard_open = true;
        g_rt.keyboard_overlay = 0;
        g_rt.keyboard_text = existing_text != nullptr ? existing_text : "";
        g_rt.texture_dirty.store(true);
        return vr::VROverlayError_None;
    }

    vr::EVROverlayError ShowKeyboardForOverlay(vr::VROverlayHandle_t handle, vr::EGamepadTextInputMode,
                                               vr::EGamepadTextInputLineMode, uint32_t, const char*,
                                               uint32_t, const char* existing_text, uint64_t) override {
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        if (FindOverlayLocked(handle) == nullptr) return vr::VROverlayError_InvalidHandle;
        g_rt.keyboard_open = true;
        g_rt.keyboard_overlay = static_cast<uint32_t>(handle);
        g_rt.keyboard_text = existing_text != nullptr ? existing_text : "";
        g_rt.texture_dirty.store(true);
        return vr::VROverlayError_None;
    }

    uint32_t GetKeyboardText(char* text, uint32_t count) override {
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        if (text == nullptr || count == 0) return 0;
        const size_t length = std::min<size_t>(g_rt.keyboard_text.size(), count - 1);
        memcpy(text, g_rt.keyboard_text.data(), length);
        text[length] = '\0';
        return static_cast<uint32_t>(length);
    }

    void HideKeyboard() override {
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        g_rt.keyboard_open = false;
        g_rt.keyboard_overlay = 0;
        g_rt.texture_dirty.store(true);
    }

private:
    vr::EVROverlayError SetTransform(vr::VROverlayHandle_t handle, const vr::HmdMatrix34_t* transform, int kind) {
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        MockOverlay* overlay = FindOverlayLocked(handle);
        if (overlay == nullptr) return vr::VROverlayError_InvalidHandle;
        if (transform != nullptr) overlay->transform = *transform;
        overlay->transform_kind = kind;
        return vr::VROverlayError_None;
    }
};

class MockInput final : public vr::MockInputBase {
public:
    vr::EVRInputError SetActionManifestPath(const char* path) override {
        manifest_path_ = path != nullptr ? path : "";
        return vr::VRInputError_None;
    }

    vr::EVRInputError GetActionSetHandle(const char* name, vr::VRActionSetHandle_t* handle) override {
        if (handle == nullptr) return vr::VRInputError_InvalidParam;
        if (name == nullptr || name[0] == '\0') {
            *handle = vr::k_ulInvalidActionSetHandle;
            return vr::VRInputError_None;
        }
        // 兼容既有 vrc-panel 绑定：/actions/vrcp 固定为句柄 1。
        if (strstr(name, "/actions/vrcp") != nullptr) {
            *handle = 1;
            return vr::VRInputError_None;
        }
        auto it = action_set_handles_.find(name);
        if (it == action_set_handles_.end()) {
            it = action_set_handles_.emplace(name, next_action_set_++).first;
        }
        *handle = it->second;
        return vr::VRInputError_None;
    }

    vr::EVRInputError GetActionHandle(const char* name, vr::VRActionHandle_t* handle) override {
        if (handle == nullptr) return vr::VRInputError_InvalidParam;
        if (name == nullptr || name[0] == '\0') {
            *handle = vr::k_ulInvalidActionHandle;
            return vr::VRInputError_None;
        }
        // 兼容既有 vrc-panel 轮盘动作：OpenWheel（含 OpenWheelTouch）与 keel-xr 轮盘固定为句柄 2；
        // 轮盘确认键固定为句柄 3，方便 /input/digital 注入。
        if (strstr(name, "OpenWheel") != nullptr || strstr(name, "keelxr/in/Wheel") != nullptr) {
            *handle = 2;
            return vr::VRInputError_None;
        }
        if (strstr(name, "keelxr/in/Confirm") != nullptr) {
            *handle = 3;
            return vr::VRInputError_None;
        }
        if (strstr(name, "keelxr/in/Modifier") != nullptr) {
            *handle = 4;
            return vr::VRInputError_None;
        }
        auto it = action_handles_.find(name);
        if (it == action_handles_.end()) {
            it = action_handles_.emplace(name, next_action_++).first;
        }
        *handle = it->second;
        return vr::VRInputError_None;
    }

    vr::EVRInputError GetInputSourceHandle(const char* name, vr::VRInputValueHandle_t* handle) override {
        if (handle == nullptr) return vr::VRInputError_InvalidParam;
        if (name == nullptr || name[0] == '\0') {
            *handle = vr::k_ulInvalidInputValueHandle;
            return vr::VRInputError_None;
        }
        if (strstr(name, "/user/hand/left") != nullptr) {
            *handle = 100;
            return vr::VRInputError_None;
        }
        if (strstr(name, "/user/hand/right") != nullptr) {
            *handle = 101;
            return vr::VRInputError_None;
        }
        auto it = source_handles_.find(name);
        if (it == source_handles_.end()) {
            it = source_handles_.emplace(name, next_source_++).first;
        }
        *handle = it->second;
        return vr::VRInputError_None;
    }

    vr::EVRInputError UpdateActionState(vr::VRActiveActionSet_t*, uint32_t, uint32_t) override {
        return vr::VRInputError_None;
    }

    vr::EVRInputError GetDigitalActionData(vr::VRActionHandle_t action, vr::InputDigitalActionData_t* data, uint32_t size,
                                           vr::VRInputValueHandle_t) override {
        if (data == nullptr || action == vr::k_ulInvalidActionHandle) return vr::VRInputError_InvalidHandle;
        memset(data, 0, std::min<uint32_t>(size, sizeof(*data)));
        {
            std::lock_guard<std::mutex> lock(injected_mutex_);
            auto it = digital_injected_.find(action);
            if (it != digital_injected_.end()) {
                const uint32_t count = std::min<uint32_t>(size, sizeof(*data));
                memcpy(data, &it->second, count);
                it->second.bChanged = false;
                return vr::VRInputError_None;
            }
        }
        if (action == 2) {
            data->bActive = true;
            data->bState = g_rt.action_state.load();
            data->bChanged = data->bState != last_state_;
            last_state_ = data->bState;
            data->fUpdateTime = 0.0f;
            return vr::VRInputError_None;
        }
        data->bActive = true;
        data->bState = false;
        data->bChanged = false;
        data->fUpdateTime = 0.0f;
        return vr::VRInputError_None;
    }

    vr::EVRInputError GetAnalogActionData(vr::VRActionHandle_t action, vr::InputAnalogActionData_t* data, uint32_t size,
                                          vr::VRInputValueHandle_t) override {
        if (data == nullptr) return vr::VRInputError_None;
        memset(data, 0, std::min<uint32_t>(size, sizeof(*data)));
        std::lock_guard<std::mutex> lock(injected_mutex_);
        const auto it = analog_injected_.find(action);
        if (it != analog_injected_.end()) {
            const uint32_t count = std::min<uint32_t>(size, sizeof(*data));
            memcpy(data, &it->second, count);
        }
        return vr::VRInputError_None;
    }

    // ---- HTTP 测试接口使用的注入助手 ----
    vr::VRActionHandle_t EnsureActionHandle(const std::string& action) {
        if (action.empty()) return vr::k_ulInvalidActionHandle;
        if (action[0] >= '0' && action[0] <= '9') {
            return static_cast<vr::VRActionHandle_t>(std::strtoul(action.c_str(), nullptr, 10));
        }
        if (action.find("OpenWheel") != std::string::npos || action.find("keelxr/in/Wheel") != std::string::npos) {
            return 2;
        }
        if (action.find("keelxr/in/Confirm") != std::string::npos || action == "Confirm") {
            return 3;
        }
        if (action.find("keelxr/in/Modifier") != std::string::npos || action == "Modifier") {
            return 4;
        }
        std::lock_guard<std::mutex> lock(injected_mutex_);
        auto it = action_handles_.find(action);
        if (it == action_handles_.end()) it = action_handles_.emplace(action, next_action_++).first;
        return it->second;
    }

    void SetDigitalAction(const std::string& action, bool state) {
        const vr::VRActionHandle_t handle = EnsureActionHandle(action);
        if (handle == vr::k_ulInvalidActionHandle) return;
        std::lock_guard<std::mutex> lock(injected_mutex_);
        vr::InputDigitalActionData_t data = {};
        data.bActive = true;
        data.bState = state;
        data.bChanged = true;
        data.fUpdateTime = 0.0f;
        digital_injected_[handle] = data;
    }

    void SetAnalogAction(const std::string& action, float x, float y) {
        const vr::VRActionHandle_t handle = EnsureActionHandle(action);
        if (handle == vr::k_ulInvalidActionHandle) return;
        std::lock_guard<std::mutex> lock(injected_mutex_);
        vr::InputAnalogActionData_t data = {};
        data.bActive = true;
        data.x = x;
        data.y = y;
        data.fUpdateTime = 0.0f;
        analog_injected_[handle] = data;
    }

    void ResetInjected() {
        std::lock_guard<std::mutex> lock(injected_mutex_);
        digital_injected_.clear();
        analog_injected_.clear();
    }

    std::string DescribeJson() {
        std::lock_guard<std::mutex> lock(injected_mutex_);
        std::string out = "{";
        out += "\"action_sets\":[";
        bool first = true;
        for (const auto& item : action_set_handles_) {
            if (!first) out += ",";
            first = false;
            out += "{\"path\":\"" + EscapeJson(item.first) + "\",\"handle\":" + std::to_string(item.second) + "}";
        }
        out += "],\"actions\":[";
        first = true;
        for (const auto& item : action_handles_) {
            if (!first) out += ",";
            first = false;
            out += "{\"path\":\"" + EscapeJson(item.first) + "\",\"handle\":" + std::to_string(item.second) + "}";
        }
        out += "],\"sources\":[";
        first = true;
        for (const auto& item : source_handles_) {
            if (!first) out += ",";
            first = false;
            out += "{\"path\":\"" + EscapeJson(item.first) + "\",\"handle\":" + std::to_string(item.second) + "}";
        }
        out += "],\"injected_digital\":[";
        first = true;
        for (const auto& item : digital_injected_) {
            if (!first) out += ",";
            first = false;
            out += "{\"handle\":" + std::to_string(item.first) + ",\"state\":" +
                   (item.second.bState ? "true" : "false") + "}";
        }
        out += "],\"injected_analog\":[";
        first = true;
        for (const auto& item : analog_injected_) {
            if (!first) out += ",";
            first = false;
            char buffer[96] = {};
            snprintf(buffer, sizeof(buffer), "{\"handle\":%u,\"x\":%.4f,\"y\":%.4f}",
                     static_cast<unsigned>(item.first), item.second.x, item.second.y);
            out += buffer;
        }
        out += "]}";
        return out;
    }

    vr::EVRInputError TriggerHapticVibrationAction(vr::VRActionHandle_t, float, float, float, float,
                                                   vr::VRInputValueHandle_t) override {
        const unsigned long long now = GetTickCount64();
        g_rt.haptic_until_ms.store(now + 80);
        g_rt.haptic_count.fetch_add(1);
        return vr::VRInputError_None;
    }

private:
    std::string manifest_path_;
    std::map<std::string, vr::VRActionSetHandle_t> action_set_handles_;
    std::map<std::string, vr::VRActionHandle_t> action_handles_;
    std::map<std::string, vr::VRInputValueHandle_t> source_handles_;
    std::map<vr::VRActionHandle_t, vr::InputDigitalActionData_t> digital_injected_;
    std::map<vr::VRActionHandle_t, vr::InputAnalogActionData_t> analog_injected_;
    vr::VRActionSetHandle_t next_action_set_ = 10;
    vr::VRActionHandle_t next_action_ = 20;
    vr::VRInputValueHandle_t next_source_ = 102;
    bool last_state_ = false;
    std::mutex injected_mutex_;
};

MockSystem g_system_instance;
MockOverlayImpl g_overlay_instance;
MockInput g_input_instance;

// ===========================================================================
// 本地 HTTP 调试/测试接口（默认 127.0.0.1:17171，可用 OVR_MOCK_HTTP_PORT 覆盖，0 关闭）
// Agent 可：读场景状态 / 导出预览 PNG / 注入 Overlay 鼠标事件 / 调相机与 Overlay /
// 注入手柄位姿与 OpenVR Action（测试输入系统）。
// ===========================================================================
bool JsonFindRaw(const std::string& body, const char* key, std::string& raw) {
    const std::string pattern = std::string("\"") + key + "\"";
    size_t pos = body.find(pattern);
    if (pos == std::string::npos) return false;
    pos = body.find(':', pos + pattern.size());
    if (pos == std::string::npos) return false;
    ++pos;
    while (pos < body.size() && (body[pos] == ' ' || body[pos] == '\t' || body[pos] == '\n' || body[pos] == '\r')) ++pos;
    if (pos >= body.size()) return false;
    if (body[pos] == '"') {
        ++pos;
        std::string out;
        while (pos < body.size()) {
            const char c = body[pos];
            if (c == '\\' && pos + 1 < body.size()) {
                const char next = body[pos + 1];
                if (next == 'n') out.push_back('\n');
                else if (next == 't') out.push_back('\t');
                else out.push_back(next);
                pos += 2;
                continue;
            }
            if (c == '"') break;
            out.push_back(c);
            ++pos;
        }
        raw = out;
        return true;
    }
    const size_t start = pos;
    while (pos < body.size() && body[pos] != ',' && body[pos] != '}' && body[pos] != ']' && body[pos] != ' ' &&
           body[pos] != '\t' && body[pos] != '\n' && body[pos] != '\r') {
        ++pos;
    }
    raw = body.substr(start, pos - start);
    return !raw.empty();
}

std::string JsonString(const std::string& body, const char* key, const std::string& fallback = "") {
    std::string raw;
    return JsonFindRaw(body, key, raw) ? raw : fallback;
}

bool JsonHas(const std::string& body, const char* key) {
    std::string raw;
    return JsonFindRaw(body, key, raw);
}

double JsonNumber(const std::string& body, const char* key, double fallback, bool* found = nullptr) {
    std::string raw;
    if (!JsonFindRaw(body, key, raw)) {
        if (found != nullptr) *found = false;
        return fallback;
    }
    if (found != nullptr) *found = true;
    return std::strtod(raw.c_str(), nullptr);
}

bool JsonBool(const std::string& body, const char* key, bool fallback, bool* found = nullptr) {
    std::string raw;
    if (!JsonFindRaw(body, key, raw)) {
        if (found != nullptr) *found = false;
        return fallback;
    }
    if (found != nullptr) *found = true;
    return raw == "true" || raw == "1";
}

bool ResolveOverlayHandle(const std::string& spec, uint32_t& handle_out) {
    std::lock_guard<std::mutex> lock(g_rt.mutex);
    if (!spec.empty()) {
        if (spec[0] >= '0' && spec[0] <= '9') {
            const uint32_t handle = static_cast<uint32_t>(std::strtoul(spec.c_str(), nullptr, 10));
            if (FindOverlayLocked(handle) != nullptr) {
                handle_out = handle;
                return true;
            }
            return false;
        }
        for (const auto& item : g_rt.overlays) {
            if (item.second.key == spec) {
                handle_out = item.second.handle;
                return true;
            }
        }
        return false;
    }
    const MockOverlay* regular = nullptr;
    const MockOverlay* dashboard = nullptr;
    for (const auto& item : g_rt.overlays) {
        const MockOverlay& overlay = item.second;
        if (!overlay.visible || overlay.is_thumbnail || overlay.pixels.empty()) continue;
        if (overlay.is_dashboard) {
            if (dashboard == nullptr) dashboard = &overlay;
        } else if (regular == nullptr || overlay.sort_order >= regular->sort_order) {
            regular = &overlay;
        }
    }
    const MockOverlay* chosen = regular != nullptr ? regular : dashboard;
    if (chosen == nullptr) return false;
    handle_out = chosen->handle;
    return true;
}

std::string BuildStateJson() {
    std::lock_guard<std::mutex> lock(g_rt.mutex);
    std::string out = "{\"camera\":{";
    char buffer[512] = {};
    snprintf(buffer, sizeof(buffer),
             "\"x\":%.3f,\"y\":%.3f,\"z\":%.3f,\"yaw\":%.2f,\"pitch\":%.2f},\"haptic_count\":%d,\"view\":{\"stereo\":%s},"
             "\"overlays\":[",
             g_rt.cam_x.load(), g_rt.cam_y.load(), g_rt.cam_z.load(), g_rt.cam_yaw.load() * 180.0f / kPi,
             g_rt.cam_pitch.load() * 180.0f / kPi, g_rt.haptic_count.load(),
             g_rt.preview_stereo.load() ? "true" : "false");
    out += buffer;
    bool first = true;
    for (const auto& item : g_rt.overlays) {
        const MockOverlay& overlay = item.second;
        if (!first) out += ",";
        first = false;
        snprintf(buffer, sizeof(buffer),
                 "{\"handle\":%u,\"key\":\"%s\",\"name\":\"%s\",\"visible\":%s,\"dashboard\":%s,\"thumbnail\":%s,"
                 "\"input_method\":%d,\"width_meters\":%.3f,\"alpha\":%.3f,\"sort_order\":%u,"
                 "\"pixel_width\":%d,\"pixel_height\":%d,\"transform_kind\":%d,"
                 "\"transform\":{\"x\":%.3f,\"y\":%.3f,\"z\":%.3f},\"premultiplied\":%s,\"sbs\":%s,"
                 "\"backdrop_blur\":%.1f,\"transparent\":%s}",
                 static_cast<unsigned>(overlay.handle), EscapeJson(overlay.key).c_str(),
                 EscapeJson(overlay.name).c_str(), overlay.visible ? "true" : "false",
                 overlay.is_dashboard ? "true" : "false", overlay.is_thumbnail ? "true" : "false",
                 static_cast<int>(overlay.input_method), overlay.width_meters, overlay.alpha, overlay.sort_order,
                 overlay.pixel_width, overlay.pixel_height, overlay.transform_kind, overlay.transform.m[0][3],
                 overlay.transform.m[1][3], overlay.transform.m[2][3],
                 HasOverlayFlag(overlay, vr::VROverlayFlags_IsPremultiplied) ? "true" : "false",
                 HasOverlayFlag(overlay, vr::VROverlayFlags_SideBySide_Parallel) ? "true" : "false",
                 overlay.backdrop_blur, overlay.has_transparency ? "true" : "false");
        out += buffer;
    }
    out += "],\"keyboard\":{";
    out += "\"open\":";
    out += g_rt.keyboard_open ? "true" : "false";
    out += ",\"overlay\":";
    out += std::to_string(g_rt.keyboard_overlay);
    out += ",\"text\":\"";
    out += EscapeJson(g_rt.keyboard_text);
    out += "\"},\"wheel\":{";
    out += "\"visible\":";
    out += g_rt.wheel_visible.load() ? "true" : "false";
    out += ",\"key_down\":";
    out += g_rt.wheel_key_down.load() ? "true" : "false";
    out += ",\"request\":";
    out += std::to_string(g_rt.wheel_request.load());
    out += "},\"input\":";
    // DescribeJson 需要 action 映射：放在 g_input_instance 上
    out += g_input_instance.DescribeJson();
    out += "}";
    return out;
}

void PushOverlayScrollEvent(uint32_t handle, float x, float y, float xdelta, float ydelta) {
    vr::VREvent_t event = {};
    event.eventType = vr::VREvent_ScrollDiscrete;
    (void)x;
    (void)y;
    event.data.scroll.xdelta = xdelta;
    event.data.scroll.ydelta = ydelta;
    std::lock_guard<std::mutex> lock(g_rt.mutex);
    MockOverlay* target = FindOverlayLocked(handle);
    if (target != nullptr) target->events.push_back(event);
}

uint32_t Crc32Update(uint32_t crc, const uint8_t* data, size_t length) {
    static uint32_t table[256];
    static std::once_flag once;
    std::call_once(once, [] {
        for (uint32_t i = 0; i < 256; ++i) {
            uint32_t c = i;
            for (int k = 0; k < 8; ++k) c = (c & 1u) ? (0xEDB88320u ^ (c >> 1)) : (c >> 1);
            table[i] = c;
        }
    });
    uint32_t c = crc;
    for (size_t i = 0; i < length; ++i) c = table[(c ^ data[i]) & 0xFFu] ^ (c >> 8);
    return c;
}

void AppendBe32(std::string& out, uint32_t value) {
    out.push_back(static_cast<char>((value >> 24) & 0xFF));
    out.push_back(static_cast<char>((value >> 16) & 0xFF));
    out.push_back(static_cast<char>((value >> 8) & 0xFF));
    out.push_back(static_cast<char>(value & 0xFF));
}

void AppendPngChunk(std::string& png, const char* type, const std::string& data) {
    AppendBe32(png, static_cast<uint32_t>(data.size()));
    const size_t type_start = png.size();
    png.append(type, 4);
    png += data;
    const uint32_t crc = Crc32Update(0xFFFFFFFFu, reinterpret_cast<const uint8_t*>(png.data() + type_start),
                                     png.size() - type_start) ^ 0xFFFFFFFFu;
    AppendBe32(png, crc);
}

std::string EncodePngFromBgra(const std::vector<uint8_t>& bgra, int width, int height) {
    std::vector<uint8_t> raw;
    raw.reserve(static_cast<size_t>(width * 4 + 1) * height);
    for (int y = 0; y < height; ++y) {
        raw.push_back(0);
        const uint8_t* row = bgra.data() + static_cast<size_t>(y) * width * 4;
        for (int x = 0; x < width; ++x) {
            raw.push_back(row[x * 4 + 2]);  // R
            raw.push_back(row[x * 4 + 1]);  // G
            raw.push_back(row[x * 4 + 0]);  // B
            raw.push_back(255);             // 预览帧不透明（DIB 的 alpha 通道无意义）
        }
    }
    std::string zlib;
    zlib.push_back(static_cast<char>(0x78));
    zlib.push_back(static_cast<char>(0x01));
    size_t pos = 0;
    while (pos < raw.size()) {
        const size_t chunk = std::min<size_t>(65535, raw.size() - pos);
        const bool final_block = pos + chunk >= raw.size();
        zlib.push_back(static_cast<char>(final_block ? 1 : 0));
        zlib.push_back(static_cast<char>(chunk & 0xFF));
        zlib.push_back(static_cast<char>((chunk >> 8) & 0xFF));
        const uint16_t nlen = static_cast<uint16_t>(~chunk);
        zlib.push_back(static_cast<char>(nlen & 0xFF));
        zlib.push_back(static_cast<char>((nlen >> 8) & 0xFF));
        zlib.append(reinterpret_cast<const char*>(raw.data() + pos), chunk);
        pos += chunk;
    }
    uint32_t a = 1;
    uint32_t b = 0;
    for (uint8_t byte : raw) {
        a = (a + byte) % 65521u;
        b = (b + a) % 65521u;
    }
    AppendBe32(zlib, (b << 16) | a);

    std::string ihdr;
    AppendBe32(ihdr, static_cast<uint32_t>(width));
    AppendBe32(ihdr, static_cast<uint32_t>(height));
    ihdr.push_back(8);
    ihdr.push_back(6);
    ihdr.push_back(0);
    ihdr.push_back(0);
    ihdr.push_back(0);

    std::string png;
    const unsigned char signature[8] = {137, 80, 78, 71, 13, 10, 26, 10};
    png.append(reinterpret_cast<const char*>(signature), 8);
    AppendPngChunk(png, "IHDR", ihdr);
    AppendPngChunk(png, "IDAT", zlib);
    AppendPngChunk(png, "IEND", "");
    return png;
}

struct HttpReply {
    int status = 200;
    std::string content_type = "application/json";
    std::string body;
};

HttpReply JsonReply(int status, const std::string& json) {
    HttpReply reply;
    reply.status = status;
    reply.body = json;
    return reply;
}

HttpReply HandleHttpCommand(const std::string& path, const std::string& body) {
    if (path == "/mouse") {
        uint32_t handle = 0;
        if (!ResolveOverlayHandle(JsonString(body, "overlay"), handle)) {
            return JsonReply(404, "{\"ok\":false,\"error\":\"no visible overlay\"}");
        }
        int width = 0;
        int height = 0;
        {
            std::lock_guard<std::mutex> lock(g_rt.mutex);
            MockOverlay* overlay = FindOverlayLocked(handle);
            if (overlay == nullptr || overlay->pixel_width <= 0 || overlay->pixel_height <= 0) {
                return JsonReply(409, "{\"ok\":false,\"error\":\"overlay has no texture yet\"}");
            }
            // SBS 贴图左右各半为单眼逻辑画面；鼠标归一化坐标按逻辑内容宽度映射（与 SetOverlayMouseScale 一致）
            const bool sbs = HasOverlayFlag(*overlay, vr::VROverlayFlags_SideBySide_Parallel) ||
                             HasOverlayFlag(*overlay, vr::VROverlayFlags_SideBySide_Crossed);
            width = std::max(1, sbs ? overlay->pixel_width / 2 : overlay->pixel_width);
            height = overlay->pixel_height;
        }
        const double nx = JsonNumber(body, "x", 0.5);
        const double ny = JsonNumber(body, "y", 0.5);
        const int px = std::clamp(static_cast<int>(nx * width), 0, width - 1);
        const int py = std::clamp(static_cast<int>(ny * height), 0, height - 1);
        const std::string type = JsonString(body, "type", "move");
        const std::string button_name = JsonString(body, "button", "left");
        uint32_t button = vr::VRMouseButton_Left;
        if (button_name == "right") button = vr::VRMouseButton_Right;
        else if (button_name == "middle") button = vr::VRMouseButton_Middle;
        // 多点触控：pointer/hand 选择独立指针（0 默认鼠标，1 左手激光，2 右手激光），默认 0 保持旧行为
        int32_t pointer = 0;
        bool has_pointer = false;
        const double pointer_number = JsonNumber(body, "pointer", 0.0, &has_pointer);
        if (has_pointer) pointer = static_cast<int32_t>(pointer_number);
        const std::string hand = JsonString(body, "hand", "");
        if (hand == "left" || hand == "0") pointer = 1;
        else if (hand == "right" || hand == "1") pointer = 2;
        if (pointer < 0 || pointer > 2) {
            return JsonReply(400, "{\"ok\":false,\"error\":\"pointer must be 0(default)|1(left)|2(right)\"}");
        }
        if (type == "move") {
            PushOverlayMouseEvent(handle, vr::VREvent_MouseMove, px, py, 0, height, pointer);
        } else if (type == "down") {
            PushOverlayMouseEvent(handle, vr::VREvent_MouseButtonDown, px, py, button, height, pointer);
        } else if (type == "up") {
            PushOverlayMouseEvent(handle, vr::VREvent_MouseButtonUp, px, py, button, height, pointer);
        } else if (type == "click") {
            PushOverlayMouseEvent(handle, vr::VREvent_MouseMove, px, py, 0, height, pointer);
            PushOverlayMouseEvent(handle, vr::VREvent_MouseButtonDown, px, py, button, height, pointer);
            PushOverlayMouseEvent(handle, vr::VREvent_MouseButtonUp, px, py, button, height, pointer);
        } else if (type == "scroll") {
            const double delta = JsonNumber(body, "delta", -1.0);
            PushOverlayMouseEvent(handle, vr::VREvent_MouseMove, px, py, 0, height, pointer);
            PushOverlayScrollEvent(handle, static_cast<float>(px), static_cast<float>(height - 1 - py), 0.0f,
                                   static_cast<float>(delta));
        } else {
            return JsonReply(400, "{\"ok\":false,\"error\":\"type must be move|down|up|click|scroll\"}");
        }
        char response[200] = {};
        snprintf(response, sizeof(response),
                 "{\"ok\":true,\"overlay\":%u,\"px\":%d,\"py\":%d,\"type\":\"%s\",\"pointer\":%d}",
                 static_cast<unsigned>(handle), px, py, type.c_str(), pointer);
        return JsonReply(200, response);
    }
    if (path == "/overlay") {
        const std::string spec = JsonString(body, "key", JsonString(body, "overlay"));
        uint32_t handle = 0;
        if (!ResolveOverlayHandle(spec, handle)) {
            return JsonReply(404, "{\"ok\":false,\"error\":\"overlay not found\"}");
        }
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        MockOverlay* overlay = FindOverlayLocked(handle);
        if (overlay == nullptr) return JsonReply(404, "{\"ok\":false,\"error\":\"overlay not found\"}");
        bool visible_changed = false;
        bool visible = overlay->visible;
        if (JsonBool(body, "visible", visible, &visible_changed)) {
            overlay->visible = visible;
        }
        if (JsonHas(body, "show")) overlay->visible = JsonBool(body, "show", true);
        bool found = false;
        const double alpha = JsonNumber(body, "alpha", overlay->alpha, &found);
        if (found) overlay->alpha = static_cast<float>(std::clamp(alpha, 0.0, 1.0));
        const double width = JsonNumber(body, "width", overlay->width_meters, &found);
        if (found) overlay->width_meters = static_cast<float>(std::max(0.05, width));
        const double sort_order = JsonNumber(body, "sort_order", overlay->sort_order, &found);
        if (found) overlay->sort_order = static_cast<uint32_t>(std::max(0.0, sort_order));
        const std::string input = JsonString(body, "input", "");
        if (!input.empty()) {
            overlay->input_method = input == "mouse" ? vr::VROverlayInputMethod_Mouse : vr::VROverlayInputMethod_None;
        }
        const std::string kind = JsonString(body, "transform_kind", "");
        if (!kind.empty()) overlay->transform_kind = kind == "hmd" ? 2 : 1;
        const std::string premultiplied = JsonString(body, "premultiplied", "");
        if (!premultiplied.empty()) {
            overlay->flags[static_cast<int>(vr::VROverlayFlags_IsPremultiplied)] =
                premultiplied == "true" || premultiplied == "1";
        }
        // 毛玻璃模拟模糊半径（输出像素），0 关闭
        const double backdrop_blur = JsonNumber(body, "backdrop_blur", overlay->backdrop_blur, &found);
        if (found) overlay->backdrop_blur = static_cast<float>(std::clamp(backdrop_blur, 0.0, 64.0));
        bool has_transform = false;
        const double x = JsonNumber(body, "x", 0.0, &has_transform);
        const double y = JsonNumber(body, "y", 0.0, &found);
        has_transform = has_transform || found;
        const double z = JsonNumber(body, "z", 0.0, &found);
        has_transform = has_transform || found;
        const double yaw = JsonNumber(body, "yaw", 0.0, &found);
        has_transform = has_transform || found;
        const double pitch = JsonNumber(body, "pitch", 0.0, &found);
        has_transform = has_transform || found;
        const double roll = JsonNumber(body, "roll", 0.0, &found);
        has_transform = has_transform || found;
        if (has_transform) {
            if (overlay->transform_kind == 0) overlay->transform_kind = 1;
            overlay->transform = MatrixFromEulerDegrees(static_cast<float>(x), static_cast<float>(y),
                                                        static_cast<float>(z), static_cast<float>(yaw),
                                                        static_cast<float>(pitch), static_cast<float>(roll));
        }
        g_rt.texture_dirty.store(true);
        char response[96] = {};
        snprintf(response, sizeof(response), "{\"ok\":true,\"overlay\":%u}", static_cast<unsigned>(handle));
        return JsonReply(200, response);
    }
    if (path == "/camera") {
        bool found = false;
        const double x = JsonNumber(body, "x", 0.0, &found);
        if (found) g_rt.cam_x.store(static_cast<float>(std::clamp(x, -14.0, 14.0)));
        const double y = JsonNumber(body, "y", 0.0, &found);
        if (found) g_rt.cam_y.store(static_cast<float>(std::clamp(y, 0.4, 4.0)));
        const double z = JsonNumber(body, "z", 0.0, &found);
        if (found) g_rt.cam_z.store(static_cast<float>(std::clamp(z, -14.0, 14.0)));
        const double yaw = JsonNumber(body, "yaw", 0.0, &found);
        if (found) g_rt.cam_yaw.store(static_cast<float>(yaw * kPi / 180.0));
        const double pitch = JsonNumber(body, "pitch", 0.0, &found);
        if (found) {
            g_rt.cam_pitch.store(static_cast<float>(std::clamp(pitch, -80.0, 80.0) * kPi / 180.0));
        }
        g_rt.texture_dirty.store(true);
        return JsonReply(200, "{\"ok\":true}");
    }
    if (path == "/pose") {
        const std::string device = JsonString(body, "device", "right");
        const bool reset = JsonBool(body, "reset", false);
        if (device == "hmd") {
            if (reset) {
                g_rt.cam_x.store(0.0f);
                g_rt.cam_y.store(1.6f);
                g_rt.cam_z.store(0.0f);
                g_rt.cam_yaw.store(0.0f);
                g_rt.cam_pitch.store(0.0f);
            } else {
                bool found = false;
                const double x = JsonNumber(body, "x", 0.0, &found);
                if (found) g_rt.cam_x.store(static_cast<float>(x));
                const double y = JsonNumber(body, "y", 0.0, &found);
                if (found) g_rt.cam_y.store(static_cast<float>(y));
                const double z = JsonNumber(body, "z", 0.0, &found);
                if (found) g_rt.cam_z.store(static_cast<float>(z));
                const double yaw = JsonNumber(body, "yaw", 0.0, &found);
                if (found) g_rt.cam_yaw.store(static_cast<float>(yaw * kPi / 180.0));
                const double pitch = JsonNumber(body, "pitch", 0.0, &found);
                if (found) g_rt.cam_pitch.store(static_cast<float>(pitch * kPi / 180.0));
            }
            g_rt.texture_dirty.store(true);
            return JsonReply(200, "{\"ok\":true,\"device\":\"hmd\"}");
        }
        if (device != "left" && device != "right") {
            return JsonReply(400, "{\"ok\":false,\"error\":\"device must be left|right|hmd\"}");
        }
        std::lock_guard<std::mutex> lock(g_rt.mutex);
        auto& target = device == "left" ? g_rt.hand_left_override : g_rt.hand_right_override;
        if (reset) {
            target.enabled = false;
            return JsonReply(200, "{\"ok\":true,\"reset\":true}");
        }
        target.enabled = true;
        target.x = static_cast<float>(JsonNumber(body, "x", 0.0));
        target.y = static_cast<float>(JsonNumber(body, "y", 0.0));
        target.z = static_cast<float>(JsonNumber(body, "z", 0.0));
        target.yaw = static_cast<float>(JsonNumber(body, "yaw", 0.0));
        target.pitch = static_cast<float>(JsonNumber(body, "pitch", 0.0));
        target.roll = static_cast<float>(JsonNumber(body, "roll", 0.0));
        return JsonReply(200, "{\"ok\":true}");
    }
    if (path == "/key") {
        uint32_t handle = 0;
        {
            std::lock_guard<std::mutex> lock(g_rt.mutex);
            if (g_rt.keyboard_open) handle = g_rt.keyboard_overlay;
        }
        if (handle == 0) {
            if (!ResolveOverlayHandle(JsonString(body, "overlay"), handle)) {
                return JsonReply(404, "{\"ok\":false,\"error\":\"no overlay for keyboard\"}");
            }
        }
        const std::string text = JsonString(body, "text", "");
        std::string type = JsonString(body, "type", text.empty() ? "" : "text");
        if (type.empty()) return JsonReply(400, "{\"ok\":false,\"error\":\"text or type required\"}");
        if (type == "esc") {
            g_rt.key_esc_request.store(1);
            return JsonReply(200, "{\"ok\":true,\"type\":\"esc\"}");
        }
        if (type == "enter") {
            PushOverlayKeyboardEvent(handle, vr::VREvent_KeyboardDone, nullptr);
        } else if (type == "close") {
            PushOverlayKeyboardEvent(handle, vr::VREvent_KeyboardClosed, nullptr);
            std::lock_guard<std::mutex> lock(g_rt.mutex);
            g_rt.keyboard_open = false;
            g_rt.keyboard_overlay = 0;
        } else if (type == "backspace") {
            PushOverlayKeyboardEvent(handle, vr::VREvent_KeyboardCharInput, "\b");
            std::lock_guard<std::mutex> lock(g_rt.mutex);
            if (!g_rt.keyboard_text.empty()) {
                size_t cut = g_rt.keyboard_text.size() - 1;
                while (cut > 0 && (static_cast<unsigned char>(g_rt.keyboard_text[cut]) & 0xC0) == 0x80) --cut;
                g_rt.keyboard_text.erase(cut);
            }
        } else if (type == "text") {
            if (text.empty()) return JsonReply(400, "{\"ok\":false,\"error\":\"text required\"}");
            // 按码点切成符合 SteamVR 语义的 UTF-8 片段（每段最多 7 字节）
            size_t i = 0;
            while (i < text.size()) {
                const unsigned char lead = static_cast<unsigned char>(text[i]);
                size_t length = 1;
                if ((lead & 0xE0) == 0xC0) length = 2;
                else if ((lead & 0xF0) == 0xE0) length = 3;
                else if ((lead & 0xF8) == 0xF0) length = 4;
                length = std::min(length, text.size() - i);
                PushOverlayKeyboardEvent(handle, vr::VREvent_KeyboardCharInput, text.substr(i, length).c_str());
                i += length;
            }
            std::lock_guard<std::mutex> lock(g_rt.mutex);
            g_rt.keyboard_text += text;
        } else {
            return JsonReply(400, "{\"ok\":false,\"error\":\"type must be text|backspace|enter|close\"}");
        }
        char response[96] = {};
        snprintf(response, sizeof(response), "{\"ok\":true,\"overlay\":%u}", static_cast<unsigned>(handle));
        return JsonReply(200, response);
    }
    if (path == "/input/digital") {
        const std::string action = JsonString(body, "action", "");
        if (action.empty()) return JsonReply(400, "{\"ok\":false,\"error\":\"action required\"}");
        const bool state = JsonBool(body, "state", true);
        g_input_instance.SetDigitalAction(action, state);
        return JsonReply(200, "{\"ok\":true}");
    }
    if (path == "/input/analog") {
        const std::string action = JsonString(body, "action", "");
        if (action.empty()) return JsonReply(400, "{\"ok\":false,\"error\":\"action required\"}");
        g_input_instance.SetAnalogAction(action, static_cast<float>(JsonNumber(body, "x", 0.0)),
                                         static_cast<float>(JsonNumber(body, "y", 0.0)));
        return JsonReply(200, "{\"ok\":true}");
    }
    if (path == "/operate") {
        const std::string mode = JsonString(body, "mode", "toggle");
        int request = 1;
        if (mode == "enter") request = 2;
        else if (mode == "exit") request = 3;
        else if (mode != "toggle") return JsonReply(400, "{\"ok\":false,\"error\":\"mode must be toggle|enter|exit\"}");
        g_rt.operate_request.store(request);
        return JsonReply(200, "{\"ok\":true,\"mode\":\"" + mode + "\"}");
    }
    if (path == "/wheel") {
        // 轮盘输入注入：open/close/toggle/confirm(x)/cancel/select（按方向扇区选择）
        std::string action = JsonString(body, "action", "");
        if (action.empty()) action = JsonString(body, "mode", "toggle");
        int request = 0;
        bool key_down = g_rt.wheel_key_down.load();
        if (action == "open") {
            request = 1;
            key_down = true;
        } else if (action == "close") {
            request = 2;
            key_down = false;
        } else if (action == "toggle") {
            request = 3;
            key_down = !key_down;
        } else if (action == "confirm" || action == "x") {
            request = 4;
            key_down = false;
        } else if (action == "cancel" || action == "back") {
            request = 5;
            key_down = false;
        } else if (action == "select") {
            static const char* kSectors[8] = {"right", "down_right", "down", "down_left",
                                              "left",  "up_left",    "up",   "up_right"};
            const std::string sector = JsonString(body, "sector", "right");
            int index = -1;
            for (int i = 0; i < 8; ++i) {
                if (sector == kSectors[i]) {
                    index = i;
                    break;
                }
            }
            if (index < 0) {
                return JsonReply(400, "{\"ok\":false,\"error\":\"sector must be right|down_right|down|down_left|left|up_left|up|up_right\"}");
            }
            request = 6 + index;
            key_down = false;
        } else {
            return JsonReply(400, "{\"ok\":false,\"error\":\"action must be open|close|toggle|confirm|x|cancel|back|select\"}");
        }
        g_rt.wheel_key_down.store(key_down);
        g_rt.wheel_request.store(request);
        char response[128] = {};
        snprintf(response, sizeof(response), "{\"ok\":true,\"action\":\"%s\",\"request\":%d}", action.c_str(), request);
        return JsonReply(200, response);
    }
    if (path == "/view") {
        // 预览渲染模式：{"stereo":true|false} 或 {"toggle":true}
        bool stereo = g_rt.preview_stereo.load();
        bool found = false;
        stereo = JsonBool(body, "stereo", stereo, &found);
        if (JsonBool(body, "toggle", false)) stereo = !g_rt.preview_stereo.load();
        g_rt.preview_stereo.store(stereo);
        g_rt.texture_dirty.store(true);
        char response[96] = {};
        snprintf(response, sizeof(response), "{\"ok\":true,\"stereo\":%s}", stereo ? "true" : "false");
        return JsonReply(200, response);
    }
    if (path == "/reset") {
        g_rt.cam_x.store(0.0f);
        g_rt.cam_y.store(1.6f);
        g_rt.cam_z.store(0.0f);
        g_rt.cam_yaw.store(0.0f);
        g_rt.cam_pitch.store(0.0f);
        g_rt.preview_stereo.store(false);
        {
            std::lock_guard<std::mutex> lock(g_rt.mutex);
            g_rt.hand_left_override.enabled = false;
            g_rt.hand_right_override.enabled = false;
        }
        g_input_instance.ResetInjected();
        g_rt.operate_request.store(0);
        g_rt.wheel_request.store(0);
        g_rt.key_esc_request.store(0);
        g_rt.wheel_key_down.store(false);
        g_rt.texture_dirty.store(true);
        return JsonReply(200, "{\"ok\":true}");
    }
    return JsonReply(404, "{\"ok\":false,\"error\":\"unknown endpoint\"}");
}

std::string ResponseStatusText(int status) {
    switch (status) {
        case 200: return "OK";
        case 400: return "Bad Request";
        case 404: return "Not Found";
        case 409: return "Conflict";
        default: return "OK";
    }
}

bool SendAll(SOCKET socket, const char* data, size_t length) {
    size_t sent = 0;
    while (sent < length) {
        const int n = send(socket, data + sent, static_cast<int>(std::min<size_t>(length - sent, 1 << 20)), 0);
        if (n <= 0) return false;
        sent += static_cast<size_t>(n);
    }
    return true;
}

void SendHttpReply(SOCKET client, const HttpReply& reply) {
    std::string head = "HTTP/1.1 " + std::to_string(reply.status) + " " + ResponseStatusText(reply.status) + "\r\n";
    head += "Content-Type: " + reply.content_type + "\r\n";
    head += "Content-Length: " + std::to_string(reply.body.size()) + "\r\n";
    head += "Connection: close\r\n";
    head += "Access-Control-Allow-Origin: *\r\n\r\n";
    SendAll(client, head.data(), head.size());
    if (!reply.body.empty()) SendAll(client, reply.body.data(), reply.body.size());
}

void HandleHttpClient(SOCKET client) {
    DWORD timeout_ms = 1500;
    setsockopt(client, SOL_SOCKET, SO_RCVTIMEO, reinterpret_cast<const char*>(&timeout_ms), sizeof(timeout_ms));
    setsockopt(client, SOL_SOCKET, SO_SNDTIMEO, reinterpret_cast<const char*>(&timeout_ms), sizeof(timeout_ms));
    std::string request;
    char chunk[4096];
    size_t header_end = std::string::npos;
    while (request.size() < (1u << 20)) {
        const int n = recv(client, chunk, sizeof(chunk), 0);
        if (n <= 0) break;
        request.append(chunk, static_cast<size_t>(n));
        header_end = request.find("\r\n\r\n");
        if (header_end != std::string::npos) break;
    }
    if (header_end == std::string::npos) return;
    const size_t line_end = request.find("\r\n");
    if (line_end == std::string::npos) return;
    const std::string request_line = request.substr(0, line_end);
    const size_t first_space = request_line.find(' ');
    const size_t second_space = request_line.find(' ', first_space == std::string::npos ? 0 : first_space + 1);
    if (first_space == std::string::npos || second_space == std::string::npos) return;
    const std::string method = request_line.substr(0, first_space);
    std::string path = request_line.substr(first_space + 1, second_space - first_space - 1);
    const size_t query = path.find('?');
    if (query != std::string::npos) path = path.substr(0, query);

    size_t content_length = 0;
    const std::string headers = request.substr(0, header_end);
    const std::string length_key = "content-length:";
    size_t search = 0;
    while (true) {
        const size_t pos = headers.find('\n', search);
        if (pos == std::string::npos) break;
        std::string line = headers.substr(search, pos - search);
        search = pos + 1;
        std::transform(line.begin(), line.end(), line.begin(),
                       [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
        if (line.rfind(length_key, 0) == 0) {
            content_length = static_cast<size_t>(std::strtoul(line.c_str() + length_key.size(), nullptr, 10));
            break;
        }
    }
    std::string body = request.substr(header_end + 4);
    while (body.size() < content_length && body.size() < (1u << 20)) {
        const int n = recv(client, chunk, sizeof(chunk), 0);
        if (n <= 0) break;
        body.append(chunk, static_cast<size_t>(n));
    }

    HttpReply reply;
    if (method == "GET" && path == "/state") {
        reply = JsonReply(200, BuildStateJson());
    } else if (method == "GET" && path == "/screenshot") {
        std::vector<uint8_t> frame;
        int width = 0;
        int height = 0;
        {
            std::lock_guard<std::mutex> lock(g_frame_mutex);
            frame = g_last_frame_bgra;
            width = g_last_frame_width;
            height = g_last_frame_height;
        }
        if (frame.empty() || width <= 0 || height <= 0) {
            reply = JsonReply(404, "{\"ok\":false,\"error\":\"no frame rendered yet\"}");
        } else {
            reply.status = 200;
            reply.content_type = "image/png";
            reply.body = EncodePngFromBgra(frame, width, height);
        }
    } else if (method == "POST") {
        reply = HandleHttpCommand(path, body);
    } else if (method == "GET" && path == "/") {
        reply = JsonReply(
            200,
            "{\"service\":\"keel-xr ovr-mock\",\"endpoints\":[\"GET /state\",\"GET /screenshot\","
            "\"POST /mouse\",\"POST /key\",\"POST /overlay\",\"POST /view\",\"POST /camera\",\"POST /pose\","
            "\"POST /input/digital\",\"POST /input/analog\",\"POST /reset\",\"POST /operate\",\"POST /wheel\"]}");
    } else {
        reply = JsonReply(404, "{\"ok\":false,\"error\":\"not found\"}");
    }
    SendHttpReply(client, reply);
}

std::atomic<bool> g_http_running{false};
std::thread g_http_thread;
SOCKET g_http_listen = INVALID_SOCKET;
int g_http_port = 0;

void WriteHttpPortFile(int port) {
    wchar_t temp[MAX_PATH] = {};
    GetTempPathW(MAX_PATH, temp);
    const std::wstring file_path = std::wstring(temp) + L"keel-xr-ovr-mock-http.txt";
    FILE* file = nullptr;
    if (_wfopen_s(&file, file_path.c_str(), L"wb") == 0 && file != nullptr) {
        std::fprintf(file, "http://127.0.0.1:%d\n", port);
        std::fclose(file);
    }
}

void DeleteHttpPortFile() {
    wchar_t temp[MAX_PATH] = {};
    GetTempPathW(MAX_PATH, temp);
    const std::wstring file_path = std::wstring(temp) + L"keel-xr-ovr-mock-http.txt";
    DeleteFileW(file_path.c_str());
}

void HttpServerThreadMain() {
    WSADATA wsa = {};
    if (WSAStartup(MAKEWORD(2, 2), &wsa) != 0) return;
    while (g_http_running.load()) {
        fd_set read_set;
        FD_ZERO(&read_set);
        FD_SET(g_http_listen, &read_set);
        timeval tv = {0, 200000};
        if (select(0, &read_set, nullptr, nullptr, &tv) <= 0) continue;
        const SOCKET client = accept(g_http_listen, nullptr, nullptr);
        if (client == INVALID_SOCKET) continue;
        HandleHttpClient(client);
        closesocket(client);
    }
    if (g_http_listen != INVALID_SOCKET) closesocket(g_http_listen);
    g_http_listen = INVALID_SOCKET;
    WSACleanup();
}

void StartHttpServer() {
    if (g_http_thread.joinable()) return;
    int port = 17171;
    if (const char* env = std::getenv("OVR_MOCK_HTTP_PORT")) {
        const int parsed = std::atoi(env);
        if (parsed == 0) return;
        if (parsed > 0) port = parsed;
    }
    WSADATA wsa = {};
    if (WSAStartup(MAKEWORD(2, 2), &wsa) != 0) return;
    SOCKET listen_socket = INVALID_SOCKET;
    int bound_port = 0;
    for (int attempt = 0; attempt < 10; ++attempt) {
        const int candidate = port + attempt;
        SOCKET sock = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
        if (sock == INVALID_SOCKET) continue;
        sockaddr_in addr = {};
        addr.sin_family = AF_INET;
        addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        addr.sin_port = htons(static_cast<u_short>(candidate));
        if (bind(sock, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) == 0 && listen(sock, 8) == 0) {
            listen_socket = sock;
            bound_port = candidate;
            break;
        }
        closesocket(sock);
    }
    if (listen_socket == INVALID_SOCKET) return;
    g_http_listen = listen_socket;
    g_http_port = bound_port;
    g_http_running.store(true);
    WriteHttpPortFile(bound_port);
    g_http_thread = std::thread(HttpServerThreadMain);
}

void StopHttpServer() {
    if (!g_http_thread.joinable()) return;
    g_http_running.store(false);
    g_http_thread.join();
    DeleteHttpPortFile();
}

}  // namespace

extern "C" {

VR_INTERFACE bool VR_CALLTYPE VR_IsHmdPresent() { return true; }
VR_INTERFACE bool VR_CALLTYPE VR_IsRuntimeInstalled() { return true; }

VR_INTERFACE bool VR_CALLTYPE VR_GetRuntimePath(char* buffer, uint32_t buffer_size, uint32_t* required_size) {
    const char* path = "ovr-mock";
    if (required_size != nullptr) *required_size = static_cast<uint32_t>(strlen(path) + 1);
    if (buffer != nullptr && buffer_size > 0) {
        strncpy(buffer, path, buffer_size - 1);
        buffer[buffer_size - 1] = '\0';
    }
    return true;
}

VR_INTERFACE uint32_t VR_CALLTYPE VR_InitInternal2(vr::EVRInitError* error, vr::EVRApplicationType, const char*) {
    if (error != nullptr) *error = vr::VRInitError_None;
    if (!g_rt.vr_started) {
        g_rt.vr_started = true;
        StartPreviewWindow();
        StartHttpServer();
    }
    return 1;
}

VR_INTERFACE uint32_t VR_CALLTYPE VR_GetInitToken() { return g_rt.vr_started ? 1u : 0u; }

VR_INTERFACE void VR_CALLTYPE VR_ShutdownInternal() {
    if (g_rt.vr_started) {
        g_rt.vr_started = false;
        StopHttpServer();
        StopPreviewWindow();
    }
}

VR_INTERFACE void* VR_CALLTYPE VR_GetGenericInterface(const char* version, vr::EVRInitError* error) {
    if (error != nullptr) *error = vr::VRInitError_None;
    if (version == nullptr) {
        if (error != nullptr) *error = vr::VRInitError_Init_InterfaceNotFound;
        return nullptr;
    }
    if (strcmp(version, vr::IVRSystem_Version) == 0) return &g_system_instance;
    if (strcmp(version, vr::IVROverlay_Version) == 0) return &g_overlay_instance;
    if (strcmp(version, vr::IVRInput_Version) == 0) return &g_input_instance;
    if (error != nullptr) *error = vr::VRInitError_Init_InterfaceNotFound;
    return nullptr;
}

VR_INTERFACE const char* VR_CALLTYPE VR_GetVRInitErrorAsSymbol(vr::EVRInitError error) {
    return error == vr::VRInitError_None ? "VRInitError_None" : "VRInitError_Unknown";
}

VR_INTERFACE const char* VR_CALLTYPE VR_GetVRInitErrorAsEnglishDescription(vr::EVRInitError error) {
    return error == vr::VRInitError_None ? "No error" : "Mock OpenVR runtime error";
}

/* 供 keel_xr_openvr 窗口宿主通过 GetProcAddress 轮询的操作模式注入请求（仅测试引擎提供）。 */
__declspec(dllexport) int32_t keel_xr_mock_take_operate_request(void) {
    return g_rt.operate_request.exchange(0);
}

/* 供 keel_xr_openvr 轮盘输入泵轮询的轮盘键/X 键/扇区选择注入请求（仅测试引擎提供）。 */
__declspec(dllexport) int32_t keel_xr_mock_take_wheel_request(void) {
    return g_rt.wheel_request.exchange(0);
}

/* 供 keel_xr_openvr 轮询 Esc 注入请求（设置对话框关闭；仅测试引擎提供）。 */
__declspec(dllexport) int32_t keel_xr_mock_take_key_esc_request(void) {
    return g_rt.key_esc_request.exchange(0);
}

}  // extern "C"
