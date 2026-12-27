plugins {
    alias(libs.plugins.kotlinJvm)
    application
}

group = "moe.lolosia.keel.xr"

dependencies {
    implementation(project(":keel-xr-ui"))
}

application {
    mainClass.set("moe.lolosia.keelxr.ui.preview.PreviewMainKt")
}

tasks.named<JavaExec>("run") {
    systemProperty("preview.out", layout.buildDirectory.dir("preview").get().asFile.absolutePath)
}
