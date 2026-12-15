import buildsrc.convention.ElementType

plugins {
    id("buildsrc.convention.codegen-c")
}

codegenC {
    packageName.set("net.echonolix.caelum.xess")
    // Only ABI records, handle tags and named enums belong in the generated surface.
    elementMapper = { type, name ->
        when (type) {
            ElementType.STRUCT, ElementType.ENUM -> name
            else -> null
        }
    }
}

dependencies {
    ktgenInput(files("include/caelum_xess.h"))
    api(project(":caelum-vulkan"))
    api(project(":caelum-dxgi"))
    implementation(project(":caelum-directx"))
    testImplementation(kotlin("test-junit5"))
}

tasks.test {
    useJUnitPlatform { excludeTags("native", "xell", "xefg") }
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

fun registerAbiCheck(name: String, tag: String, library: String) {
    tasks.register<Test>(name) {
        group = "verification"
        description = "Checks the $library binding against its pinned Windows x64 SDK and DLL."
        testClassesDirs = sourceSets.test.get().output.classesDirs
        classpath = sourceSets.test.get().runtimeClasspath
        useJUnitPlatform { includeTags(tag) }
        jvmArgs("--enable-native-access=ALL-UNNAMED")
        outputs.upToDateWhen { false }
        outputs.cacheIf { false }
        testLogging { showStandardStreams = true }
    }
}

registerAbiCheck("verifyUpstreamAbi", "native", "XeSS-SR")
registerAbiCheck("verifyXellAbi", "xell", "XeLL")
registerAbiCheck("verifyXefgAbi", "xefg", "XeSS-FG")

tasks.jar {
    from(files("INTEL-LICENSE.txt", "UPSTREAM.md", "upstream.sha256", "optional.sha256", "SURFACE.md")) {
        into("META-INF/licenses/caelum-xess")
    }
}
tasks.named<Jar>("sourcesJar") {
    from("include") { into("include") }
    dependsOn(tasks.ktgen)
    from("INTEL-LICENSE.txt") { into("META-INF/licenses/caelum-xess") }
    from("UPSTREAM.md", "SURFACE.md", "upstream.sha256", "optional.sha256", "README.md", "build.gradle.kts")
}
