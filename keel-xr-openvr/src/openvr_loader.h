// 动态加载 openvr_api.dll 的通用封装（不硬链接 Valve 运行库）。
#pragma once

#include <windows.h>

#include <openvr.h>

#include <string>

namespace keel_xr {

std::wstring Utf8ToWide(const std::string& text);
std::string WideToUtf8(const std::wstring& text);

class OpenVrLibrary {
public:
    HMODULE module = nullptr;
    decltype(&vr::VR_IsHmdPresent) is_hmd_present = nullptr;
    decltype(&vr::VR_IsRuntimeInstalled) is_runtime_installed = nullptr;
    decltype(&vr::VR_InitInternal2) init_internal2 = nullptr;
    decltype(&vr::VR_ShutdownInternal) shutdown_internal = nullptr;
    decltype(&vr::VR_GetGenericInterface) get_generic_interface = nullptr;
    decltype(&vr::VR_GetVRInitErrorAsSymbol) init_error_symbol = nullptr;
    decltype(&vr::VR_GetVRInitErrorAsEnglishDescription) init_error_description = nullptr;

    bool Load(const std::string& configured_dll, std::string& error);
    void Unload();
    std::string ErrorText(vr::EVRInitError code) const;
};

}  // namespace keel_xr
