#!/usr/bin/env python3
"""Fail when a release AAB or APK lacks Tailcat or has native code that Google Play rejects."""
from pathlib import Path
import re
import struct
import sys
import zipfile

root = Path(__file__).resolve().parent.parent
bundle = Path(sys.argv[1]) if len(sys.argv) > 1 else root / "app/build/outputs/bundle/release/app-release.aab"
REQUIRED_ABIS = ("arm64-v8a", "armeabi-v7a", "x86_64")
PAGE_SIZE = 16 * 1024
PT_LOAD = 1
# Go and sherpa-onnx reach these classes through JNI by name, so R8 must not rename or remove them.
JNI_CLASSES = (
    "Lgo/Seq;", "Ltailcatkit/Tailcatkit;", "Ltailcatkit/InterfaceProvider;",
    "Lcom/k2fsa/sherpa/onnx/OnlineRecognizerConfig;", "Lcom/k2fsa/sherpa/onnx/OnlineStream;",
)


def load_alignments(elf: bytes) -> list[int]:
    if elf[:4] != b"\x7fELF" or elf[4] != 2:
        raise ValueError("not a 64-bit ELF file")
    endian = "<" if elf[5] == 1 else ">"
    phoff, = struct.unpack_from(endian + "Q", elf, 0x20)
    phentsize, phnum = struct.unpack_from(endian + "HH", elf, 0x36)
    alignments = []
    for index in range(phnum):
        offset = phoff + index * phentsize
        kind, = struct.unpack_from(endian + "I", elf, offset)
        if kind == PT_LOAD:
            alignments.append(struct.unpack_from(endian + "Q", elf, offset + 0x30)[0])
    return alignments


def defined_classes(dex: bytes) -> set[str]:
    """Return descriptors of classes the DEX defines, not ones it only references."""
    string_ids_off, = struct.unpack_from("<I", dex, 0x3C)
    type_ids_off, = struct.unpack_from("<I", dex, 0x44)
    class_defs_size, class_defs_off = struct.unpack_from("<II", dex, 0x60)
    names = set()
    for index in range(class_defs_size):
        type_idx, = struct.unpack_from("<I", dex, class_defs_off + index * 32)
        string_idx, = struct.unpack_from("<I", dex, type_ids_off + type_idx * 4)
        offset, = struct.unpack_from("<I", dex, string_ids_off + string_idx * 4)
        while dex[offset] & 0x80:  # Skip the ULEB128 UTF-16 length.
            offset += 1
        offset += 1
        names.add(dex[offset:dex.index(0, offset)].decode("utf-8", "replace"))
    return names


errors = []
with zipfile.ZipFile(bundle) as archive:
    names = archive.namelist()
    prefix = "base/lib/" if any(name.startswith("base/lib/") for name in names) else "lib/"
    libraries = [name for name in names if name.startswith(prefix) and name.endswith(".so")]
    for abi in REQUIRED_ABIS:
        if f"{prefix}{abi}/libgojni.so" not in libraries:
            errors.append(f"Tailcat library is missing for {abi}")
    if f"{prefix}arm64-v8a/libsherpa-onnx-jni.so" not in libraries:
        errors.append("Voice dictation library is missing for arm64-v8a")
    classes = set()
    for name in names:
        if re.fullmatch(r"(base/dex/)?classes\d*\.dex", name):
            classes |= defined_classes(archive.read(name))
    for descriptor in JNI_CLASSES:
        if descriptor not in classes:
            errors.append(f"{descriptor} is missing or renamed in the DEX files")
    for name in sorted(libraries):
        if name[len(prefix):].split("/")[0] not in ("arm64-v8a", "x86_64"):
            continue
        alignments = load_alignments(archive.read(name))
        if not alignments or min(alignments) < PAGE_SIZE:
            errors.append(f"{name} LOAD segments are not 16 KB aligned: {alignments}")

if errors:
    raise SystemExit("\n".join([f"{bundle} is not ready for Google Play:"] + errors))
print(f"{bundle.name}: Tailcat present for {', '.join(REQUIRED_ABIS)}; 64-bit libraries are 16 KB aligned")
