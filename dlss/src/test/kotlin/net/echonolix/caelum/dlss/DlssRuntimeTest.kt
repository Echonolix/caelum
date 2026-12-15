package net.echonolix.caelum.dlss

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.asAllocateScope
import net.echonolix.caelum.dlss.structs.*
import net.echonolix.caelum.dxgi.com.*
import net.echonolix.caelum.vulkan.enums.VkFormat
import net.echonolix.caelum.vulkan.handles.*
import org.junit.jupiter.api.io.TempDir
import java.lang.foreign.Arena
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_FLOAT
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class DlssRuntimeTest {
    @TempDir lateinit var temp: Path

    private fun project(): DlssProject = DlssProject(
        UUID.fromString("9569fc6b-fac5-46c9-8865-b84dab330faf"), "試作-1.0",
        temp.resolve("記錄"), Files.createFile(temp.resolve("nvngx_dlss.dll")),
    )

    private fun com(name: String, address: Long): ComRef<IUnknown> = ComRef.borrow(
        MemorySegment.ofAddress(address), ComInterface(name, ComInterfaces.IUNKNOWN.iid, 3),
    )

    private val adapter = com("IDXGIAdapter1", 0x2000)
    private val device = com("ID3D12Device", 0x2300)
    private val command = com("ID3D12GraphicsCommandList4", 0x2400)
    private fun image(n: Int) = com("ID3D12Resource", 0x3000L + n)

    private class OwnedCom(arena: Arena, type: String) {
        val references = AtomicInteger(1)
        val owner: ComPtr<IUnknown>

        init {
            val table = arena.allocate(ADDRESS, 3)
            val linker = Linker.nativeLinker()
            for ((slot, method) in listOf("incrementAndGet", "decrementAndGet").withIndex()) {
                val count = MethodHandles.lookup().findVirtual(
                    AtomicInteger::class.java, method, MethodType.methodType(Int::class.javaPrimitiveType),
                ).bindTo(references)
                val callback = MethodHandles.dropArguments(count, 0, MemorySegment::class.java)
                table.setAtIndex(ADDRESS, slot + 1L, linker.upcallStub(callback, ComPtr.REFERENCE_COUNT_DESCRIPTOR, arena))
            }
            val instance = arena.allocate(ADDRESS)
            instance.set(ADDRESS, 0, table)
            owner = ComPtr.adopt(instance, ComInterface(type, ComInterfaces.IUNKNOWN.iid, 3))
        }
    }

    @Test
    fun ownedDeviceSurvivesItsCallerAndAllFrameLocksCoverTheNativeCall() {
        val p = project()
        Arena.ofConfined().use { scope ->
            val owned = OwnedCom(scope, "ID3D12Device")
            val list = OwnedCom(scope, "ID3D12GraphicsCommandList")
            val images = List(6) { OwnedCom(scope, "ID3D12Resource") }
            val refs = images.map { it.owner }
            TestBridge().use { stub ->
                stub.inspect = { name, _ ->
                    if (name == "evaluate_d3d12") {
                        assertTrue(Thread.holdsLock(list.owner))
                        assertTrue(refs.all(Thread::holdsLock))
                    }
                }
                stub.runtime().use { runtime ->
                    stub.failures["init_d3d12"] = 0xbad00002L
                    assertFailsWith<DlssException> { runtime.createD3D12Session(p, owned.owner) }
                    assertEquals(1, owned.references.get())
                    assertEquals(listOf("init_d3d12"), stub.calls)
                    stub.failures.clear()
                    runtime.createD3D12Session(p, owned.owner).use { session ->
                        assertEquals(2, owned.references.get())
                        owned.owner.close()
                        assertEquals(1, owned.references.get())
                        val settings = session.optimalSettings(1920, 1080)
                        session.createFeature(list.owner, settings).use { feature ->
                            feature.evaluate(list.owner, refs[0], refs[1], refs[2], refs[3], 0f, 0f, true, refs[4], refs[5])
                        }
                    }
                    assertEquals(0, owned.references.get())
                }
            }
            assertTrue(images.all { it.references.get() == 1 })
            list.owner.close()
            refs.forEach { it.close() }
            assertTrue(images.all { it.references.get() == 0 })
        }
    }

    @Test
    fun rawResultAndGeneratedDefaults() {
        assertTrue(DlssResult(1uL).succeeded)
        assertTrue(DlssResult(0xbae00001uL).succeeded)
        assertFalse(DlssResult(0xbadfffffuL).succeeded)
        val status = DlssResult(0x00000005bad00001uL)
        assertFalse(status.succeeded)
        assertEquals(5, status.bridgeError)
        assertEquals(0xbad00001u, status.ngxResult)
        Arena.ofConfined().use { arena ->
            val scope = arena.asAllocateScope()
            val c = CdlCreate.allocate(scope) { outputWidth = 1920u }
            assertEquals(1920u, c.outputWidth)
            assertEquals(3u, c.flags)
            assertEquals(1u, c.creationNodeMask)
            assertEquals(1u, c.visibilityNodeMask)
            assertEquals(0.toUByte(), c.outputSubrects)
            assertEquals(0.toUByte(), c.packedRoughness)
            assertEquals(0.toUByte(), c.linearDepth)
            assertEquals(1u, CdlProject.allocate(scope).featureId)
            assertEquals(0L, CdlD3D12Denoise.allocate(scope).specularHitDistance._address)
            assertEquals(0L, CdlVkDenoise.allocate(scope).roughness.image._address)
            val f = CdlFrame.allocate(scope)
            assertEquals(1f, f.mvScaleX)
            assertEquals(1f, f.exposureScale)
            assertEquals(0u, f.transparencyX)
            assertEquals(0f, f.sharpness)
            assertEquals(1u, CdlVkImage.allocate(scope).layerCount)
            assertEquals(0L, CdlVkImages.allocate(scope).bias.image._address)
        }
        assertFailsWith<IllegalArgumentException> { DlssCreateOptions(flags = 0x80000000u) }
        assertFailsWith<IllegalArgumentException> { DlssFrameOptions(mvScaleY = Float.NaN) }
    }

    @Test
    fun missingFeatureAndVersionMismatchStopBeforeInit() {
        for (version in listOf("cdl_abi_version", "cdl_sdk_version", "cdl_ngx_version")) {
            TestBridge().use { stub ->
                stub.wrongVersion(version)
                assertFailsWith<DlssAbiException> { stub.runtime() }
                assertTrue(stub.calls.isEmpty())
            }
        }
        TestBridge().use { stub ->
            stub.missingSymbol = "cdl_create_vk"
            assertFailsWith<UnsatisfiedLinkError> { stub.runtime() }
        }
        assertFailsWith<IllegalArgumentException> { DlssRuntime.load(temp.resolve("missing.dll")) }
        val p = project()
        TestBridge().use { stub ->
            stub.runtime().use { runtime ->
                assertFailsWith<IllegalArgumentException> {
                    runtime.createD3D12Session(p.copy(featureDll = temp.resolve("absent/nvngx_dlss.dll")), device)
                }
                assertFailsWith<IllegalArgumentException> { runtime.createD3D12Session(p, adapter) }
                assertTrue(stub.calls.isEmpty())
                runtime.createD3D12Session(p, device).close()
            }
        }
    }

    @Test
    fun d3d12LifecycleAndFrameContents() {
        val p = project().copy(applicationId = 0xfeedcafe00010001uL)
        TestBridge().use { stub ->
            var evaluations = 0
            var frameAddress = 0L
            stub.inspect = { name, args ->
                when (name) {
                    "d3d12_requirements", "init_d3d12" -> stub.assertProject(args[0], p)
                    "create_d3d12" -> {
                        val c = NPointer<CdlCreate>(args[3].address())
                        assertEquals(11u, c.preset)
                        assertEquals(3u, c.flags)
                        assertEquals(1920u, c.outputWidth)
                        assertEquals(720u, c.renderHeight)
                    }
                    "evaluate_d3d12" -> {
                        val f = NPointer<CdlFrame>(args[3].address())
                        val r = NPointer<CdlD3D12Images>(args[4].address())
                        assertEquals(command.address, args[1].address())
                        assertEquals(0x3001L, r.color._address)
                        assertEquals(0x3002L, r.depth._address)
                        assertEquals(0x3003L, r.motion._address)
                        assertEquals(0x3004L, r.output._address)
                        assertEquals(-0.375f, f.jitterX)
                        assertEquals(0.25f, f.jitterY)
                        if (evaluations++ == 0) {
                            frameAddress = f._address
                            assertEquals(0x3005L, r.exposure._address)
                            assertEquals(0x3006L, r.bias._address)
                            assertEquals(1.toUByte(), f.reset)
                            assertEquals(1200u, f.renderWidth)
                            assertEquals(2.5f, f.mvScaleX)
                            assertEquals(16.5f, f.frameTimeMs)
                        } else {
                            assertEquals(frameAddress, f._address)
                            assertEquals(0L, r.exposure._address)
                            assertEquals(0L, r.bias._address)
                            assertEquals(0.toUByte(), f.reset)
                            assertEquals(1280u, f.renderWidth)
                            assertEquals(1f, f.mvScaleX)
                        }
                    }
                }
            }
            val runtime = stub.runtime()
            val requirement = runtime.d3d12Requirements(p, adapter)
            assertTrue(requirement.supported)
            assertEquals("10.0.1", requirement.minOsVersion)
            assertEquals(0xf0000301u, requirement.minHardware)
            val session = runtime.createD3D12Session(p, device)
            assertFailsWith<IllegalStateException> { runtime.createD3D12Session(p, device) }
            assertFailsWith<IllegalStateException> { runtime.close() }
            assertTrue(session.capabilities.available)
            assertNull(session.capabilities.minDriverMinor)
            assertEquals(589u, session.capabilities.minDriverMajor)
            assertEquals(0xf000000011112222uL, session.stats().allocatedBytes)
            val settings = session.optimalSettings(1920, 1080)
            val feature = session.createFeature(command, settings, DlssCreateOptions(preset = DlssPreset.K))
            assertFailsWith<IllegalStateException> { session.close() }
            assertEquals(1u, feature.evaluate(command, image(1), image(2), image(3), image(4), -0.375f, 0.25f, true,
                image(5), image(6), renderWidth = 1200, options = DlssFrameOptions(mvScaleX = 2.5f, frameTimeMs = 16.5f)))
            assertEquals(1u, feature.evaluate(command, image(1), image(2), image(3), image(4), -0.375f, 0.25f, false))
            assertFailsWith<IllegalArgumentException> {
                feature.evaluate(command, image(1), image(2), image(3), image(4), 0f, 0f, false, renderWidth = 1441)
            }
            assertEquals(2, evaluations)
            feature.close()
            feature.close()
            assertFailsWith<IllegalStateException> {
                feature.evaluate(command, image(1), image(2), image(3), image(4), 0f, 0f, false)
            }
            session.close()
            session.close()
            assertFailsWith<IllegalStateException> { session.stats() }
            assertEquals(listOf("release", "destroy", "destroy", "shutdown"), stub.calls.takeLast(4))
            runtime.createD3D12Session(p, device).close()
            runtime.close()
            runtime.close()
            assertFailsWith<IllegalStateException> { runtime.d3d12Requirements(p, adapter) }
        }
    }

    @Test
    fun rollbackPreservesPrimaryAndCleanupResults() {
        val p = project()
        TestBridge().use { stub ->
            stub.runtime().use { runtime ->
                stub.failures["read_capabilities"] = 0xbad00003L
                stub.failures["destroy"] = 0xbad00004L
                stub.failures["shutdown"] = 0xbad00005L
                val failure = assertFailsWith<DlssException> { runtime.createD3D12Session(p, device) }
                assertEquals(0xbad00003u, failure.ngxResult)
                assertEquals(listOf(0xbad00004u, 0xbad00005u), failure.suppressed.map { (it as DlssException).ngxResult })
                assertEquals("controlled NGX failure", failure.diagnostic)
                stub.failures.clear()
                runtime.createD3D12Session(p, device).use { session ->
                    val settings = session.optimalSettings(1920, 1080)
                    stub.failures["create_d3d12"] = 0xbad00002L
                    assertFailsWith<DlssException> { session.createFeature(command, settings) }
                    assertEquals(listOf("allocate", "create_d3d12", "destroy"), stub.calls.takeLast(3))
                    stub.failures.clear()
                    stub.nullOwnerAt = "create_d3d12"
                    assertFailsWith<IllegalStateException> { session.createFeature(command, settings) }
                    assertEquals("destroy", stub.calls.last())
                    stub.nullOwnerAt = null
                    val feature = session.createFeature(command, settings)
                    stub.failures["evaluate_d3d12"] = 3L shl 32
                    val eval = assertFailsWith<DlssException> {
                        feature.evaluate(command, image(1), image(2), image(3), image(4), 0f, 0f, false)
                    }
                    assertEquals(3, eval.bridgeError)
                    assertEquals("NGX_D3D12_EVALUATE_DLSS_EXT", eval.operation)
                    stub.failures["release"] = 0xbad00011L
                    assertFailsWith<DlssException> { feature.close() }
                    feature.close()
                    assertEquals(listOf("release", "destroy"), stub.calls.takeLast(2))
                }
            }
        }
    }

    @Test
    fun unsupportedIsReportedAndConcurrentOwnersStayIndependent() {
        val p = project()
        TestBridge().use { stub ->
            stub.runtime().use { runtime ->
                stub.available = false
                assertFalse(runtime.d3d12Requirements(p, adapter).supported)
                val first = runtime.createD3D12Session(p, device)
                assertFalse(first.capabilities.available)
                assertEquals(0xbad00001u, first.capabilities.featureInitResult)
                assertFailsWith<IllegalStateException> { first.optimalSettings(1920, 1080) }
                stub.available = true
                runtime.createD3D12Session(p, com("ID3D12Device", 0x9900)).use { second ->
                    val settings = second.optimalSettings(1920, 1080)
                    assertFailsWith<IllegalArgumentException> { first.createFeature(command, settings) }
                    first.close()
                    val wrongThread = CompletableFuture.supplyAsync { runCatching { second.close() }.exceptionOrNull() }.join()
                    assertIs<IllegalStateException>(wrongThread)
                    second.createFeature(command, settings).close()
                }
                assertEquals(2, stub.calls.count { it == "shutdown" })
            }
        }
    }

    @Test
    fun rayReconstructionUsesSeparateCapabilitiesMatricesAndResources() {
        val p = project().copy(featureDll = Files.createFile(temp.resolve("nvngx_dlssd.dll")), feature = DlssFeatureKind.RAY_RECONSTRUCTION)
        val view = FloatArray(16) { it + .25f }
        val projection = FloatArray(16) { it - .75f }
        TestBridge().use { stub ->
            stub.inspect = { name, args ->
                when (name) {
                    "init_d3d12", "d3d12_requirements" -> stub.assertProject(args[0], p)
                    "create_d3d12" -> {
                        val c = NPointer<CdlCreate>(args[3].address())
                        assertEquals(6u, c.preset)
                        assertEquals(1.toUByte(), c.packedRoughness)
                        assertEquals(1.toUByte(), c.linearDepth)
                    }
                    "evaluate_dlssd_d3d12" -> {
                        val a = NPointer<CdlD3D12Denoise>(args[4].address())
                        assertEquals(image(1).address, a.images.color._address)
                        assertEquals(image(4).address, a.images.output._address)
                        assertEquals(image(5).address, a.diffuseAlbedo._address)
                        assertEquals(image(6).address, a.specularAlbedo._address)
                        assertEquals(image(7).address, a.normals._address)
                        assertEquals(0L, a.roughness._address)
                        assertEquals(image(8).address, a.diffuseHitDistance._address)
                        assertEquals(image(9).address, a.specularHitDistance._address)
                        assertContentEquals(view, MemorySegment.ofAddress(a.worldToView._address).reinterpret(64).toArray(JAVA_FLOAT))
                        assertContentEquals(projection, MemorySegment.ofAddress(a.viewToClip._address).reinterpret(64).toArray(JAVA_FLOAT))
                        assertEquals(1.toUByte(), NPointer<CdlFrame>(args[3].address()).reset)
                    }
                }
            }
            stub.runtime().use { runtime ->
                assertFailsWith<IllegalArgumentException> {
                    runtime.d3d12Requirements(p.copy(feature = DlssFeatureKind.SUPER_RESOLUTION), adapter)
                }
                assertTrue(runtime.d3d12Requirements(p, adapter).supported)
                runtime.createD3D12Session(p, device).use { session ->
                    val settings = session.optimalSettings(1920, 1080)
                    assertFailsWith<IllegalArgumentException> { session.createFeature(command, settings) }
                    val options = DlssdCreateOptions(packedRoughness = true, linearDepth = true, preset = DlssdPreset.F)
                    session.createRayReconstructionFeature(command, settings, options).use { feature ->
                        fun eval(roughness: ComRef<*>?, matrix: FloatArray) = feature.evaluate(
                            command, image(1), image(2), image(3), image(4), image(5), image(6), image(7),
                            roughness, matrix, projection, -.25f, .125f, true, image(8), image(9),
                        )
                        assertFailsWith<IllegalArgumentException> { eval(image(10), view) }
                        assertFailsWith<IllegalArgumentException> { eval(null, FloatArray(15)) }
                        assertEquals(1u, eval(null, view))
                        assertEquals(1, stub.calls.count { it == "evaluate_dlssd_d3d12" })
                        assertFalse("evaluate_d3d12" in stub.calls)
                    }
                }
                assertEquals(listOf("release", "destroy", "destroy", "shutdown"), stub.calls.takeLast(4))
            }
        }
    }

    @Test
    fun vulkanDispatchChecksObjectIdentityEvenWhenHandleBitsMatch() {
        val p = project()
        val instance = object : VkInstance, VkInstanceHandle by VkInstanceHandle.fromNativeData(0x1010) {
            override val funcContainer: VkInstanceFuncContainer get() = error("No driver calls")
        }
        val physical = VkPhysicalDevice.fromNativeData(instance, 0x2020)
        fun logical(): VkDevice = object : VkDevice, VkDeviceHandle by VkDeviceHandle.fromNativeData(0x3030),
            VkPhysicalDeviceContainer by physical {
            override val funcContainer: VkDeviceFuncContainer get() = error("No driver calls")
        }
        val dev = logical()
        val other = logical()
        fun commandBuffer(owner: VkDevice) = VkCommandBuffer.fromNativeData(VkCommandPool.fromNativeData(owner, 0x4040), 0x5050)
        fun texture(index: Long, owner: VkDevice = dev) = DlssVulkanImage(
            VkImage.fromNativeData(owner, 0x6000 + index), VkImageView.fromNativeData(owner, 0x7000 + index),
            VkFormat.R16G16B16A16_SFLOAT, 1920, 1080, baseMipLevel = index.toInt(),
        )
        val gipa = MemorySegment.ofAddress(0x8080)
        val gdpa = MemorySegment.ofAddress(0x9090)
        TestBridge().use { stub ->
            stub.inspect = { name, args ->
                when (name) {
                    "vk_instance_extensions", "vk_device_extensions", "vk_requirements" -> stub.assertProject(args[0], p)
                    "init_vk" -> {
                        stub.assertProject(args[0], p)
                        val info = NPointer<CdlVkDevice>(args[1].address())
                        assertEquals(0x1010L, info.instance._address)
                        assertEquals(0x2020L, info.physicalDevice._address)
                        assertEquals(0x3030L, info.device._address)
                        assertEquals(gipa.address(), info.getInstanceProcAddr._address)
                        assertEquals(gdpa.address(), info.getDeviceProcAddr._address)
                    }
                    "evaluate_vk" -> {
                        val r = NPointer<CdlVkImages>(args[4].address())
                        assertEquals(0x6001L, r.color.image._address)
                        assertEquals(0x7002L, r.depth.view._address)
                        assertEquals(3u, r.motion.baseMipLevel)
                        assertEquals(0x6004L, r.output.image._address)
                        assertEquals(0L, r.exposure.image._address)
                    }
                }
            }
            stub.runtime().use { runtime ->
                val extensions = runtime.vulkanInstanceExtensions(p)
                assertEquals(listOf("VK_vk_instance_extensions", "VK_another"), extensions)
                assertFailsWith<IllegalArgumentException> { runtime.checkVulkanExtensions(p, physical, extensions.toSet(), emptySet()) }
                assertTrue(runtime.vulkanRequirements(p, physical).supported)
                assertFailsWith<IllegalArgumentException> { runtime.createVulkanSession(p, dev, gipa, MemorySegment.NULL) }
                runtime.createVulkanSession(p, dev, gipa, gdpa).use { session ->
                    val settings = session.optimalSettings(1920, 1080)
                    assertFailsWith<IllegalArgumentException> { session.createFeature(commandBuffer(other), settings) }
                    val cmd = commandBuffer(dev)
                    session.createFeature(cmd, settings).use { feature ->
                        assertFailsWith<IllegalArgumentException> {
                            feature.evaluate(cmd, texture(1), texture(2, other), texture(3), texture(4), 0f, 0f, true)
                        }
                        assertEquals(1u, feature.evaluate(cmd, texture(1), texture(2), texture(3), texture(4), 0f, 0f, true))
                    }
                    assertFailsWith<IllegalArgumentException> { session.createRayReconstructionFeature(cmd, settings) }
                }
                val rr = p.copy(featureDll = Files.createFile(temp.resolve("nvngx_dlssd.dll")), feature = DlssFeatureKind.RAY_RECONSTRUCTION)
                var evaluations = 0
                stub.inspect = { name, args ->
                    if (name == "init_vk") stub.assertProject(args[0], rr)
                    if (name == "evaluate_dlssd_vk") {
                        val r = NPointer<CdlVkDenoise>(args[4].address())
                        assertEquals(0x6001L, r.images.color.image._address)
                        assertEquals(0x6004L, r.images.output.image._address)
                        assertEquals(0x7005L, r.diffuseAlbedo.view._address)
                        assertEquals(0x6006L, r.specularAlbedo.image._address)
                        assertEquals(7u, r.normals.baseMipLevel)
                        assertEquals(0x6008L, r.roughness.image._address)
                        assertEquals(if (evaluations++ == 0) 0x6009L else 0L, r.specularHitDistance.image._address)
                    }
                }
                runtime.createVulkanSession(rr, dev, gipa, gdpa).use { session ->
                    val settings = session.optimalSettings(1920, 1080)
                    val cmd = commandBuffer(dev)
                    session.createRayReconstructionFeature(cmd, settings).use { feature ->
                        fun eval(hit: DlssVulkanImage?) = feature.evaluate(
                            cmd, texture(1), texture(2), texture(3), texture(4), texture(5), texture(6), texture(7), texture(8),
                            FloatArray(16), FloatArray(16), .25f, 0f, false, specularHitDistance = hit,
                        )
                        assertFailsWith<IllegalArgumentException> { eval(texture(9, other)) }
                        assertEquals(1u, eval(texture(9)))
                        assertEquals(1u, eval(null))
                        assertEquals(2, evaluations)
                    }
                }
            }
        }
    }
}
