import java.security.MessageDigest

plugins {
    id("buildsrc.convention.kotlin-jvm")
}

dependencies {
    implementation(project(":caelum-core"))
    implementation(project(":caelum-vulkan"))
    implementation(project(":caelum-glfw"))
    implementation(project(":caelum-glfw-vulkan"))
    implementation(project(":caelum-dxgi"))
    implementation(project(":caelum-directx"))
    implementation(project(":caelum-xess"))
    implementation(project(":caelum-fsr"))
    implementation(project(":caelum-dlss"))
    testImplementation(kotlin("test-junit5"))
}

// Compile just the standalone window helper into this unpublished project.
kotlin.sourceSets.main {
    kotlin.srcDir(rootProject.file("directx/src/test/kotlin"))
    kotlin.include("net/echonolix/caelum/upscaling/**", "**/demo/d3d11/Win32DemoWindow.kt")
}

tasks.test {
    useJUnitPlatform { excludeTags("ray-abi") }
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

tasks.register<Test>("verifyRayInstanceAbi") {
    group = "verification"
    description = "Compare the packed hardware ray instance with both pinned x64 SDK declarations."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("ray-abi") }
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    outputs.upToDateWhen { false }
    outputs.cacheIf { false }
}

val dxc = providers.environmentVariable("CAELUM_DXC")
    .orElse(providers.environmentVariable("VULKAN_SDK").map { "$it/Bin/dxc.exe" })
    .orElse("dxc")
val shaders = layout.buildDirectory.dir("shaders")
val compilerTasks = listOf(
    "SceneVS" to "vs_6_0", "ScenePS" to "ps_6_0", "SceneMaskPS" to "ps_6_0", "DisplayPS" to "ps_6_0",
    "RayCS" to "cs_6_5", "ReferenceCS" to "cs_6_5", "IndirectCS" to "cs_6_6", "ComposeCS" to "cs_6_6",
).flatMap { (entry, profile) ->
    val targets = if (entry == "IndirectCS" || entry == "ComposeCS") listOf("dxil") else listOf("dxil", "spv")
    targets.map { target ->
        val shader = if (profile.startsWith("cs_")) "rays" else "upscaling"
        val source = layout.projectDirectory.file("src/main/shaders/$shader.hlsl")
        val output = shaders.map { it.file("$entry.$target") }
        tasks.register<Exec>("compile$entry" + target.replaceFirstChar { it.uppercase() }) {
            val compiler = dxc.get()
            inputs.file(source)
            inputs.property("compiler", compiler)
            if (file(compiler).isFile) inputs.file(compiler)
            inputs.property("profile", profile)
            outputs.file(output)
            executable = compiler
            args("-E", entry, "-T", profile, "-O3", "-WX")
            if (target == "spv") args("-spirv", "-fspv-target-env=vulkan1.2", "-D", "VULKAN=1")
            args("-Fo", output.get().asFile.absolutePath, source.asFile.absolutePath)
            doFirst { output.get().asFile.parentFile.mkdirs() }
        }
    }
}

val compileShaders = tasks.register("compileShaders") {
    group = "upscaling"
    dependsOn(compilerTasks)
    val compiler = dxc.get()
    val directory = shaders.get().asFile
    doLast {
        val version = ProcessBuilder(compiler, "--version").redirectErrorStream(true).start()
        val text = version.inputStream.bufferedReader().readText().trim()
        check(version.waitFor() == 0) { text }
        directory.resolve("dxc.txt").writeText(text)
        directory.resolve("sha256.txt").printWriter().use { out ->
            directory.listFiles()!!.filter { it.extension in setOf("dxil", "spv") }.sortedBy { it.name }.forEach {
                out.println(MessageDigest.getInstance("SHA-256").digest(it.readBytes()).toHexString() + "  " + it.name)
            }
        }
    }
}

mapOf("directxUpscaleDemo" to "d3d12", "vulkanUpscaleDemo" to "vulkan", "upscaleSmoke" to "matrix").forEach { (task, backend) ->
    tasks.register<JavaExec>(task) {
        group = "upscaling"
        description = "Run the $backend upscaling demo and capture verification evidence."
        dependsOn(compileShaders)
        classpath = sourceSets.main.get().runtimeClasspath
        mainClass.set("net.echonolix.caelum.upscaling.MainKt")
        jvmArgs("--enable-native-access=ALL-UNNAMED", "-Xmx2g")
        workingDir = rootProject.projectDir
        args(backend)
        if (backend != "d3d12" && providers.gradleProperty("demoValidation").orNull == "true" &&
            providers.gradleProperty("demoLatency").orNull.equals("reflex", ignoreCase = true)) {
            environment("VK_LAYER_VALIDATE_SYNC", "1")
        }
        systemProperty("demoShaders", shaders.get().asFile.absolutePath)
        systemProperty("demoEvidence", layout.buildDirectory.dir("evidence").get().asFile.absolutePath)
        for (key in listOf("upscaler", "demoHidden", "demoFrames", "demoQuality", "demoAdapter",
            "demoOutput", "demoInput", "demoValidation", "demoRepeat", "demoView", "demoRun", "demoCapture",
            "demoFsrVersion", "demoReactive", "demoLatency", "demoFrameGeneration", "demoInterpolated", "demoToggle", "demoHud", "demoTrace", "demoDynamicFps",
            "demoRasterGrid", "demoRay", "demoReferenceSamples", "demoReflexFps", "demoRayPreset")) {
            providers.gradleProperty(key).orNull?.let { systemProperty(key, it) }
        }
    }
}
