import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

/**
 * keel-ui：WebView / Compose UI 与插件之间共享的公共运行时（由 keel 迁入，坐标/包名/API 不变）。
 *
 * - 只依赖协程与序列化，不依赖 keel-api / keel-host / Compose；
 * - 业务插件与 Compose wasm 页面共用同一份协议、编解码与生成的 `@UiApi` 代理 / 分发器；
 * - 目标同时覆盖 Native（插件侧）与 wasmJs（WebView 页面侧）。
 */
plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlinSerialization)
    `maven-publish`
}

group = "moe.lolosia.keel"
version = libs.versions.keel.get()

kotlin {
    mingwX64()
    linuxX64()
    linuxArm64()
    jvm()

    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        browser()
    }

    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.coroutines.core)
            api(libs.kotlinx.serialization.core)
            api(libs.kotlinx.serialization.cbor)
            api(libs.kotlinx.serialization.json)
        }
        wasmJsMain.dependencies {
            implementation(libs.kotlinx.browser)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

// 本机没有 Chrome / Firefox 时不跑 wasm 浏览器测试；JVM 与 Native 测试照常执行。
tasks.matching { it.name == "wasmJsBrowserTest" }.configureEach {
    enabled = false
}
