plugins {
    alias(libs.plugins.kotlinMultiplatform)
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
            api(project(":keel-xr-api"))
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
