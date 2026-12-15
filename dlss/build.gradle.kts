plugins {
    id("buildsrc.convention.codegen-c")
}

codegenC {
    packageName.set("net.echonolix.caelum.dlss")
    // Struct views are generated. The C entry points use ADDRESS descriptors in a per-DLL table.
    preprocessDefines.put("CAELUM_DLSS_CODEGEN", "1")
}

dependencies {
    ktgenInput(files("include/caelum_dlss_ngx.h", "streamline/include/caelum_dlss_sl.h"))
    api(project(":caelum-vulkan"))
    api(project(":caelum-dxgi"))
    testImplementation(kotlin("test-junit5"))
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}
tasks.test { exclude("**/DlssUpstreamTest*", "**/StreamlineUpstreamTest*", "**/StreamlineStartup*") }

tasks.jar {
    from(files("UPSTREAM.md", "SURFACE.md", "NOTICE.md", "upstream.sha256")) { into("META-INF/caelum/dlss") }
    from("streamline/README.md") { into("META-INF/caelum/dlss/streamline") }
}
tasks.processResources {
    from("streamline/upstream.sha256") { into("META-INF/caelum/dlss/streamline") }
}
tasks.named<Jar>("sourcesJar") {
    dependsOn(tasks.ktgen)
    from("include") { into("include") }
    from("src/main/cpp") { into("src/main/cpp") }
    from("src/test/cpp") { into("src/test/cpp") }
    from("streamline") {
        include("README.md", "upstream.sha256", "build-sl.ps1", "include/*.h", "src/*.cpp", "src/*.hpp", "test/*.cpp")
        into("streamline")
    }
    from("README.md", "UPSTREAM.md", "SURFACE.md", "NOTICE.md", "build.gradle.kts", "build-ngx.ps1", "upstream.sha256")
}

// External, opt-in builds only. Linking NGX into a host DLL does not add that DLL to either JAR.
val nativeOutput = layout.buildDirectory.dir("native/windows-x86_64")
val bridge = nativeOutput.map { it.file("caelum_dlss_ngx.dll") }
val bridgeImports = nativeOutput.map { it.file("caelum_dlss_ngx.lib") }
val sdk = providers.environmentVariable("CAELUM_DLSS_SDK")
val vk = providers.environmentVariable("CAELUM_VULKAN_HEADERS")
val llvm = providers.environmentVariable("CAELUM_LLVM_BIN").orElse("C:/Program Files/LLVM/bin")
val compilerFlags = listOf("/nologo", "/std:c++17", "/MD", "/O2", "/EHsc", "/W4", "/Brepro",
    "/DNOMINMAX", "/DWIN32_LEAN_AND_MEAN", "/DNDEBUG")

fun Exec.ngxNative(mode: String) {
    val script = layout.projectDirectory.file("build-ngx.ps1")
    inputs.files(script, "upstream.sha256")
    inputs.dir("include")
    inputs.dir("src/main/cpp")
    inputs.property("compilerFlags", compilerFlags)
    inputs.property("target", "x86_64-pc-windows-msvc")
    inputs.property("sdk", sdk.orElse(""))
    inputs.property("vulkanHeaders", vk.orElse(""))
    inputs.files(sdk.map { listOf(file(it).resolve("include"), file(it).resolve("lib/Windows_x86_64/x64/nvsdk_ngx_d.lib")) }.orElse(emptyList()))
    inputs.files(vk.map { listOf(file(it).resolve("vulkan"), file(it).resolve("vk_video")) }.orElse(emptyList()))
    inputs.files(llvm.map { listOf("clang-cl.exe", "clang.exe", "llvm-readobj.exe").map(file(it)::resolve) })
    for (name in listOf("INCLUDE", "LIB", "VCToolsInstallDir", "WindowsSDKVersion")) {
        inputs.property(name, providers.environmentVariable(name).orElse(""))
    }
    commandLine("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", script.asFile,
        "-Mode", mode, "-OutDir", nativeOutput.get().asFile, "-LlvmBin", llvm.get(),
        "-Flags", compilerFlags.joinToString(" "))
}

