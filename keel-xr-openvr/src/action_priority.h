// 按手限制的 OpenVR Action Set 提交与数字动作读取。
// 设计来源：EasyVRUI 的 UpdateActionState 行为；OpenVR/SteamVR 是首个运行时实现，
// 其它 runtime 只需提供等价能力，不改变上层 UI 语义。
#pragma once

#include <openvr.h>

#include <cstddef>

#if defined(_WIN32)
#  if defined(KEEL_XR_OPENVR_BUILD)
#    define KEEL_XR_CPP_API __declspec(dllexport)
#  else
#    define KEEL_XR_CPP_API __declspec(dllimport)
#  endif
#else
#  define KEEL_XR_CPP_API
#endif

namespace keel_xr {

struct HandActionBinding {
    vr::VRActionSetHandle_t action_set = vr::k_ulInvalidActionSetHandle;
    vr::VRActionHandle_t digital_action = vr::k_ulInvalidActionHandle;
    vr::VRInputValueHandle_t device = vr::k_ulInvalidInputValueHandle;
};

/*
 * 提交可选的无限制 pose action set（优先级 0）与每只手一条受限 action set：
 * - device 有效时：ulRestrictedToDevice = device，active[i] 为真时 nPriority 提到
 *   k_nActionSetOverlayGlobalPriorityMax，否则为 0；
 * - device 无效时退回无限制、优先级 0（仅用于 mock/旧运行时）。
 * 返回 UpdateActionState 是否成功。
 */
KEEL_XR_CPP_API bool SubmitHandActionStates(vr::IVRInput* input,
                                            const HandActionBinding* bindings,
                                            std::size_t count,
                                            const bool* active,
                                            vr::VRActionSetHandle_t pose_action_set = vr::k_ulInvalidActionSetHandle);

/* 读取某只手的数字动作状态；held = bActive && bState。 */
KEEL_XR_CPP_API bool ReadHandDigitalAction(vr::IVRInput* input, const HandActionBinding& binding, bool* held, bool* active);

}  // namespace keel_xr
