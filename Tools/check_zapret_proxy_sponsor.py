#!/usr/bin/env python3
"""Static guard for the permanent ZaStoGram promo and free-proxy shortcuts."""

from pathlib import Path
import re
import sys


ROOT = Path(__file__).resolve().parents[1]
DIALOGS_ADAPTER = ROOT / "TMessagesProj/src/main/java/org/telegram/ui/Adapters/DialogsAdapter.java"
PROMO_ROW = ROOT / "TMessagesProj/src/main/java/org/telegram/zastogram/promo/PromoRow.java"
DIALOGS_ACTIVITY = ROOT / "TMessagesProj/src/main/java/org/telegram/ui/DialogsActivity.java"
DIALOG_CELL = ROOT / "TMessagesProj/src/main/java/org/telegram/ui/Cells/DialogCell.java"
SETTINGS_ACTIVITY = ROOT / "TMessagesProj/src/main/java/org/telegram/ui/SettingsActivity.java"
FREE_PROXY_SETTINGS_ACTIVITY = ROOT / "TMessagesProj/src/main/java/org/telegram/ui/FreeProxySettingsActivity.java"
STRINGS = ROOT / "TMessagesProj/src/zastogram/res/values/strings.xml"
ZASTO_PRIVACY = ROOT / "TMessagesProj/src/main/java/org/telegram/messenger/ZaStoPrivacy.java"


EXPECTED_STRINGS = {
    "ZapretVpnBot": "ZaSto VPN",
    "FreeProxyChannels": "Бесплатные прокси",
    "FreeProxyMtProxyEveryday": "MTProxy everyday",
    "FreeProxyProxyMtProto": "Proxy MTProto",
    "FreeProxyProxyFreeRu": "Proxy Free Ru",
    "FreeProxyTgMtProxyLol": "TG MTProxy LOL",
    "FreeProxyMemtproxy": "memtproxy",
    "FreeProxyTProxyRu": "TProxy RU",
    "FreeProxyProxyFreeMTProto": "Proxy Free MTProto",
    "FreeProxyTelMTProto": "Tel MTProto",
}

EXPECTED_LINKS = {
    28: ("FreeProxyMtProxyEveryday", "https://t.me/MTProxy_everyday"),
    29: ("FreeProxyProxyMtProto", "https://t.me/ProxyMTProto"),
    30: ("FreeProxyProxyFreeRu", "https://t.me/ProxyFree_Ru"),
    31: ("FreeProxyTgMtProxyLol", "https://t.me/tgmtproxylol"),
    32: ("FreeProxyMemtproxy", "https://t.me/memtproxy"),
    33: ("FreeProxyTProxyRu", "https://t.me/TProxyRU"),
    34: ("FreeProxyProxyFreeMTProto", "https://t.me/ProxyFreeMTProto"),
    35: ("FreeProxyTelMTProto", "https://t.me/TelMTProto"),
}


