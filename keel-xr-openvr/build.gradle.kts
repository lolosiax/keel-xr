import java.io.File

val isWindows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
val cmakeSource = layout.projectDirectory
val cmakeBuild = layout.buildDirectory.dir("cmake")
val releaseDir = cmakeBuild.map { it.dir("Release") }

fun cmakeExecutable(): String {
    (findProperty("native.cmake") as String?)?.takeIf { it.isNotBlank() }?.let { return it }
    System.getenv("CMAKE")?.takeIf { it.isNotBlank() }?.let { return it }
    val fromPath = System.getenv("PATH").orEmpty()
        .split(File.pathSeparator)
        .map { File(it, "cmake.exe") }
        .firstOrNull { it.isFile }
    if (fromPath != null) return fromPath.absolutePath
    val roots = listOfNotNull(
        System.getenv("ProgramFiles"),
        System.getenv("ProgramFiles(x86)"),
        "C:\\Program Files",
        "C:\\Program Files (x86)",
        "D:\\Program Files",
        "D:\\Program Files (x86)",
    )
    val editions = listOf("Community", "Professional", "Enterprise", "BuildTools")
    for (root in roots) {
        for (major in listOf("18", "17")) {
            for (edition in editions) {
                val candidate = File(
                    root,
                    "Microsoft Visual Studio/$major/$edition/Common7/IDE/CommonExtensions/Microsoft/CMake/CMake/bin/cmake.exe",
                )
                if (candidate.isFile) return candidate.absolutePath
            }
        }
    }
    return "cmake"
}

fun cmakeSupportedGenerators(cmakePath: String): String = try {
    val process = ProcessBuilder(cmakePath, "--help").redirectErrorStream(true).start()
    val text = process.inputStream.bufferedReader().readText()
    process.waitFor()
    text
} catch (_: Exception) {
    ""
}

fun visualStudioGenerator(): String {
    (findProperty("native.generator") as String?)?.takeIf { it.isNotBlank() }?.let { return it }
    System.getenv("CMAKE_GENERATOR")?.takeIf { it.isNotBlank() }?.let { return it }
    val roots = listOfNotNull(
        System.getenv("ProgramFiles(x86)"),
        System.getenv("ProgramFiles"),
        "C:\\Program Files (x86)",
        "C:\\Program Files",
        "D:\\Program Files (x86)",
        "D:\\Program Files",
    )
    val candidates = buildList {
        if (roots.any { File(it, "Microsoft Visual Studio/18").isDirectory }) add("Visual Studio 18 2026")
        if (roots.any { File(it, "Microsoft Visual Studio/2022").isDirectory } ||
            File("C:\\Program Files (x86)/Microsoft Visual Studio/2019").isDirectory
        ) add("Visual Studio 17 2022")
    }
    val supported = cmakeSupportedGenerators(cmake)
    return candidates.firstOrNull { supported.contains(it) } ?: "Visual Studio 17 2022"
}

val cmake by lazy { cmakeExecutable() }
val generator by lazy { visualStudioGenerator() }

val thirdpartyManifest = rootProject.file("tools/thirdparty/manifest.json")
val thirdpartyCache = rootProject.layout.projectDirectory.dir(".cache/thirdparty")
val thirdpartyVersions = (groovy.json.JsonSlurper().parse(thirdpartyManifest) as Map<*, *>)["libraries"] as Map<*, *>
val openvrVersion = (thirdpartyVersions["openvr"] as Map<*, *>)["version"] as String

val fetchThirdparty by tasks.registering(Exec::class) {
    group = "native"
    description = "按 tools/thirdparty/manifest.json 下载并校验 OpenVR 头文件"
    workingDir = rootProject.projectDir
    inputs.file(thirdpartyManifest)
    inputs.file(rootProject.file("tools/thirdparty/fetch.ps1"))
    outputs.dir(thirdpartyCache.dir("openvr/$openvrVersion"))
    commandLine(
        "powershell", "-NoProfile", "-ExecutionPolicy", "Bypass",
        "-File", rootProject.file("tools/thirdparty/fetch.ps1").absolutePath,
        "-Name", "openvr",
    )
}

val nativeConfigure by tasks.registering(Exec::class) {
    group = "native"
    description = "配置 keel-xr-openvr 原生工程"
    onlyIf { isWindows }
    dependsOn(fetchThirdparty)
    inputs.file(cmakeSource.file("CMakeLists.txt"))
    outputs.file(cmakeBuild.map { it.file("CMakeCache.txt") })
    commandLine(
        cmake,
        "-S", cmakeSource.asFile.absolutePath,
        "-B", cmakeBuild.get().asFile.absolutePath,
        "-G", generator,
        "-A", "x64",
        "-DKEEL_XR_THIRDPARTY_DIR=${thirdpartyCache.asFile.absolutePath}",
    )
}

val nativeBuild by tasks.registering(Exec::class) {
    group = "native"
    description = "编译 keel_xr_openvr.dll 与冒烟程序（Release）"
    onlyIf { isWindows }
    dependsOn(nativeConfigure)
    inputs.file(cmakeSource.file("CMakeLists.txt"))
    inputs.dir(cmakeSource.dir("include"))
    inputs.dir(cmakeSource.dir("src"))
    inputs.dir(cmakeSource.dir("tools"))
    outputs.dir(releaseDir)
    commandLine(
        cmake,
        "--build", cmakeBuild.get().asFile.absolutePath,
        "--config", "Release",
    )
}
