package net.echonolix.caelum.fsr

import net.echonolix.caelum.calloc
import net.echonolix.caelum.fsr.structs.*
import net.echonolix.caelum.fsr.unions.*
import net.echonolix.caelum.useAllocateScope
import java.lang.foreign.Arena
import kotlin.test.*

internal class FsrDescriptorTest {
    @Test
    fun anonymousUnionsShareWordsAndRespectArrayStride() = Arena.ofConfined().useAllocateScope {
        val array = calloc(FfxApiResourceDescription, 2L)
        val first = array[0L]
        val second = array[1L]
        assertEquals(32L, second._address - first._address)
        first.usage = 0x1234abcdU
        second.width = 0x80001022U
        second.stride = 0xfe119acbU
        second.alignment = 0x23ffa011U
        assertEquals(0x80001022U, second.size)
        assertEquals(0xfe119acbU, second.height)
        assertEquals(0x23ffa011U, second.depth)
        assertEquals(second.width, second.widthOrSize.size)
        assertEquals(second.height, second.heightOrStride.stride)
        assertEquals(second.depth, second.depthOrAlignment.alignment)
        for (union in listOf(FfxApiWidthOrSize.layout, FfxApiHeightOrStride.layout, FfxApiDepthOrAlignment.layout)) {
            assertEquals(4L, union.byteSize())
            assertEquals(4L, union.byteAlignment())
        }
        second.heightOrStride.height = 102u
        assertEquals(102u, second.stride)
        second.size = 37u
        assertEquals(37u, second.width)
        assertEquals(0x1234abcdU, first.usage)
    }

    @Test
    fun defaultsAndChainValidation() = Arena.ofConfined().useAllocateScope {
        val desc = FfxCreateContextDescUpscale.allocate(this)
        val version = FfxCreateContextDescUpscaleVersion.allocate(this)
        val dx = FfxCreateBackendDX12Desc.allocate(this)
        val vk = FfxCreateBackendVKDesc.allocate(this)
        assertEquals(FFX_UPSCALER_VERSION, version.version)
        assertEquals(0L, desc.header.pNext._address)
        assertEquals(1f, FfxDispatchDescUpscale.allocate(this).preExposure)
        assertFailsWith<IllegalArgumentException> { chain(FsrApi.D3D12, listOf(desc.header, dx.header)) }
        assertFailsWith<IllegalArgumentException> { chain(FsrApi.D3D12, listOf(desc.header, vk.header, version.header)) }
        assertFailsWith<IllegalArgumentException> { chain(FsrApi.D3D12, listOf(desc.header, dx.header, dx.header, version.header)) }
        assertFailsWith<IllegalArgumentException> { chain(FsrApi.D3D12, listOf(desc.header, calloc(FfxApiHeader).ptr())) }
        version.header.pNext = desc.header
        assertFailsWith<IllegalArgumentException> { chain(FsrApi.D3D12, listOf(desc.header, dx.header, version.header)) }
        version.header.pNext = net.echonolix.caelum.nullptr()
        chain(FsrApi.D3D12, listOf(desc.header, dx.header, version.header))
        assertEquals(dx._address, desc.header.pNext._address)
        assertEquals(version._address, dx.header.pNext._address)
        assertEquals(0L, version.header.pNext._address)
    }
}
