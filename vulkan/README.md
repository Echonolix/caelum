# Vulkan handles

Use `Vk` for the default Windows loader. For a loader or interposer owned by the application,
`VkLoader.fromProcAddress(gipa, gdpa)` builds a separate dispatch tree. Use that same loader for
enumerating globals and creating the instance. Omit `gdpa` to resolve it through the parent instance.
Both native addresses are borrowed. Keep their library loaded through destruction of every child.
[VkLoaderTest](src/test/kotlin/net/echonolix/caelum/vulkan/VkLoaderTest.kt) exercises two independent trees.

The [generator](codegen/src/main/kotlin/net/echonolix/caelum/vulkan/tasks/GenerateHandleTask.kt) emits both a raw handle
and a parent-aware object for each supported handle in the [registry](codegen/src/main/resources/vk.xml).
Use the object factory only with a live native parent and handle. Constructing a device resolves functions through its
instance immediately. A CPU test can use a raw `VkDeviceHandle` and explicitly supply the device boundary, as in
[VulkanHandleTest](src/test/kotlin/net/echonolix/caelum/vulkan/handles/VulkanHandleTest.kt).

The `net.echonolix.caelum.vulkan.handles.nativeValue` extension returns the handle's 64 bits as a JVM primitive.
Generated implementations inherit one immutable field from `VkHandle.Stored`. The `value` property still satisfies
`NEnum<T, Long>`. Other implementations, including wrappers that override the delegated value, use their own getter
and may box. Repeated reads of a mutable wrapper may differ. Take one snapshot at a boundary that needs a stable point.

The raw and parent-aware forms use object type and bits for equality. A bit pattern alone conveys no native ownership,
device identity or permission to use a handle after its lifetime. The nullable descriptor conversion still encodes null
as zero. See the [generator and JVM verification](../docs/acceptance/vulkan-handles-20261212/README.md).
