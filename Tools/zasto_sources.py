"""Code of ZaStoGram that belongs together but lives apart from the files of Telegram it is called from."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "TMessagesProj/src/main/java/org/telegram"
TGNET = ROOT / "TMessagesProj/jni/tgnet"


def connections_manager() -> str:
    """ConnectionsManager with what it hands over: DNS, stages of proxy connections, the log of parse errors."""
    files = ["tgnet/ConnectionsManager.java"] + [f"zastogram/net/{name}.java" for name in ("Dns", "ProxyStages", "TlParseLog")]
    return "\n".join((JAVA / name).read_text(encoding="utf-8", errors="replace") for name in files)


def connection_socket() -> str:
    """ConnectionSocket.cpp with the methods Telegram does not have, the steps of closeSocket right after it."""
    header, own, telegram = (
        (TGNET / name).read_text(encoding="utf-8", errors="replace")
        for name in ("zsg/ConnectionSocketZsg.h", "zsg/ConnectionSocketZsg.cpp", "ConnectionSocket.cpp")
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


CONNECTION_SOCKET_CPP = Joined(TGNET / "ConnectionSocket.cpp")
