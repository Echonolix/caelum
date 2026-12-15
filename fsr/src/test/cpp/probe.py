"""Compile the Windows x64 ABI oracle. Reads only original vendor declarations."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys

here = Path(__file__).resolve().parent
module = here.parents[2]
fg = "--frame-generation" in sys.argv
denoiser = "--denoiser" in sys.argv
out = module / ("build/denoiser-abi" if denoiser else "build/fg-abi" if fg else "build/abi")
out.mkdir(parents=True, exist_ok=True)
for required in (["CAELUM_FSR_SDK"] if denoiser else ["CAELUM_FSR_SDK", "CAELUM_VULKAN_HEADERS"]):
    if not os.environ.get(required):
        raise SystemExit(f"{required} is required for this ABI probe")
kit = Path(os.environ["CAELUM_FSR_SDK"]) / "Kits/FidelityFX"
if not denoiser:
    vk = Path(os.environ["CAELUM_VULKAN_HEADERS"])
    if not (vk / "vulkan/vulkan.h").is_file():
        raise SystemExit("CAELUM_VULKAN_HEADERS must contain vulkan/vulkan.h")
    for entry in (module / "vulkan.sha256").read_text().splitlines():
        sha, relative = entry.split()
        file = vk / relative
        if hashlib.sha256(file.read_bytes()).hexdigest() != sha:
            raise SystemExit(f"Expected Vulkan-Headers v1.4.365: {file}")

macros, symbols = [], []
entries = (module / "upstream.sha256").read_text().splitlines()
if fg:
    entries = [e for e in entries if "  api/" in e or "  signedbin/amd_fidelityfx_loader_" in e]
    entries += (module / "framegeneration.sha256").read_text().splitlines()
elif denoiser:
    entries = [e for e in entries if ("  api/" in e and "/vk/" not in e) or
               "  signedbin/amd_fidelityfx_loader_dx12.dll" in e]
    entries += (module / "denoiser.sha256").read_text().splitlines()
for entry in entries:
    sha, relative = entry.split()
    file = kit / relative
    if hashlib.sha256(file.read_bytes()).hexdigest() != sha:
        raise SystemExit(f"Wrong SDK, architecture, truncated file or Git LFS pointer: {file}")
    if relative.endswith(".dll"):
        pe = subprocess.check_output(["llvm-readobj", "--file-headers", "--coff-exports", file], text=True)
        if "IMAGE_FILE_MACHINE_AMD64" not in pe:
            raise SystemExit(f"Expected an AMD64 Windows library: {file}")
        exported = set(re.findall(r"Name: (ffx\w+)", pe))
        required = {"ffxCreateContext", "ffxDestroyContext", "ffxConfigure", "ffxQuery", "ffxDispatch"}
        if not required <= exported:
            raise SystemExit(f"Missing {required - exported} in {file}")
        symbols.append(f"exports {file.name} " + " ".join(sorted(exported)))
    else:
        text = file.read_text(encoding="utf-8-sig")
        for macro in re.findall(r"(?m)^#define[ \t]+(FFX_\w+)[ \t]+", text):
            if fg:
                if (macro.startswith("FFX_API_EFFECT_ID_FRAMEGENERATION") or
                    (relative.startswith("framegeneration/") and macro != "FFX_FRAMEGENERATION_PREPARE_REPLACEMENT_SUFFIX")):
                    macros.append(macro)
            elif denoiser:
                if relative.startswith("denoisers/") or macro == "FFX_API_EFFECT_ID_DENOISER":
                    macros.append(macro)
            elif macro.startswith(("FFX_UPSCALER_", "FFX_API_CONFIGURE_", "FFX_API_QUERY_", "FFX_API_CREATE_",
                                 "FFX_API_DISPATCH_", "FFX_API_DESC_")) or macro in (
                "FFX_API_BACKEND_ID_DX12", "FFX_API_BACKEND_ID_VK", "FFX_API_BACKEND_MASK",
                "FFX_API_EFFECT_MASK", "FFX_API_EFFECT_ID_GENERAL", "FFX_API_EFFECT_ID_UPSCALE",
            ):
                macros.append(macro)

compiler = ["clang++", "-std=c++17", "-Wno-deprecated-declarations", "-Wno-pragma-once-outside-header",
            "-I" + str(kit), "-I" + str(out)]
if not denoiser:
    compiler.append("-I" + str(vk))
print(subprocess.check_output(["clang++", "--version"], text=True).strip())
print("Verifying", len(symbols), "pinned PE files")
records, enums, functions = {}, {}, {}
excluded = {
    "ffxFunctions", "FfxApiMatrix4x4", "FfxApiFloatBounds", "FfxApiFloat4", "FfxApiRect2D",
    "FfxApiFloatCoords3D", "FfxApiBackbufferTransferFunction",
}
patterns = ["FfxApi", "ffx", "VkDeviceContext"]
if fg:
    compiler.append("-DCAELUM_FG")
    patterns += ["FfxFrameGeneration", "VkQueueInfoFFXAPI", "VkExtent2D", "VkSwapchainCreateInfoKHR"]
    excluded -= {"FfxApiRect2D", "FfxApiBackbufferTransferFunction"}
elif denoiser:
    compiler.append("-DCAELUM_DENOISER")
    patterns.remove("VkDeviceContext")
    denoiser_types = {"FfxApiFloatCoords3D", "FfxApiFloat4", "FfxApiFloatBounds", "FfxApiMatrix4x4"}
    excluded -= denoiser_types
for pattern in patterns:
    data = subprocess.check_output(
        [*compiler, "-x", "c++", "-fsyntax-only", "-Xclang", "-ast-dump=json", "-Xclang",
         "-ast-dump-filter=" + pattern, here / "abi_includes.hpp"], text=True, encoding="utf-8"
    )
    # Clang emits one top-level JSON object per matching declaration, not an array.
    decoder = json.JSONDecoder()
    pos = 0
    while pos < len(data):
        node, pos = decoder.raw_decode(data, pos)
        while pos < len(data) and data[pos].isspace():
            pos += 1
        name = node.get("name", "")
        if not name.startswith(pattern) or name in excluded:
            continue
        if denoiser and "Denoiser" not in name and name not in denoiser_types and node["kind"] != "FunctionDecl":
            continue
        if fg and not ("framegeneration" in name.lower() or name in {
            "FfxApiRect2D", "FfxApiBackbufferTransferFunction", "VkQueueInfoFFXAPI",
            "VkExtent2D", "VkSwapchainCreateInfoKHR", "FfxApiSwapchainFramePacingTuning",
            "FfxApiUiCompositionFlags", "ffxQueryDescSwapchainReplacementFunctionsVK",
        } or node["kind"] == "FunctionDecl"):
            continue
        children = node.get("inner", [])
        if node["kind"] == "CXXRecordDecl" and node.get("completeDefinition"):
            fields = []
            for child in children:
                if child["kind"] == "FieldDecl" and child.get("name"):
                    fields.append(child["name"])
                elif child["kind"] == "CXXRecordDecl" and child.get("tagUsed") == "union":
                    fields.extend(f["name"] for f in child["inner"] if f["kind"] == "FieldDecl")
            records[name] = fields
        if node["kind"] == "EnumDecl":
            enums[name] = [f["name"] for f in children if f["kind"] == "EnumConstantDecl"]
        if node["kind"] == "FunctionDecl" and any(f["kind"] == "DLLExportAttr" for f in children):
            functions[name] = node["type"]["qualType"]

if set(functions) != {"ffxCreateContext", "ffxDestroyContext", "ffxConfigure", "ffxQuery", "ffxDispatch"}:
    raise SystemExit(f"Unexpected ffx exports in AST: {functions}")
lines = []
for record, fields in records.items():
    lines.append(f"RECORD({record});")
    lines.extend(f"FIELD({record}, {field});" for field in fields)
for enum, keys in enums.items():
    lines.extend(f"ENUM({enum}, {key});" for key in keys)
lines.extend(f"CONSTANT({key});" for key in macros)
(out / "records.inc").write_text("\n".join(lines), encoding="ascii")
(out / "functions.json").write_text(json.dumps(functions, indent=2), encoding="ascii")
print(f"AST: {len(records)} records, {sum(map(len, records.values()))} members, {len(enums)} enums, {len(macros)} constants")
subprocess.run([*compiler, "-MD", "-MF", "abi-dependencies.d", here / "abi_probe.cpp", "-o", "abi_probe.exe"],
               check=True, cwd=out)
dependencies = set()
for line in (out / "abi-dependencies.d").read_text().splitlines()[1:]:
    dependency = Path(line.strip().removesuffix("\\").strip().replace("\\ ", " ")).resolve()
    dependencies.add(dependency)
with (out / "abi-dependencies.sha256").open("w", encoding="utf-8") as report:
    for dependency in sorted(dependencies):
        print(hashlib.sha256(dependency.read_bytes()).hexdigest(), dependency, file=report)
oracle = subprocess.check_output([out / "abi_probe.exe"], text=True, cwd=out)
if fg:
    oracle = re.sub(r"(enum FfxApiConfigureFrameGenerationSwapChainKeyVK \w+)_VK ", r"\1 ", oracle)
    oracle = re.sub(r"^((?:record|field) )(VkExtent2D|VkSwapchainCreateInfoKHR) ", r"\1Ffx\2 ", oracle, flags=re.M)
(out / "oracle.txt").write_text(oracle + "\n".join(symbols) + "\n", encoding="ascii")
if fg:
    subprocess.run([*compiler, "-shared", here / "fg_witness.cpp", "-o", "fg-witness.dll"], check=True, cwd=out)
    sys.exit(0)
if denoiser:
    subprocess.run([*compiler, "-shared", here / "denoiser_witness.cpp", "-o", "denoiser-witness.dll"], check=True, cwd=out)
    sys.exit(0)
for key, sentinel in [("a", "0x81234567u"), ("b", "0xfedcba98u")]:
    build = subprocess.run([*compiler, "-shared", "-DSENTINEL=" + sentinel, here / "witness.cpp",
                            "-o", f"witness-{key}.dll"], capture_output=True, cwd=out)
    if build.returncode:
        raise SystemExit((build.stdout + build.stderr).decode(errors="replace"))
