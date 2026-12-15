# External SDK notices

Caelum's Kotlin bindings, the C transport header, the C++ adapter and the ABI probes are maintained in this repository. NVIDIA SDK headers, libraries, driver components and a linked host bridge are external inputs and are excluded from both Maven JARs.

Use of the NVIDIA SDK is governed by the [NVIDIA RTX SDKs License for v310.9.16](https://github.com/NVIDIA/DLSS/blob/9981c6350dc58c0ce21f024fd65e31e851c31689/LICENSE.txt). The license includes the following notice for applicable modifications and derivative works of source code distributed under section 2(b).

> This software contains source code provided by NVIDIA Corporation.

The external SDK remains subject to NVIDIA's terms. Linking it locally does not grant permission to redistribute the resulting DLL or the SDK as a separate package. Check the distribution conditions before shipping any application containing those components.

The native build uses [Khronos Vulkan-Headers](https://github.com/KhronosGroup/Vulkan-Headers/tree/v1.4.365) under the applicable upstream [licenses](https://github.com/KhronosGroup/Vulkan-Headers/blob/v1.4.365/LICENSE.md). It also requires Microsoft's Windows SDK and Visual C++ toolchain installed separately.

The optional Streamline bridge is compiled locally against [Streamline 2.14.16](https://github.com/NVIDIA-RTX/Streamline/releases/tag/v2.14.16). The SDK includes the [Streamline license](https://github.com/NVIDIA-RTX/Streamline/blob/v2.14.16/license.txt) and [third-party notices](https://github.com/NVIDIA-RTX/Streamline/blob/v2.14.16/3rd-party-licenses.md). Refer to the production package's separate `bin/x64/reflex.license.txt` and `bin/x64/nvngx_dlss.license.txt` for the applicable binary terms. The repository supplies its own adapter, declarations, tests and hashes. No Streamline DLL or official SDK header is included.