def main() -> int:
    dialogs_adapter = DIALOGS_ADAPTER.read_text(encoding="utf-8")
    promo_row = PROMO_ROW.read_text(encoding="utf-8")
    dialogs_activity = DIALOGS_ACTIVITY.read_text(encoding="utf-8")
    dialog_cell = DIALOG_CELL.read_text(encoding="utf-8")
    settings_activity = SETTINGS_ACTIVITY.read_text(encoding="utf-8")
    settings_section = (ROOT / "TMessagesProj/src/main/java/org/telegram/zastogram/app/SettingsSection.java").read_text(encoding="utf-8")
    free_proxy_settings_activity = FREE_PROXY_SETTINGS_ACTIVITY.read_text(encoding="utf-8")
    strings = STRINGS.read_text(encoding="utf-8")
    errors: list[str] = []

    def require(condition: bool, message: str) -> None:
        if not condition:
            errors.append(message)

    for name, value in EXPECTED_STRINGS.items():
        require(
            f'<string name="{name}">{value}</string>' in strings,
            f"Missing string resource {name}={value}",
        )

    for hook, what in (
        ("promoRow = new PromoRow(", "create the ZaStoGram row"),
        ("promoRow.skip(position)", "leave the row out of the positions of chats"),
        ("promoRow.withoutPromo(array, messagesController)", "take the channel and sponsors out of the chats"),
        ("promoRow.place(", "find the place of the row"),
        ("new ItemInternal(PromoRow.VIEW_TYPE)", "insert the row"),
        ("promoRow.bind((DialogCell) holder.itemView)", "fill the row"),
    ):
        require(hook in dialogs_adapter, f"DialogsAdapter must {what}: {hook}")
    require(dialogs_adapter.count("insertPromoRow();") == 2, "DialogsAdapter must insert the row in both kinds of lists")
    shown = promo_row[promo_row.find("private boolean isShown()"):promo_row.find("public boolean isAt(")]
    # The only allowed dependency is the user's own "pin the ZaStoGram channel"
    # choice (on by default); proxy and ad state must never hide the row.
    require(
        "SharedConfig" not in shown and "ZaStoPrivacy" not in shown.replace("ZaStoPrivacy.SHOW_ZASTOGRAM_PROMO", ""),
        "ZaStoGram promo must not depend on proxy or ad state (only on SHOW_ZASTOGRAM_PROMO)",
    )
    zasto_privacy = ZASTO_PRIVACY.read_text(encoding="utf-8")
    require(
        "SHOW_ZASTOGRAM_PROMO = true;" in zasto_privacy
        and "getBoolean(KEY_SHOW_ZASTOGRAM_PROMO, true)" in zasto_privacy,
        "The ZaStoGram channel must stay pinned by default",
    )
    require('USERNAME = "zastogram"' in promo_row, "The row must use the real ZaStoGram channel username")
    require(
        "messagesController.promoDialogType == MessagesController.PROMO_TYPE_PROXY" in promo_row,
        "The legacy Telegram proxy promo dialog must be removed",
    )
    require("archive ? i + 1 : i" in promo_row, "ZaStoGram stays before chats but after the archive row")
    require("return isShown() && dialogId != 0" in promo_row, "ZaStoGram row detection must be limited to the main chat list")
    require("CustomDialog" not in promo_row, "ZaStoGram row must not be rendered as a fake CustomDialog")
    require(
        "getUserNameResolver().resolve(USERNAME" in promo_row and "messagesController.dialogs_dict.get(id)" in promo_row,
        "The row must resolve @zastogram and prefer an existing real dialog",
    )
    require(
        "cell.setZastogramPromo(true)" in promo_row
        and "cell.setDialog(dialog, adapter.getDialogsType(), folderId)" in promo_row
        and "cell.setDialog(dialogId, post" in promo_row
        and "timeString = getString(R.string.AppName)" in dialog_cell,
        "ZaStoGram row must bind the real peer and render the app-name promo badge",
    )
    require(
        "TLMethod_messages_getHistory" in promo_row
        and "request.limit = 1" in promo_row
        and "post = new MessageObject" in promo_row
        and "postRequestTime != 0" in promo_row,
        "ZaStoGram row must load one latest public post for non-subscribers without delaying the first request",
    )
    require(
        "promoRow.isAt(position)" in dialogs_activity and "openByUserName(org.telegram.zastogram.promo.PromoRow.USERNAME" in dialogs_activity,
        "DialogsActivity must open @zastogram through Telegram username resolution",
    )
    custom_dialog_start = dialog_cell.find("public void setDialog(CustomDialog dialog)")
    custom_dialog_end = dialog_cell.find("private void checkOnline()", custom_dialog_start)
    custom_dialog_body = dialog_cell[custom_dialog_start:custom_dialog_end]
    require(
        "currentDialogId = 0;" in custom_dialog_body
        and "message = null;" in custom_dialog_body
        and "user = null;" in custom_dialog_body
        and "chat = null;" in custom_dialog_body
        and "encryptedChat = null;" in custom_dialog_body,
        "DialogCell custom rows must clear recycled real-dialog state",
    )
    require(
        dialog_cell.count("customDialog = null;") >= 4,
        "DialogCell real chat/topic setters must clear recycled custom-dialog state",
    )
    real_dialog_start = dialog_cell.find("public void setDialog(TLGen_Dialog dialog, int type, int folder)")
    real_dialog_end = dialog_cell.find("protected boolean drawLock2()", real_dialog_start)
    real_dialog_body = dialog_cell[real_dialog_start:real_dialog_end]
    require(
        "forumTopic = null;" in real_dialog_body
        and "isTopic = false;" in real_dialog_body
        and "isForum = false;" in real_dialog_body
        and "groupMessages = null;" in real_dialog_body,
        "DialogCell real dialog binding must clear recycled topic/folder state",
    )

    require(
        "SettingsSection.addItems(items, getVersionName())" in settings_activity
        and "SettingsSection.onClick(item.id, this, this::presentSettingFragment)" in settings_activity
        and "getString(R.string.FreeProxyChannels)" in settings_section
        and "open.run(new FreeProxySettingsActivity())" in settings_section,
        "Settings must open the dedicated FreeProxySettingsActivity",
    )
    require(
        "items.add(UItem.asHeader(LocaleController.getString(R.string.FreeProxyChannels)))" in free_proxy_settings_activity,
        "FreeProxySettingsActivity must include the FreeProxyChannels block",
    )
    require(
        "SettingCell.Factory.of(27," in free_proxy_settings_activity
        and "LocaleController.getString(R.string.ZapretVpnBot)" in free_proxy_settings_activity
        and '"@zapretvpns_bot"' in free_proxy_settings_activity,
        "FreeProxySettingsActivity must pin the ZaSto VPN bot above the catalog",
    )
    require(
        free_proxy_settings_activity.find("SettingCell.Factory.of(27,")
        < free_proxy_settings_activity.find("SettingCell.Factory.of(1002,")
        < free_proxy_settings_activity.find("items.add(UItem.asHeader(LocaleController.getString(R.string.FreeProxyChannels)))"),
        "ZaSto VPN bot must be the first row in FreeProxySettingsActivity",
    )
    require(
        'getMessagesController().openByUserName("zapretvpns_bot", this, 1)' in free_proxy_settings_activity,
        "FreeProxySettingsActivity must open the pinned bot inside Telegram",
    )

    for item_id, (string_name, url) in EXPECTED_LINKS.items():
        require(
            re.search(
                rf"SettingCell\.Factory\.of\({item_id},[^;]+LocaleController\.getString\(R\.string\.{string_name}\)\)",
                free_proxy_settings_activity,
                re.DOTALL,
            )
            is not None,
            f"FreeProxySettingsActivity item {item_id} must use {string_name}",
        )
        require(
            re.search(
                rf"case {item_id}:\s+Browser\.openUrl\(getParentActivity\(\), \"{re.escape(url)}\"\);\s+break;",
                free_proxy_settings_activity,
                re.DOTALL,
            )
            is not None,
            f"FreeProxySettingsActivity item {item_id} must open {url}",
        )

    if errors:
        print("Zapret proxy sponsor check failed:")
        for error in errors:
            print(f"- {error}")
        return 1

    print("Zapret proxy sponsor check passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
