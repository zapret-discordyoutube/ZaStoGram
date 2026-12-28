#!/usr/bin/env python3
"""Static guard for always showing peer IDs on profile info screens."""

from pathlib import Path
import re
import sys


ROOT = Path(__file__).resolve().parents[1]
PROFILE_ACTIVITY = ROOT / "TMessagesProj/src/main/java/org/telegram/ui/ProfileActivity.java"
PEER_IDS = ROOT / "TMessagesProj/src/main/java/org/telegram/zastogram/profile/PeerIds.java"
STRINGS = ROOT / "TMessagesProj/src/zastogram/res/values/strings.xml"
STRINGS_RU = ROOT / "TMessagesProj/src/zastogram/res/values-ru/strings.xml"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8", errors="replace")


def method_body(text: str, signature: str) -> str:
    start = text.find(signature)
    if start < 0:
        return ""
    brace = text.find("{", start)
    if brace < 0:
        return ""
    depth = 0
    for index in range(brace, len(text)):
        char = text[index]
        if char == "{":
            depth += 1
        elif char == "}":
            depth -= 1
            if depth == 0:
                return text[start:index + 1]
    return ""


def main() -> int:
    profile = read(PROFILE_ACTIVITY)
    peer_ids = read(PEER_IDS)
    strings = read(STRINGS)
    strings_ru = read(STRINGS_RU)
    failures: list[str] = []

    def require(condition: bool, message: str) -> None:
        if not condition:
            failures.append(message)

    require('<string name="PeerId">ID</string>' in strings, "Default strings must define PeerId")
    require('<string name="PeerIdCopied">ID copied to clipboard</string>' in strings, "Default strings must define PeerIdCopied")
    require('<string name="PeerId">ID</string>' in strings_ru, "Russian strings must define PeerId")
    require('<string name="PeerIdCopied">ID скопирован в буфер обмена</string>' in strings_ru, "Russian strings must define PeerIdCopied")

    update_rows = method_body(profile, "private void updateRowsIds()")
    bind_holder = method_body(profile, "public void onBindViewHolder(RecyclerView.ViewHolder holder, int position)")
    view_type = method_body(profile, "public int getItemViewType(int position)")

    require("private int peerIdRow;" in profile, "ProfileActivity must declare peerIdRow")
    require("peerIdRow = -1;" in update_rows, "ProfileActivity.updateRowsIds must reset peerIdRow")
    require(
        re.search(r"if \(user != null && username != null\)[\s\S]*?usernameRow = rowCount\+\+;[\s\S]*?peerIdRow = rowCount\+\+;", update_rows) is not None,
        "ProfileActivity user profiles must add peerIdRow after username handling, even when username is absent",
    )
    require(
        "peerIdRow = rowCount++;" in update_rows and "else if (chatId != 0)" in update_rows,
        "ProfileActivity chat profiles must add peerIdRow for groups, channels, and private chats",
    )
    require(
        "position == peerIdRow" in view_type and "VIEW_TYPE_TEXT_DETAIL" in view_type,
        "ProfileActivity must render peerIdRow as a TextDetailCell",
    )
    require(
        "position == peerIdRow" in bind_holder and "PeerIds.getIdText(userId, chatId, dialogId)" in bind_holder and "R.string.PeerId" in bind_holder,
        "ProfileActivity must bind peerIdRow with the current peer ID",
    )
    require("PeerIds.copyId(this, userId, chatId, dialogId)" in profile and "R.string.PeerIdCopied" in peer_ids, "ProfileActivity must copy peer ID from the info row")

    if failures:
        print("Profile peer ID contract failed:", file=sys.stderr)
        for failure in failures:
            print(f" - {failure}", file=sys.stderr)
        return 1

    print("Profile peer ID contract passed.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
