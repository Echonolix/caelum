# caelum-xess upstream and ABI

## External Intel runtime

The binding targets the Windows x64 C API in [Intel XeSS SDK v3.0.2](https://github.com/intel/xess/releases/tag/v3.0.2),
commit [8fe81bdbbaf00b3c1b733fd0d830c333dc84e6f0](https://github.com/intel/xess/tree/8fe81bdbbaf00b3c1b733fd0d830c333dc84e6f0).
The official [SR integration guide](https://github.com/intel/xess/blob/8fe81bdbbaf00b3c1b733fd0d830c333dc84e6f0/doc/xess_sr_developer_guide_english.md)
describes the dispatcher and the platform-specific implementations.
The Intel Simplified Software License (October 2022) is included verbatim as
[INTEL-LICENSE.txt](INTEL-LICENSE.txt). Both JARs carry that notice. Supply an
original Intel runtime separately. The binding ships no Intel DLL, import library,
SDK header, debug implementation or driver.

The SDK tag, Windows file version and SR API version are different identifiers.
The pinned `bin/libxess.dll` is a 77,795,704-byte AMD64 PE with Windows file
version `2.0.2.68`. Both the native probe and `XessRuntime.version()` returned
`2.0.2` with reserved word `0`. On the verification host Authenticode reported
`Valid` for Intel Corporation, certificate thumbprint
`2B81BFC21940CD420FC263C975FB41A79B643DF4`. An application can select a trusted
path explicitly. Only the reproducibility test enforces the pinned file hashes.

[upstream.sha256](upstream.sha256) records the required SR inputs. The `xess/`
prefix denotes `CAELUM_XESS_SDK`, the checkout or extracted SDK directory
containing `inc/xess` and `bin`. The `vulkan/` prefix denotes
`CAELUM_VULKAN_HEADERS`, the include directory of
[Vulkan-Headers v1.4.365](https://github.com/KhronosGroup/Vulkan-Headers/tree/v1.4.365/include).
Preserve upstream bytes, including header line endings, when recreating this set.
The test rejects missing files, partial downloads, Git LFS pointers and mismatched
hashes before loading the DLL. The original header sources are
[common](https://github.com/intel/xess/blob/8fe81bdbbaf00b3c1b733fd0d830c333dc84e6f0/inc/xess/xess.h),
[D3D12](https://github.com/intel/xess/blob/8fe81bdbbaf00b3c1b733fd0d830c333dc84e6f0/inc/xess/xess_d3d12.h)
and [Vulkan](https://github.com/intel/xess/blob/8fe81bdbbaf00b3c1b733fd0d830c333dc84e6f0/inc/xess/xess_vk.h).

| Additional inspected input | SHA-256 |
| --- | --- |
| `LICENSE.txt` | `784BE42C39A4A4D03CF85D88E15E59D75828FCA773CE45B8DBFFFBD7EAF208DF` |
| `doc/xess_sr_developer_guide_english.md` | `38C16FA8C2D71E293F336F7D3EC7EDC2ADC9F8EC2F6196CAB9C8350281AFD891` |
| `lib/libxess.lib`, unused by both the probe and JVM | `5E16BF3745358B54ECFB52F04BC4327536409F981A317819005075F57E0BE813` |
| Windows SDK `10.0.22621.0/um/d3d12.h` | `82EB33195558E43CEE6A254FB48C076D65FB55209BE2EB6878573585AA7AE5C8` |

## Optional D3D12 runtimes

[optional.sha256](optional.sha256) pins the original Intel headers and
runtime files relative to `CAELUM_XESS_SDK` at the same SDK commit. Each
optional check requires only its own pair of headers, DLL and the Windows
build tools. Both PE files are AMD64 and had a valid Intel Corporation
Authenticode signature with certificate thumbprint
`B9DB0C4AC026EED174330D824A05EA655322F4D2` on the verification host.

| Gate | Pinned sources | DLL | Size in bytes | File version | Native and FFM version |
| --- | --- | --- | ---: | --- | --- |
| `verifyXellAbi` | [XeLL](https://github.com/intel/xess/blob/8fe81bdbbaf00b3c1b733fd0d830c333dc84e6f0/inc/xell/xell.h) and [D3D12](https://github.com/intel/xess/blob/8fe81bdbbaf00b3c1b733fd0d830c333dc84e6f0/inc/xell/xell_d3d12.h) | `libxell.dll` | 415,368 | 1.3.2.10 | 1.3.2.0 |
| `verifyXefgAbi` | [XeSS-FG](https://github.com/intel/xess/blob/8fe81bdbbaf00b3c1b733fd0d830c333dc84e6f0/inc/xess_fg/xefg_swapchain.h) and [D3D12](https://github.com/intel/xess/blob/8fe81bdbbaf00b3c1b733fd0d830c333dc84e6f0/inc/xess_fg/xefg_swapchain_d3d12.h) | `libxess_fg.dll` | 22,957,432 | 1.3.1.78 | 1.3.1.0 |

| Additional inspected input | SHA-256 |
| --- | --- |
| [XeLL guide](https://github.com/intel/xess/blob/8fe81bdbbaf00b3c1b733fd0d830c333dc84e6f0/doc/xell_developer_guide_english.md) | `15406D8C71AEF01CE9C7422A3EEF04726E9538530321728C0F6878E5A799EF40` |
| [XeSS-FG guide](https://github.com/intel/xess/blob/8fe81bdbbaf00b3c1b733fd0d830c333dc84e6f0/doc/xess_fg_developer_guide_english.md) | `67BA86B2ABCB701632309A51616D4E837324EA15D282C71A256228A351B5059A` |

`src/test/cpp/xell_probe.cpp` and `xefg_probe.cpp` include pinned Intel
declarations directly and share the SR probe's reporting helpers in
`abi_common.hpp`. The XeLL probe checks 3 records, 18 fields after bitfield
grouping, 22 enum constants, 9 functions and 1 callback. It checks the
MSVC bitfield masks separately. The FG probe checks 7 records, 39 fields,
56 enum constants, 23 functions and 1 callback. It also rejects a truncated
matrix and substituting `bool` for the pipeline's `uint8_t`.
Evidence directories `xess/build/upstream-xell/` and
`xess/build/upstream-xefg/` retain respectively 207 and 213 direct and
transitive header hashes on this host.

## Code generation and independent verification

[include/caelum_xess.h](include/caelum_xess.h) is a fixed Caelum description of
the fields, enum values and opaque pointer tags. It is the complete input to
`codegen-c`. Fixed-width members have the SDK's natural alignment up to eight
bytes. The upstream coordinate alias uses the exact same two-word layout as
`xess_2d_t`. Vulkan non-dispatchable handles are pointers on this target.
The hand-written downcalls keep the raw C names, use `ADDRESS` for pointers
and `JAVA_BOOLEAN` for `bool`, and return the original signed status. This
avoids binding an optional export through the global class-loader lookup.

The verification host used JDK 24.0.1, Kotlin 2.4.21, `ktgen` commit
`8debdc35341466ed9178407649e6fdc3a88089c8`, Clang 20.1.4, MSVC toolset
14.43.34808 and Windows SDK 10.0.22621.0. `verifyUpstreamAbi` builds
`src/test/cpp/abi_probe.cpp` using `clang++.exe --target=x86_64-pc-windows-msvc
-std=c++17 -I<SDK>/inc -I<Vulkan-Headers>/include -H`. The probe includes
only the original Intel and platform declarations. It performs native signature
assertions and loads `xessGetVersion` with `LoadLibraryW` and `GetProcAddress`.
Clang AST dumps check the member lists, order, names, enum constants and exported
declarations. `llvm-readobj --file-headers --coff-exports` checks the actual PE.
The same test resolves each symbol in the scoped Java FFM lookup.

The test checks every generated record, both accessor families and the stride
of a second element with asymmetric high-bit samples. C++ reads back Kotlin's
field writes. Independent mutations remove a field, change its offset, replace
an unsigned type with a signed one, and remove a DLL symbol. Every mutation must
fail the corresponding check. Synthetic pointer values never enter the SDK.

Local evidence is written under `xess/build/upstream/`. `headers.sha256`
records all direct and transitive compiler inputs (223 on the verification
host). `oracle.txt`, `ast-*.txt`, `exports.txt`, `from-c.bin`,
`from-kotlin.bin` and `summary.txt` retain the detailed results. These
host-specific paths and files stay outside published artifacts. The result
applies to Windows x64 only. GPU evidence is collected separately by the demos.
