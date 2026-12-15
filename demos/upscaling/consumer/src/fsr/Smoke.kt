package example.fsr

import example.checkModules
import net.echonolix.caelum.fsr.FsrDenoiser
import net.echonolix.caelum.fsr.FsrFrameGeneration
import net.echonolix.caelum.fsr.FsrRuntime
import java.nio.file.Path

fun main() {
    checkModules()
    check(System.getenv("CAELUM_XESS_SDK") == null && System.getenv("CAELUM_DLSS_SDK") == null)
    val root = Path.of(System.getenv("CAELUM_FSR_SDK"), "Kits", "FidelityFX", "signedbin")
    for (api in listOf("dx12", "vk")) {
        val loader = root.resolve("amd_fidelityfx_loader_$api.dll")
        FsrRuntime.load(loader).use {
            check(it.upscalerPath.fileName.toString() == "amd_fidelityfx_upscaler_$api.dll")
            println("FSR ${it.api} ${it.upscalerPath}")
            if (java.lang.Boolean.getBoolean("optionalSdk")) {
                FsrFrameGeneration.load(loader).use { fg ->
                    check(fg.api == it.api && fg.frameGenerationPath.fileName.toString() == "amd_fidelityfx_framegeneration_$api.dll")
                    println("FSR FG ${fg.frameGenerationPath}")
                    if (api == "dx12") FsrDenoiser.load(loader).use { rr ->
                        check(rr.denoiserPath.fileName.toString() == "amd_fidelityfx_denoiser_dx12.dll")
                        println("FSR RR ${rr.denoiserPath}")
                    }
                }
            }
        }
    }
}
