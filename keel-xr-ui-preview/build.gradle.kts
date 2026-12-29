import java.io.File

plugins {
    alias(libs.plugins.kotlinJvm)
    application
}

group = "moe.lolosia.keel.xr"

dependencies {
    implementation(project(":keel-xr-ui"))
    // IME 演示用 JNA 绑定 Windows IMM32 隐藏宿主 DLL；仅预览/测试工具使用，不进插件发行包
    implementation(libs.jna)
}

application {
    mainClass.set("moe.lolosia.keelxr.ui.preview.PreviewMainKt")
}

tasks.named<JavaExec>("run") {
    systemProperty("preview.out", layout.buildDirectory.dir("preview").get().asFile.absolutePath)
}

// ---- IME 演示原生宿主构建（Windows IMM32 隐藏窗口） ----

val isWindows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
val nativeSourceDir = layout.projectDirectory.dir("native")
val nativeBuildDir = layout.buildDirectory.dir("native/cmake")
val nativeReleaseDir = nativeBuildDir.map { it.dir("Release") }

fun queryVswhere(vararg args: String): String? = runCatching {
    val root = System.getenv("ProgramFiles(x86)") ?: "C:/Program Files (x86)"
    val exe = File(root, "Microsoft Visual Studio/Installer/vswhere.exe")
    if (!exe.isFile) return null
    val process = ProcessBuilder(listOf(exe.absolutePath) + args)
        .redirectErrorStream(true)
        .start()
    val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
    process.waitFor()
    output.ifBlank { null }
}.getOrNull()

fun resolveCmakeGenerator(): String {
    (findProperty("keel.cmake.generator") as String?)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    val version = queryVswhere("-latest", "-products", "*", "-property", "installationVersion") ?: return "Visual Studio 17 2022"
    return when {
        version.startsWith("18.") -> "Visual Studio 18 2026"
        version.startsWith("17.") -> "Visual Studio 17 2022"
        version.startsWith("16.") -> "Visual Studio 16 2019"
        else -> "Visual Studio 17 2022"
    }
}

fun resolveCmake(): String {
    (findProperty("keel.cmake") as String?)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    val onPath = System.getenv("PATH").orEmpty()
        .split(File.pathSeparator)
        .map { File(it, if (isWindows) "cmake.exe" else "cmake") }
        .firstOrNull { it.isFile }
    if (onPath != null) return onPath.absolutePath
    return queryVswhere("-latest", "-products", "*", "-find", "**/cmake.exe")
        ?.lineSequence()
        ?.map { it.trim() }
        ?.firstOrNull { it.isNotEmpty() && File(it).isFile }
        ?: "cmake"
}

val resolvedCmake = resolveCmake()
val resolvedGenerator = resolveCmakeGenerator()

val imeNativeConfigure by tasks.registering(Exec::class) {
    group = "native"
    description = "配置 keel-xr IME 演示原生宿主（$resolvedGenerator / x64）"
    onlyIf { isWindows }
    inputs.property("cmakeExe", resolvedCmake)
    inputs.property("cmakeGenerator", resolvedGenerator)
    inputs.file(nativeSourceDir.file("CMakeLists.txt"))
    outputs.file(nativeBuildDir.map { it.file("CMakeCache.txt") })
    commandLine(
        resolvedCmake,
        "-S", nativeSourceDir.asFile.absolutePath,
        "-B", nativeBuildDir.get().asFile.absolutePath,
        "-G", resolvedGenerator,
        "-A", "x64",
    )
}

val imeNativeBuild by tasks.registering(Exec::class) {
    group = "native"
    description = "编译 keel-xr IME 演示隐藏宿主 DLL（Release）"
    onlyIf { isWindows }
    dependsOn(imeNativeConfigure)
    inputs.dir(nativeSourceDir.dir("src"))
    inputs.dir(nativeSourceDir.dir("include"))
    outputs.dir(nativeReleaseDir)
    commandLine(
        resolvedCmake,
        "--build", nativeBuildDir.get().asFile.absolutePath,
        "--config", "Release",
    )
}

tasks.register<JavaExec>("imeDemo") {
    group = "verification"
    description = "启动交互式 IME/虚拟键盘演示（Windows，需本机系统输入法）"
    dependsOn(imeNativeBuild)
    mainClass.set("moe.lolosia.keelxr.ui.preview.ime.ImeDemoMainKt")
    classpath = sourceSets["main"].runtimeClasspath
    workingDir = rootProject.projectDir
    val backend = (System.getenv("KEEL_XR_IME_BACKEND") ?: "imm32").lowercase()
    val dllName = if (backend == "tsf") "keel_xr_ime_tsf_host.dll" else "keel_xr_ime_host.dll"
    systemProperty(
        "keel.ime.native",
        nativeReleaseDir.map { it.file(dllName).asFile.absolutePath }.get(),
    )
}

tasks.register<JavaExec>("androidImeDemo") {
    group = "verification"
    description = "启动 Android 风格普通 UI 键盘演示（Windows，需本机系统输入法）"
    dependsOn(imeNativeBuild)
    mainClass.set("moe.lolosia.keelxr.ui.preview.ime.ImeDemoMainKt")
    classpath = sourceSets["main"].runtimeClasspath
    workingDir = rootProject.projectDir
    environment("KEEL_XR_IME_VARIANT", "android")
    systemProperty(
        "keel.ime.native",
        nativeReleaseDir.map { it.file("keel_xr_ime_host.dll").asFile.absolutePath }.get(),
    )
}
