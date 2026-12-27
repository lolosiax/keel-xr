import moe.lolosia.keel.gradle.common.*

/**
 * 通用 WebView2 壳插件（由 keel 迁入，坐标/包名不变）：持有唯一的 WebView2 窗口（侧边栏 + 插件页面 iframe），
 * 负责页面资源物化、外层信封转发，以及把页面 RPC 经 Host `UI_CALL` 路由到目标插件。
 */
plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.keelPlugin)
    `maven-publish`
}

group = "moe.lolosia.keel.plugins"
version = libs.versions.keel.get()

publishing {
    publications {
        create<MavenPublication>("keel") {
            artifactId = "keel-plugin-webview"
            artifact(tasks.named("keelPackageRelease")) { extension = "keel" }
        }
    }
}

keel {
    plugin {
        keelVersion = libs.versions.keel.get()
        target("mingwX64")
        buildType = "DEBUG"
        resources("build/generated/pluginResources")
    }
}

kotlin {
    mingwX64 {
        // 关闭 keel.standardTargets 后需显式声明共享库，否则 .keel 包内缺少 lib/mingwX64/keel-plugin-webview.dll
        binaries.sharedLib { baseName = "keel-plugin-webview" }
        compilations.getByName("main").cinterops {
            create("keelwebview") {
                definitionFile.set(project.file("src/nativeInterop/cinterop/keel_webview.def"))
                includeDirs.allHeaders(project.file("native/include"))
            }
        }
    }

    sourceSets {
        all {
            languageSettings.optIn("kotlinx.cinterop.ExperimentalForeignApi")
        }
        commonMain.dependencies {
            api("moe.lolosia.keel:keel-api:${libs.versions.keel.get()}")
            api(project(":keel-ui"))
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
        }
    }
}

/** 把 CMake 构建出的 WebView2 外壳 DLL 复制进插件资源 `native/`。 */
val copyNative by tasks.registering(Sync::class) {
    group = "keel"
    description = "把 WebView2 外壳 DLL 复制进插件资源目录"
    dependsOn(":keel-plugin-webview:native:nativeBuild")
    from(layout.projectDirectory.dir("native/build/cmake/Release")) {
        include("keel_webview.dll", "WebView2Loader.dll")
    }
    into(layout.buildDirectory.dir("generated/pluginResources/native"))
}

tasks.matching {
    it.name == "keelPackage" || it.name == "keelPackageRelease" || it.name == "keelPrepareRun"
}.configureEach {
    dependsOn(copyNative)
}
