# Vulkan 生成句柄的 JVM 载体

2026-12-12，Windows x86-64，GraalVM JDK 25。基线 `c606d553b7b7e1402ab9f9df1e7f33ca8ae0e2f3`，ktgen `d0599a18f1b33c0d3b494f9e664f905ed5a7f98a`。行为见[模块说明](../../../vulkan/README.md)。

## 生成和 CPU 验证

- `37afd5c3-ef95-4671-a18a-5f6654e91579` 首次生成和打包后，测试用虚构实例创建真实设备包装，构造 `VkDeviceFuncContainer` 时向 Vulkan loader 查询设备函数，测试进程在 loader 内退出。没有可用的测试通过记录。更正夹具后，实例和设备只委托给生成的原始句柄。函数表 getter 明确拒绝 native 调用。
- `17a1dc63-643a-4046-938f-dd0861f73871` 对 `:caelum-vulkan:ktgen`、`:caelum-vulkan:test` 强制重新执行，同时构建 jar 和 sourcesJar。共 56 项 Gradle 任务，27 项执行、29 项已最新。3 个用例全部通过。高位为 1 的句柄在原始类型、带父对象类型和描述符之间保持位模式。同类相等和哈希、不同类型、父设备和实例、空句柄、外部委托覆盖可变值分别验证。
- 预热 16,384 轮后，混合 6 种生成实例，65,536 轮共 393,216 次 `nativeValue` 读取。线程分配计数增量为 0 B。计量区间只包含读取和累加。外部实现仍按自身 getter 取值。
- 生产和测试补丁的 SHA-256 为 `55d7f4b1dca45aca18cc8a2cc29b50ecd7f2b091e1277ecb471617a00616a8be`。核对 `8ebe87c2-c9f6-4f76-a752-abac32847c3b` 记录了首次失败的调用位置、通过复验的补丁和消费者输入的一致性。以上是 JVM 侧验证，不包含真实设备操作、平台移植或发布。

## Registry 和类文件

首次核对 `10827bd8-d0cc-4c38-913f-805b24dec3e0` 将 registry 所有非别名句柄都算入生成范围，也拒绝了两个只有 Kotlin 类型别名的载体类发生字节变化。复核 [扩展筛选](../../../vulkan/codegen/src/main/kotlin/net/echonolix/caelum/vulkan/schema/FilteredRegistry.kt) 与 [前缀排除](../../../vulkan/codegen/src/main/kotlin/net/echonolix/caelum/vulkan/VulkanCodegen.kt) 后，`804496c4-033c-47e5-8dde-d9b48cf8312e` 在相同制品上要求新旧集合均精确覆盖 54 项。60 项里 2 项归属视频队列，另外 4 项归属 provisional、fuchsia 和 sci。未增删既有句柄。

核对 108 份生成源码和对应的 108 个实现类。旧 jar 的 3,935 个类均保留，新增 `VkHandle.Stored`。216 个 JVM 成员由这个直接父类提供。核对改变的类名、接口、父类迁移、公开及受保护成员的名称、静态属性、可见性和描述符。额外变化的 `FuncPtrTypeDefsKt` 与 `TypeDefsKt` 均无字段和方法，类签名及符号名集合一致。此检查不承诺 Kotlin Metadata 字节一致。删除 `VkSemaphoreHandle`、补入未支持的 CUDA 句柄和缺少新 getter 的反例均被拒绝。

`javap` 显示生成对象分支的 getter 返回 `J`，自定义实现分支调用原有 `getValue(): java.lang.Long`。`value` 的原签名和原生 64 位载体都保留。

| 输入或制品 | SHA-256 |
| --- | --- |
| vk.xml | `4ab953836756807a93cee72bc3c63554826b445af43003e0d7d7e876818428ca` |
| 旧包内嵌 Vulkan jar | `ec757b22accdde92542be37eb60cd974f22510dc15f9bcd76ccaae90c035d37c` |
| 候选 Vulkan jar | `3cb9b00a85e953ad2c07d11029b976786f027ab507e7643fe0f555487d625f6f` |
| 候选 sources jar | `80d63f8463827d2398d2f851784ab05f8452861590cfad2e33de4a8cdfb274e7` |
