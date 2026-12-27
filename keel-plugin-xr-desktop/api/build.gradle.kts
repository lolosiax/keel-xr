plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlinSerialization)
    // 目标集合 / 生成目录源集 / 发布配置 / 编译顺序由 keel.plugin.api 负责
    alias(libs.plugins.keelPluginApi)
}

// 契约方法直接引用 keel-xr-api 的 @Serializable DTO，发布后的宿主 api 工件需传递依赖它。
plugins.withId("org.jetbrains.kotlin.multiplatform") {
    extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension> {
        sourceSets.getByName("commonMain").dependencies {
            api(project(":keel-xr-api"))
        }
    }
}

// 多模块工程里 keelApiGenerate 注册在插件子工程上，keel.plugin.api 只按 rootProject 查找，
// 这里显式补上生成顺序依赖，保证 api 构建前先生成 @PublicApi 镜像。
tasks.configureEach {
    if (name.startsWith("compileKotlin") || name.endsWith("KotlinMetadata") ||
        name.lowercase().endsWith("sourcesjar") || name.startsWith("generateKotlin")
    ) {
        dependsOn(":keel-plugin-xr-desktop:keelApiGenerate")
    }
}

// 与 impl 侧同名任务对齐，便于单独校验 @PublicApi 产物同步。
tasks.register("keelApiGenerate") {
    group = "keel"
    description = "转发到 :keel-plugin-xr-desktop:keelApiGenerate 同步 @PublicApi 产物"
    dependsOn(":keel-plugin-xr-desktop:keelApiGenerate")
}
