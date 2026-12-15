"""Reproduce the optional FG records, tags and C enum values. Does not need the SR effect."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess

module = Path(__file__).resolve().parents[1]
sdk = Path(os.environ["CAELUM_FSR_SDK"]) / "Kits/FidelityFX"
vk = Path(os.environ["CAELUM_VULKAN_HEADERS"])
target = module / "build/normalize"
target.mkdir(exist_ok=True, parents=True)
kotlin = module / "src/main/kotlin/net/echonolix/caelum/fsr"

def read(name, root, prefix=""):
    entries = {}
    for line in (module / name).read_text().splitlines():
        expected, path = line.split()
        if not path.startswith(prefix) or not path.endswith(".h"):
            continue
        data = (root / path).read_bytes()
        if hashlib.sha256(data).hexdigest() != expected:
            raise ValueError(f"Not a pinned SDK header: {path}")
        entries[Path(path).name] = data.decode("utf-8-sig")
    return entries

headers = read("upstream.sha256", sdk, "api/")
headers.update(read("framegeneration.sha256", sdk))
headers.update(read("vulkan.sha256", vk))

def source(name):
    text = headers[name].replace("\r\n", "\n")
    text = re.sub(r"(?s)/\*.*?\*/", "", text)
    return re.sub(r"[ \t]*//[^\n]*", "", text)

def record(name, text):
    return re.search(r"(?ms)^(?:typedef )?(?:struct|enum) " + name + r"\s*\{.*?^\}[^;]*;", text)[0]

# VkSwapchainCreateInfoKHR is embedded by value. Preserve every field in an
# FFX-local view. The public Kotlin methods consume Caelum's Vk* types.
core = source("vulkan_core.h")
native = "\n".join(record(name, core) for name in ("VkExtent2D", "VkSwapchainCreateInfoKHR"))
native = native.replace("VkExtent2D", "FfxVkExtent2D").replace("VkSwapchainCreateInfoKHR", "FfxVkSwapchainCreateInfoKHR")
types = source("ffx_api_types.h")
fg = "\n".join(source(name) for name in (
    "ffx_framegeneration_api_types.h", "ffx_framegeneration.h", "ffx_api_framegeneration_dx12.h",
    "ffx_api_framegeneration_vk.h",
))
decls = "\n".join([native, record("FfxApiRect2D", types), record("FfxApiBackbufferTransferFunction", types),
                   record("VkQueueInfoFFXAPI", source("ffx_api_vk.h")), fg])
decls = re.sub(r"FFX_DEPRECATION\([^\n]*?\) ", "", decls)
tags = re.findall(r"(?m)^#define[ \t]+(FFX_API_EFFECT_ID_FRAMEGENERATION\w*)[ \t]+", source("ffx_api.h"))
tags += [name for name in re.findall(r"(?m)^#define[ \t]+(FFX_\w+)[ \t]+", fg)
         if name != "FFX_FRAMEGENERATION_PREPARE_REPLACEMENT_SUFFIX"]
enumerators = list(dict.fromkeys(re.findall(r"(?m)^\s*(FFX_\w+)\s*(?:=|,|$)", decls)))
constants = tags + enumerators
probe = target / "constants_fg.cpp"
probe.write_text("""
#include "framegeneration/include/ffx_framegeneration.h"
#include "framegeneration/include/dx12/ffx_api_framegeneration_dx12.h"
#define PfnFfxResourceAllocatorFunc PfnFfxResourceAllocatorFuncVK
#define PfnFfxResourceDeallocatorFunc PfnFfxResourceDeallocatorFuncVK
#define FFX_API_CONFIGURE_FG_SWAPCHAIN_KEY_WAITCALLBACK FFX_API_CONFIGURE_FG_SWAPCHAIN_KEY_WAITCALLBACK_VK
#define FFX_API_CONFIGURE_FG_SWAPCHAIN_KEY_FRAMEPACINGTUNING FFX_API_CONFIGURE_FG_SWAPCHAIN_KEY_FRAMEPACINGTUNING_VK
#include "framegeneration/include/vk/ffx_api_framegeneration_vk.h"
#undef FFX_API_CONFIGURE_FG_SWAPCHAIN_KEY_WAITCALLBACK
#undef FFX_API_CONFIGURE_FG_SWAPCHAIN_KEY_FRAMEPACINGTUNING
enum CaelumFGConstants : unsigned long long {
""" + "".join(f"    c_{tag} = {tag},\n" for tag in constants) + "};\n")
ast = subprocess.check_output([
    "clang++", "-std=c++17", "-fsyntax-only", "-I" + str(sdk), "-I" + str(vk),
    "-Xclang", "-ast-dump=json", "-Xclang", "-ast-dump-filter=CaelumFGConstants", str(probe)
])
values = {node["name"][2:]: int(node["inner"][0]["value"]) for node in json.loads(ast)["inner"]}
if list(values) != constants:
    raise ValueError("Clang did not evaluate every requested FG macro")
(kotlin / "FfxFrameGenerationConstants.kt").write_text(
    "// FSR SDK 2.4.0. Evaluated by Clang via tools/normalize_fg.py.\n"
    "package net.echonolix.caelum.fsr\n\n" +
    "".join(f"public const val {tag}: " + (
        f"ULong = 0x{values[tag]:X}uL\n" if tag.startswith("FFX_API_")
        else f"UInt = 0x{values[tag]:X}u\n") for tag in tags), newline="\n"
)

def records():
    for match in re.finditer(r"(?ms)^(?:typedef )?(struct|enum) (\w+)\s*\{(.*?)^\}[^;]*;", decls):
        kind, name, body = match.groups()
        if kind == "enum":
            body = "\n".join(f"    {key} = {values[key]}," for key in re.findall(r"(?m)^\s*(FFX_\w+)", body))
        body = re.sub(r"(?<!struct )\bffx(?:Api|(?:CreateContext|Configure|Query|Dispatch)Desc)Header\b", "struct ffxApiHeader", body)
        body = re.sub(r"\bbool\b", "uint8_t", body)
        body = re.sub(r"\b(VkQueueInfoFFXAPI|FfxVkExtent2D)\b", r"struct \1", body)
        body = re.sub(r"\bVkSwapchainCreateInfoKHR\b", "struct FfxVkSwapchainCreateInfoKHR", body)
        body = re.sub(r"\b(VkSwapchainCreateFlagsKHR|VkImageUsageFlags|VkBool32)\b", "uint32_t", body)
        body = re.sub(r"\b(VkStructureType|VkFormat|VkColorSpaceKHR|VkSharingMode|VkSurfaceTransformFlagBitsKHR|VkCompositeAlphaFlagBitsKHR|VkPresentModeKHR)\b", "int32_t", body)
        body = re.sub(r"\b(VkQueue|VkPhysicalDevice|VkDevice|VkSwapchainKHR|VkSurfaceKHR|HWND)\b", r"void* /* \1 */", body)
        body = re.sub(r"\b(VkAllocationCallbacks|DXGI_SWAP_CHAIN_\w+|IDXGIFactory|IDXGISwapChain4|ID3D12CommandQueue)\*", r"void* /* \1* */", body)
        body = re.sub(r"\b(PFN_\w+|FfxApiPresentCallbackFunc|FfxApiFrameGenerationDispatchFunc)\b", r"void* /* \1 */", body)
        body = "\n".join("    " + re.sub(r"\s+", " ", s.strip()) for s in body.splitlines() if s.strip())
        yield f"{kind} {name} {{\n{body}\n}};"

normalized = """/*
 * AMD FSR SDK 2.4.0, Copyright (C) 2026 Advanced Micro Devices, Inc. MIT.
 * Embedded Vulkan declarations, Copyright 2015-2026 The Khronos Group Inc. MIT.
 * See LICENSE-AMD.txt, LICENSE-VULKAN.txt and tools/normalize_fg.py.
 * Parsed after caelum_fsr.h. Cross-API PFNs use their native FFM descriptors.
 */
""" + "\n\n".join(records()) + "\n"
(module / "include/framegeneration.h").write_text(normalized, newline="\n")

# Every descriptor is introduced by its matching macro in the SDK.
typed = {}
for tag, record_name in re.findall(
        r"(?m)^#define (FFX_API_\w+)[^\n]*\n\s*(?:typedef )?struct ((?:ffx|Ffx)\w+)\n", decls):
    typed[record_name[0].upper() + record_name[1:]] = tag
if set(typed.values()) != {key for key in tags if "_DESC_TYPE_" in key or key == "FFX_API_FRAME_GENERATION_CONFIG"}:
    raise ValueError("Missing or repeated FG descriptor tag")
(kotlin / "structs/FfxFrameGenerationDescriptors.kt").write_text(
    "// FSR SDK 2.4.0. Original per-record tags from tools/normalize_fg.py.\n"
    "package net.echonolix.caelum.fsr.structs\n\n"
    "import net.echonolix.caelum.NStruct\n"
    "import net.echonolix.caelum.fsr.*\n\n"
    "internal fun frameGenerationTag(type: NStruct): ULong? = when (type) {\n"
    + "".join(f"    {name} -> {tag}\n" for name, tag in typed.items())
    + "    FfxVkExtent2D, FfxVkSwapchainCreateInfoKHR, FfxApiRect2D, VkQueueInfoFFXAPI, FfxApiSwapchainFramePacingTuning -> null\n"
    + '    else -> error("Expected an FFX descriptor, got $type")\n}\n', newline="\n")
