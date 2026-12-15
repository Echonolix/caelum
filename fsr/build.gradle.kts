import buildsrc.convention.ElementType

plugins {
    id("buildsrc.convention.codegen-c")
}

codegenC {
    packageName.set("net.echonolix.caelum.fsr")
    elementMapper = { type, name ->
        when {
            type == ElementType.CONST && !name.startsWith("FFX_") -> null
            name.startsWith("ffx") -> name.replaceFirstChar { it.uppercaseChar() }
            else -> name
        }
    }
}

dependencies {
    ktgenInput(layout.projectDirectory.dir("include").asFileTree)
    api(project(":caelum-vulkan"))
    api(project(":caelum-dxgi"))
    implementation(project(":caelum-directx"))
    testImplementation(kotlin("test-junit5"))
}

tasks.withType<Test>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

tasks.test {
    useJUnitPlatform { excludeTags("upstream", "antilag", "framegeneration", "denoiser") }
}

val buildAntiLagBridge = tasks.register<Exec>("buildAntiLagBridge") {
    group = "build"
    description = "Build the optional Anti-Lag 2 D3D12 bridge with clang++ and the pinned AMD SDK"
    inputs.files("src/main/cpp/caelum_antilag2.cpp", "src/main/cpp/caelum_antilag2.h",
        "tools/build_antilag.py", "antilag.sha256")
    inputs.dir(providers.environmentVariable("CAELUM_ANTILAG_SDK"))
    outputs.file(layout.buildDirectory.file("antilag/caelum_antilag2.dll"))
    outputs.cacheIf { false }
    commandLine("py", "-3", "tools/build_antilag.py")
}

fun nativeVerification(name: String, tag: String, purpose: String) = tasks.register<Test>(name) {
    group = "verification"
    description = purpose
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags(tag) }
    outputs.upToDateWhen { false }
    outputs.cacheIf { false }
    testLogging { showStandardStreams = true }
}

nativeVerification("verifyAntiLagAbi", "antilag", "Check the Windows x64 Anti-Lag 2 bridge and Vulkan registry ABI")
    .configure { dependsOn(buildAntiLagBridge) }
nativeVerification("verifyUpstreamAbi", "upstream", "Check the pinned SR SDK, loader symbols and dispatch on Windows x64")
nativeVerification("verifyFrameGenerationAbi", "framegeneration", "Check the FG and replacement-swapchain ABI independently of SR")
nativeVerification("verifyDenoiserAbi", "denoiser", "Check the D3D12 Ray Regeneration ABI and indirect specular dispatch")

val effectManifests = files("upstream.sha256", "framegeneration.sha256", "denoiser.sha256")
tasks.processResources {
    from(effectManifests) { into("META-INF/caelum-fsr") }
}

tasks.withType<Jar>().configureEach {
    from(files("LICENSE-AMD.txt", "LICENSE-ANTILAG2.txt", "LICENSE-VULKAN.txt", "antilag.sha256", "UPSTREAM.md", "SURFACE.md", "vulkan.sha256")) {
        into("META-INF/caelum-fsr")
    }
}

tasks.named<Jar>("sourcesJar") {
    dependsOn(tasks.ktgen)
    from("include") { into("include") }
    from("tools") { into("tools") }
    from("src/main/cpp") { into("src/main/cpp") }
    from(effectManifests) { into("META-INF/caelum-fsr") }
}
