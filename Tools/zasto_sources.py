"""Code of ZaStoGram that belongs together but lives apart from the files of Telegram it is called from."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "TMessagesProj/src/main/java/org/telegram"
TGNET = ROOT / "TMessagesProj/jni/zsg_net/tgnet"

# What was moved out of a file of Telegram. A guard that imports this module reads the file together with it: the rules
# are about the code, wherever it lies.
MOVED_OUT = {
    "jni/zsg_net/TgNetWrapper.cpp": ["jni/zsg_net/tgnet/zsg/TgNetWrapperZsg.h"],
    "jni/zsg_net/tgnet/Connection.cpp": ["jni/zsg_net/tgnet/zsg/ConnectionZsg.cpp"],
    "jni/zsg_net/tgnet/ConnectionsManager.cpp": ["jni/zsg_net/tgnet/zsg/ConnectionsManagerZsg.h", "jni/zsg_net/tgnet/zsg/ConnectionsManagerZsg.cpp"],
    "org/telegram/tgnet/ConnectionsManager.java": [
        "src/main/java/org/telegram/zastogram/net/WssRoute.java", "src/main/java/org/telegram/zastogram/net/MtProxyModes.java"],
    "jni/zsg_net/tgnet/ConnectionSocket.h": ["jni/zsg_net/tgnet/zsg/ConnectionSocketMembers.h"],
    "org/telegram/messenger/NotificationsService.java": ["src/main/java/org/telegram/zastogram/app/ConnectionNotification.java"],
    "org/telegram/messenger/PushListenerController.java": ["src/main/java/org/telegram/zastogram/app/UnifiedPushProvider.java"],
    "org/telegram/messenger/SharedConfig.java": ["src/main/java/org/telegram/zastogram/net/ProxyPrefs.java"],
    "org/telegram/ui/ChatActivity.java": [
        f"src/main/java/org/telegram/zastogram/chat/{name}.java"
        for name in ("AppendMediaMode", "DeletedMarks", "EditHistoryDialog", "MessageTechnicalDetails")],
}
_read_text = Path.read_text


def _read_with_moved_out(self, *args, **kwargs):
    text = _read_text(self, *args, **kwargs)
    for name, parts in MOVED_OUT.items():
        if self.as_posix().endswith("/" + name):
            text += "".join("\n" + _read_text(ROOT / "TMessagesProj" / part, encoding="utf-8") for part in parts)
    return text


Path.read_text = _read_with_moved_out


def connections_manager() -> str:
    """ConnectionsManager with what it hands over: DNS, stages of proxy connections, the log of parse errors."""
    files = ["tgnet/ConnectionsManager.java"] + [f"zastogram/net/{name}.java" for name in ("Dns", "ProxyStages", "TlParseLog")]
    return "\n".join((JAVA / name).read_text(encoding="utf-8", errors="replace") for name in files)


def connection_socket() -> str:
    """ConnectionSocket.cpp with the methods Telegram does not have, the steps of closeSocket right after it."""
    header, own, telegram = (
        (TGNET / name).read_text(encoding="utf-8", errors="replace")
        for name in ("zsg/ConnectionSocketZsg.h", "zsg/ConnectionSocketZsg.cpp", "zsg/ConnectionSocket.cpp")
    )
    for first, last, before in (
        ("bool ConnectionSocket::closeStepReentryGuard", "ConnectionSocket::closeStepResetStateAndNotify", "void ConnectionSocket::onEvent("),
        ("void ConnectionSocket::requestPendingHostResolve", "ConnectionSocket::requestPendingHostResolve", "void ConnectionSocket::onHostNameResolved("),
    ):
        start = own.index(first)
        end = own.index("\n}\n", own.rindex(last)) + 3
        place = telegram.index(before)
        telegram = telegram[:place] + own[start:end] + "\n" + telegram[place:]
        own = own[:start] + own[end:]
    return "\n".join((header, own, telegram))


class Joined(type(Path())):
    """A path for the guards that read files themselves: the text of several files instead of one."""

    def read_text(self, *args, **kwargs) -> str:
        return connection_socket()


CONNECTION_SOCKET_CPP = Joined(TGNET / "zsg/ConnectionSocket.cpp")
