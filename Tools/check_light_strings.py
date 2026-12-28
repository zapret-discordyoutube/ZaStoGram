#!/usr/bin/env python3
"""Guard: no string is taken from Android's resources directly.

The light APK (zastoEdition=light) shrinks the resources, and Telegram's own build step (TelegramStringsTask, strings_discard.xml)
then removes every string from them: the texts live in assets and come only from LocaleController. Context.getString(R.string.X)
throws there; NotificationsService did it, so the background connection could not start (found 2026-12-28).
"""
from pathlib import Path

from source_overlay import compiled
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
CALLS = "getString|getText|setText|setHint|setTitle|setMessage|setContentTitle|setContentText|makeText|setContentDescription|setPositiveButton|setNegativeButton"
NAME = re.compile(r"\bR\.string\.(\w+)")
# the call whose argument list is still open right before the name
CALL = re.compile(r"(?:([\w().]{1,80})\.)?\b(" + CALLS + r")\(\s*(?:[\w.]+(?:\(\))?,\s*)?$")
ALLOWED = re.compile(r"AppName|AppNameBeta|Zasto\w+")

errors = []
for base in ("TMessagesProj/src/main/java", "TMessagesProj_AppStandalone/src/main/java"):
    for path in compiled(ROOT / base):
        text = path.read_text(encoding="utf-8", errors="replace")
        if path.name == "LocaleController.java" or "R.string." not in text:
            continue
        static = re.search(r"import static org\.telegram\.messenger\.LocaleController\.(getString|\*);", text)
        for match in NAME.finditer(text):
            name, start = match.group(1), match.start()
            if ALLOWED.fullmatch(name) or text.endswith("android.", 0, start):
                continue
            call = CALL.search(text[max(0, start - 160):start])
            if not call:
                continue
            owner, function = call.groups()
            if owner and owner.endswith("LocaleController") or function == "getString" and not owner and static:
                continue
            line = text.count("\n", 0, start) + 1
            if text[text.rfind("\n", 0, start) + 1:start].lstrip().startswith(("//", "*")):
                continue
            errors.append(f"{path.relative_to(ROOT)}:{line}: {function}(R.string.{name}): use LocaleController.getString")

if errors:
    print("Light strings guard failed:")
    for error in errors:
        print(" -", error)
    sys.exit(1)
print("Light strings guard passed.")
