import moe.lolosia.keel.gradle.common.*

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.keelPlugin)
    `maven-publish`
}

group = "moe.lolosia.keelxr"
version = "0.1.0"

// 桌面主面板宿主以 keel 插件统一坐标发布 .keel 工件，供下游经 runPlugin/include 从 Maven 加载：
// moe.lolosia.keel.plugins:keel-plugin-xr-desktop:0.3.0-SNAPSHOT@keel（本地 sibling 打包仍保留 0.1.0 文件名）。
publishing {
    publications {
        create<MavenPublication>("keel") {
            groupId = "moe.lolosia.keel.plugins"
            artifactId = "keel-plugin-xr-desktop"
            version = libs.versions.keel.get()
            artifact(tasks.named("keelPackageRelease")) { extension = "keel" }
        }
    }
}

// 只发布 .keel 插件工件；去掉 KMP 自动生成的库 publication，避免触发仅 mingwX64 的 Linux/元数据编译。
gradle.projectsEvaluated {
    val publications = publishing.publications
    publications.toList().filter { it.name != "keel" }.forEach { publications.remove(it) }
    // publishToMavenLocal 聚合任务仍记住已创建的多目标 publication 任务，重置依赖为只发布 .keel。
    tasks.matching { it.name == "publishToMavenLocal" }.configureEach {
        setDependsOn(listOf(tasks.named("publishKeelPublicationToMavenLocal")))
    }
}
tasks.matching { task ->
    task.name.startsWith("publish") && task.name.contains("PublicationTo") && !task.name.contains("KeelPublication")
}.configureEach {
    enabled = false
}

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
    mingwX64 {
        compilations.getByName("main").cinterops {
            create("keelxrdesktop") {
                definitionFile.set(project.file("src/nativeInterop/cinterop/keelxrdesktop.def"))
                includeDirs.allHeaders(project.file("native/include"))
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
    description = "把 keel_xr_desktop.dll 复制进插件资源目录"
    dependsOn(":keel-plugin-xr-desktop:native:nativeBuild")
    from(layout.projectDirectory.dir("native/build/cmake/Release")) {
        include("keel_xr_desktop.dll")
    }
    into(layout.buildDirectory.dir("generated/pluginResources/native"))
}

tasks.matching {
    it.name == "keelPackage" || it.name == "keelPackageRelease" || it.name == "keelPrepareRun"
}.configureEach {
    dependsOn(copyNative)
}
