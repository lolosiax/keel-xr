/*
 * keel-xr 桌面窗口运行时 C ABI：独立 Win32 窗口 + Direct2D/DirectWrite 执行 KXDL DisplayList，
 * 向插件暴露帧提交、输入事件、剪贴板与打开外部链接能力。
 *
 * 线程：窗口、消息循环与 D2D 渲染在独立 Win32 消息线程；除 poll/copy 外其余接口可从任意线程调用。
 * 关闭窗口（WM_CLOSE）只隐藏窗口并产生 CLOSE 事件，不退出宿主进程。
 */
#ifndef KEEL_XR_DESKTOP_H
#define KEEL_XR_DESKTOP_H

#include <stdint.h>

#if defined(_WIN32)
#  if defined(KEEL_XR_DESKTOP_BUILD)
#    define KEEL_XR_DESKTOP_API __declspec(dllexport)
#  else
#    define KEEL_XR_DESKTOP_API __declspec(dllimport)
#  endif
#else
#  define KEEL_XR_DESKTOP_API
#endif

#ifdef __cplusplus
extern "C" {
#endif

#define KEEL_XR_DESKTOP_ABI_VERSION 1

#define KEEL_XR_DESKTOP_OK 0
#define KEEL_XR_DESKTOP_E_INVALID_ARG (-1)
#define KEEL_XR_DESKTOP_E_NOT_RUNNING (-2)
#define KEEL_XR_DESKTOP_E_WINDOW (-3)
#define KEEL_XR_DESKTOP_E_BUFFER_TOO_SMALL (-4)
#define KEEL_XR_DESKTOP_E_FAILED (-5)
#define KEEL_XR_DESKTOP_E_STATE (-6)

/* 事件类型（与 DesktopInputType 映射；FOCUS/BLUR 为桌面窗口焦点变化） */
#define KEEL_XR_DESKTOP_EVENT_POINTER_MOVE 1
#define KEEL_XR_DESKTOP_EVENT_POINTER_DOWN 2
#define KEEL_XR_DESKTOP_EVENT_POINTER_UP 3
#define KEEL_XR_DESKTOP_EVENT_WHEEL 4
#define KEEL_XR_DESKTOP_EVENT_KEY_CHAR 5
#define KEEL_XR_DESKTOP_EVENT_KEY_BACKSPACE 6
#define KEEL_XR_DESKTOP_EVENT_KEY_ENTER 7
#define KEEL_XR_DESKTOP_EVENT_KEY_ESC 8
#define KEEL_XR_DESKTOP_EVENT_RESIZE 9
#define KEEL_XR_DESKTOP_EVENT_FILE_DROP 10
#define KEEL_XR_DESKTOP_EVENT_CLOSE 11
#define KEEL_XR_DESKTOP_EVENT_FOCUS 12
#define KEEL_XR_DESKTOP_EVENT_BLUR 13
#define KEEL_XR_DESKTOP_EVENT_KEY_DELETE 14
#define KEEL_XR_DESKTOP_EVENT_KEY_LEFT 15
#define KEEL_XR_DESKTOP_EVENT_KEY_RIGHT 16
#define KEEL_XR_DESKTOP_EVENT_KEY_UP 17
#define KEEL_XR_DESKTOP_EVENT_KEY_DOWN 18
#define KEEL_XR_DESKTOP_EVENT_KEY_HOME 19
#define KEEL_XR_DESKTOP_EVENT_KEY_END 20

/* FILE_DROP 路径列表缓冲：UTF-8，多个路径以 NUL 分隔，files_length 含末尾 NUL */
#define KEEL_XR_DESKTOP_FILES_BUFFER_BYTES 4096

typedef struct keel_xr_desktop_config {
    uint32_t abi_version;
    uint32_t width_dp;  /* 客户区逻辑宽（dp）；0 使用默认 1280 */
    uint32_t height_dp; /* 客户区逻辑高（dp）；0 使用默认 800 */
    char title[256];    /* UTF-8 窗口标题；空串使用默认 Keel */
} keel_xr_desktop_config;

typedef struct keel_xr_desktop_event {
    uint32_t type;
    float x;   /* 指针/滚轮事件：客户区 0..1 归一化坐标，左上为原点 */
    float y;
    int32_t button;       /* 0 左键 / 1 右键 / 2 中键 */
    float wheel;          /* 滚轮增量（每格 1.0，正数向下滚动，与 keel-xr 输入约定一致） */
    uint32_t codepoint;   /* KEY_CHAR 的 Unicode 码点 */
    float width_dp;       /* RESIZE：客户区逻辑宽 */
    float height_dp;      /* RESIZE：客户区逻辑高 */
    uint32_t file_count;  /* FILE_DROP：路径数量 */
    uint32_t files_length;/* FILE_DROP：files_utf8 有效字节数（含每个路径末尾 NUL） */
    char files_utf8[KEEL_XR_DESKTOP_FILES_BUFFER_BYTES];
} keel_xr_desktop_event;

KEEL_XR_DESKTOP_API uint32_t keel_xr_desktop_abi_version(void);

/* 创建窗口并启动消息线程（初始显示）；重复调用返回 E_STATE。 */
KEEL_XR_DESKTOP_API int32_t keel_xr_desktop_start(const keel_xr_desktop_config* config);
/* 停止消息线程并销毁窗口（幂等）。 */
KEEL_XR_DESKTOP_API int32_t keel_xr_desktop_stop(void);
/* 销毁窗口并停止（与 stop 等价；用于显式关闭窗口）。 */
KEEL_XR_DESKTOP_API int32_t keel_xr_desktop_destroy(void);
KEEL_XR_DESKTOP_API int32_t keel_xr_desktop_is_running(void);

KEEL_XR_DESKTOP_API int32_t keel_xr_desktop_show(void);
KEEL_XR_DESKTOP_API int32_t keel_xr_desktop_hide(void);
KEEL_XR_DESKTOP_API int32_t keel_xr_desktop_set_title(const char* title_utf8);
KEEL_XR_DESKTOP_API int32_t keel_xr_desktop_set_size(uint32_t width_dp, uint32_t height_dp);

/* 提交一帧 DisplayList（KXDL）；revision 用于去重，较旧或重复帧被忽略。 */
KEEL_XR_DESKTOP_API int32_t keel_xr_desktop_submit_frame(const uint8_t* data, uint32_t length, uint32_t revision);
/* 读取当前客户区逻辑尺寸（dp）。 */
KEEL_XR_DESKTOP_API int32_t keel_xr_desktop_get_size(float* out_width_dp, float* out_height_dp);
/* 轮询一个事件：返回 1 表示已填充 [out]，0 表示队列为空，负数表示错误。 */
KEEL_XR_DESKTOP_API int32_t keel_xr_desktop_poll_event(keel_xr_desktop_event* out);

/*
 * 剪贴板（UTF-8）：buffer 为 NULL 或容量不足时返回 E_BUFFER_TOO_SMALL，
 * 并把所需字节数（含末尾 NUL）写入 out_required（可为 NULL）。
 */
KEEL_XR_DESKTOP_API int32_t keel_xr_desktop_clipboard_get(char* buffer, uint32_t capacity,
                                                          uint32_t* out_required);
KEEL_XR_DESKTOP_API int32_t keel_xr_desktop_clipboard_set(const char* text_utf8);
/* 打开外部链接（仅允许 http:// 与 https://）。 */
KEEL_XR_DESKTOP_API int32_t keel_xr_desktop_open_url(const char* url_utf8);

KEEL_XR_DESKTOP_API const char* keel_xr_desktop_last_error(void);

#ifdef __cplusplus
}
#endif

#endif /* KEEL_XR_DESKTOP_H */
