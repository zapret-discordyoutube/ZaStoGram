#!/usr/bin/env python3
"""Code of Telegram that ZaStoGram replaces but keeps in place: a merge changes it silently, so the change is noticed here.

When this guard fails after a merge: read what Telegram changed, carry it over to the replacement named below, then
run the guard with --accept.
"""
from hashlib import sha256
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
JAVA = "TMessagesProj/src/main/java/org/telegram/"
MANAGER = JAVA + "tgnet/ConnectionsManager.java"
DNS = JAVA + "zastogram/net/Dns.java"
FAKE_TLS = "TMessagesProj/jni/tgnet/zsg/ConnectionSocketZsg.h (class TlsHello)"

# file, first line of the block, first line after it (None: the whole file), replacement, hash
REPLACED = [
    (MANAGER, "    private static class ResolvedDomain {", "    private static int lastClassGuid", DNS, "5294e8703c224c80"),
    (MANAGER, "    public static void onRequestNewServerIpAndPort(", "    public static void onProxyError(", DNS, "49dcbe17acfc7139"),
    (MANAGER, "    public static void getHostByName(", "    public static void onBytesReceived(", DNS, "f92bbf3ed70d79a8"),
    (MANAGER, "    private static class ResolveHostByNameTask", "    public static long lastPremiumFloodWaitShown", DNS, "811e112bd0aaf270"),
    ("TMessagesProj/jni/tgnet/TLSHello.h", None, None, FAKE_TLS, "0c6e0d7ac3e4f283"),
    ("TMessagesProj/jni/tgnet/TLSHello.cpp", None, None, FAKE_TLS, "32995d6114f4b6cb"),
]


def digest(path: str, start: str | None, end: str | None) -> str:
    text = (ROOT / path).read_text(encoding="utf-8")
    if start is not None:
        begin = text.index(start)
        text = text[begin:text.index(end, begin)]
    return sha256(re.sub(r"\s+", " ", text).encode()).hexdigest()[:16]


def main() -> int:
    current = [digest(path, start, end) for path, start, end, _, _ in REPLACED]
    changed = [(item, now) for item, now in zip(REPLACED, current) if item[4] != now]
    if "--accept" in sys.argv:
        source = Path(__file__).read_text(encoding="utf-8")
        for item, now in changed:
            source = source.replace(f'"{item[4]}"', f'"{now}"')
        Path(__file__).write_text(source, encoding="utf-8")
        print(f"accepted {len(changed)} changes")
        return 0
    for (path, start, _, replacement, _), _ in changed:
        print(f"Telegram changed {path}{' at «' + start.strip() + '»' if start else ''}: carry it over to {replacement}, then --accept")
    if not changed:
        print("Replaced code of Telegram is unchanged.")
    return 1 if changed else 0


if __name__ == "__main__":
    raise SystemExit(main())
