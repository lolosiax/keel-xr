plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlinSerialization)
    `maven-publish`
}

group = "moe.lolosia.keel.xr"

kotlin {
    jvm()
    mingwX64()
    // keel 插件工程的元数据依赖要求 commonMain 对所有 native 目标可解析
    linuxX64()
    linuxArm64()

    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.serialization.core)
            implementation(libs.kotlinx.serialization.cbor)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
