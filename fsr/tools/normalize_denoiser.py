"""Extract the public Ray Regeneration C surface. No Vulkan or SR headers needed."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess

module = Path(__file__).resolve().parents[1]
sdk = Path(os.environ["CAELUM_FSR_SDK"]) / "Kits/FidelityFX"
headers = {}
for manifest in ("upstream.sha256", "denoiser.sha256"):
    for entry in (module / manifest).read_text().splitlines():
        expected, path = entry.split()
        if path not in {"api/include/ffx_api.h", "api/include/ffx_api_types.h", "denoisers/include/ffx_denoiser.h"}:
            continue
        raw = (sdk / path).read_bytes()
        if hashlib.sha256(raw).hexdigest() != expected:
            raise ValueError(f"Expected FSR SDK v2.4.0 header: {path}")
        text = raw.decode("utf-8-sig").replace("\r\n", "\n")
        headers[Path(path).name] = re.sub(r"[ \t]*//[^\n]*", "", text)

api = headers["ffx_api.h"]
types = headers["ffx_api_types.h"]
effect = headers["ffx_denoiser.h"]
tags = re.findall(r"(?m)^#define[ \t]+(FFX_API_EFFECT_ID_DENOISER)[ \t]+", api)
tags += re.findall(r"(?m)^#define[ \t]+(FFX_\w+)[ \t]+", effect)
keys = re.findall(r"(?m)^\s*(FFX_\w+)\s*=", effect)
probe = module / "build/normalize/constants_denoiser.cpp"
probe.parent.mkdir(exist_ok=True, parents=True)
probe.write_text('#include "denoisers/include/ffx_denoiser.h"\nenum CaelumDenoiserConstants : unsigned long long {\n'
                 + "".join(f"    c_{key} = {key},\n" for key in tags + keys) + "};\n")
ast = subprocess.check_output([
    "clang++", "-std=c++17", "-fsyntax-only", "-I" + str(sdk),
    "-Xclang", "-ast-dump=json", "-Xclang", "-ast-dump-filter=CaelumDenoiserConstants", str(probe)
])
values = {node["name"][2:]: int(node["inner"][0]["value"]) for node in json.loads(ast)["inner"]}
if list(values) != tags + keys:
    raise ValueError("Clang did not evaluate every denoiser constant")
alias = "FFX_DENOISER_DISPATCH_NON_GAMMA_ALBEDO"
if values[alias] != values["FFX_DENOISER_DISPATCH_NON_ENCODED_ALBEDO"]:
    raise ValueError("Expected the deprecated albedo spelling to be an alias")
kotlin = module / "src/main/kotlin/net/echonolix/caelum/fsr"
(kotlin / "FfxDenoiserConstants.kt").write_text(
    "// FSR SDK 2.4.0. Evaluated by Clang via tools/normalize_denoiser.py.\n"
    "package net.echonolix.caelum.fsr\n\n" +
    "".join(f"public const val {tag}: " + (
        f"ULong = 0x{values[tag]:X}uL\n" if "_DESC_TYPE_" in tag or "_EFFECT_ID_" in tag
        else f"UInt = 0x{values[tag]:X}u\n") for tag in tags), newline="\n"
)

def records():
    for source in (types, effect):
        for match in re.finditer(r"(?ms)^(?:typedef )?(struct|enum) (\w+)\s*\{(.*?)^\}[^;]*;", source):
            kind, name, body = match.groups()
            if source is types and name not in {"FfxApiFloatCoords3D", "FfxApiFloat4", "FfxApiMatrix4x4", "FfxApiFloatBounds"}:
                continue
            if kind == "enum":
                # A second enum constant with the same number generates an unreachable when branch.
                # DenoiserAliases.kt exposes the legacy spelling as a typed alias instead.
                body = "\n".join(f"    {key} = {values[key]}," for key in re.findall(r"(?m)^\s*(FFX_\w+)", body) if key != alias)
            body = re.sub(r"\bffx(?:CreateContext|Configure|Query|Dispatch)DescHeader\b", "struct ffxApiHeader", body)
            body = re.sub(r"(?<!struct )\b(FfxApiFloat4|FfxApiMatrix4x4|FfxApiFloatBounds)\b", r"struct \1", body)
            body = "\n".join("    " + re.sub(r"\s+", " ", s.strip()) for s in body.splitlines() if s.strip())
            yield f"{kind} {name} {{\n{body}\n}};"

normalized = """/*
 * MIT, Copyright (C) 2026 Advanced Micro Devices, Inc. See LICENSE-AMD.txt.
 * D3D12 Ray Regeneration 1.2.1 declarations from tools/normalize_denoiser.py.
 * Parsed with the shared records in caelum_fsr.h.
 */
""" + "\n\n".join(records()) + "\n"
(module / "include/denoiser.h").write_text(normalized, newline="\n")
