plugins {
    `java-platform`
    `maven-publish`
}

dependencies {
    constraints {
        api(project(":caelum-core"))
        api(project(":caelum-opengl"))
        api(project(":caelum-vulkan"))
        api(project(":caelum-sdl3"))
        api(project(":caelum-glfw"))
        api(project(":caelum-glfw-vulkan"))
        api(project(":caelum-dxgi"))
        api(project(":caelum-directx"))
        api(project(":caelum-xess"))
        api(project(":caelum-fsr"))
        api(project(":caelum-dlss"))
        api(project(":caelum-assimp"))
        api(project(":caelum-openal"))
        api(project(":caelum-vma"))
        api(project(":caelum-zstd"))
        api(project(":caelum-mdbx"))
        api(project(":caelum-jolt"))
        api(project(":caelum-bc7e"))
        api(project(":caelum-mimalloc"))
        api(project(":caelum-codegen-api"))
        api(project(":caelum-codegen-cpp"))
        api(project(":caelum-struct"))
    }
}

publishing {
    publications {
        create<MavenPublication>("caelum-bom") {
            from(components["javaPlatform"])
        }
    }
}
