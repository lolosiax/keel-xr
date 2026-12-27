// keel-xr-openvr C ABI 门面：会话生命周期、原生上下文、Dashboard 请求与触觉。
#include "keel_xr_openvr.h"

#include "openvr_loader.h"

#include <algorithm>
#include <chrono>
#include <cstring>
#include <mutex>
#include <string>

#include <openvr.h>

namespace {

struct SessionState {
    std::mutex mutex;
    bool running = false;
    uint32_t generation = 0;
    keel_xr::OpenVrLibrary library;
    keel_xr_native_context context = {};
    std::string last_error;
};

SessionState& State() {
    static SessionState state;
    return state;
}

void SetError(SessionState& state, const std::string& message) {
    std::lock_guard<std::mutex> lock(state.mutex);
    state.last_error = message;
}

std::string CopyField(const char* value, size_t capacity) {
    if (value == nullptr || capacity == 0) return {};
    const size_t length = strnlen(value, capacity);
    return std::string(value, length);
}

}  // namespace

extern "C" {

int32_t keel_xr_session_start(const keel_xr_session_config* config) {
    SessionState& state = State();
    std::lock_guard<std::mutex> lock(state.mutex);
    if (state.running) {
        state.last_error = "OpenVR 会话已在运行";
        return KEEL_XR_E_ALREADY_RUNNING;
    }

    const keel_xr_session_config empty = {};
    const keel_xr_session_config* source = config != nullptr ? config : &empty;
    const std::string configured_dll = CopyField(source->openvr_dll, sizeof(source->openvr_dll));

    std::string error;
    if (!state.library.Load(configured_dll, error)) {
        state.last_error = error;
        return KEEL_XR_E_INIT;
    }
    if (!state.library.is_runtime_installed()) {
        state.last_error = "未检测到 OpenVR 运行时";
        state.library.Unload();
        return KEEL_XR_E_INIT;
    }
    if (!state.library.is_hmd_present()) {
        state.last_error = "未检测到 OpenVR 头显";
        state.library.Unload();
        return KEEL_XR_E_INIT;
    }

    vr::EVRInitError init_error = vr::VRInitError_None;
    const uint32_t init_token = state.library.init_internal2(&init_error, vr::VRApplication_Overlay, nullptr);
    if (init_error != vr::VRInitError_None) {
        state.last_error = "OpenVR 初始化失败：" + state.library.ErrorText(init_error);
        state.library.Unload();
        return KEEL_XR_E_INIT;
    }
    (void)init_token;

    vr::EVRInitError interface_error = vr::VRInitError_None;
    vr::IVROverlay* overlay =
        reinterpret_cast<vr::IVROverlay*>(state.library.get_generic_interface(vr::IVROverlay_Version, &interface_error));
    if (overlay == nullptr) {
        state.last_error = "无法获取 IVROverlay 接口：" + state.library.ErrorText(interface_error);
        state.library.shutdown_internal();
        state.library.Unload();
        return KEEL_XR_E_INIT;
    }
    vr::IVRSystem* system =
        reinterpret_cast<vr::IVRSystem*>(state.library.get_generic_interface(vr::IVRSystem_Version, &interface_error));
    if (system != nullptr) {
        system->SetSDKVersion(vr::k_nSteamVRVersionMajor, vr::k_nSteamVRVersionMinor, vr::k_nSteamVRVersionBuild);
    }
    vr::EVRInitError input_error = vr::VRInitError_None;
    vr::IVRInput* input =
        reinterpret_cast<vr::IVRInput*>(state.library.get_generic_interface(vr::IVRInput_Version, &input_error));

    state.context = {};
    state.context.abi_version = KEEL_XR_NATIVE_CONTEXT_VERSION;
    state.generation += 1;
    state.context.generation = state.generation;
    state.context.vr_system = system;
    state.context.vr_overlay = overlay;
    state.context.vr_input = input;
    state.running = true;
    state.last_error.clear();
    return KEEL_XR_OK;
}

int32_t keel_xr_session_stop(void) {
    SessionState& state = State();
    std::lock_guard<std::mutex> lock(state.mutex);
    if (!state.running) return KEEL_XR_OK;
    if (state.library.module != nullptr) {
        if (state.library.shutdown_internal != nullptr) state.library.shutdown_internal();
        state.library.Unload();
    }
    state.context = {};
    state.running = false;
    return KEEL_XR_OK;
}

int32_t keel_xr_session_is_running(void) {
    SessionState& state = State();
    std::lock_guard<std::mutex> lock(state.mutex);
    return state.running ? 1 : 0;
}

uint32_t keel_xr_session_generation(void) {
    SessionState& state = State();
    std::lock_guard<std::mutex> lock(state.mutex);
    return state.generation;
}

const char* keel_xr_last_error(void) {
    SessionState& state = State();
    std::lock_guard<std::mutex> lock(state.mutex);
    thread_local std::string buffer;
    buffer = state.last_error;
    return buffer.c_str();
}

int32_t keel_xr_get_native_context(keel_xr_native_context* out) {
    if (out == nullptr) return KEEL_XR_E_INVALID_ARG;
    SessionState& state = State();
    std::lock_guard<std::mutex> lock(state.mutex);
    if (!state.running) return KEEL_XR_E_NOT_RUNNING;
    *out = state.context;
    out->abi_version = KEEL_XR_NATIVE_CONTEXT_VERSION;
    return KEEL_XR_OK;
}

int32_t keel_xr_show_dashboard(const char* overlay_key) {
    if (overlay_key == nullptr || overlay_key[0] == '\0') return KEEL_XR_E_INVALID_ARG;
    SessionState& state = State();
    std::lock_guard<std::mutex> lock(state.mutex);
    if (!state.running) return KEEL_XR_E_NOT_RUNNING;
    auto* overlay = static_cast<vr::IVROverlay*>(state.context.vr_overlay);
    if (overlay == nullptr) return KEEL_XR_E_NOT_RUNNING;
    overlay->ShowDashboard(overlay_key);
    return KEEL_XR_OK;
}

int32_t keel_xr_haptic_pulse(int32_t hand, double duration_seconds) {
    SessionState& state = State();
    std::lock_guard<std::mutex> lock(state.mutex);
    if (!state.running) return KEEL_XR_E_NOT_RUNNING;
    auto* system = static_cast<vr::IVRSystem*>(state.context.vr_system);
    if (system == nullptr) return KEEL_XR_E_NOT_RUNNING;
    const vr::ETrackedControllerRole role =
        hand == 1 ? vr::TrackedControllerRole_RightHand : vr::TrackedControllerRole_LeftHand;
    const vr::TrackedDeviceIndex_t index = system->GetTrackedDeviceIndexForControllerRole(role);
    if (index == vr::k_unTrackedDeviceIndexInvalid || index >= vr::k_unMaxTrackedDeviceCount) {
        return KEEL_XR_E_NOT_FOUND;
    }
    const double clamped = duration_seconds <= 0.0 ? 0.002 : std::min(duration_seconds, 0.004);
    system->TriggerHapticPulse(index, 0, static_cast<unsigned short>(clamped * 1000000.0));
    return KEEL_XR_OK;
}

}  // extern "C"
