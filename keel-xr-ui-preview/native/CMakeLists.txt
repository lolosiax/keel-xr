cmake_minimum_required(VERSION 3.20)

project(keel_xr_ime_host LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>")

# IME 演示宿主只依赖 Windows 自带 user32/imm32，无第三方依赖。
add_library(keel_xr_ime_host SHARED
    src/keel_xr_ime_host.cpp
)

target_include_directories(keel_xr_ime_host PUBLIC include)

target_compile_definitions(keel_xr_ime_host PRIVATE
    KEEL_XR_IME_HOST_BUILD
    UNICODE
    _UNICODE
    NOMINMAX
    WIN32_LEAN_AND_MEAN
    _WIN32_WINNT=0x0A00
)

if(MSVC)
    target_compile_options(keel_xr_ime_host PRIVATE /utf-8 /W4 /permissive-)
endif()

target_link_libraries(keel_xr_ime_host PRIVATE
    user32
    imm32
    ole32
    oleaut32
)

set_target_properties(keel_xr_ime_host PROPERTIES OUTPUT_NAME "keel_xr_ime_host")

# TSF 实验后端：与 IMM32 宿主导出相同 C ABI，独立成 DLL 便于对比与回退。
add_library(keel_xr_ime_tsf_host SHARED
    src/keel_xr_ime_tsf_host.cpp
)

target_include_directories(keel_xr_ime_tsf_host PUBLIC include)

target_compile_definitions(keel_xr_ime_tsf_host PRIVATE
    KEEL_XR_IME_HOST_BUILD
    _CRT_SECURE_NO_WARNINGS
    UNICODE
    _UNICODE
    NOMINMAX
    WIN32_LEAN_AND_MEAN
    _WIN32_WINNT=0x0A00
)

if(MSVC)
    target_compile_options(keel_xr_ime_tsf_host PRIVATE /utf-8 /W4 /permissive-)
endif()

target_link_libraries(keel_xr_ime_tsf_host PRIVATE
    user32
    imm32
    ole32
    oleaut32
    uuid
)

set_target_properties(keel_xr_ime_tsf_host PROPERTIES OUTPUT_NAME "keel_xr_ime_tsf_host")
