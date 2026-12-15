# caelum-xess

Kotlin bindings for Intel XeSS Super Resolution on Windows x64 with D3D12 and
Vulkan entry points. Separate D3D12 runtimes expose XeLL and XeSS Frame
Generation. The module targets [XeSS SDK v3.0.2](https://github.com/intel/xess/releases/tag/v3.0.2)
and JDK 24. It depends on Caelum core, Vulkan, DXGI and the DirectX catalog.
It can be compiled and CPU-tested without an installed graphics SDK or GPU.

## Install and load

Use `net.echonolix:caelum-xess` with the [Caelum BOM](../README.MD#maven).
Obtain the SDK's original `bin/libxess.dll`, retain its
[Intel license](INTEL-LICENSE.txt) and select the trusted file explicitly.
The binary and source JARs contain the notice. No vendor library is extracted
or installed by Caelum. Start the JVM with `--enable-native-access=ALL-UNNAMED`
for classpath applications.

```kotlin
import net.echonolix.caelum.xess.XessRuntime
import java.nio.file.Path

fun main() {
    val sdk = checkNotNull(System.getenv("CAELUM_XESS_SDK"))
    XessRuntime.load(Path.of(sdk, "bin", "libxess.dll")).use { runtime ->
        println(runtime.version())
    }
}
```

The pinned SR dispatcher reports `2.0.2`. Query `context.intelXeFXVersion()`
separately for Intel's implementation. A zero implementation version is
expected on cross-vendor hardware. Class loading and symbol lookup are local
to each runtime. The managed path checks the chosen backend's required symbols
before acquiring its first context. Pipeline builds and tuning functions are
resolved on demand.

## D3D12

The application supplies a hardware device, queue, recording graphics command
list, textures, descriptors and synchronization. The following helper requests
the actual render extent. Its callback allocates the matching resources,
records the scene and the XeSS pass, submits work and waits for the last fence
before returning or propagating a failure.

```kotlin
import net.echonolix.caelum.dxgi.com.ComRef
import net.echonolix.caelum.xess.*
import java.nio.file.Path

fun render(
    dll: Path,
    device: ComRef<*>,
    renderAndWait: (XessD3D12Context, XessResolution) -> Unit,
) {
    XessRuntime.load(dll).use { runtime ->
        runtime.createD3D12Context(device).use { context ->
            if (!context.isOptimalDriver()) println("XeSS recommends a newer driver")
            val quality = XessQuality.QUALITY
            val input = context.optimalInputResolution(1920, 1080, quality).optimal
            context.initialize(1920, 1080, quality)
            check(context.initParams().quality == quality)
            renderAndWait(context, input)
        }
    }
}
```

Record the temporal pass after scene rendering. Here `color`, `velocity` and
`depth` are input-size `ID3D12Resource` references in
`NON_PIXEL_SHADER_RESOURCE`. The output is an output-size resource in
`UNORDERED_ACCESS`. Pass the same subpixel jitter used in the projection.

```kotlin
context.execute(
    commandList, color, velocity, depth, output,
    input.width, input.height, jitterX, jitterY, resetHistory,
)
```

Insert the required UAV and transition barriers before reading the result,
then restore application descriptor heaps, root signature and pipeline state.
If using an external descriptor heap, set
`XessInitFlag.EXTERNAL_DESCRIPTOR_HEAP.value` and provide a shader-visible
CBV/SRV/UAV heap and a byte offset. Query `properties(width, height)` for its
descriptor count and the temporary heap sizes.

## Vulkan

1. Call `runtime.vulkanInstanceRequirements()` before creating the instance.
   Honor the returned minimum API and merge extension names with the application's
   requirements. The pinned dispatcher reported API 1.3 on the verification host.
2. For each physical device, query `runtime.vulkanDeviceExtensions(physicalDevice)`.
   Check the device's advertised capabilities along with the application's own
   queues, formats and swapchain requirements.
3. Pass a writable `VkPhysicalDeviceFeatures2` chain to
   `runtime.vulkanDeviceFeatures(physicalDevice, head)`. A null head requests a
   new chain. Check the requested features and avoid duplicate `sType` entries,
   including promoted core features. Pass the returned head to
   `VkDeviceCreateInfo.pNext` and set `pEnabledFeatures` to null. Keep the
   original chain and runtime alive through creation. XeSS owns nodes it adds.
4. Use `runtime.createVulkanContext(device)` and the same resolution and
   initialization sequence as D3D12. Construct `XessVulkanImage` for each
   image, view, format, extent and actual subresource range. The default aspect
   is color. Supply the depth aspect for a depth image.
5. Call `context.execute(commandBuffer, color, velocity, depth, output,
   input.width, input.height, jitterX, jitterY, resetHistory)` outside a render
   pass. Use `SHADER_READ_ONLY_OPTIMAL` for inputs and `GENERAL` for output.
   Add the appropriate memory dependencies and layouts before consuming it.

## Ownership, execution and errors

- Use managed objects on their creating thread. The caller retains devices,
  heaps, caches and textures. A `ComPtr` stays locked during a native call.
  Keep borrowed COM references and all GPU resources alive through completion.
  Never dereference or allocate the generated opaque type tags.
- Call `buildPipelines` optionally after context creation and before the first
  init. The flags and cache or pipeline library must match `initialize`.
  `pipelinesReady()` reports false only during asynchronous compilation.
  Initialization blocks until any pending compilation finishes.
- Flags default to zero for normal depth and input-resolution motion.
  High-resolution motion can omit depth. Supply exposure and responsive mask
  textures when their flags are enabled. Jitter is in input pixels in
  `[-0.5, 0.5]`. Set `resetHistory` on the first frame and after discontinuities.
  See Intel's [integration guide](https://github.com/intel/xess/blob/v3.0.2/doc/xess_sr_developer_guide_english.md)
  for coordinate conventions, formats and temporal sampling.
- `setLoggingCallback(level) { severity, message -> ... }` delivers a copied
  UTF-8 message on the calling SDK thread. Keep listeners short and avoid
  re-entry. A thrown listener exception is reported at the next managed
  context operation or close. A null listener suppresses further delivery.
- Complete GPU submissions before reinitialization or destruction. Close
  contexts first, then the runtime and finally application-owned graphics
  objects. `close()` is idempotent after success. A failed destroy retains
  the context so it can be retried. A runtime refuses to unload with live
  managed children.
- `XessLoadException` reports a missing DLL or export. `XessException` retains
  the operation, backend and original XeSS integer code. Unsupported hardware
  and an unsupported driver have distinct codes. `isOptimalDriver()` maps
  only the old-driver warning to false. Direct `runtime.raw` calls return
  unchanged integer codes. The raw caller owns all handles, callbacks and
  pointed-to storage, and must destroy raw contexts before unloading.

## Optional D3D12 low latency and frame generation

Load `bin/libxell.dll` through `XellRuntime.load(path)`. For frame generation
also load `bin/libxess_fg.dll` through `XefgRuntime.load(path)`. Each runtime
owns a separate, eagerly resolved function table. SR can run without either
DLL. The optional APIs share the thread, logging, explicit path and destruction
rules above. `XellException` and `XefgException` retain the function and code.
XeLL accepts zero, XeSS-FG also returns positive warnings. Raw calls preserve
every status. The [XeLL guide](https://github.com/intel/xess/blob/v3.0.2/doc/xell_developer_guide_english.md)
requires active XeSS-FG interpolation for low latency on non-Intel hardware.
Reading back an enabled sleep mode confirms the requested policy only.

1. Create `ll = llRuntime.createD3D12Context(device)`. For FG, also create
   `fg = fgRuntime.createD3D12Context(device)` on the same device. Call
   `fg.setLatencyReduction(ll)` before initializing the proxy. Check
   `fg.properties().maxSupportedInterpolations` before choosing a generated
   frame count in `XefgInitOptions`. One generated frame requests 2×.
2. Use `fg.initializeFromDescription(hwnd, desc, queue, factory, options)`
   with a native HWND and `DXGI_SWAP_CHAIN_DESC1` on a window without a swap
   chain. The alternate `initializeFromSwapChain` transfers a detached,
   uniquely owned reference. Never pass an address still owned by a live
   `ComPtr`. Obtain an owned proxy with `fg.swapChain(swapChainType)`.
   Use it for all DXGI operations, including back buffers and `ResizeBuffers`.
3. For a separate premultiplied UI use `XefgUiMode.HUDLESS_UITEXTURE` and
   `fg.setUiCompositionEnabled(true)`. After draining the GPU, enable
   `ll.setSleepMode(true)` before `fg.setEnabled(true)`. For standalone
   XeLL, omit FG operations and use the application's ordinary swap chain.
4. Use one increasing 32-bit ID throughout a frame. Keep calling XeLL sleep
   and markers during pass-through. See the loop below for the FG order.
5. After GPU completion disable FG before disabling XeLL. Release back
   buffers and all proxy references before closing FG. Close XeLL afterwards,
   then the runtimes. Keep the device and presenting queue alive throughout.

```kotlin
ll.sleep(id)
ll.marker(id, XellMarker.SIMULATION_START)
ll.marker(id, XellMarker.INPUT_SAMPLE) // optional
// Sample input and simulate.
ll.marker(id, XellMarker.SIMULATION_END)
ll.marker(id, XellMarker.RENDERSUBMIT_START)
// Record scene and SR, then tag depth, motion, HUD-less color and UI.
fg.tagFrameResource(id, XefgResourceType.DEPTH, depth, w, h, incomingState)
fg.tagFrameResource(id, XefgResourceType.MOTION_VECTOR, motion, w, h, incomingState)
fg.tagFrameResource(id, XefgResourceType.HUDLESS_COLOR, color, outW, outH, incomingState)
fg.tagFrameResource(id, XefgResourceType.UI, ui, outW, outH, incomingState)
fg.tagFrameConstants(id, view, projection, jitterX, jitterY, scaleX, scaleY, reset, frameMs)
// Submit work to the presenting queue.
ll.marker(id, XellMarker.RENDERSUBMIT_END)
ll.marker(id, XellMarker.PRESENT_START)
fg.setPresentId(id)
// Present on the owned proxy.
ll.marker(id, XellMarker.PRESENT_END)
ll.checkFrameComplete()
val result = fg.lastPresentStatus()
```

Tag each actual D3D12 resource state independently. The default
`UNTIL_NEXT_PRESENT` borrows unchanged textures through Present. `ONLY_NOW`
records a copy and needs an open command list. Respect GPU fences in both
cases. Supply two row-major unjittered matrices of 16 floats, pixel jitter,
motion multipliers, a history reset and milliseconds. Follow the
[XeSS-FG guide](https://github.com/intel/xess/blob/v3.0.2/doc/xess_fg_developer_guide_english.md)
for dimensions, allowed formats, state transitions and queue synchronization.
Check `result.status`, `frameGenResult`, `framesPresented` and
`isFrameGenEnabled` separately. A reset or warning may yield one frame.
`ll.frameReports()` copies all 64 records with nanosecond timestamps.
Neither SDK counters nor marker timestamps establish displayed interpolation
or a physical latency reduction on their own.

## Verification

Run from the repository root. The normal generator uses only the local
projection and the repository's [codegen-c prerequisites](../codegen-c/README.md).

```powershell
.\gradlew.bat :caelum-xess:ktgen :caelum-xess:compileKotlin :caelum-xess:test

$env:CAELUM_XESS_SDK = 'C:\SDKs\xess-v3.0.2'
$env:CAELUM_VULKAN_HEADERS = 'C:\SDKs\Vulkan-Headers-1.4.365\include'
.\gradlew.bat :caelum-xess:verifyUpstreamAbi
.\gradlew.bat :caelum-xess:verifyXellAbi :caelum-xess:verifyXefgAbi
```

The three independent gates require Clang, `llvm-readobj`, an x64 MSVC
toolset and the Windows SDK. Only SR needs Vulkan headers. Each gate checks
its original headers, generated layouts, accessors,
exports, FFM calls and real library version without creating a graphics
device. [UPSTREAM.md](UPSTREAM.md) documents the exact inputs and local
evidence. [SURFACE.md](SURFACE.md) maps all supported C functions and types.
Use the [upscaling demos](../demos/upscaling/README.md) for actual GPU commands,
rendered readback and validation. CPU tests cover optional features through
controlled stubs and do not establish device-specific support.

Check the selected adapter's interpolation limit before requesting multiple
generated frames. On non-Intel adapters, enable XeSS-FG when using XeLL.
