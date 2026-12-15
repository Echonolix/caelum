package net.echonolix.caelum.fsr

import net.echonolix.caelum.directx.DirectXVersion
import net.echonolix.caelum.directx.api.DirectXApiCatalog
import net.echonolix.caelum.dxgi.com.*
import java.lang.foreign.Arena
import java.lang.foreign.MemoryLayout.PathElement.groupElement
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.*

/** Retain the D3D12 device, lists and resources through the last fence. */
public class FsrD3D12Context internal constructor(
    public val backend: FsrD3D12Backend,
    state: FsrState,
    version: FsrVersion,
) : FsrContext(state, version) {
    private var lastCommand: ComRef<*>? = null

    /** Copies GetDesc immediately. The resulting binding borrows [resource]. */
    public fun image(resource: ComRef<*>, state: UInt = 4u, additionalUsage: UInt = 0u): FsrResource {
        requireOpen()
        return D3D12.bind(this, backend.device, resource, state, additionalUsage)
    }

    public fun dispatch(commandList: ComRef<*>, frame: FsrFrame) {
        recordOn(commandList) { record(it, frame) }
    }

    public fun generateReactiveMask(commandList: ComRef<*>, frame: FsrReactiveMask) {
        recordOn(commandList) { recordMask(it, frame) }
    }

    private fun recordOn(commandList: ComRef<*>, action: (MemorySegment) -> Unit) {
        requireOpen()
        commandList.accessAddress {
            if (lastCommand !== commandList) {
                require(D3D12.commandPattern.matches(commandList.type.name)) { "Expected ID3D12GraphicsCommandList" }
                D3D12.checkOwner(backend.device, commandList)
                lastCommand = commandList
            }
            action(it)
        }
    }
}

internal fun <R> ComRef<*>.accessAddress(action: (MemorySegment) -> R): R =
    if (this is ComPtr<*>) withAddress(action) else action(segment)

internal object D3D12 {
    val resourcePattern = Regex("ID3D12Resource[0-9]*")
    val commandPattern = Regex("ID3D12GraphicsCommandList[0-9]*")
    private val profile = DirectXApiCatalog.profile(DirectXVersion.DIRECT3D_12)
    private val getDevice = profile.primary.requireInterface("ID3D12DeviceChild").requireMethod("GetDevice")
    private val getDesc = profile.primary.requireInterface("ID3D12Resource").requireMethod("GetDesc")
    private val deviceSignature = getDevice.functionDescriptor(profile.types)
    private val descSignature = getDesc.functionDescriptor(profile.types)
    val descLayout = profile.types.layout("D3D12_RESOURCE_DESC")
    private val dimension = descLayout.byteOffset(groupElement("Dimension"))
    private val format = descLayout.byteOffset(groupElement("Format"))
    private val width = descLayout.byteOffset(groupElement("Width"))
    private val height = descLayout.byteOffset(groupElement("Height"))
    private val layers = descLayout.byteOffset(groupElement("DepthOrArraySize"))
    private val levels = descLayout.byteOffset(groupElement("MipLevels"))
    private val flags = descLayout.byteOffset(groupElement("Flags"))

    fun bind(owner: Any, device: ComRef<*>, resource: ComRef<*>, state: UInt, additionalUsage: UInt): FsrResource {
        require(resourcePattern.matches(resource.type.name)) { "Expected ID3D12Resource" }
        return resource.accessAddress { address ->
            checkOwner(device, resource)
            FsrResource(owner, address.address(), resource, describe(resource, address, additionalUsage), state)
        }
    }

    fun checkOwner(device: ComRef<*>, child: ComRef<*>) {
        device.accessAddress { parent ->
            Arena.ofConfined().use { arena ->
                val iid = ComInterfaces.IUNKNOWN.iid.allocate(arena)
                val out = arena.allocate(ADDRESS)
                val query = device.method(ComPtr.QUERY_INTERFACE_SLOT, ComPtr.QUERY_INTERFACE_DESCRIPTOR)
                HResult(query.invokeExact(parent, iid, out) as Int).check("ID3D12Device.QueryInterface(IUnknown)")
                ComPtr.adopt(out.get(ADDRESS, 0), ComInterfaces.IUNKNOWN).use { expected ->
                    out.set(ADDRESS, 0, MemorySegment.NULL)
                    val get = child.method(getDevice.slot, deviceSignature)
                    HResult(get.invokeExact(child.segment, iid, out) as Int).check("ID3D12DeviceChild.GetDevice")
                    ComPtr.adopt(out.get(ADDRESS, 0), ComInterfaces.IUNKNOWN).use { actual ->
                        require(expected.address == actual.address) { "D3D12 resource or command list belongs to a different device" }
                    }
                }
            }
        }
    }

    fun describe(resource: ComRef<*>, address: MemorySegment, additionalUsage: UInt): FsrResourceDescription =
        Arena.ofConfined().use { arena ->
            val out = arena.allocate(descLayout)
            // The generated Windows COM catalog models GetDesc as (this, hidden return storage) -> storage.
            val result = resource.method(getDesc.slot, descSignature).invokeExact(address, out) as MemorySegment
            check(result.address() == out.address()) { "ID3D12Resource.GetDesc returned unexpected storage" }
            FsrResources.describeDX12(
                out.get(JAVA_INT, dimension), out.get(JAVA_INT, format), out.get(JAVA_LONG, width).toULong(),
                out.get(JAVA_INT, height).toUInt(), out.get(JAVA_SHORT, layers).toUShort().toUInt(),
                out.get(JAVA_SHORT, levels).toUShort().toUInt(), out.get(JAVA_INT, flags).toUInt(), additionalUsage,
            )
        }
}
