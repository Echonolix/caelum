package net.echonolix.caelum.fsr

import net.echonolix.caelum.fsr.enums.FfxApiUpscaleQualityMode.*

public data class FsrVersion(public val id: ULong, public val name: String)

public enum class FsrQuality(public val value: UInt) {
    NATIVE_AA(FFX_UPSCALE_QUALITY_MODE_NATIVEAA.value.toUInt()),
    QUALITY(FFX_UPSCALE_QUALITY_MODE_QUALITY.value.toUInt()),
    BALANCED(FFX_UPSCALE_QUALITY_MODE_BALANCED.value.toUInt()),
    PERFORMANCE(FFX_UPSCALE_QUALITY_MODE_PERFORMANCE.value.toUInt()),
    ULTRA_PERFORMANCE(FFX_UPSCALE_QUALITY_MODE_ULTRA_PERFORMANCE.value.toUInt()),
}

public data class FsrExtent(public val width: Int, public val height: Int) {
    init {
        require(width > 0 && height > 0) { "Invalid FSR extent $width x $height" }
    }

    internal fun fitsIn(capacity: FsrExtent): Boolean = width <= capacity.width && height <= capacity.height
}

public data class FsrJitter(public val x: Float, public val y: Float)

public data class FsrMemoryUsage(public val totalUsageInBytes: ULong, public val aliasableUsageInBytes: ULong)

public data class FsrResourceRequirements(public val required: ULong, public val optional: ULong) {
    public val requiresExposure: Boolean get() = required and 8uL != 0uL
    public val requiresReactive: Boolean get() = required and 16uL != 0uL
    public val requiresTransparencyAndComposition: Boolean get() = required and 32uL != 0uL
}

/**
 * Borrowed frame inputs and output. Motion defaults to input pixels, time is in
 * milliseconds and vertical field of view is in radians. The application records
 * barriers and retains these resources until completion of the submitted GPU work.
 */
public class FsrFrame(
    public val color: FsrResource,
    public val depth: FsrResource,
    public val motionVectors: FsrResource,
    public val output: FsrResource,
    public val renderSize: FsrExtent,
    public val upscaleSize: FsrExtent,
    public val jitter: FsrJitter,
    public val frameTimeDelta: Float,
    public val cameraNear: Float,
    public val cameraFar: Float,
    public val cameraFovAngleVertical: Float,
    public val reset: Boolean,
    public val exposure: FsrResource? = null,
    public val reactive: FsrResource? = null,
    public val transparencyAndComposition: FsrResource? = null,
    public val preExposure: Float = 1f,
    public val motionVectorScaleX: Float = 1f,
    public val motionVectorScaleY: Float = 1f,
    public val enableSharpening: Boolean = false,
    public val sharpness: Float = 0f,
    public val viewSpaceToMetersFactor: Float = 1f,
    public val flags: UInt = 0u,
) {
    init {
        require(jitter.x.isFinite() && jitter.y.isFinite())
        require(motionVectorScaleX.isFinite() && motionVectorScaleY.isFinite())
        require(frameTimeDelta.isFinite() && frameTimeDelta >= 0f) { "Frame time must be in milliseconds" }
        require(preExposure.isFinite() && preExposure > 0f)
        require(cameraNear.isFinite() && cameraFar.isFinite() && cameraFar != cameraNear)
        require(cameraFovAngleVertical > 0f && cameraFovAngleVertical < Math.PI)
        require(sharpness in 0f..1f)
        require(viewSpaceToMetersFactor.isFinite() && viewSpaceToMetersFactor > 0f)
    }
}

public class FsrReactiveMask(
    public val colorOpaqueOnly: FsrResource,
    public val colorPreUpscale: FsrResource,
    public val outReactive: FsrResource,
    public val renderSize: FsrExtent,
    public val scale: Float,
    public val cutoffThreshold: Float,
    public val binaryValue: Float,
    public val flags: UInt = 0u,
) {
    init {
        require(scale.isFinite() && cutoffThreshold.isFinite() && binaryValue.isFinite())
    }
}
