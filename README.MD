# Caelum

Caelum is a Kotlin framework providing a idiomatic way to interact with native libraries and memory.
Built on top of Java Project Panama's foreign function interface (FFI) and foreign memory access (FMA) APIs,
it enables low-overhead access to native libraries and memory. 
It also has a custom-built toolchain that generates caelum bindings from C headers automatically.

Binding maintainers should follow the ABI, provenance, and publication checks
in [`BINDING-AUTHORING.md`](BINDING-AUTHORING.md).

The Jolt Physics module's API and build policy are documented in
[`jolt/README.md`](jolt/README.md), with its phases in the
[`caelum-jolt` roadmap](docs/caelum-jolt-roadmap.md).
Native runtime and portable release acceptance are pending.

## List of modules
| Name               | Description                                           |
|--------------------|-------------------------------------------------------|
| caelum-core        | Core API with basic native memory access              |
| caelum-struct      | A Gradle plugins providing support for custom structs |
| caelum-opengl      | Generated OpenGL bindings and capability loading       |
| caelum-vulkan      | Vulkan API with OOP structure                         |
| [caelum-jolt](jolt/README.md) | Jolt Physics C ABI/FFM binding with managed resources (Windows tested; portable acceptance pending) |
| caelum-glfw        | Cross platform window library                         |
| caelum-glfw-vulkan | An extension for glfw that provides Vulkan support    |
| [caelum-sdl3](sdl3/README.md) | Generated SDL 3 native bindings and runtime loader |
| caelum-dxgi        | DXGI 1.0-1.6 bindings and shared Windows COM runtime   |
| caelum-directx     | Direct3D 9 through current Direct3D 12 bindings        |
| [caelum-xess](xess/README.md) | XeSS-SR on D3D12 and Vulkan, XeLL and XeSS-FG on D3D12 |
| [caelum-fsr](fsr/README.md) | AMD FSR upscaling, frame generation and Anti-Lag, plus D3D12 Ray Regeneration |
| [caelum-dlss](dlss/README.md) | NVIDIA DLSS SR, Ray Reconstruction, Reflex and DLSS-G via NGX and Streamline |
| caelum-assimp      | Assimp asset import/export C API bindings              |
| caelum-openal      | OpenAL 1.1 audio and device-context API bindings       |
| caelum-vma         | VMA core/virtual bindings and compiled native implementation |
| caelum-codegen-cpp | Clang-based C++ API to stable C ABI/FFM code generator |
| caelum-mdbx        | libmdbx bindings and transaction ownership with bundled native libraries |
| caelum-mimalloc    | Explicit native allocation without process-wide malloc replacement |
| caelum-zstd        | Zstandard bindings with bundled cross-compiled libraries |
| caelum-bc7e        | bc7e.ispc BC7 encoder bindings with bundled cross-compiled libraries |

## Cross-compiled native libraries

`buildsrc.convention.cross-native` builds one shared library per supported target
(Windows x86_64, Linux x86_64 and macOS arm64) from supported hosts, using a Zig and ISPC toolchain that
Gradle downloads at pinned versions and verifies by SHA-256. The binaries are packaged
as `META-INF/caelum/native/<os>-<arch>/`, and `NativeLibraries.load` in
caelum-core extracts and loads the one for the running platform before codegen-c
bindings resolve their symbols. See [`zstd/README.md`](zstd/README.md) and
[`bc7e/README.md`](bc7e/README.md), and [`mdbx/README.md`](mdbx/README.md).

## C++ and header-only bindings

`codegen-cpp` uses Clang's semantic AST to lower the supported C++ surface into
a deterministic `extern "C"` shim and a Kotlin FFM binding. The companion
`buildsrc.convention.native-library` build convention generates a single
implementation translation unit and compiles it to a host `.dll`, `.so`, or
`.dylib`. See [`codegen-cpp/README.md`](codegen-cpp/README.md) for the supported
surface and [`vma/README.md`](vma/README.md) for the first concrete integration.

## Maven

Caelum defaults to JDK 24. Use `-PcaelumJavaVersion=25` to build and run generators/tests with GraalVM 25. Publish the current checkout to Maven Local with:

