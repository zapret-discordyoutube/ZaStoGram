#!/usr/bin/env python3
"""The start screen shows the ZaStoGram badge: the app lays its own tg_splash_320 over Telegram's paper plane."""
from pathlib import Path
from xml.etree import ElementTree

ROOT = Path(__file__).resolve().parents[1]
OVERLAY = ROOT / "TMessagesProj_AppStandalone/src/zastogram/res"
STYLES = [ROOT / f"TMessagesProj/src/main/res/{name}/styles.xml" for name in ("values-v31", "values-night")]


def main() -> None:
    for style in STYLES:
        if "@drawable/tg_splash_320" not in style.read_text(encoding="utf-8"):
            raise SystemExit(f"splash icon check failed: {style.relative_to(ROOT)} no longer uses tg_splash_320, "
                             "the overlay of ZaStoGram would not be shown")
    drawables = {item.get("name"): item.text for item in ElementTree.parse(OVERLAY / "values/drawables.xml").getroot()}
    if drawables.get("tg_splash_320") != "@mipmap/zsg_icon_foreground":
        raise SystemExit("splash icon check failed: the overlay must replace tg_splash_320 with the ZaStoGram badge")
    print("splash icon check passed")


if __name__ == "__main__":
    main()
