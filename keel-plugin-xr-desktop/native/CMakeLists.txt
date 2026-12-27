cmake_minimum_required(VERSION 3.20)

project(keel_xr_desktop LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>")

# 桌面运行时只依赖 Windows 自带 D2D1/DirectWrite/user32/shell32，无第三方依赖。
add_library(keel_xr_desktop SHARED
    src/keel_xr_desktop.cpp
)

target_include_directories(keel_xr_desktop PUBLIC include)

target_compile_definitions(keel_xr_desktop PRIVATE
    KEEL_XR_DESKTOP_BUILD
    UNICODE
    _UNICODE
    NOMINMAX
    WIN32_LEAN_AND_MEAN
    _WIN32_WINNT=0x0A00
)

if(MSVC)
    target_compile_options(keel_xr_desktop PRIVATE /utf-8 /W4 /permissive-)
endif()

target_link_libraries(keel_xr_desktop PRIVATE
    user32
    gdi32
    d2d1
    dwrite
    shell32
)

set_target_properties(keel_xr_desktop PROPERTIES OUTPUT_NAME "keel_xr_desktop")
