/*
 * keel-xr OpenVR 底层适配 C ABI。
 *
 * 当前只铺设最基础且与业务无关的能力：动态加载 openvr_api.dll、初始化 Overlay 会话、
 * 暴露原生接口上下文、ShowDashboard、触觉脉冲。面板/控件/DisplayList 渲染不在此层实现。
 *
 * 约定：不硬链接 Valve 运行库；`openvr_dll` 可指向真实 SteamVR 或开发用 mock 运行时。
 */
#ifndef KEEL_XR_OPENVR_H
#define KEEL_XR_OPENVR_H

#include <stdint.h>

#if defined(_WIN32)
#  if defined(KEEL_XR_OPENVR_BUILD)
#    define KEEL_XR_API __declspec(dllexport)
#  else
#    define KEEL_XR_API __declspec(dllimport)
#  endif
#else
#  define KEEL_XR_API
#endif

#ifdef __cplusplus
extern "C" {
#endif

#define KEEL_XR_OK 0
#define KEEL_XR_E_INVALID_ARG (-1)
#define KEEL_XR_E_NOT_RUNNING (-2)
#define KEEL_XR_E_ALREADY_RUNNING (-3)
#define KEEL_XR_E_NOT_IMPLEMENTED (-4)
#define KEEL_XR_E_INIT (-5)
#define KEEL_XR_E_IO (-6)
#define KEEL_XR_E_NOT_FOUND (-7)

#define KEEL_XR_NATIVE_CONTEXT_VERSION 1

typedef struct keel_xr_session_config {
    /* 手动指定 openvr_api.dll（UTF-8）；留空自动从 SteamVR 安装目录/环境查找。 */
    char openvr_dll[520];
} keel_xr_session_config;

typedef struct keel_xr_native_context {
    uint32_t abi_version;
    uint32_t generation;
    void* vr_system;   /* IVRSystem* */
    void* vr_overlay;  /* IVROverlay* */
    void* vr_input;    /* IVRInput*，可能为空 */
} keel_xr_native_context;

/* 启动/停止 OpenVR Overlay 会话；start 阻塞到初始化完成或失败。 */
KEEL_XR_API int32_t keel_xr_session_start(const keel_xr_session_config* config);
KEEL_XR_API int32_t keel_xr_session_stop(void);
KEEL_XR_API int32_t keel_xr_session_is_running(void);
KEEL_XR_API uint32_t keel_xr_session_generation(void);
KEEL_XR_API const char* keel_xr_last_error(void);

/* 读取当前会话原始接口指针；调用方每次使用前校验 abi_version 与 generation。 */
KEEL_XR_API int32_t keel_xr_get_native_context(keel_xr_native_context* out);

/* 请求 SteamVR Dashboard 显示指定 overlay key（任意线程可调）。 */
KEEL_XR_API int32_t keel_xr_show_dashboard(const char* overlay_key);

/* 触觉脉冲：hand = 0 左手 / 1 右手；duration_seconds 夹紧到 2ms~4ms。 */
KEEL_XR_API int32_t keel_xr_haptic_pulse(int32_t hand, double duration_seconds);

#ifdef __cplusplus
}
#endif

#endif /* KEEL_XR_OPENVR_H */
