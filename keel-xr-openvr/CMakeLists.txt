cmake_minimum_required(VERSION 3.20)

project(keel_xr_openvr LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>")

# OpenVR 头文件由 tools/thirdparty/manifest.json 拉取到 .cache/thirdparty（不入库）
set(KEEL_XR_THIRDPARTY_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../.cache/thirdparty" CACHE PATH "thirdparty cache root")
set(OPENVR_INCLUDE_DIR "${KEEL_XR_THIRDPARTY_DIR}/openvr/2.18.4")
if(NOT EXISTS "${OPENVR_INCLUDE_DIR}/openvr.h")
    message(FATAL_ERROR "缺少 OpenVR 头文件；请在仓库根执行 tools/thirdparty/fetch.ps1 -Name openvr")
endif()

# 通用 OpenVR 底层适配基础：动态加载、会话生命周期、按手 action 优先级、DisplayList 渲染与 Overlay 提交。
# 不包含 RmlUi / 业务面板 / 控件逻辑。
add_library(keel_xr_openvr SHARED
    src/openvr_loader.cpp
    src/session.cpp
    src/action_priority.cpp
    src/ui_engine.cpp
)

target_link_libraries(keel_xr_openvr PRIVATE d3d11 dxgi d2d1 dwrite dxguid)

target_include_directories(keel_xr_openvr
    PUBLIC include
    PRIVATE src "${OPENVR_INCLUDE_DIR}"
)

target_compile_definitions(keel_xr_openvr PRIVATE
    KEEL_XR_OPENVR_BUILD
    UNICODE
    _UNICODE
    NOMINMAX
    WIN32_LEAN_AND_MEAN
    _WIN32_WINNT=0x0A00
)

if(MSVC)
    target_compile_options(keel_xr_openvr PRIVATE /utf-8 /W4 /permissive- /wd4005)
endif()

add_executable(keel_xr_openvr_smoke tools/keel_xr_openvr_smoke.cpp)
target_include_directories(keel_xr_openvr_smoke PRIVATE include src "${OPENVR_INCLUDE_DIR}")
target_link_libraries(keel_xr_openvr_smoke PRIVATE keel_xr_openvr)
target_compile_definitions(keel_xr_openvr_smoke PRIVATE
    UNICODE
    _UNICODE
    NOMINMAX
    WIN32_LEAN_AND_MEAN
    _WIN32_WINNT=0x0A00
)
if(MSVC)
    target_compile_options(keel_xr_openvr_smoke PRIVATE /utf-8 /W4 /permissive- /wd4005)
endif()
