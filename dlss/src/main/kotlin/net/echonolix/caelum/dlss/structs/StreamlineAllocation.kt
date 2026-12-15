package net.echonolix.caelum.dlss.structs

import net.echonolix.caelum.AllocateScope
import net.echonolix.caelum.NValue
import net.echonolix.caelum.calloc

/** Reserved bytes are zeroed. Callers still supply required dimensions, camera data and real resources. */
public inline fun CslConfig.allocate(scope: AllocateScope, block: NValue<CslConfig>.() -> Unit = {}): NValue<CslConfig> =
    scope.calloc(this).apply(block)

public inline fun CslDispatch.allocate(scope: AllocateScope, block: NValue<CslDispatch>.() -> Unit = {}): NValue<CslDispatch> =
    scope.calloc(this).apply(block)

public inline fun CslVersion.allocate(scope: AllocateScope, block: NValue<CslVersion>.() -> Unit = {}): NValue<CslVersion> =
    scope.calloc(this).apply(block)

public inline fun CslRequirements.allocate(scope: AllocateScope, block: NValue<CslRequirements>.() -> Unit = {}): NValue<CslRequirements> =
    scope.calloc(this).apply(block)

public inline fun CslFeatureVersion.allocate(scope: AllocateScope, block: NValue<CslFeatureVersion>.() -> Unit = {}): NValue<CslFeatureVersion> =
    scope.calloc(this).apply(block)

public inline fun CslReflexOptions.allocate(scope: AllocateScope, block: NValue<CslReflexOptions>.() -> Unit = {}): NValue<CslReflexOptions> =
    scope.calloc(this).apply(block)

public inline fun CslReflexReport.allocate(scope: AllocateScope, block: NValue<CslReflexReport>.() -> Unit = {}): NValue<CslReflexReport> =
    scope.calloc(this).apply(block)

public inline fun CslReflexState.allocate(scope: AllocateScope, block: NValue<CslReflexState>.() -> Unit = {}): NValue<CslReflexState> =
    scope.calloc(this).apply(block)

public inline fun CslCamera.allocate(scope: AllocateScope, block: NValue<CslCamera>.() -> Unit = {}): NValue<CslCamera> =
    scope.calloc(this).apply(block)

public inline fun CslFrame.allocate(scope: AllocateScope, block: NValue<CslFrame>.() -> Unit = {}): NValue<CslFrame> =
    scope.calloc(this).apply(block)

public inline fun CslDlssGOptions.allocate(scope: AllocateScope, block: NValue<CslDlssGOptions>.() -> Unit = {}): NValue<CslDlssGOptions> =
    scope.calloc(this).apply {
        numFramesToGenerate = 1u
        block()
    }

public inline fun CslDlssGState.allocate(scope: AllocateScope, block: NValue<CslDlssGState>.() -> Unit = {}): NValue<CslDlssGState> =
    scope.calloc(this).apply(block)

public inline fun CslDlssOptions.allocate(scope: AllocateScope, block: NValue<CslDlssOptions>.() -> Unit = {}): NValue<CslDlssOptions> =
    scope.calloc(this).apply {
        outputWidth = UInt.MAX_VALUE
        outputHeight = UInt.MAX_VALUE
        preExposure = 1f
        exposureScale = 1f
        hdr = 1u
        block()
    }

public inline fun CslDlssSettings.allocate(scope: AllocateScope, block: NValue<CslDlssSettings>.() -> Unit = {}): NValue<CslDlssSettings> =
    scope.calloc(this).apply(block)

public inline fun CslConstants.allocate(scope: AllocateScope, block: NValue<CslConstants>.() -> Unit = {}): NValue<CslConstants> =
    scope.calloc(this).apply {
        motionVectorsInvalidValue = Float.MAX_VALUE
        minRelativeLinearDepthObjectSeparation = 40f
        block()
    }

public inline fun CslTag.allocate(scope: AllocateScope, block: NValue<CslTag>.() -> Unit = {}): NValue<CslTag> =
    scope.calloc(this).apply {
        state = UInt.MAX_VALUE
        block()
    }
