package net.echonolix.caelum.dlss

import net.echonolix.caelum.vulkan.enums.VkFormat
import net.echonolix.caelum.vulkan.handles.VkImage
import net.echonolix.caelum.vulkan.handles.VkImageView
import net.echonolix.caelum.vulkan.handles.nativeValue
import java.nio.file.Path
import java.util.UUID

/** Use one stable UUID for a project. Supply an Application ID only if issued by NVIDIA. */
public data class DlssProject(
    public val projectId: UUID,
    public val engineVersion: String,
    public val dataDirectory: Path,
    public val featureDll: Path,
    public val applicationId: ULong? = null,
    public val feature: DlssFeatureKind = DlssFeatureKind.SUPER_RESOLUTION,
) {
    init {
        require(projectId != UUID(0, 0)) { "DLSS requires a non-zero project UUID" }
        require(engineVersion.isNotBlank() && '\u0000' !in engineVersion) { "Invalid DLSS engine version" }
        require(applicationId != 0uL) { "Application ID must be issued by NVIDIA" }
    }
}

public enum class DlssFeatureKind(public val value: UInt, public val dllName: String) {
    SUPER_RESOLUTION(1u, "nvngx_dlss.dll"),
    RAY_RECONSTRUCTION(13u, "nvngx_dlssd.dll"),
}

public data class DlssRequirements(
    public val supportFlags: UInt,
    public val minHardware: UInt,
    public val minOsVersion: String,
    public val ngxResult: UInt,
) {
    public val supported: Boolean get() = supportFlags == 0u
}

/** Null means the corresponding optional query failed. Raw query results are retained. */
public data class DlssCapabilities(
    public val available: Boolean,
    public val needsUpdatedDriver: Boolean?,
    public val minDriverMajor: UInt?,
    public val minDriverMinor: UInt?,
    public val featureInitResult: UInt?,
    public val needsDriverResult: UInt,
    public val minDriverMajorResult: UInt,
    public val minDriverMinorResult: UInt,
    public val featureInitQueryResult: UInt,
)

public data class DlssStats(
    public val allocatedBytes: ULong,
    public val optimizationLevel: UInt,
    public val devBranch: UInt,
)

public enum class DlssQuality(public val value: Int) {
    PERFORMANCE(0), BALANCED(1), QUALITY(2), ULTRA_PERFORMANCE(3), ULTRA_QUALITY(4), DLAA(5),
}

public enum class DlssPreset(public val value: UInt) {
    DEFAULT(0u), J(10u), K(11u), L(12u), M(13u),
}

public enum class DlssdPreset(public val value: UInt) { DEFAULT(0u), D(4u), E(5u), F(6u) }

public object DlssFlags {
    public const val HDR: UInt = 1u
    public const val MV_LOW_RES: UInt = 2u
    public const val MV_JITTERED: UInt = 4u
    public const val DEPTH_INVERTED: UInt = 8u
    public const val AUTO_EXPOSURE: UInt = 64u
    public const val ALPHA_UPSCALING: UInt = 128u
    public val DEFAULT: UInt = HDR or MV_LOW_RES
    internal val VALID = DEFAULT or MV_JITTERED or DEPTH_INVERTED or AUTO_EXPOSURE or ALPHA_UPSCALING
}

public data class DlssCreateOptions(
    public val flags: UInt = DlssFlags.DEFAULT,
    public val preset: DlssPreset = DlssPreset.DEFAULT,
    public val outputSubrects: Boolean = false,
    public val creationNodeMask: UInt = 1u,
    public val visibilityNodeMask: UInt = 1u,
) {
    init {
        require(flags and DlssFlags.VALID.inv() == 0u) { "Reserved or unsupported DLSS feature flags" }
        require(creationNodeMask.countOneBits() == 1 && (creationNodeMask and visibilityNodeMask) == creationNodeMask) {
            "A single creation node must be visible"
        }
    }
}

