cmake_minimum_required(VERSION 3.20)

project(ovr_mock_native LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>")

# mock openvr_api.dll：最小 OpenVR ABI + 桌面预览窗口 + 键鼠虚拟手柄（仅开发调试）
add_library(openvr_api SHARED
    src/mock_openvr.cpp
)

# OpenVR 头文件由 tools/thirdparty/manifest.json 拉取到 .cache/thirdparty（不入库）
set(OVR_MOCK_THIRDPARTY_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../.cache/thirdparty" CACHE PATH "thirdparty cache root")
set(OPENVR_INCLUDE_DIR "${OVR_MOCK_THIRDPARTY_DIR}/openvr/2.18.4")
if(NOT EXISTS "${OPENVR_INCLUDE_DIR}/openvr.h")
    message(FATAL_ERROR "缺少 OpenVR 头文件；请在仓库根执行 tools/thirdparty/fetch.ps1 -Name openvr")
endif()

target_include_directories(openvr_api PRIVATE
    src
    "${OPENVR_INCLUDE_DIR}"
)

target_compile_definitions(openvr_api PRIVATE
    UNICODE
    _UNICODE
    NOMINMAX
    WIN32_LEAN_AND_MEAN
    _WIN32_WINNT=0x0A00
)

if(MSVC)
    target_compile_options(openvr_api PRIVATE /utf-8 /W4 /permissive- /wd4005)
endif()

target_link_libraries(openvr_api PRIVATE
    d3d11
    dxgi
    user32
    gdi32
    ws2_32
)

set_target_properties(openvr_api PROPERTIES OUTPUT_NAME "openvr_api")
