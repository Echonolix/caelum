package net.echonolix.caelum.fsr

import net.echonolix.caelum.AllocateScope
import net.echonolix.caelum.NPointer
import net.echonolix.caelum.NType
import net.echonolix.caelum.asAllocateScope
import net.echonolix.caelum.fsr.structs.*
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.*

internal val NPointer<*>.segment: MemorySegment get() = MemorySegment.ofAddress(_address)
internal fun MemorySegment.pointer(): NPointer<NType> = NPointer(address())

internal fun NPointer<FfxApiDimensions2D>.write(extent: FsrExtent) {
    width = extent.width.toUInt()
    height = extent.height.toUInt()
}

internal fun String.Companion.fromFfx(address: Long): String {
    check(address != 0L) { "FSR returned a null provider name" }
    return MemorySegment.ofAddress(address).reinterpret(4096).getString(0L)
}

/** Link only our own freshly initialized nodes. Do not walk an arbitrary native pNext. */
internal fun chain(api: FsrApi, nodes: List<NPointer<FfxApiHeader>>) {
    val head = nodes.first()
    val tags = mutableSetOf<ULong>()
    for (node in nodes) {
        require(node._address != 0L && node.pNext._address == 0L) { "Expected an unlinked FFX descriptor" }
        val tag = node.type
        require(tag != 0uL && tags.add(tag)) { "Missing or repeated FFX descriptor type $tag" }
        when (tag) {
            FFX_API_CREATE_CONTEXT_DESC_TYPE_BACKEND_DX12,
            FFX_API_CREATE_CONTEXT_DESC_TYPE_BACKEND_DX12_ALLOCATION_CALLBACKS -> require(api == FsrApi.D3D12)
            FFX_API_CREATE_CONTEXT_DESC_TYPE_BACKEND_VK,
            FFX_API_CREATE_CONTEXT_DESC_TYPE_BACKEND_VK_ALLOCATION_CALLBACKS -> require(api == FsrApi.VULKAN)
        }
    }
    if (head.type == FFX_API_CREATE_CONTEXT_DESC_TYPE_UPSCALE) {
        require(FFX_API_CREATE_CONTEXT_DESC_TYPE_UPSCALE_VERSION in tags) { "Missing FSR API version" }
        require(FFX_API_CREATE_CONTEXT_DESC_TYPE_BACKEND_DX12 in tags || FFX_API_CREATE_CONTEXT_DESC_TYPE_BACKEND_VK in tags)
    }
    for (i in 1 until nodes.size) nodes[i - 1].pNext = nodes[i]
}