val buildNgxBridge = tasks.register<Exec>("buildNgxBridge") {
    group = "build"
    description = "Builds the external Windows x64 DLSS SR and Ray Reconstruction bridge from the pinned NVIDIA SDK."
    ngxNative("bridge")
    outputs.files(bridge, bridgeImports)
}
for ((taskName, mode, dll) in listOf(
    Triple("verifyNgxRequirements", "requirements", "nvngx_dlss.dll"),
    Triple("verifyDlssdRequirements", "dlssd-requirements", "nvngx_dlssd.dll"),
)) {
    tasks.register<Exec>(taskName) {
        group = "verification"
        description = "Compares direct NGX and bridge calls for $dll on DXGI and Vulkan adapters without rendering."
        dependsOn(buildNgxBridge)
        ngxNative(mode)
        inputs.file("src/test/cpp/requirements_probe.cpp")
        inputs.files(bridge, bridgeImports)
        inputs.files(sdk.map { file(it).resolve("lib/Windows_x86_64/rel/$dll") }.orElse(file(dll)))
        outputs.file(nativeOutput.map { it.file("$mode.txt") })
        outputs.upToDateWhen { false }
    }
}
val probeNgxAbi = tasks.register<Exec>("probeNgxAbi") {
    group = "verification"
    dependsOn(buildNgxBridge)
    ngxNative("probe")
    inputs.dir("src/test/cpp")
    inputs.file(bridge)
    outputs.files(nativeOutput.map { it.file("abi.txt") }, nativeOutput.map { it.file("symbols.txt") },
        nativeOutput.map { it.file("abi_probe.exe") })
}
tasks.register<Test>("verifyUpstreamAbi") {
    group = "verification"
    description = "Checks the live NGX bridge and generated Kotlin layouts against Windows x64 native probes."
    dependsOn(probeNgxAbi)
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    include("**/DlssUpstreamTest*")
    inputs.files(probeNgxAbi, bridge)
    systemProperty("caelum.dlss.native", nativeOutput.get().asFile.absolutePath)
}

// Streamline uses dynamic interposition. These tasks never depend on the standalone NGX SDK.
val slSdk = providers.environmentVariable("CAELUM_STREAMLINE_SDK")
val slBridge = nativeOutput.map { it.file("caelum_dlss_sl.dll") }

fun Exec.streamlineNative(mode: String) {
    val script = layout.projectDirectory.file("streamline/build-sl.ps1")
    inputs.files(script, "streamline/upstream.sha256")
    inputs.dir("streamline/include")
    inputs.dir("streamline/src")
    inputs.property("compilerFlags", compilerFlags)
    inputs.property("target", "x86_64-pc-windows-msvc")
    inputs.property("sdk", slSdk.orElse(""))
    inputs.files(slSdk.map { listOf(file(it).resolve("include")) }.orElse(emptyList()))
    inputs.files(llvm.map { listOf("clang-cl.exe", "clang.exe", "llvm-readobj.exe").map(file(it)::resolve) })
    for (name in listOf("INCLUDE", "LIB", "VCToolsInstallDir", "WindowsSDKVersion")) {
        inputs.property(name, providers.environmentVariable(name).orElse(""))
    }
    commandLine("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", script.asFile,
        "-Mode", mode, "-OutDir", nativeOutput.get().asFile, "-LlvmBin", llvm.get(),
        "-Flags", compilerFlags.joinToString(" "))
}
val buildStreamlineBridge = tasks.register<Exec>("buildStreamlineBridge") {
    group = "build"
    description = "Builds the external Windows x64 Streamline production bridge."
    streamlineNative("bridge")
    outputs.files(slBridge, nativeOutput.map { it.file("caelum_dlss_sl.lib") })
}
val probeStreamlineAbi = tasks.register<Exec>("probeStreamlineAbi") {
    group = "verification"
    dependsOn(buildStreamlineBridge)
    streamlineNative("probe")
    inputs.dir("streamline/test")
    inputs.file(slBridge)
    inputs.files(slSdk.map { listOf(file(it).resolve("bin/x64/sl.interposer.dll")) }.orElse(emptyList()))
    outputs.file(nativeOutput.map { it.file("sl-interposer.txt") })
    outputs.files(nativeOutput.map { it.file("sl-abi.txt") }, nativeOutput.map { it.file("sl-symbols.txt") },
        nativeOutput.map { it.file("sl_abi_probe.exe") })
}
tasks.register<Test>("verifyStreamlineAbi") {
    group = "verification"
    description = "Checks the independent Streamline bridge and SDK layouts, conversions and exact FFM symbols."
    dependsOn(probeStreamlineAbi)
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    include("**/StreamlineUpstreamTest*")
    inputs.files(probeStreamlineAbi, slBridge)
    systemProperty("caelum.dlss.sl.native", nativeOutput.get().asFile.absolutePath)
}
tasks.register<Test>("verifyStreamlineStartup") {
    group = "verification"
    description = "Exercises signed production Streamline initialization and teardown, without rendering."
    dependsOn(buildStreamlineBridge)
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    include("**/StreamlineStartup*Test.class")
    forkEvery = 1
    inputs.file(slBridge)
    inputs.property("sdk", slSdk.orElse(""))
    outputs.upToDateWhen { false }
    systemProperty("caelum.dlss.sl.native", nativeOutput.get().asFile.absolutePath)
}
