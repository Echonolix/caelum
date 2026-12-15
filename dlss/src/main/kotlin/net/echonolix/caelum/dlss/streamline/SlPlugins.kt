package net.echonolix.caelum.dlss.streamline

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Inspect the selected, production-only dependency set before interposer code runs. */
internal fun verifiedPlugins(sdk: Path, frameGeneration: Boolean, superResolution: Boolean): Path {
    require(sdk.isAbsolute && Files.isDirectory(sdk)) { "Missing absolute Streamline SDK path $sdk" }
    val directory = sdk.toRealPath().resolve("bin/x64")
    require(Files.isDirectory(directory)) { "Missing Streamline production directory $directory" }
    val pins = checkNotNull(StreamlineRuntime::class.java.getResourceAsStream("/META-INF/caelum/dlss/streamline/upstream.sha256")) {
        "Streamline SDK pins missing from the Caelum classpath"
    }.bufferedReader().useLines { lines -> lines.associate { it.substringAfter("  ") to it.substringBefore("  ") } }
    val files = buildList {
        addAll(listOf("sl.interposer.dll", "sl.common.dll", "sl.reflex.dll", "sl.pcl.dll", "NvLowLatencyVk.dll"))
        if (frameGeneration) addAll(listOf("sl.dlss_g.dll", "nvngx_dlssg.dll"))
        if (superResolution) addAll(listOf("sl.dlss.dll", "nvngx_dlss.dll"))
    }
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    for (name in files) {
        val file = directory.resolve(name)
        require(Files.isRegularFile(file)) { "Missing Streamline production dependency $file" }
        Files.newInputStream(file).use { input ->
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val hash = HexFormat.of().formatHex(digest.digest())
        require(hash == pins.getValue("bin/x64/$name")) { "Mismatched Streamline 2.14.16 production DLL $file (SHA-256 $hash)" }
    }
    return directory.toRealPath()
}
