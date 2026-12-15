"""Explicit Windows x64 build. The base SR tasks never invoke this file."""
import hashlib
import os
from pathlib import Path
import subprocess

root = Path(__file__).resolve().parents[1]
out = root / "build/antilag"
out.mkdir(parents=True, exist_ok=True)
sdk = Path(os.environ["CAELUM_ANTILAG_SDK"]).resolve(strict=True)
for row in (root / "antilag.sha256").read_text("utf-8").splitlines():
    digest, name = row.split("  ")
    if hashlib.sha256((sdk / name).read_bytes()).hexdigest() != digest:
        raise ValueError(f"Expected unmodified AntiLag2-SDK v2.0.0a: {sdk / name}")

subprocess.run(["clang++", "--version"], check=True)
subprocess.run(["clang++", "-std=c++17", "-m64", "-O2", "-shared", f"-I{sdk}",
                str(root / "src/main/cpp/caelum_antilag2.cpp"), "-o", "caelum_antilag2.dll"],
               cwd=out, check=True)
