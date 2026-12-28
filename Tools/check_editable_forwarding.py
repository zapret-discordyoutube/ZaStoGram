#!/usr/bin/env python3
from pathlib import Path
import sys


ROOT = Path(__file__).resolve().parents[1]
DRAFT = ROOT / "TMessagesProj/src/main/java/org/telegram/messenger/EditableForwardDraft.java"
PREVIEW_PARAMS = ROOT / "TMessagesProj/src/main/java/org/telegram/messenger/MessagePreviewParams.java"
PREVIEW_VIEW = ROOT / "TMessagesProj/src/main/java/org/telegram/ui/Components/MessagePreviewView.java"
CHAT_ACTIVITY = ROOT / "TMessagesProj/src/main/java/org/telegram/ui/ChatActivity.java"
FORWARDING = ROOT / "TMessagesProj/src/main/java/org/telegram/zastogram/send/EditableForwarding.java"
MENU = ROOT / "TMessagesProj/src/main/java/org/telegram/zastogram/send/EditableForwardMenu.java"
SENDER = ROOT / "TMessagesProj/src/main/java/org/telegram/zastogram/send/EditableForwardSend.java"
STRINGS = ROOT / "TMessagesProj/src/zastogram/res/values/strings.xml"
STRINGS_RU = ROOT / "TMessagesProj/src/zastogram/res/values-ru/strings.xml"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8", errors="replace") if path.exists() else ""


def require(condition: bool, message: str, failures: list[str]) -> None:
    if not condition:
        failures.append(message)


def main() -> int:
    failures: list[str] = []
    draft = read(DRAFT)
    params = read(PREVIEW_PARAMS)
    view = read(PREVIEW_VIEW)
    chat = read(CHAT_ACTIVITY)
    forwarding = read(FORWARDING)
    menu = read(MENU)
    sender = read(SENDER)
    strings = read(STRINGS)
    strings_ru = read(STRINGS_RU)

    for token in (
        "public class EditableForwardDraft",
        "enum GroupingMode",
        "ALBUM",
        "SEPARATE_POSTS",
        "public static class Item",
        "setCaption(",
        "setGroupingMode(",
        "buildPreviewMessages(",
        "getSelectedItems()",
        "canCopy(",
    ):
        require(token in draft, f"EditableForwardDraft must contain {token}", failures)

    require("editableForwarding = new org.telegram.zastogram.send.EditableForwarding(this)" in params, "MessagePreviewParams must own the editable forwarding state", failures)
    require("editableForwarding.onForwardUpdated(forwardMessages, dialogId)" in params, "MessagePreviewParams must tell about a new list of messages", failures)
    require("draft.buildPreviewMessages(" in forwarding, "Preview rebuild must use draft-built messages", failures)

    require("new EditableForwardMenu(" in view and ".addTo(menu)" in view, "MessagePreviewView must show the editable mode rows", failures)
    require("EditableForwardMenu.editCaption(" in view, "MessagePreviewView must edit per-item captions", failures)
    require("editableForwarding.rebuildPreview()" in view, "MessagePreviewView must show the draft", failures)
    require("R.string.EditableForwardMode" in menu and "R.string.EditableForwardSeparatePosts" in menu, "The menu must expose the mode and the grouping", failures)
    require("forwarding.editCaption(" in menu, "Caption editor must write into the draft", failures)

    require("EditableForwardDraft editableForwardDraft" in chat, "ChatActivity forward boundary must accept the draft", failures)
    require("EditableForwardSend.send(" in chat, "ChatActivity must call the dedicated editable send path", failures)
    require("editableForwarding.getDraftForSend()" in chat, "ChatActivity must take the draft from the preview", failures)

    require("EditableForwardDraft.Item" in sender, "The sender must send draft items", failures)
    require('params.put("groupId"' in sender, "Editable album sending must pass groupId", failures)
    require('params.put("final", "1")' in sender, "Editable album sending must mark final grouped item", failures)
    require("processForwardFromMyName(" not in sender, "Editable path must not fall back to server-forward helper", failures)

    for name in (
        "EditableForwardMode",
        "EditableForwardAlbum",
        "EditableForwardSeparatePosts",
        "EditableForwardEditCaption",
        "EditableForwardCaptionHint",
        "EditableForwardUnsupported",
    ):
        require(f'name="{name}"' in strings, f"base strings must define {name}", failures)
        require(f'name="{name}"' in strings_ru, f"Russian strings must define {name}", failures)

    if failures:
        print("Editable forwarding guard failed:", file=sys.stderr)
        for failure in failures:
            print(f" - {failure}", file=sys.stderr)
        return 1
    print("Editable forwarding guard passed")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
