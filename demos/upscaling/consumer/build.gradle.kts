plugins {
    kotlin("jvm") version "2.4.21"
}

val vendor = providers.gradleProperty("vendor").get()
val vendors = if (vendor == "all") listOf("xess", "fsr", "dlss") else listOf(vendor)
val selected = providers.gradleProperty("selected").getOrElse(vendors.first())
require(selected in vendors)
val repository = file(providers.gradleProperty("repository").get())
require(repository.resolve("net/echonolix/caelum-bom").isDirectory)
val candidate = providers.gradleProperty("candidate").getOrElse("1.0-SNAPSHOT")

repositories {
    exclusiveContent {
        forRepository { maven { url = repository.toURI() } }
        filter { includeGroup("net.echonolix") }
    }
    mavenCentral()
}

dependencies {
    implementation(platform("net.echonolix:caelum-bom:$candidate"))
    for (module in vendors) implementation("net.echonolix:caelum-$module")
}

kotlin {
    jvmToolchain(24)
    sourceSets.main {
        for (module in vendors) kotlin.srcDir("src/$module")
    }
}

tasks.register<JavaExec>("verifyConsumer") {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("example.$selected.SmokeKt")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    systemProperty("modules", vendors.joinToString(","))
    val optional = providers.gradleProperty("optionalSdk").orNull == "true"
    systemProperty("optionalSdk", optional)
    val keep = buildSet {
        add("CAELUM_${selected.uppercase()}_SDK")
        if (selected == "dlss") {
            add("CAELUM_DLSS_BRIDGE")
            if (optional) {
                add("CAELUM_STREAMLINE_SDK")
                add("CAELUM_STREAMLINE_BRIDGE")
            }
        }
    }
    environment.keys.removeIf { it.startsWith("CAELUM_") && it !in keep }
}
