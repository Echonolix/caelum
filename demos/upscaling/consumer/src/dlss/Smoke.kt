package example.dlss

import example.checkModules
import net.echonolix.caelum.dlss.DlssProject
import net.echonolix.caelum.dlss.DlssRuntime
import net.echonolix.caelum.dlss.DlssFeatureKind
import net.echonolix.caelum.dlss.streamline.SlBackend
import net.echonolix.caelum.dlss.streamline.SlFeature
import net.echonolix.caelum.dlss.streamline.StreamlineRuntime
import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.createDirectories

fun main() {
    checkModules()
    check(System.getenv("CAELUM_XESS_SDK") == null && System.getenv("CAELUM_FSR_SDK") == null)
    val dll = Path.of(System.getenv("CAELUM_DLSS_SDK"), "lib", "Windows_x86_64", "rel", "nvngx_dlss.dll")
    val data = Path.of("build", "ngx").toAbsolutePath().createDirectories()
    val project = DlssProject(UUID.fromString("26c8f002-667e-411d-b1dc-b764ca86a333"), "Caelum-1.0", data, dll)
    DlssRuntime.load(Path.of(System.getenv("CAELUM_DLSS_BRIDGE"))).use {
        check(it.raw.abiVersion > 0)
        println("DLSS ABI ${it.raw.abiVersion} ${it.vulkanInstanceExtensions(project)}")
        if (java.lang.Boolean.getBoolean("optionalSdk")) {
            val rr = DlssFeatureKind.RAY_RECONSTRUCTION
            val denoiser = project.copy(feature = rr, featureDll = dll.resolveSibling(rr.dllName))
            println("DLSSD ${it.vulkanInstanceExtensions(denoiser)}")
        }
    }
    if (java.lang.Boolean.getBoolean("optionalSdk")) {
        StreamlineRuntime.load(
            Path.of(System.getenv("CAELUM_STREAMLINE_BRIDGE")), Path.of(System.getenv("CAELUM_STREAMLINE_SDK")),
            data.resolve("sl"), SlBackend.D3D12, project.projectId, project.engineVersion,
            frameGeneration = true, superResolution = true,
        ).use { sl ->
            for (feature in listOf(SlFeature.REFLEX, SlFeature.PCL, SlFeature.DLSS_G, SlFeature.DLSS)) {
                println("Streamline $feature ${sl.requirements(feature)}")
            }
        }
    }
}
