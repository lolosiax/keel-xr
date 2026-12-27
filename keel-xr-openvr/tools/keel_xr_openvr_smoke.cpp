// keel-xr-openvr 冒烟：用 mock openvr_api.dll 验证动态加载、会话、接口上下文、
// ShowDashboard、按手 action 提交/读取与触觉调用。
#include "action_priority.h"
#include "keel_xr_openvr.h"

#include <openvr.h>

#include <cstdio>
#include <cstring>

namespace {

int Fail(const char* what, int rc) {
    std::fprintf(stderr, "smoke FAIL: %s (rc=%d, last_error=%s)\n", what, rc, keel_xr_last_error());
    return 1;
}

}  // namespace

int main(int argc, char** argv) {
    const char* dll_path = nullptr;
    for (int i = 1; i + 1 < argc; ++i) {
        if (std::strcmp(argv[i], "--openvr-dll") == 0) dll_path = argv[i + 1];
    }
    if (dll_path == nullptr || dll_path[0] == '\0') {
        std::fprintf(stderr, "usage: keel_xr_openvr_smoke --openvr-dll <path>\n");
        return 2;
    }

    keel_xr_session_config config = {};
    std::snprintf(config.openvr_dll, sizeof(config.openvr_dll), "%s", dll_path);
    int rc = keel_xr_session_start(&config);
    if (rc != KEEL_XR_OK) return Fail("session_start", rc);
    if (keel_xr_session_is_running() != 1) return Fail("session_is_running", 0);

    keel_xr_native_context context = {};
    rc = keel_xr_get_native_context(&context);
    if (rc != KEEL_XR_OK) return Fail("native_context", rc);
    if (context.abi_version != KEEL_XR_NATIVE_CONTEXT_VERSION || context.generation == 0 ||
        context.vr_system == nullptr || context.vr_overlay == nullptr) {
        std::fprintf(stderr, "smoke FAIL: native context incomplete\n");
        return 1;
    }

    auto* overlay = static_cast<vr::IVROverlay*>(context.vr_overlay);
    vr::VROverlayHandle_t overlay_handle = vr::k_ulOverlayHandleInvalid;
    if (overlay->CreateOverlay("keel-xr.smoke", "Keel XR Smoke", &overlay_handle) != vr::VROverlayError_None ||
        overlay_handle == vr::k_ulOverlayHandleInvalid) {
        std::fprintf(stderr, "smoke FAIL: CreateOverlay\n");
        return 1;
    }
    rc = keel_xr_show_dashboard("keel-xr.smoke");
    if (rc != KEEL_XR_OK) return Fail("show_dashboard", rc);

    if (context.vr_input != nullptr) {
        auto* input = static_cast<vr::IVRInput*>(context.vr_input);
        vr::VRActionSetHandle_t action_set = vr::k_ulInvalidActionSetHandle;
        vr::VRActionHandle_t action = vr::k_ulInvalidActionHandle;
        vr::VRInputValueHandle_t left = vr::k_ulInvalidInputValueHandle;
        vr::VRInputValueHandle_t right = vr::k_ulInvalidInputValueHandle;
        input->SetActionManifestPath("mock://keel-xr/actions.json");
        input->GetActionSetHandle("/actions/keelxr", &action_set);
        input->GetActionHandle("/actions/keelxr/in/primary", &action);
        input->GetInputSourceHandle("/user/hand/left", &left);
        input->GetInputSourceHandle("/user/hand/right", &right);
        if (action_set == vr::k_ulInvalidActionSetHandle || action == vr::k_ulInvalidActionHandle) {
            std::fprintf(stderr, "smoke FAIL: mock 未分配 action 句柄\n");
            return 1;
        }
        keel_xr::HandActionBinding hands[2] = {
            {action_set, action, left},
            {action_set, action, right},
        };
        const bool active[2] = {true, false};
        if (!keel_xr::SubmitHandActionStates(input, hands, 2, active)) {
            std::fprintf(stderr, "smoke FAIL: SubmitHandActionStates\n");
            return 1;
        }
        bool held = false;
        bool action_active = false;
        if (!keel_xr::ReadHandDigitalAction(input, hands[0], &held, &action_active)) {
            std::fprintf(stderr, "smoke FAIL: ReadHandDigitalAction\n");
            return 1;
        }
    }

    rc = keel_xr_haptic_pulse(0, 0.002);
    if (rc != KEEL_XR_OK && rc != KEEL_XR_E_NOT_FOUND) return Fail("haptic_pulse", rc);

    rc = keel_xr_session_stop();
    if (rc != KEEL_XR_OK) return Fail("session_stop", rc);
    std::printf("keel-xr-openvr smoke PASS\n");
    return 0;
}
