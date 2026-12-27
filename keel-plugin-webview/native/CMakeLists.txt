cmake_minimum_required(VERSION 3.20)

project(keel_webview_native LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>")

set(KEEL_XR_THIRDPARTY_DIR "" CACHE PATH "thirdparty 缓存根目录（tools/thirdparty/fetch.ps1）")
set(KEEL_WEBVIEW2_VERSION "" CACHE STRING "WebView2 SDK 版本（tools/thirdparty/manifest.json）")
if(NOT KEEL_XR_THIRDPARTY_DIR OR NOT KEEL_WEBVIEW2_VERSION)
    message(FATAL_ERROR "需要 -DKEEL_XR_THIRDPARTY_DIR 与 -DKEEL_WEBVIEW2_VERSION（先运行 tools/thirdparty/fetch.ps1 -Name webview2）")
endif()
set(WEBVIEW2_DIR "${KEEL_XR_THIRDPARTY_DIR}/webview2/${KEEL_WEBVIEW2_VERSION}")

add_library(keel_webview SHARED
    src/keel_webview.cpp
)

target_include_directories(keel_webview PRIVATE
    include
    "${WEBVIEW2_DIR}"
)

target_compile_definitions(keel_webview PRIVATE
    KEEL_WEBVIEW_BUILD
    UNICODE
    _UNICODE
    NOMINMAX
    WIN32_LEAN_AND_MEAN
    _WIN32_WINNT=0x0A00
)

if(MSVC)
    target_compile_options(keel_webview PRIVATE /utf-8 /W4 /permissive-)
endif()

target_link_libraries(keel_webview PRIVATE
    ole32
    oleaut32
    user32
    gdi32
    shell32
    shlwapi
    dwmapi
    windowscodecs
    "${WEBVIEW2_DIR}/WebView2Loader.dll.lib"
)

set_target_properties(keel_webview PROPERTIES OUTPUT_NAME "keel_webview")

add_custom_command(TARGET keel_webview POST_BUILD
    COMMAND ${CMAKE_COMMAND} -E copy_if_different
        "${WEBVIEW2_DIR}/WebView2Loader.dll"
        "$<TARGET_FILE_DIR:keel_webview>/WebView2Loader.dll"
)
