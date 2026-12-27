/** keel-ui-ksp：@UiApi 接口的 KSP 生成器（由 keel 迁入，坐标/包名/API 不变）。 */
plugins {
    alias(libs.plugins.kotlinJvm)
    `maven-publish`
}

group = "moe.lolosia.keel.toolchain"
version = libs.versions.keel.get()

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(libs.ksp.symbol.processing.api)
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
        }
    }
}