internal class FsrQueries(
    private val backend: FsrBackend<*>,
    private val cell: MemorySegment = MemorySegment.NULL,
    private val provider: FsrVersion? = null,
) {
    private val runtime = backend.runtime

    private fun query(head: NPointer<FfxApiHeader>, scope: AllocateScope, hasDevice: Boolean = false) {
        if (cell.address() == 0L) {
            backend.link(head, scope, provider, hasDevice)
        }
        val status = backend.withDevice { runtime.raw.ffxQuery(cell, head.segment) }
        runtime.checkResult("ffxQuery(0x${head.type.toString(16)})", status, provider)
    }

    fun versions(createType: ULong = FFX_API_CREATE_CONTEXT_DESC_TYPE_UPSCALE): List<FsrVersion> = Arena.ofConfined().use { arena ->
        val scope = arena.asAllocateScope()
        val count = arena.allocate(JAVA_LONG)
        val desc = FfxQueryDescGetVersions.allocate(scope) {
            createDescType = createType
            device = backend.devicePointer(scope)
            outputCount = NPointer(count.address())
        }
        query(desc.header, scope, hasDevice = true)
        val capacity = count.get(JAVA_LONG, 0)
        if (capacity == 0L) return emptyList()
        check(capacity in 1..Int.MAX_VALUE.toLong()) { "Invalid FSR version count $capacity" }
        val ids = arena.allocate(JAVA_LONG, capacity)
        val names = arena.allocate(ADDRESS, capacity)
        desc.versionIds = NPointer(ids.address())
        desc.versionNames = NPointer(names.address())
        query(desc.header, scope, hasDevice = true)
        val size = count.get(JAVA_LONG, 0)
        check(size in 0..capacity) { "FSR returned $size versions for $capacity entries" }
        List(size.toInt()) { i ->
            val id = ids.getAtIndex(JAVA_LONG, i.toLong()).toULong()
            val name = String.fromFfx(names.getAtIndex(ADDRESS, i.toLong()).address())
            FsrVersion(id, name)
        }
    }

    fun providerVersion(): FsrVersion = Arena.ofConfined().use { arena ->
        val scope = arena.asAllocateScope()
        val desc = FfxQueryGetProviderVersion.allocate(scope)
        query(desc.header, scope)
        check(desc.versionId != 0uL) { "FSR returned an invalid active provider ID" }
        FsrVersion(desc.versionId, String.fromFfx(desc.versionName._address))
    }

    fun ratio(quality: FsrQuality): Float = Arena.ofConfined().use { arena ->
        val scope = arena.asAllocateScope()
        val output = arena.allocate(JAVA_FLOAT)
        val desc = FfxQueryDescUpscaleGetUpscaleRatioFromQualityMode.allocate(scope) {
            qualityMode = quality.value
            pOutUpscaleRatio = NPointer(output.address())
        }
        query(desc.header, scope)
        output.get(JAVA_FLOAT, 0).also { check(it.isFinite() && it > 0f) { "Invalid FSR ratio $it" } }
    }

    fun renderSize(display: FsrExtent, quality: FsrQuality): FsrExtent = Arena.ofConfined().use { arena ->
        val scope = arena.asAllocateScope()
        val width = arena.allocate(JAVA_INT)
        val height = arena.allocate(JAVA_INT)
        val desc = FfxQueryDescUpscaleGetRenderResolutionFromQualityMode.allocate(scope) {
            displayWidth = display.width.toUInt()
            displayHeight = display.height.toUInt()
            qualityMode = quality.value
            pOutRenderWidth = NPointer(width.address())
            pOutRenderHeight = NPointer(height.address())
        }
        query(desc.header, scope)
        FsrExtent(width.get(JAVA_INT, 0), height.get(JAVA_INT, 0))
    }

    fun phaseCount(renderWidth: Int, displayWidth: Int): Int = Arena.ofConfined().use { arena ->
        require(renderWidth > 0 && displayWidth > 0)
        val scope = arena.asAllocateScope()
        val output = arena.allocate(JAVA_INT)
        val desc = FfxQueryDescUpscaleGetJitterPhaseCount.allocate(scope) {
            this.renderWidth = renderWidth.toUInt()
            this.displayWidth = displayWidth.toUInt()
            pOutPhaseCount = NPointer(output.address())
        }
        query(desc.header, scope)
        output.get(JAVA_INT, 0).also { check(it > 0) { "Invalid FSR jitter phase count $it" } }
    }

    fun offset(index: Int, phaseCount: Int): FsrJitter = Arena.ofConfined().use { arena ->
        require(index >= 0 && phaseCount > 0)
        val scope = arena.asAllocateScope()
        val x = arena.allocate(JAVA_FLOAT)
        val y = arena.allocate(JAVA_FLOAT)
        val desc = FfxQueryDescUpscaleGetJitterOffset.allocate(scope) {
            this.index = index
            this.phaseCount = phaseCount
            pOutX = NPointer(x.address())
            pOutY = NPointer(y.address())
        }
        query(desc.header, scope)
        FsrJitter(x.get(JAVA_FLOAT, 0), y.get(JAVA_FLOAT, 0))
    }

    fun requirements(): FsrResourceRequirements = Arena.ofConfined().use { arena ->
        val scope = arena.asAllocateScope()
        val desc = FfxQueryDescUpscaleGetResourceRequirements.allocate(scope)
        query(desc.header, scope)
        FsrResourceRequirements(desc.required_resources, desc.optional_resources)
    }

    fun memory(): FsrMemoryUsage = Arena.ofConfined().use { arena ->
        val scope = arena.asAllocateScope()
        val usage = FfxApiEffectMemoryUsage.allocate(scope)
        val desc = FfxQueryDescUpscaleGetGPUMemoryUsage.allocate(scope) {
            gpuMemoryUsageUpscaler = usage.ptr()
        }
        query(desc.header, scope)
        FsrMemoryUsage(usage.totalUsageInBytes, usage.aliasableUsageInBytes)
    }

    fun memoryV2(render: FsrExtent, upscale: FsrExtent, flags: UInt): FsrMemoryUsage = Arena.ofConfined().use { arena ->
        val scope = arena.asAllocateScope()
        val usage = FfxApiEffectMemoryUsage.allocate(scope)
        val desc = FfxQueryDescUpscaleGetGPUMemoryUsageV2.allocate(scope) {
            device = backend.devicePointer(scope)
            maxRenderSize.write(render)
            maxUpscaleSize.write(upscale)
            this.flags = flags
            gpuMemoryUsageUpscaler = usage.ptr()
        }
        query(desc.header, scope, hasDevice = true)
        FsrMemoryUsage(usage.totalUsageInBytes, usage.aliasableUsageInBytes)
    }
}
