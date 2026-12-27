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

// 开发调试用 OpenVR 运行时模拟器（mock openvr_api.dll + 键鼠虚拟手柄）
include(":ovr-mock-plugin:native")
include(":ovr-mock-plugin:keel-plugin-ovr-mock")
