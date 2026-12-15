package example.xess

import example.checkModules
import net.echonolix.caelum.xess.XessRuntime
import net.echonolix.caelum.xess.XefgRuntime
import net.echonolix.caelum.xess.XellRuntime
import java.nio.file.Path

fun main() {
    checkModules()
    check(System.getenv("CAELUM_FSR_SDK") == null && System.getenv("CAELUM_DLSS_SDK") == null)
    val bin = Path.of(System.getenv("CAELUM_XESS_SDK"), "bin")
    XessRuntime.load(bin.resolve("libxess.dll")).use {
        check(it.version().major > 0)
        println("XeSS ${it.version()} ${it.vulkanInstanceRequirements()}")
    }
    if (java.lang.Boolean.getBoolean("optionalSdk")) {
        XellRuntime.load(bin.resolve("libxell.dll")).use { latency ->
            XefgRuntime.load(bin.resolve("libxess_fg.dll")).use { generation ->
                check(latency.version().major > 0 && generation.version().major > 0)
                println("XeLL ${latency.version()} XeSS-FG ${generation.version()}")
            }
        }
    }
}
