#!/usr/bin/env python3
"""Make the baseline profile of the APK: the list of the code Android compiles when the app is installed.

Usage: make_baseline_profile.py <recorded profile>

Without the list the app runs in the interpreter after every update, until the phone spends a night on the charger. The
recorded profile is the text of "cmd package dump-profiles --dump-classes-and-methods <package>" after everyday use of a
build on an emulator (start, chat list, chats, typing, settings). Names that are gone after a merge do no harm, new code
is just not in the list: record it again from time to time.
"""
import re
import sys
from pathlib import Path

FOLDER = Path(__file__).resolve().parents[1] / "TMessagesProj_AppStandalone/src/standalone/baselineProfiles"

# Work the emulator does not show without a network: new messages, the database, notifications, files.
WHOLE_CLASSES = """
androidx/recyclerview/widget/**
org/telegram/SQLite/**
org/telegram/messenger/AndroidUtilities*
org/telegram/messenger/DispatchQueue*
org/telegram/messenger/Emoji*
org/telegram/messenger/FileLoadOperation*
org/telegram/messenger/FileLoader*
org/telegram/messenger/FilePathDatabase*
org/telegram/messenger/ImageLoader*
org/telegram/messenger/ImageLocation*
org/telegram/messenger/ImageReceiver*
org/telegram/messenger/LocaleController*
org/telegram/messenger/MessageObject*
org/telegram/messenger/MessagesController*
org/telegram/messenger/MessagesStorage*
org/telegram/messenger/NotificationCenter*
org/telegram/messenger/NotificationsController*
org/telegram/messenger/SendMessagesHelper*
org/telegram/tgnet/AbstractSerializedData
org/telegram/tgnet/ConnectionsManager*
org/telegram/tgnet/NativeByteBuffer*
org/telegram/tgnet/SerializedData
org/telegram/tgnet/TLObject
org/telegram/tgnet/TLRPC$Chat*
org/telegram/tgnet/TLRPC$Message*
org/telegram/tgnet/TLRPC$Peer*
org/telegram/tgnet/TLRPC$TL_channel
org/telegram/tgnet/TLRPC$TL_chat*
org/telegram/tgnet/TLRPC$TL_document*
org/telegram/tgnet/TLRPC$TL_message
org/telegram/tgnet/TLRPC$TL_messageEntity*
org/telegram/tgnet/TLRPC$TL_messageMedia*
org/telegram/tgnet/TLRPC$TL_messageReply*
org/telegram/tgnet/TLRPC$TL_messageService
org/telegram/tgnet/TLRPC$TL_peer*
org/telegram/tgnet/TLRPC$TL_photo*
org/telegram/tgnet/TLRPC$TL_update*
org/telegram/tgnet/TLRPC$TL_user*
org/telegram/tgnet/TLRPC$Update*
org/telegram/tgnet/TLRPC$User*
org/telegram/ui/ActionBar/ActionBar*
org/telegram/ui/ActionBar/Theme*
org/telegram/ui/Adapters/DialogsAdapter*
org/telegram/ui/Cells/BaseCell*
org/telegram/ui/Cells/ChatActionCell*
org/telegram/ui/Cells/ChatMessageCell*
org/telegram/ui/Cells/DialogCell*
org/telegram/ui/Cells/TextSelectionHelper*
org/telegram/ui/Components/AnimatedEmojiDrawable*
org/telegram/ui/Components/AnimatedEmojiSpan*
org/telegram/ui/Components/AnimatedFloat
org/telegram/ui/Components/AnimatedTextView*
org/telegram/ui/Components/AvatarDrawable*
org/telegram/ui/Components/Reactions/ReactionsLayoutInBubble*
org/telegram/ui/Components/RecyclerListView*
org/telegram/ui/recyclerview/**
org/telegram/zastogram/**
""".split()

LIBRARIES = ("com/google/", "androidx/datastore/", "kotlinx/", "kotlin/", "j$/", "com/android/")  # they bring their own
METHOD = re.compile(r"^([HSP]*)L([^;]+);->(.+)$")
CLASS = re.compile(r"^(\[*)L([^;]+);$")


def usable(name):
    return not name.startswith(LIBRARIES) and "$$ExternalSynthetic" not in name and "$r8$" not in name \
        and "/zastogram/bench/" not in name


def main():
    if len(sys.argv) != 2:
        raise SystemExit(__doc__)
    startup, methods, classes = set(), {}, set()
    for line in Path(sys.argv[1]).read_text().splitlines():
        match = METHOD.match(line)
        if match:
            flags, name, method = match.groups()
            if usable(name) and "$r8$" not in method and "lambda$" not in method and "-$$" not in method:
                rule = f"L{name};->{method}"
                methods[rule] = "S" in flags or methods.get(rule, False)
                if "S" in flags:
                    startup.add(rule)
                    startup.add(f"L{name};")
        else:
            match = CLASS.match(line)
            if match and not match.group(1) and usable(match.group(2)):
                classes.add(f"L{match.group(2)};")
    if len(startup) < 1000 or len(methods) < 3000:
        raise SystemExit(f"too little for a profile: {len(methods)} methods, {len(startup)} startup rules")
    FOLDER.mkdir(parents=True, exist_ok=True)
    rules = [f"HPL{name};->**(**)**" for name in WHOLE_CLASSES]
    rules += [("HSP" if early else "HP") + rule for rule, early in sorted(methods.items())]
    (FOLDER / "baseline-prof.txt").write_text("\n".join(rules + sorted(classes)) + "\n")
    (FOLDER / "startup-prof.txt").write_text(
        "\n".join("HSP" + rule if "->" in rule else rule for rule in sorted(startup)) + "\n")
    print(f"{len(methods)} methods, {len(classes)} classes, {len(startup)} startup rules, {len(WHOLE_CLASSES)} patterns")


if __name__ == "__main__":
    main()
