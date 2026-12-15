package net.echonolix.caelum.dlss.structs

import net.echonolix.caelum.AllocateScope
import net.echonolix.caelum.NValue
import net.echonolix.caelum.calloc
import net.echonolix.caelum.dlss.DlssFlags
import net.echonolix.caelum.dlss.DlssFeatureKind
import net.echonolix.caelum.dlss.DlssQuality

/** Clear reserved bytes before applying the caller's explicit parameters. */
public inline fun CdlCreate.allocate(scope: AllocateScope, block: NValue<CdlCreate>.() -> Unit = {}): NValue<CdlCreate> =
    scope.calloc(this).apply {
        flags = DlssFlags.DEFAULT
        quality = DlssQuality.QUALITY.value
        creationNodeMask = 1u
        visibilityNodeMask = 1u
        block()
    }

public inline fun CdlFrame.allocate(scope: AllocateScope, block: NValue<CdlFrame>.() -> Unit = {}): NValue<CdlFrame> =
    scope.calloc(this).apply {
        mvScaleX = 1f
        mvScaleY = 1f
        preExposure = 1f
        exposureScale = 1f
        block()
    }

public inline fun CdlSettings.allocate(scope: AllocateScope, block: NValue<CdlSettings>.() -> Unit = {}): NValue<CdlSettings> =
    scope.calloc(this).apply {
        quality = DlssQuality.QUALITY.value
        block()
    }

public inline fun CdlVkImage.allocate(scope: AllocateScope, block: NValue<CdlVkImage>.() -> Unit = {}): NValue<CdlVkImage> =
    scope.calloc(this).apply {
        aspectMask = 1u
        levelCount = 1u
        layerCount = 1u
        block()
    }

public inline fun CdlProject.allocate(scope: AllocateScope, block: NValue<CdlProject>.() -> Unit = {}): NValue<CdlProject> =
    scope.calloc(this).apply {
        featureId = DlssFeatureKind.SUPER_RESOLUTION.value
        block()
    }

public inline fun CdlExtensions.allocate(scope: AllocateScope, block: NValue<CdlExtensions>.() -> Unit = {}): NValue<CdlExtensions> =
    scope.calloc(this).apply(block)

public inline fun CdlRequirements.allocate(scope: AllocateScope, block: NValue<CdlRequirements>.() -> Unit = {}): NValue<CdlRequirements> =
    scope.calloc(this).apply(block)

public inline fun CdlVkDevice.allocate(scope: AllocateScope, block: NValue<CdlVkDevice>.() -> Unit = {}): NValue<CdlVkDevice> =
    scope.calloc(this).apply(block)

public inline fun CdlCapabilities.allocate(scope: AllocateScope, block: NValue<CdlCapabilities>.() -> Unit = {}): NValue<CdlCapabilities> =
    scope.calloc(this).apply(block)

public inline fun CdlStats.allocate(scope: AllocateScope, block: NValue<CdlStats>.() -> Unit = {}): NValue<CdlStats> =
    scope.calloc(this).apply(block)

public inline fun CdlD3D12Images.allocate(scope: AllocateScope, block: NValue<CdlD3D12Images>.() -> Unit = {}): NValue<CdlD3D12Images> =
    scope.calloc(this).apply(block)

public inline fun CdlVkImages.allocate(scope: AllocateScope, block: NValue<CdlVkImages>.() -> Unit = {}): NValue<CdlVkImages> =
    scope.calloc(this).apply(block)

public inline fun CdlD3D12Denoise.allocate(scope: AllocateScope, block: NValue<CdlD3D12Denoise>.() -> Unit = {}): NValue<CdlD3D12Denoise> =
    scope.calloc(this).apply(block)

public inline fun CdlVkDenoise.allocate(scope: AllocateScope, block: NValue<CdlVkDenoise>.() -> Unit = {}): NValue<CdlVkDenoise> =
    scope.calloc(this).apply(block)
