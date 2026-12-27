import moe.lolosia.keel.gradle.common.*

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.keelPlugin)
}

group = "moe.lolosia.ovrmock"
version = "0.1.0"

keel {
    plugin {
        keelVersion = libs.versions.keel.get()
        target("mingwX64")
        buildType = "DEBUG"
        resources("build/generated/pluginResources")
    }
}

keelAbi {
    version = libs.versions.keel.get()
}

kotlin {
    sourceSets {
        all {
            languageSettings.optIn("kotlinx.cinterop.ExperimentalForeignApi")
        }
        commonMain.dependencies {
            api(libs.keel.api)
        }
        nativeMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}

val copyNative by tasks.registering(Sync::class) {
    group = "keel"
    description = "把 mock openvr_api.dll 复制进插件资源目录"
    dependsOn(":ovr-mock-plugin:native:nativeBuild")
    from(rootProject.layout.projectDirectory.dir("ovr-mock-plugin/native/build/cmake/Release")) {
        include("openvr_api.dll")
    }
    into(layout.buildDirectory.dir("generated/pluginResources/native"))
}

tasks.matching {
    it.name == "keelPackage" || it.name == "keelPackageRelease" || it.name == "keelPrepareRun"
}.configureEach {
    dependsOn(copyNative)
}