/** DLUnified creates one reconstruction and upscaling feature. Packed roughness uses normals.w. */
public data class DlssdCreateOptions(
    public val flags: UInt = DlssFlags.DEFAULT,
    public val packedRoughness: Boolean = false,
    public val linearDepth: Boolean = false,
    public val preset: DlssdPreset = DlssdPreset.DEFAULT,
    public val outputSubrects: Boolean = false,
    public val creationNodeMask: UInt = 1u,
    public val visibilityNodeMask: UInt = 1u,
) {
    internal val common: DlssCreateOptions = DlssCreateOptions(
        flags, DlssPreset.DEFAULT, outputSubrects, creationNodeMask, visibilityNodeMask,
    )

    init {
        require(flags and DlssFlags.ALPHA_UPSCALING == 0u) { "The DLSSD path does not supply separate alpha resources" }
    }
}

/** An optimal-settings query belongs to the session whose capability table produced it. */
public class DlssSettings internal constructor(
    internal val owner: DlssSession,
    public val outputWidth: Int,
    public val outputHeight: Int,
    public val quality: DlssQuality,
    public val renderWidth: Int,
    public val renderHeight: Int,
    public val minWidth: Int,
    public val minHeight: Int,
    public val maxWidth: Int,
    public val maxHeight: Int,
    @Deprecated("NGX no longer supports sharpening") public val sharpness: Float,
) {
    init {
        check(minWidth > 0 && minHeight > 0 && renderWidth in minWidth..maxWidth && renderHeight in minHeight..maxHeight) {
            "NGX returned invalid render dimensions $renderWidth x $renderHeight for $quality"
        }
    }
}

/** Reuse an instance when only jitter and reset change between frames. All units are input pixels or milliseconds. */
public data class DlssFrameOptions(
    public val mvScaleX: Float = 1f,
    public val mvScaleY: Float = 1f,
    public val preExposure: Float = 1f,
    public val exposureScale: Float = 1f,
    public val frameTimeMs: Float = 0f,
    public val colorX: Int = 0,
    public val colorY: Int = 0,
    public val depthX: Int = 0,
    public val depthY: Int = 0,
    public val motionX: Int = 0,
    public val motionY: Int = 0,
    public val biasX: Int = 0,
    public val biasY: Int = 0,
    public val outputX: Int = 0,
    public val outputY: Int = 0,
    public val invertIndicatorX: Boolean = false,
    public val invertIndicatorY: Boolean = false,
) {
    init {
        require(mvScaleX.isFinite() && mvScaleY.isFinite() && mvScaleX != 0f && mvScaleY != 0f)
        require(preExposure > 0f && preExposure.isFinite() && exposureScale > 0f && exposureScale.isFinite())
        require(frameTimeMs.isFinite() && frameTimeMs >= 0f)
        require((colorX or colorY or depthX or depthY or motionX or motionY or biasX or biasY or outputX or outputY) >= 0)
    }

    public companion object {
        public val DEFAULT: DlssFrameOptions = DlssFrameOptions()
    }
}

/** Borrowed image and matching view. The caller keeps both alive until the last GPU fence. */
public class DlssVulkanImage(
    public val image: VkImage,
    public val view: VkImageView,
    public val format: VkFormat,
    public val width: Int,
    public val height: Int,
    public val aspectMask: Int = 1,
    public val baseMipLevel: Int = 0,
    public val levelCount: Int = 1,
    public val baseArrayLayer: Int = 0,
    public val layerCount: Int = 1,
) {
    init {
        require(image.device === view.device) { "Vulkan image and view have different owners" }
        require(image.nativeValue != 0L && view.nativeValue != 0L && format != VkFormat.UNDEFINED)
        require(width > 0 && height > 0 && aspectMask != 0)
        require(baseMipLevel >= 0 && levelCount > 0 && baseArrayLayer >= 0 && layerCount > 0)
    }
}
