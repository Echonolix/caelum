dependencyResolutionManagement {

    @Suppress("UnstableApiUsage")
    repositories {
        mavenCentral()
        gradlePluginPortal()
        maven("https://maven.endoqa.io")
    }
}

pluginManagement {
    includeBuild("../ktgen")

    plugins {
        id("org.jetbrains.kotlin.jvm") version "2.4.21"
    }
}

includeBuild("../ktgen")

fun includeNativeModules() {
    include(
        ":codegen-c",
        ":codegen-c:tree-sitter-lang-c",
        ":codegen-c:c-ast",
        ":codegen-c:adapter"
    )

    (listOf(
        "core",
        "opengl",
        "sdl3",
        "vulkan",
    ).flatMap {
        sequenceOf(
            "caelum-$it" to file(it),
            "caelum-$it:codegen" to file("$it/codegen")
        )
    } + listOf(
        "codegen-api",
        "bom",
        "struct",
        "glfw",
        "glfw-vulkan",
        "dxgi",
        "directx",
        "xess",
        "fsr",
        "dlss",
        "assimp",
        "openal",
        "vma",
        "codegen-cpp",
        "zstd",
        "mdbx",
        "jolt",
        "bc7e",
        "mimalloc"
    ).map {
        "caelum-$it" to file(it)
    }).forEach { (name, dir) ->
        include(name)
        project(":$name").projectDir = dir
    }
}

includeNativeModules()

include(":upscaling-demos")
project(":upscaling-demos").projectDir = file("demos/upscaling")

rootProject.name = "caelum"