```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-24"
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
.\gradlew.bat publishToMavenLocal
```

Maven projects can import the BOM and then select only the bindings they use:

```xml
<properties>
    <caelum.version>1.0-SNAPSHOT</caelum.version>
</properties>

<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>net.echonolix</groupId>
            <artifactId>caelum-bom</artifactId>
            <version>${caelum.version}</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>

<dependencies>
    <dependency>
        <groupId>net.echonolix</groupId>
        <artifactId>caelum-opengl</artifactId>
    </dependency>
    <dependency>
        <groupId>net.echonolix</groupId>
        <artifactId>caelum-glfw</artifactId>
    </dependency>
    <dependency>
        <groupId>net.echonolix</groupId>
        <artifactId>caelum-assimp</artifactId>
    </dependency>
    <dependency>
        <groupId>net.echonolix</groupId>
        <artifactId>caelum-openal</artifactId>
    </dependency>
</dependencies>
```

Most artifacts contain the Caelum bindings, not platform native libraries such
as GLFW, Assimp, or OpenAL; applications still load the matching native library
before the first binding call. `caelum-zstd` and `caelum-bc7e` bundle every
supported target and load it through their `load()` entry points. `caelum-vma` is
another exception: its build compiles and
packages the current host's VMA implementation under
`META-INF/caelum/native/<os>-<arch>/`. A host build is a local artifact; a
multi-platform Maven release still needs distinct platform variants/classifiers
and CI builds, which this change does not configure. See each binding module's
README for its ABI and loading requirements, and
[`samples/maven-consumer`](samples/maven-consumer) for a minimal Maven consumer.

The group and version can be overridden with `-PcaelumGroup` and
`-PcaelumVersion`. To publish to an authenticated Maven repository, provide
`-PmavenRepositoryUrl`, `-PmavenRepositoryUsername`, and
`-PmavenRepositoryPassword` (or the equivalent uppercase environment
variables), then run `publish`.

## Demos

The [upscaling demos](demos/upscaling/README.md) exercise Vulkan and Direct3D 12
on Windows x64. Each can render the same moving scene with native resolution,
bilinear scaling, XeSS, FSR or DLSS. Separate modes cover latency markers,
visible frame interpolation and noisy ray-traced inputs. The vendor runtimes
and the local NGX, Streamline and Anti-Lag bridges stay outside the JARs.
Vulkan frame generation has known validation issues with
[DLSS-G](dlss/streamline/README.md) and [FSR](fsr/README.md).

See the [Caelum OpenGL lit teapot demo](opengl/README.md) for a runnable check
that exercises `caelum-opengl` and `caelum-glfw` together.

On Windows, the DirectX Stanford Dragon sample exercises the Direct3D convenience layer and
the generated ABI catalog through a native Direct3D 12 renderer:

```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-24"
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
.\gradlew.bat :caelum-directx:directxDragonDemo
```

Pass `'-PdemoDxr=true'` to render the dragon through the hardware DXR path.
It builds the BLAS from the cleaned indexed Stanford mesh, dispatches at 960 x 720 with
eight samples per pixel by default, traces a secondary mirror-reflection ray on
each primary hit, and copies the GPU-produced gold image into the swap chain.
Use `'-PdemoDxrSamples=N'` to select 1–32 samples per pixel. Unsupported hardware
is reported as an error rather than silently falling back.

PowerShell users should quote decimal-valued Gradle properties such as
`'-PdemoSeconds=1.0'`; otherwise PowerShell can split the suffix into a separate
Gradle task name. See [the DirectX module guide](directx/README.md) for a hidden
smoke invocation and the exact success markers.

The [Jolt / DirectX demos](directx/JOLT-DEMOS.md) add mixed-shape stacking, bowling,
and a moving platform with sensor/ray queries. Run `:caelum-directx:joltStackDemo`,
`joltBowlingDemo`, or `joltKinematicDemo`. `:caelum-directx:joltDemosSmoke` runs all
three with hidden windows, physics assertions and GPU PNG output.

## License
This project is licensed under the Apache License 2.0 - see the [LICENSE](LICENSE) file for details.
