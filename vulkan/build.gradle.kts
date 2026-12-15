import org.jetbrains.kotlin.gradle.utils.extendsFrom

plugins {
    id("buildsrc.convention.published-module")
    id("net.echonolix.ktgen")
}

ktgen {
    defaultCompile.set(false)
}

val baseSrc = sourceSets.create("baseSrc") {
    kotlin.srcDir(ktgen.outputDir.file("baseSrc"))
}

fun SourceSet.setup(parents: List<SourceSet>) {
    kotlin.srcDir(ktgen.outputDir.file(this.name))
    val dependencyConfiguration = if (name == SourceSet.TEST_SOURCE_SET_NAME) {
        implementationConfigurationName
    } else {
        apiConfigurationName
    }
    parents.forEach {
        configurations.named(dependencyConfiguration)
            .extendsFrom(configurations.named(it.apiConfigurationName))
    }
    dependencies {
        parents.forEach {
            dependencyConfiguration(it.output)
        }
    }
}

fun SourceSet.setup(parent: SourceSet) {
    setup(listOf(parent))
}

val enumsBase = (0..7).map {
    sourceSets.create("enums$it") {
        setup(baseSrc)
    }
}

val enums = sourceSets.create("enums") {
    setup(enumsBase)
}

val objectHandles = sourceSets.create("objectHandles") {
    setup(enums)
}

val groupsBase = (0..7).map {
    sourceSets.create("groups$it") {
        setup(objectHandles)
    }
}

val groups = sourceSets.create("groups") {
    setup(groupsBase)
}

val objectBase = sourceSets.create("objectBase") {
    setup(groups)
}

val allGenSourceSets = listOf(baseSrc) + enumsBase + enums +
    groupsBase + groups + objectHandles +
    objectBase

allGenSourceSets.forEach {
    tasks.named(it.getCompileTaskName("kotlin")) {
        dependsOn(tasks.ktgen)
    }
}

sourceSets.main.configure {
    setup(objectBase)
}

sourceSets.test.configure {
    setup(objectBase)
}

dependencies {
    ktgen(project("codegen"))
    baseSrc.apiConfigurationName(project(":caelum-core"))
    testImplementation(kotlin("test-junit5"))
    testImplementation("org.junit.jupiter:junit-jupiter-api:5.11.4")
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
}

tasks.test {
    useJUnitPlatform()
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    enableAssertions = true
}

tasks.jar {
    from(allGenSourceSets.map { it.output })
}

tasks.named<Jar>("sourcesJar") {
    from(allGenSourceSets.map { it.allSource })
}
