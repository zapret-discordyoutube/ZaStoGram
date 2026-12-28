#!/usr/bin/env python3
"""Guard: the start of the app does only what the first screen needs, and Android compiles the code when it installs an APK."""
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "TMessagesProj/src/main/java/org/telegram"
errors = []


def need(path, *snippets, why):
    text = path.read_text(encoding="utf-8", errors="replace") if path.is_file() else ""
    errors.extend(f"{path.relative_to(ROOT)}: missing {snippet!r}: {why}" for snippet in snippets if snippet not in text)


need(JAVA / "ui/DialogsActivity.java",
     "Theme.createChatResources(context, false), org.telegram.zastogram.app.AppStart.LATER_MS",
     "this::createSearchViewPager, org.telegram.zastogram.app.AppStart.LATER_MS",
     why="the chat bubbles and the search screen are not made before the first chat list is shown")
need(JAVA / "messenger/AndroidUtilities.java", "zastogram.app.AppStart.compileWebUrl(",
     why="the pattern of links takes 25 ms of the main thread")
need(JAVA / "messenger/ApplicationLoader.java", "// ZaStoGram: no WidgetSandboxSession.prewarmEngine(",
     why="a process of 32 MB for HTML widgets must not start with the app and at every return to it")
need(JAVA / "zastogram/app/FileOpen.java", "ApkInstall.update(f, activity,",
     why="an update is installed together with the profile")
need(JAVA / "zastogram/app/ApkInstall.java", '"base.dm"', "transcodeIfNeeded()",
     why="without the profile in the format of the phone the app runs in the interpreter after every update")
need(ROOT / "TMessagesProj/build.gradle", "androidx.profileinstaller:profileinstaller:1.4",
     why="1.3 does nothing on Android 15 and newer")

profiles = ROOT / "TMessagesProj_AppStandalone/src/standalone/baselineProfiles"
for name, least in (("baseline-prof.txt", 5000), ("startup-prof.txt", 2000)):
    path = profiles / name
    lines = path.read_text(encoding="utf-8").splitlines() if path.is_file() else []
    if len(lines) < least:
        errors.append(f"{name}: {len(lines)} rules, at least {least} expected: record it with Tools/make_baseline_profile.py")
    # Rules for code that is gone do no harm, but when a third of the classes is gone, the profile is of another app.
    classes = {line.split("->")[0].lstrip("HSP")[1:].rstrip(";").split("$")[0] for line in lines
               if "*" not in line and "Lorg/telegram/" in line}
    gone = [name for name in classes if not any((root / (name + ".java")).is_file() for root in (
        ROOT / "TMessagesProj/src/main/java", ROOT / "TMessagesProj_AppStandalone/src/main/java"))]
    if classes and len(gone) * 3 > len(classes):
        errors.append(f"{path.name}: {len(gone)} of {len(classes)} classes are gone, record the profile again")

if errors:
    print("Start and profile guard failed:")
    for error in errors:
        print(" -", error)
    sys.exit(1)
print("Start and profile guard passed.")
