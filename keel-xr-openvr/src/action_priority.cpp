#include "action_priority.h"

#include <vector>

namespace keel_xr {

KEEL_XR_CPP_API bool SubmitHandActionStates(vr::IVRInput* input,
                                            const HandActionBinding* bindings,
                                            size_t count,
                                            const bool* active,
                                            vr::VRActionSetHandle_t pose_action_set) {
    if (input == nullptr || bindings == nullptr || count == 0 || active == nullptr) return false;

    std::vector<vr::VRActiveActionSet_t> sets;
    sets.reserve(count + 1);
    if (pose_action_set != vr::k_ulInvalidActionSetHandle) {
        vr::VRActiveActionSet_t pose = {};
        pose.ulActionSet = pose_action_set;
        pose.ulRestrictedToDevice = vr::k_ulInvalidInputValueHandle;
        pose.ulSecondaryActionSet = vr::k_ulInvalidActionSetHandle;
        pose.nPriority = 0;
        sets.push_back(pose);
    }

    for (size_t i = 0; i < count; ++i) {
        const HandActionBinding& binding = bindings[i];
        if (binding.action_set == vr::k_ulInvalidActionSetHandle) continue;
        vr::VRActiveActionSet_t entry = {};
        entry.ulActionSet = binding.action_set;
        entry.ulSecondaryActionSet = vr::k_ulInvalidActionSetHandle;
        if (binding.device != vr::k_ulInvalidInputValueHandle) {
            // 按手限制 action set；只有正在使用该手 UI 时才把优先级提到 Overlay 全局最大，
            // 避免轮盘等 Overlay 交互被 VRChat 的同按键绑定抢走，也不长期吞掉其它按键。
            entry.ulRestrictedToDevice = binding.device;
            entry.nPriority = active[i] ? vr::k_nActionSetOverlayGlobalPriorityMax : 0;
        } else {
            entry.ulRestrictedToDevice = vr::k_ulInvalidInputValueHandle;
            entry.nPriority = 0;
        }
        sets.push_back(entry);
    }
    if (sets.empty()) return true;
    return input->UpdateActionState(sets.data(), sizeof(vr::VRActiveActionSet_t), static_cast<uint32_t>(sets.size())) ==
        vr::VRInputError_None;
}

KEEL_XR_CPP_API bool ReadHandDigitalAction(vr::IVRInput* input, const HandActionBinding& binding, bool* held, bool* active) {
    if (input == nullptr || binding.digital_action == vr::k_ulInvalidActionHandle) return false;
    vr::InputDigitalActionData_t data = {};
    const vr::EVRInputError error =
        input->GetDigitalActionData(binding.digital_action, &data, sizeof(data), binding.device);
    if (error != vr::VRInputError_None) return false;
    if (active != nullptr) *active = data.bActive;
    if (held != nullptr) *held = data.bActive && data.bState;
    return true;
}

}  // namespace keel_xr
