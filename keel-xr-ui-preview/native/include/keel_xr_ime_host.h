/*
 * keel-xr IME 演示用 Windows IMM32 隐藏宿主窗口 C ABI。
 *
 * 隐藏窗口位于屏幕外，由它接管系统键盘焦点，把系统输入法的预编辑串、候选列表与提交文本
 * 以二进制事件返回给上层（JVM 演示或后续 K/N 插件）；候选条/虚拟键盘由 UI 自己绘制。
 *
 * 说明：IMM32 在搜狗拼音等 TSF 兼容层 IME 下只暴露当前页候选列表，不提供
 * WM_IME_COMPOSITION 预编辑串；候选选择通过 keel_xr_ime_select_candidate 回送数字键给 IME，
 * 更多候选通过 keel_xr_ime_prefetch_candidates 发送 PageDown/PageUp 逐页收集并翻回原页。
 */
#ifndef KEEL_XR_IME_HOST_H
#define KEEL_XR_IME_HOST_H

#include <stdint.h>

#if defined(_WIN32)
#  if defined(KEEL_XR_IME_HOST_BUILD)
#    define KEEL_XR_IME_HOST_API __declspec(dllexport)
#  else
#    define KEEL_XR_IME_HOST_API __declspec(dllimport)
#  endif
#else
#  define KEEL_XR_IME_HOST_API
#endif

#ifdef __cplusplus
extern "C" {
#endif

#define KEEL_XR_IME_HOST_ABI_VERSION 1

#define KEEL_XR_IME_OK 0
#define KEEL_XR_IME_E_INVALID_ARG (-1)
#define KEEL_XR_IME_E_FAILED (-2)
#define KEEL_XR_IME_E_NOT_RUNNING (-3)
#define KEEL_XR_IME_E_STATE (-4)

#define KEEL_XR_IME_TEXT_BUFFER_BYTES 8192

#define KEEL_XR_IME_EVENT_TEXT 1
#define KEEL_XR_IME_EVENT_COMPOSITION 2
#define KEEL_XR_IME_EVENT_CANDIDATES 3
#define KEEL_XR_IME_EVENT_KEY 4
#define KEEL_XR_IME_EVENT_STATUS 5

#define KEEL_XR_IME_STATUS_CHINESE 1u
#define KEEL_XR_IME_STATUS_COMPOSING 2u
#define KEEL_XR_IME_STATUS_FOCUSED 4u

typedef struct keel_xr_ime_event {
    uint32_t type;
    int32_t index;      /* COMPOSITION：组合内光标；CANDIDATES：默认选中项；KEY：虚拟键码；STATUS：状态位 */
    int32_t count;      /* CANDIDATES：候选数量 */
    int32_t composing;  /* COMPOSITION/KEY：是否处于组合态 */
    uint32_t codepoint; /* 保留 */
    uint32_t reserved;
    char text_utf8[KEEL_XR_IME_TEXT_BUFFER_BYTES]; /* TEXT/COMPOSITION: UTF-8；CANDIDATES：NUL 分隔 UTF-8 */
} keel_xr_ime_event;

KEEL_XR_IME_HOST_API uint32_t keel_xr_ime_abi_version(void);
KEEL_XR_IME_HOST_API int32_t keel_xr_ime_start(void);
KEEL_XR_IME_HOST_API int32_t keel_xr_ime_stop(void);
/* 让隐藏宿主窗口接管前台与系统 IME 焦点；返回是否成功。 */
KEEL_XR_IME_HOST_API int32_t keel_xr_ime_focus(void);
/* 取消未完成组合并归还先前前台窗口。 */
KEEL_XR_IME_HOST_API int32_t keel_xr_ime_blur(void);
/* 取消当前系统输入法组合（UI 选中候选后自行提交文本前调用）。 */
KEEL_XR_IME_HOST_API int32_t keel_xr_ime_cancel_composition(void);
/* 让系统 IME 选择并提交候选：未预取时为当前页 0..8；预取后为跨页扁平序号。 */
KEEL_XR_IME_HOST_API int32_t keel_xr_ime_select_candidate(int32_t index);
/* 向 IME 发送 PageDown/PageUp 预取候选页并翻回原页，结果通过单条 CANDIDATES 事件扁平回传。 */
KEEL_XR_IME_HOST_API int32_t keel_xr_ime_prefetch_candidates(int32_t max_pages);
/* 向隐藏宿主注入一个虚拟键（虚拟键盘字母键交给系统输入法组合）。 */
KEEL_XR_IME_HOST_API int32_t keel_xr_ime_inject_key(uint32_t vk);
/* 轮询事件：1 有事件、0 无事件、负数错误。 */
KEEL_XR_IME_HOST_API int32_t keel_xr_ime_poll_event(keel_xr_ime_event* out);
/* 当前系统输入法是否处于中文/本地转换模式。 */
KEEL_XR_IME_HOST_API int32_t keel_xr_ime_is_chinese_mode(void);
/* 隐藏宿主当前是否持有前台焦点。 */
KEEL_XR_IME_HOST_API int32_t keel_xr_ime_is_focused(void);
KEEL_XR_IME_HOST_API const char* keel_xr_ime_last_error(void);

#ifdef __cplusplus
}
#endif

#endif /* KEEL_XR_IME_HOST_H */
