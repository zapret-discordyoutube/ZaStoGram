package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;

/**
 * ZaStoGram: pinned chats over Telegram's limit, kept on this device only.
 * <p>
 * The pin limit (5 chats, 10 with Premium) is checked by the client before the request and again by the server, which
 * answers messages.toggleDialogPin with PINNED_DIALOGS_TOO_MUCH. Since the merge with Telegram 13.x the limits live in
 * AppGlobalConfig, so the old "unlimited pins" plugins that patched MessagesController stopped working (tester report
 * 2026-12-17). The client check is gone now (DialogsActivity); a pin the server refuses stays pinned here: its dialog id,
 * folder and order are stored per account and put back by {@link #apply} every time the dialogs are sorted, so a reload of
 * the server's pinned list does not drop it. Unpinning removes it.
 */
public final class ZaStoLocalPins {

    private ZaStoLocalPins() {
    }

    private static SharedPreferences prefs(int account) {
        return ApplicationLoader.applicationContext.getSharedPreferences("zasto_local_pins_" + account, Context.MODE_PRIVATE);
    }

    /** Stored as "dialogId" -> "folderId:pinnedNum". */
    public static void add(int account, long dialogId, int folderId, int pinnedNum) {
        prefs(account).edit().putString(Long.toString(dialogId), folderId + ":" + pinnedNum).apply();
    }

    public static void remove(int account, long dialogId) {
        final SharedPreferences preferences = prefs(account);
        if (preferences.contains(Long.toString(dialogId))) {
            preferences.edit().remove(Long.toString(dialogId)).apply();
        }
    }

    /**
     * The answer to messages.toggleDialogPin: it is logged (the "unlimited pins" question of 2026-12-17), and a pin the
     * server refuses over the limit stays pinned on this device.
     */
    static void onServerAnswer(MessagesController controller, boolean pin, long dialogId, int folderId, int pinnedNum, TLRPC.TL_error error) {
        FileLog.d("zasto_pins toggleDialogPin pin=" + pin + " dialog=" + dialogId + " folder=" + folderId
                + " answer=" + (error == null ? "ok" : error.code + " " + error.text)
                + " limit=" + controller.config.maxPinnedDialogsCountDefault.get() + "/" + controller.config.maxPinnedDialogsCountPremium.get());
        if (!pin) {
            return;
        }
        if (error == null) {
            AndroidUtilities.runOnUIThread(() -> remove(controller.currentAccount, dialogId));
        } else if (error.text != null && error.text.startsWith("PINNED_")) {
            AndroidUtilities.runOnUIThread(() -> {
                add(controller.currentAccount, dialogId, folderId, pinnedNum);
                NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.showBulletin, org.telegram.ui.Components.Bulletin.TYPE_ERROR_SUBTITLE,
                        "Закреплено только на этом устройстве", "Сервер Telegram не даёт закрепить больше чатов (" + error.text + "), закреп хранится в ZaStoGram локально.");
            });
        }
    }

    public static boolean contains(int account, long dialogId) {
        return prefs(account).contains(Long.toString(dialogId));
    }

    /** Pins the stored dialogs again (the server's list resets every pin it does not know). Called before sorting. */
    public static void apply(MessagesController controller) {
        final java.util.Map<String, ?> all;
        try {
            all = prefs(controller.currentAccount).getAll();
        } catch (Throwable t) {
            return;
        }
        if (all.isEmpty()) {
            return;
        }
        for (java.util.Map.Entry<String, ?> entry : all.entrySet()) {
            try {
                final long dialogId = Long.parseLong(entry.getKey());
                final String[] value = String.valueOf(entry.getValue()).split(":");
                final int folderId = Integer.parseInt(value[0]);
                final int pinnedNum = Integer.parseInt(value[1]);
                final TLGen_Dialog dialog = controller.dialogs_dict.get(dialogId);
                if (dialog != null && dialog.folder_id == folderId && !dialog.pinned) {
                    dialog.pinned = true;
                    dialog.pinnedNum = pinnedNum;
                }
            } catch (Throwable t) {
                FileLog.e(t);
            }
        }
    }
}
