#!/usr/bin/env python3
"""Make one APK per ABI out of a universal one, so that a release compiles and shrinks the code once.

Usage: split_universal_apk.py <universal.apk> <output directory> <name suffix or ''> <abi> [abi ...]

An APK of one ABI is the universal APK without the files of the other ABIs (lib/, Chaquopy), with the last digit of the
version code of that ABI. The result is aligned and signed with the release key: the same ZASTO_RELEASE_* variables as
in Gradle, passed to apksigner as file names.
"""
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile

# The same digits as in TelegramBuildAppPlugin.kt; the installed APKs rely on them.
VERSION_DIGIT = {"arm64-v8a": 1, "armeabi-v7a": 2, "x86": 3, "x86_64": 4}
UNIVERSAL_DIGIT = 9
ABIS = "|".join(sorted(VERSION_DIGIT, key=len, reverse=True))
ABI_OF_ENTRY = re.compile(
    rf"^(?:lib|assets/chaquopy/bootstrap-native)/({ABIS})/|^assets/chaquopy/(?:requirements|stdlib)-({ABIS})\.imy$")
ABI_OF_CHAQUOPY_ASSET = re.compile(rf"^(?:bootstrap-native/({ABIS})/|(?:requirements|stdlib)-({ABIS})\.imy$)")
CHAQUOPY_INDEX = "assets/chaquopy/build.json"
MANIFEST = "AndroidManifest.xml"
VERSION_CODE_ATTRIBUTE = 0x0101021B


def abi_of(pattern, name):
    match = pattern.match(name)
    return next((group for group in match.groups() if group), None) if match else None


def with_version_digit(manifest: bytes, digit: int) -> bytes:
    """Binary XML: find android:versionCode of <manifest> and change its value in place."""
    data = bytearray(manifest)
    position = struct.unpack_from("<HHI", data, 0)[1]
    attribute_index = None
    while position < len(data):
        kind, header, size = struct.unpack_from("<HHI", data, position)
        if kind == 0x0180:  # the resource ids of the attribute names
            ids = struct.unpack_from(f"<{(size - header) // 4}I", data, position + header)
            attribute_index = ids.index(VERSION_CODE_ATTRIBUTE)
        elif kind == 0x0102:  # the first element is <manifest>
            body = position + header
            start, step, count = struct.unpack_from("<HHH", data, body + 8)
            for number in range(count):
                attribute = body + start + number * step
                if struct.unpack_from("<I", data, attribute + 4)[0] == attribute_index:
                    value = struct.unpack_from("<I", data, attribute + 16)[0]
                    if value % 10 != UNIVERSAL_DIGIT:
                        raise SystemExit(f"version code {value} is not of a universal APK")
                    struct.pack_into("<I", data, attribute + 16, value - UNIVERSAL_DIGIT + digit)
                    return bytes(data)
            break
        position += size
    raise SystemExit("no version code in the manifest")


def without_foreign_abis(index: bytes, abi: str) -> bytes:
    content = json.loads(index)
    content["assets"] = {name: value for name, value in content["assets"].items()
                         if abi_of(ABI_OF_CHAQUOPY_ASSET, name) in (None, abi)}
    return json.dumps(content, indent=4, sort_keys=True).encode()


def copy_entry(source, info, target):
    """Copy an entry as it is, without packing it again."""
    source.fp.seek(info.header_offset + 26)
    name_length, extra_length = struct.unpack("<HH", source.fp.read(4))
    source.fp.seek(name_length + extra_length, os.SEEK_CUR)
    info.header_offset = target.fp.tell()
    info.flag_bits &= ~0x08
    info.extra = b""
    target.fp.write(info.FileHeader(zip64=False))
    left = info.compress_size
    while left:
        chunk = source.fp.read(min(left, 1 << 20))
        if not chunk:
            raise SystemExit(f"{info.filename} is cut short")
        target.fp.write(chunk)
        left -= len(chunk)
    target.start_dir = target.fp.tell()
    target.filelist.append(info)
    target.NameToInfo[info.filename] = info
    target._didModify = True


def split(universal: Path, unsigned: Path, abi: str):
    found = False
    with ZipFile(universal) as source, ZipFile(unsigned, "w", ZIP_DEFLATED) as target:
        for info in source.infolist():
            owner = abi_of(ABI_OF_ENTRY, info.filename)
            if owner not in (None, abi):
                continue
            found |= owner == abi
            if info.filename == MANIFEST:
                data = with_version_digit(source.read(info), VERSION_DIGIT[abi])
            elif info.filename == CHAQUOPY_INDEX:
                data = without_foreign_abis(source.read(info), abi)
            else:
                copy_entry(source, info, target)
                continue
            target.writestr(info.filename, data, ZIP_STORED if info.compress_type == ZIP_STORED else ZIP_DEFLATED)
    if not found:
        raise SystemExit(f"{universal} has nothing for {abi}")


def main():
    if len(sys.argv) < 5 or any(abi not in VERSION_DIGIT for abi in sys.argv[4:]):
        raise SystemExit(__doc__)
    universal, output, suffix, abis = Path(sys.argv[1]), Path(sys.argv[2]), sys.argv[3], sys.argv[4:]
    tools = sorted((Path(os.environ["ANDROID_HOME"]) / "build-tools").glob("3[5-9]*"))[-1]
    key = {name: os.environ["ZASTO_RELEASE_" + name]
           for name in ("KEYSTORE", "STORE_PASSWORD_FILE", "KEY_PASSWORD_FILE", "KEY_ALIAS_FILE")}
    alias = Path(key["KEY_ALIAS_FILE"]).read_text().strip()
    output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output) as work:
        for abi in abis:
            unsigned, aligned = Path(work) / "unsigned.apk", Path(work) / "aligned.apk"
            split(universal, unsigned, abi)
            subprocess.run([tools / "zipalign", "-f", "-P", "16", "4", unsigned, aligned], check=True)
            subprocess.run([tools / "apksigner", "sign", "--ks", key["KEYSTORE"], "--ks-key-alias", alias,
                            "--ks-pass", "file:" + key["STORE_PASSWORD_FILE"],
                            "--key-pass", "file:" + key["KEY_PASSWORD_FILE"],
                            "--v1-signing-enabled", "false", "--v4-signing-enabled", "false", aligned], check=True)
            result = output / f"ZaStoGram-standalone-{abi}{suffix}.apk"
            shutil.move(aligned, result)
            print(result)


if __name__ == "__main__":
    main()
