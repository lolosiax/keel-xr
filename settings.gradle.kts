pluginManagement {
    repositories {
        // keel 的工具链插件发布在本机 ~/.m2；必须排在远程仓库前面
        mavenLocal()
        maven("https://maven.aliyun.com/repository/google") {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        maven("https://maven.aliyun.com/repository/public")
        maven("https://maven.aliyun.com/repository/gradle-plugin")
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenLocal()
        maven("https://maven.aliyun.com/repository/public")
        maven("https://maven.aliyun.com/repository/google") {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "keel-xr"

// 从 keel 迁入的公共 UI 运行时 / KSP 生成器 / WebView2 壳插件（保持原 artifact 坐标与包名）
include(":keel-ui")
include(":keel-ui-ksp")
include(":keel-plugin-webview")
include(":keel-plugin-webview:native")

// WebView2 壳插件仅支持 Windows（expect/actual 只有 mingwX64），关闭 keel 插件的标准目标自动创建，
// 由模块脚本在 kotlin { mingwX64 { ... } } 里自行声明。
gradle.beforeProject {
    if (name == "keel-plugin-webview") {
        extensions.extraProperties["keel.standardTargets"] = "false"
    }
}

// 公共 UI / XR 契约（纯 Kotlin，可被插件与 UI/运行时模块共同依赖）
include(":keel-xr-api")

// OpenVR 底层适配基础（动态加载 / 会话 / 按手 action 优先级）
include(":keel-xr-openvr")

// 声明式 UI 核心（纯 Kotlin commonMain）与 JVM 预览/接触表导出
include(":keel-xr-ui")
include(":keel-xr-ui-preview")

// 开发调试用 OpenVR 运行时模拟器（mock openvr_api.dll + 键鼠虚拟手柄）
include(":ovr-mock-plugin:native")
include(":ovr-mock-plugin:keel-plugin-ovr-mock")

// Keel XR UI 演示插件（基础控件库画廊 + DisplayList 渲染到 OpenVR Overlay）
include(":keel-plugin-xr-ui")
// 宿主 @PublicApi 契约工件（由 keel-plugin-xr-ui 的 KSP 生成并同步；外部插件经 Maven Local 消费）
include(":keel-plugin-xr-ui-api")
project(":keel-plugin-xr-ui-api").projectDir = file("keel-plugin-xr-ui/api")

// Keel XR 桌面主面板宿主（Win32 + Direct2D/DirectWrite 执行 DisplayList，替代旧 WebView 壳）
include(":keel-plugin-xr-desktop")
include(":keel-plugin-xr-desktop:native")
// 桌面宿主 @PublicApi 契约工件（由 keel-plugin-xr-desktop 的 KSP 生成并同步；外部插件经 Maven Local 消费）
include(":keel-plugin-xr-desktop-api")
project(":keel-plugin-xr-desktop-api").projectDir = file("keel-plugin-xr-desktop/api")
