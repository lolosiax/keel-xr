/*
 * keel-xr 通用 UI 渲染 C ABI：接收 Kotlin 侧生成的 DisplayList 二进制，
 * 在 D3D11 + Direct2D + DirectWrite 上执行并提交为 OpenVR Overlay。
 *
 * 约定：OpenVR 会话由 keel_xr_session_start 先行建立；本模块不重复初始化 OpenVR。
 * 线程：start/stop/submit/poll/save 均可从任意线程调用，渲染与事件泵在引擎线程。
 */
#ifndef KEEL_XR_UI_H
#define KEEL_XR_UI_H

#include <stdint.h>

#if defined(_WIN32)
#  if defined(KEEL_XR_OPENVR_BUILD)
#    define KEEL_XR_UI_API __declspec(dllexport)
#  else
#    define KEEL_XR_UI_API __declspec(dllimport)
#  endif
#else
#  define KEEL_XR_UI_API
#endif

#ifdef __cplusplus
extern "C" {
#endif

#define KEEL_XR_UI_ABI_VERSION 1

#define KEEL_XR_UI_EVENT_POINTER_MOVE 1
#define KEEL_XR_UI_EVENT_POINTER_DOWN 2
#define KEEL_XR_UI_EVENT_POINTER_UP 3
#define KEEL_XR_UI_EVENT_WHEEL 4
#define KEEL_XR_UI_EVENT_KEY_CHAR 5
#define KEEL_XR_UI_EVENT_KEY_BACKSPACE 6
#define KEEL_XR_UI_EVENT_KEY_ENTER 7
#define KEEL_XR_UI_EVENT_KEY_CLOSE 8

typedef struct keel_xr_ui_config {
    uint32_t abi_version;
    uint32_t width_px;
    uint32_t height_px;
    float width_meters;
    /* 1 = Dashboard overlay（配合 ShowDashboard，SteamVR 中可在 Dashboard 内交互）；0 = HMD 跟随 overlay */
    uint32_t dashboard;
    /* 1 = 启动后自动 ShowDashboard / ShowOverlay */
    uint32_t auto_show;
    /* 普通 overlay 距离头显前方的米数（默认 1.2） */
    float hmd_distance_meters;
    char overlay_key[128];
    char overlay_title[128];
    /* 1 = 双目 SBS 平行渲染（纹理宽为 width_px 的两倍，左右眼各半）；0 = 单目 */
    uint32_t stereo;
    /*
     * 1 = 世界固定定位：创建普通 overlay 并用 Standing 空间绝对变换锁在场景中（不跟随头显），
     * 位置相对启动时 HMD 的水平朝向计算；此时忽略 dashboard 字段。
     * 0 = 按 dashboard 字段（Dashboard overlay 或 HMD 跟随）。
     */
    uint32_t world_anchor;
    /* 世界固定定位参数（米）：前方距离（默认 1.6）、向右偏移（默认 0）、离地高度（默认 1.15） */
    float anchor_distance_meters;
    float anchor_lateral_meters;
    float anchor_height_meters;
} keel_xr_ui_config;

typedef struct keel_xr_ui_event {
    uint32_t type;
    float x; /* 0..1 归一化，左上原点 */
    float y;
    int32_t button; /* 0 左键 / 1 右键 / 2 中键 */
    float wheel;    /* 滚轮增量，正数向下滚动 */
    uint32_t codepoint;
} keel_xr_ui_event;

KEEL_XR_UI_API int32_t keel_xr_ui_start(const keel_xr_ui_config* config);
KEEL_XR_UI_API int32_t keel_xr_ui_stop(void);
KEEL_XR_UI_API int32_t keel_xr_ui_is_running(void);
/* 提交一帧 DisplayList 二进制（KXDL）；revision 用于去重。 */
KEEL_XR_UI_API int32_t keel_xr_ui_submit(const uint8_t* data, uint32_t length, uint32_t revision);
KEEL_XR_UI_API int32_t keel_xr_ui_poll_event(keel_xr_ui_event* out);
KEEL_XR_UI_API int32_t keel_xr_ui_show_dashboard(void);
KEEL_XR_UI_API int32_t keel_xr_ui_set_visible(int32_t visible);
/* 显示（1）/隐藏（0）当前 Overlay 对应的系统虚拟键盘；键盘事件经 poll_event 返回。 */
KEEL_XR_UI_API int32_t keel_xr_ui_show_keyboard(int32_t show);
/* 运行时切换窗口模式：dashboard=1 为 Dashboard overlay，0 为 HMD 跟随 overlay；会重建 Overlay 句柄。 */
KEEL_XR_UI_API int32_t keel_xr_ui_set_overlay_mode(int32_t dashboard, float hmd_distance_meters);
/* 把当前纹理导出为 32 位 BMP（用于 mock/无头验证）。 */
KEEL_XR_UI_API int32_t keel_xr_ui_save_frame_bmp(const char* path_utf8);
KEEL_XR_UI_API const char* keel_xr_ui_last_error(void);

#ifdef __cplusplus
}
#endif

#endif /* KEEL_XR_UI_H */
