#!/usr/bin/env python3
"""Files of Telegram that ZaStoGram has rewritten: Telegram's stay untouched, the build takes ours instead.

source_overlay.txt, a line for each: <git blob of Telegram's file our copy is made from> <Telegram's file> <ours>.
The Java ones are left out of the compilation by TMessagesProj/build.gradle, the C++ ones by jni/CMakeLists.txt.

After a merge with a new Telegram:
  source_overlay.py          tells which of these files Telegram has changed (a guard: fails until they are carried over)
  source_overlay.py --carry  brings those changes into our copies, as git merges a file; conflicts are left marked in them
  source_overlay.py --accept writes down that the conflicts are resolved
"""
from pathlib import Path
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
LIST = ROOT / "Tools/source_overlay.txt"


def git(*arguments, check=True):
    return subprocess.run(["git", "-C", str(ROOT), *arguments], check=check, capture_output=True)


def entries():
    return [line.split() for line in LIST.read_text(encoding="utf-8").splitlines() if line and not line.startswith("#")]


def overlaid(path) -> Path:
    """The file that is really compiled: ours for Telegram's path, or the path itself."""
    path = Path(path)
    name = str(path.relative_to(ROOT)) if path.is_absolute() else str(path)
    return next((ROOT / ours for _, telegram, ours in entries() if telegram == name), ROOT / name)


def compiled(folder):
    """The Java files under a folder of Telegram that are really compiled: ours instead of the rewritten ones."""
    folder = Path(folder)
    replaced = {ROOT / telegram: ROOT / ours for _, telegram, ours in entries()}
    for path in sorted(folder.rglob("*.java")):
        yield replaced.get(path, path)


def carry(base: str, telegram: str, ours: str) -> bool:
    with tempfile.TemporaryDirectory() as folder:
        old = Path(folder) / "old"
        old.write_bytes(git("cat-file", "blob", base).stdout)
        result = git("merge-file", "-L", "ZaStoGram", "-L", "old Telegram", "-L", "new Telegram",
                     str(ROOT / ours), str(old), str(ROOT / telegram), check=False)
    return result.returncode == 0


def main() -> int:
    lines, changed, failed = LIST.read_text(encoding="utf-8").splitlines(), 0, []
    for base, telegram, ours in entries():
        for path in (telegram, ours):
            if not (ROOT / path).is_file():
                failed.append(f"{path} is gone: Telegram has moved it, or our copy is lost")
        if failed and not (ROOT / telegram).is_file() or not (ROOT / ours).is_file():
            continue
        now = git("hash-object", telegram).stdout.decode().strip()
        marked = any(line.startswith("<<<<<<< ZaStoGram") for line in (ROOT / ours).read_text(encoding="utf-8").splitlines())
        if marked:
            failed.append(f"{ours}: conflicts are not resolved")
            continue
        if now == base:
            continue
        changed += 1
        if "--carry" in sys.argv:
            if not carry(base, telegram, ours):
                failed.append(f"{ours}: conflicts, resolve them and run --accept")
                continue
        elif "--accept" not in sys.argv:
            failed.append(f"Telegram has changed {telegram}: run Tools/source_overlay.py --carry")
            continue
        lines = [line.replace(base, now) if telegram in line.split() else line for line in lines]
    LIST.write_text("\n".join(lines) + "\n", encoding="utf-8")
    for line in failed:
        print(line)
    if not failed:
        print(f"Source overlay: {len(entries())} files, {changed} brought up to date.")
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
