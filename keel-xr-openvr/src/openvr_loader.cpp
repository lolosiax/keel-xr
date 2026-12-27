#include "openvr_loader.h"

#include <vector>

namespace keel_xr {
namespace {

bool FileExists(const std::wstring& path) {
    const DWORD attributes = GetFileAttributesW(path.c_str());
    return attributes != INVALID_FILE_ATTRIBUTES && (attributes & FILE_ATTRIBUTE_DIRECTORY) == 0;
}

std::wstring ReadRegistryString(HKEY root, const wchar_t* subkey, const wchar_t* name) {
    DWORD type = 0;
    DWORD size = 0;
    if (RegGetValueW(root, subkey, name, RRF_RT_REG_SZ | RRF_RT_REG_EXPAND_SZ, &type, nullptr, &size) != ERROR_SUCCESS ||
        size == 0) {
        return {};
    }
    std::wstring value(size / sizeof(wchar_t), L'\0');
    if (RegGetValueW(root, subkey, name, RRF_RT_REG_SZ | RRF_RT_REG_EXPAND_SZ, &type, value.data(), &size) != ERROR_SUCCESS) {
        return {};
    }
    while (!value.empty() && value.back() == L'\0') value.pop_back();
    return value;
}

std::vector<std::wstring> DllCandidates(const std::string& configured) {
    std::vector<std::wstring> candidates;
    if (!configured.empty()) {
        candidates.push_back(Utf8ToWide(configured));
        // 明确指定 DLL（例如 mock 运行时）时不再回退 SteamVR，避免配错路径悄悄切到真实运行时。
        return candidates;
    }
    auto addVrRoot = [&](const std::wstring& root) {
        if (!root.empty()) candidates.push_back(root + L"\\bin\\win64\\openvr_api.dll");
    };
    addVrRoot(ReadRegistryString(HKEY_LOCAL_MACHINE, L"SOFTWARE\\WOW6432Node\\Valve\\OpenVR", L"InstallPath"));
    addVrRoot(ReadRegistryString(HKEY_LOCAL_MACHINE, L"SOFTWARE\\Valve\\OpenVR", L"InstallPath"));

    auto addSteamRoot = [&](const std::wstring& root) {
        if (!root.empty()) candidates.push_back(root + L"\\steamapps\\common\\SteamVR\\bin\\win64\\openvr_api.dll");
    };
    addSteamRoot(ReadRegistryString(HKEY_LOCAL_MACHINE, L"SOFTWARE\\WOW6432Node\\Valve\\Steam", L"InstallPath"));
    addSteamRoot(ReadRegistryString(HKEY_CURRENT_USER, L"Software\\Valve\\Steam", L"SteamPath"));

    const wchar_t* drives[] = {L"C:", L"D:", L"E:", L"F:", L"G:", L"H:"};
    for (const wchar_t* drive : drives) {
        candidates.push_back(std::wstring(drive) + L"\\Program Files (x86)\\Steam\\steamapps\\common\\SteamVR\\bin\\win64\\openvr_api.dll");
    }
    candidates.push_back(L"openvr_api.dll");
    return candidates;
}

}  // namespace

std::wstring Utf8ToWide(const std::string& text) {
    if (text.empty()) return {};
    const int size = MultiByteToWideChar(CP_UTF8, 0, text.data(), static_cast<int>(text.size()), nullptr, 0);
    if (size <= 0) return {};
    std::wstring result(static_cast<size_t>(size), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, text.data(), static_cast<int>(text.size()), result.data(), size);
    return result;
}

std::string WideToUtf8(const std::wstring& text) {
    if (text.empty()) return {};
    const int size = WideCharToMultiByte(CP_UTF8, 0, text.data(), static_cast<int>(text.size()), nullptr, 0, nullptr, nullptr);
    if (size <= 0) return {};
    std::string result(static_cast<size_t>(size), '\0');
    WideCharToMultiByte(CP_UTF8, 0, text.data(), static_cast<int>(text.size()), result.data(), size, nullptr, nullptr);
    return result;
}

bool OpenVrLibrary::Load(const std::string& configured_dll, std::string& error) {
    const std::vector<std::wstring> candidates = DllCandidates(configured_dll);
    for (const std::wstring& candidate : candidates) {
        if (candidate != L"openvr_api.dll" && !FileExists(candidate)) continue;
        module = LoadLibraryExW(candidate.c_str(), nullptr, LOAD_WITH_ALTERED_SEARCH_PATH);
        if (module != nullptr) break;
    }
    if (module == nullptr) {
        error = configured_dll.empty()
            ? "未找到 openvr_api.dll（请安装 SteamVR，或在配置中指定路径）"
            : "加载 openvr_api.dll 失败：" + configured_dll;
        return false;
    }
    is_hmd_present = reinterpret_cast<decltype(is_hmd_present)>(GetProcAddress(module, "VR_IsHmdPresent"));
    is_runtime_installed = reinterpret_cast<decltype(is_runtime_installed)>(GetProcAddress(module, "VR_IsRuntimeInstalled"));
    init_internal2 = reinterpret_cast<decltype(init_internal2)>(GetProcAddress(module, "VR_InitInternal2"));
    shutdown_internal = reinterpret_cast<decltype(shutdown_internal)>(GetProcAddress(module, "VR_ShutdownInternal"));
    get_generic_interface = reinterpret_cast<decltype(get_generic_interface)>(GetProcAddress(module, "VR_GetGenericInterface"));
    init_error_symbol = reinterpret_cast<decltype(init_error_symbol)>(GetProcAddress(module, "VR_GetVRInitErrorAsSymbol"));
    init_error_description =
        reinterpret_cast<decltype(init_error_description)>(GetProcAddress(module, "VR_GetVRInitErrorAsEnglishDescription"));
    if (is_hmd_present == nullptr || is_runtime_installed == nullptr || init_internal2 == nullptr || shutdown_internal == nullptr ||
        get_generic_interface == nullptr) {
        Unload();
        error = "openvr_api.dll 版本过旧（缺少 VR_InitInternal2 等导出）";
        return false;
    }
    return true;
}

void OpenVrLibrary::Unload() {
    if (module != nullptr) {
        FreeLibrary(module);
        module = nullptr;
    }
    is_hmd_present = nullptr;
    is_runtime_installed = nullptr;
    init_internal2 = nullptr;
    shutdown_internal = nullptr;
    get_generic_interface = nullptr;
    init_error_symbol = nullptr;
    init_error_description = nullptr;
}

std::string OpenVrLibrary::ErrorText(vr::EVRInitError code) const {
    const char* symbol = init_error_symbol != nullptr ? init_error_symbol(code) : nullptr;
    const char* description = init_error_description != nullptr ? init_error_description(code) : nullptr;
    std::string text = symbol != nullptr && symbol[0] != '\0' ? symbol : "UnknownError";
    if (description != nullptr && description[0] != '\0') text += std::string("（") + description + "）";
    return text;
}

}  // namespace keel_xr
