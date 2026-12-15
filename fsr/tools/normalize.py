"""Regenerate the MIT-licensed SR declarations from the exact FSR SDK 2.4.0 files."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess

module = Path(__file__).resolve().parent.parent
sdk = Path(os.environ["CAELUM_FSR_SDK"]) / "Kits/FidelityFX"
vk_include = Path(os.environ["CAELUM_VULKAN_HEADERS"])
for entry in (module / "vulkan.sha256").read_text().splitlines():
    expected, path = entry.split()
    if hashlib.sha256((vk_include / path).read_bytes()).hexdigest() != expected:
        raise ValueError(f"not the pinned Vulkan header: {path}")
headers = {}
for entry in (module / "upstream.sha256").read_text().splitlines():
    expected, path = entry.split()
    if not path.endswith(".h"):
        continue
    raw = (sdk / path).read_bytes()
    if hashlib.sha256(raw).hexdigest() != expected:
        raise ValueError(f"not the pinned FSR SDK header: {path}")
    headers[Path(path).name] = raw.decode("utf-8-sig").replace("\r\n", "\n")

def source(name):
    return re.sub(r"[ \t]*//[^\n]*", "", headers[name])

api = source("ffx_api.h")
types = source("ffx_api_types.h")
upscale = source("ffx_upscale.h")
dx = source("ffx_api_dx12.h").split("#if defined(__cplusplus)")[0]
vk = source("ffx_api_vk.h").split("#if defined(__cplusplus)")[0]
license_text = re.sub(r"(?m)^// ?", "", headers["ffx_api.h"].split("#pragma")[0]).strip() + "\n"
(module / "LICENSE-AMD.txt").write_text(license_text, newline="\n")

# The SDK uses the same allocator typedef names for incompatible DX12 and VK callbacks.
# Give the Vulkan typedefs a local spelling when parsing both original headers in one TU.
target = module / "build/normalize"
target.mkdir(exist_ok=True, parents=True)
probe = target / "constants.cpp"
tags = []
for name in re.findall(r"(?m)^#define\s+(FFX_[A-Z0-9_]+)[ \t]+", "\n".join([api, dx, vk, upscale])):
    if name.startswith(("FFX_API_ENTRY", "FFX_PRAGMA_", "FFX_API_EFFECT_COUNT", "FFX_API_BACKEND_ID_XBOX")):
        continue
    if name.startswith("FFX_API_EFFECT_ID_") and name not in ("FFX_API_EFFECT_ID_UPSCALE", "FFX_API_EFFECT_ID_GENERAL"):
        continue
    tags.append(name)
enumerators = re.findall(r"(?m)^\s*(FFX_\w+)\s*(?:=|,|$)", "\n".join((api, types, upscale)))
def formats(header, name):
    switch = source(header).split("uint32_t " + name + "(")[1].split("\n}")[0]
    cases = re.findall(r"((?:\s*case \w+:)+)\s*return (FFX_API_SURFACE_FORMAT_\w+);", switch)
    return [(re.findall(r"case (\w+):", group), value) for group, value in cases]

dx_formats = formats("ffx_api_dx12.h", "ffxApiGetSurfaceFormatDX12")
vk_formats = formats("ffx_api_vk.h", "ffxApiGetSurfaceFormatVK")
constants = tags + enumerators + [key for keys, _ in dx_formats + vk_formats for key in keys]
probe.write_text("""
#include "upscalers/include/ffx_upscale.h"
#include "api/include/dx12/ffx_api_dx12.h"
#define PfnFfxResourceAllocatorFunc PfnFfxResourceAllocatorFuncVK
#define PfnFfxResourceDeallocatorFunc PfnFfxResourceDeallocatorFuncVK
#include "api/include/vk/ffx_api_vk.h"
enum CaelumConstants : unsigned long long {
""" + "".join(f"    c_{tag} = {tag},\n" for tag in constants) + "};\n")
ast = subprocess.check_output([
    "clang++", "-std=c++17", "-fsyntax-only", "-I" + str(sdk), "-I" + str(vk_include),
    "-Xclang", "-ast-dump=json", "-Xclang", "-ast-dump-filter=CaelumConstants", str(probe)
])
values = {node["name"][2:]: int(node["inner"][0]["value"]) for node in json.loads(ast)["inner"]}
if list(values) != constants:
    raise ValueError("Clang did not evaluate every requested macro")
kotlin = module / "src/main/kotlin/net/echonolix/caelum/fsr"
kotlin.mkdir(exist_ok=True, parents=True)
(kotlin / "FfxConstants.kt").write_text(
    "// FSR SDK 2.4.0. Evaluated by Clang from the upstream headers by tools/normalize.py.\n"
    "package net.echonolix.caelum.fsr\n\n" +
    "".join(f"public const val {tag}: " + (
        f"ULong = 0x{value:X}uL\n" if "_DESC_TYPE_" in tag or tag.startswith("FFX_API_EFFECT_ID_")
        else f"UInt = 0x{value:X}u\n") for tag, value in values.items() if tag in tags), newline="\n"
)
format_table = """// FSR SDK 2.4.0. Original inline switch cases and Clang values from tools/normalize.py.
package net.echonolix.caelum.fsr

import net.echonolix.caelum.fsr.enums.FfxApiSurfaceFormat.*
"""
for function, cases in [("dxSurfaceFormat", dx_formats), ("vkSurfaceFormat", vk_formats)]:
    format_table += f"\ninternal fun {function}(format: Int): UInt = when (format) {{\n"
    for keys, value in cases:
        numbers = ", ".join(str(values[key]) for key in keys)
        format_table += f"    {numbers} -> {value}\n"
    format_table += "    else -> FFX_API_SURFACE_FORMAT_UNKNOWN\n}.value.toUInt()\n"
(kotlin / "FfxFormats.kt").write_text(format_table, newline="\n")

# Keep complete records. Spell unsigned, bool and anonymous unions explicitly to avoid
# architecture-dependent fallback carriers in the generic C AST adapter.
def records(text):
    text = re.sub(r'FFX_DEPRECATION\("[^"]*"\) ', '', text)
    for match in re.finditer(r"(?ms)^(?:typedef )?(struct|enum) (\w+)\s*\{(.*?)^\}[^;]*;", text):
        kind, name, body = match.groups()
        if name in (
            "FfxApiBackbufferTransferFunction", "FfxApiRect2D", "FfxApiFloatCoords3D",
            "FfxApiFloat4", "FfxApiFloatBounds", "FfxApiMatrix4x4", "VkQueueInfoFFXAPI",
        ):
            continue
        if kind == "enum":
            body = "\n".join(f"    {key} = {values[key]}," for key in re.findall(r"(?m)^\s*(FFX_\w+)", body))
        body = re.sub(r"(?<!struct )\bffx(?:Api|(?:CreateContext|Configure|Query|Dispatch)Desc)Header\b", "struct ffxApiHeader", body)
        body = re.sub(r"\bffxStructType_t\b", "uint64_t", body)
        body = re.sub(r"\bbool\b", "uint8_t", body)
        body = re.sub(r"\bID3D12Device\*", "void*", body)
        body = re.sub(r"\b(VkDevice|VkPhysicalDevice|PFN_vkGetDeviceProcAddr)\b", "void*", body)
        body = re.sub(r"\bVkDeviceContext\b", "struct VkDeviceContext", body)
        # Function addresses are stored in pointer-sized fields. Calls (including
        # FfxApiConstantBufferAllocator returning a struct) use exact FFM descriptors.
        body = re.sub(r"\b(ffxApiMessage|ffxAlloc|ffxDealloc|PfnFfx\w+Func|FfxApiConstantBufferAllocator)\b", r"void* /* \1 */", body)
        # codegen-c lowers a typedef union to a struct. Each anonymous union
        # instead uses one storage word plus a second Kotlin view of the word.
        body = re.sub(r"union \{\s*uint32_t (\w+);\s*uint32_t (\w+);\s*\};",
                      lambda m: f"uint32_t {m[1]}; /* union alias: uint32_t {m[2]}; */", body)
        body = "\n".join("    " + re.sub(r"\s+", " ", s.strip()) for s in body.splitlines() if s.strip())
        yield f"{kind} {name} {{\n{body}\n}};"

prototypes = re.findall(r"(?m)^typedef ffxReturnCode_t \(\*PfnFfx.*?;", api)
if len(prototypes) != 5:
    raise ValueError("expected the five loader entry points")
normalized = """/*
 * MIT, Copyright (C) 2026 Advanced Micro Devices, Inc. See LICENSE-AMD.txt.
 * SR declarations extracted by tools/normalize.py. DLL calls and callbacks use
 * ADDRESS in FsrFunctions.kt. No global class-loader symbol resolution.
 */
#include <stdint.h>

""" + "\n\n".join([*records(api), *records(types), *records(dx), *records(vk), *records(upscale)])
normalized += """

/* Native prototypes. The JVM uses the exact pointer descriptors in FsrFunctions. */
#ifdef CAELUM_NATIVE_PROTOTYPES
typedef void* ffxContext;
typedef uint32_t ffxReturnCode_t;
typedef struct ffxAllocationCallbacks ffxAllocationCallbacks;
typedef struct ffxApiHeader ffxCreateContextDescHeader;
typedef struct ffxApiHeader ffxConfigureDescHeader;
typedef struct ffxApiHeader ffxQueryDescHeader;
typedef struct ffxApiHeader ffxDispatchDescHeader;
""" + "\n".join(prototypes) + "\n#endif\n"
(module / "include").mkdir(exist_ok=True)
(module / "include/caelum_fsr.h").write_text(normalized, newline="\n")
