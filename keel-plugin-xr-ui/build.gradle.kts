import moe.lolosia.keel.gradle.common.*

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.keelPlugin)
}

group = "moe.lolosia.keelxr"
version = "0.1.0"

keel {
    plugin {
        keelVersion = libs.versions.keel.get()
        target("mingwX64")
        buildType = "DEBUG"
        resources("build/generated/pluginResources")
        // 开发启动时同进程加载 ovr-mock（仅 runPlugin，不进入发行产物）；-Pkeel.run.mock=false 可走真实 SteamVR
        if (providers.gradleProperty("keel.run.mock").orNull != "false") {
            runPluginFile(
                rootProject.file("ovr-mock-plugin/keel-plugin-ovr-mock/build/keel/keel-plugin-ovr-mock-0.1.0.keel").absolutePath,
            )
        }
    }
}

keelAbi {
    version = libs.versions.keel.get()
}

kotlin {
    mingwX64 {
        compilations.getByName("main").cinterops {
            create("keelxrui") {
                definitionFile.set(project.file("src/nativeInterop/cinterop/keelxrui.def"))
                includeDirs.allHeaders(rootProject.file("keel-xr-openvr/include"))
            }
        }
    }

    sourceSets {
        all {
            languageSettings.optIn("kotlinx.cinterop.ExperimentalForeignApi")
        }
        commonMain.dependencies {
            api(libs.keel.api)
            implementation(project(":keel-xr-ui"))
            implementation(project(":keel-xr-api"))
        }
        nativeMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}

val copyNative by tasks.registering(Sync::class) {
    group = "keel"
    description = "把 keel_xr_openvr.dll 复制进插件资源目录"
    dependsOn(":keel-xr-openvr:nativeBuild")
    from(rootProject.layout.projectDirectory.dir("keel-xr-openvr/build/cmake/Release")) {
        include("keel_xr_openvr.dll")
    }
    into(layout.buildDirectory.dir("generated/pluginResources/native"))
}

tasks.matching {
    it.name == "keelPackage" || it.name == "keelPackageRelease" || it.name == "keelPrepareRun"
}.configureEach {
    dependsOn(copyNative)
}

tasks.matching { it.name == "keelPrepareRun" }.configureEach {
    dependsOn(":ovr-mock-plugin:keel-plugin-ovr-mock:keelPackage")
}
