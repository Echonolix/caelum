package net.echonolix.caelum.dlss.streamline

import net.echonolix.caelum.dxgi.Dxgi
import net.echonolix.caelum.dxgi.com.ComInterfaces
import net.echonolix.caelum.dxgi.com.ComPtr
import java.nio.file.Path
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

// The SDK owns process-wide state. Gradle forks one JVM per backend.
class StreamlineStartupD3D12Test {
    @Test fun startup() = exercise(SlBackend.D3D12)
}

class StreamlineStartupVulkanTest {
    @Test fun startup() = exercise(SlBackend.VULKAN)
}

// Reference counts are sampled only in this single-threaded integration test.
private fun referenceCount(owner: ComPtr<*>): Int = owner.withAddress { pointer ->
    val add = owner.method(ComPtr.ADD_REF_SLOT, ComPtr.REFERENCE_COUNT_DESCRIPTOR)
    val release = owner.method(ComPtr.RELEASE_SLOT, ComPtr.REFERENCE_COUNT_DESCRIPTOR)
    val retained = add.invokeExact(pointer) as Int
    val remaining = release.invokeExact(pointer) as Int
    assertEquals(retained - 1, remaining)
    remaining
}

private fun exerciseFactory(sl: StreamlineRuntime) {
    // Model a third-party factory that bypassed the interposer during creation.
    Dxgi.createFactory1().use { factory ->
        val baseline = referenceCount(factory)
        val identity = factory.queryInterface(ComInterfaces.IUNKNOWN).use { it.address }
        sl.upgradeD3D12Interface(factory).use { proxy ->
            assertNotEquals(factory.address, proxy.address)
            sl.nativeD3D12Interface(proxy).use { native ->
                assertEquals(identity, native.queryInterface(ComInterfaces.IUNKNOWN).use { it.address })
            }
            sl.upgradeD3D12Interface(proxy).use { same -> assertEquals(proxy.address, same.address) }
            assertEquals(1, referenceCount(proxy))
        }
        sl.nativeD3D12Interface(factory).use { native -> assertEquals(factory.address, native.address) }
        assertEquals(baseline, referenceCount(factory))
    }
}

private fun exercise(backend: SlBackend) {
    val dll = Path.of(System.getProperty("caelum.dlss.sl.native"), "caelum_dlss_sl.dll")
    val sdk = Path.of(System.getenv("CAELUM_STREAMLINE_SDK"))
    // NVIDIA keeps sl.log open until process detach on the no-device path.
    val data = dll.parent.resolve("sl-startup-$backend")
    val project = UUID.fromString("6ee54fc2-f9e3-43b1-91c2-fedc6515e5ab")
    StreamlineRuntime.load(dll, sdk, data, backend, project, "1", frameGeneration = true, superResolution = true).use { sl ->
        if (backend == SlBackend.D3D12) {
            for (name in listOf("CreateDXGIFactory", "CreateDXGIFactory1", "CreateDXGIFactory2", "D3D12CreateDevice")) {
                assertTrue(sl.d3d12ProcAddress(name).address() != 0L)
            }
            assertFailsWith<IllegalStateException> { sl.vkGetInstanceProcAddr }
            exerciseFactory(sl)
        } else {
            assertTrue(sl.vkGetInstanceProcAddr.address() != 0L)
            assertTrue(sl.vkGetDeviceProcAddr.address() != 0L)
            assertFailsWith<IllegalStateException> { sl.d3d12ProcAddress("D3D12CreateDevice") }
        }
        assertFailsWith<IllegalStateException> { sl.beginFrame(0) }
        for (feature in SlFeature.entries) {
            val version = sl.featureVersion(feature)
            val requirements = sl.requirements(feature)
            println("$backend $feature version=$version requirements=$requirements")
            assertEquals(SlVersion(2, 14, 16), version.streamline)
        }
        assertEquals(0, sl.shutdown())
        assertFailsWith<IllegalStateException> { sl.isLoaded(SlFeature.REFLEX) }
    }
}
