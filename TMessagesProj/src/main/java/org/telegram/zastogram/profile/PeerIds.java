package org.telegram.zastogram.profile;

import android.text.TextUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.BulletinFactory;

import java.util.Locale;

/** The rows "ID" and "Datacenter" of a profile. */
public final class PeerIds {

    private PeerIds() {
    }

    public static String getIdText(long userId, long chatId, long dialogId) {
        final long id = userId != 0 ? userId : chatId != 0 ? chatId : Math.abs(dialogId);
        return id != 0 ? Long.toString(id) : null;
    }

    public static boolean copyId(BaseFragment fragment, long userId, long chatId, long dialogId) {
        return copy(fragment, getIdText(userId, chatId, dialogId), R.string.PeerIdCopied);
    }

    /**
     * The API never reports another account's home DC directly. Like other forks, we take dc_id from the profile photo:
     * avatars are stored on the owner's home DC. Accounts without an avatar keep the row hidden (0), except our own
     * account, where the current datacenter is known natively.
     */
    public static int getDc(int account, long userId, long chatId) {
        final MessagesController controller = MessagesController.getInstance(account);
        if (userId != 0) {
            final TLRPC.User user = controller.getUser(userId);
            if (user != null && user.photo != null && user.photo.dc_id > 0) {
                return user.photo.dc_id;
            }
            if (UserObject.isUserSelf(user)) {
                return ConnectionsManager.getInstance(account).getCurrentDatacenterId();
            }
        } else if (chatId != 0) {
            final TLRPC.Chat chat = controller.getChat(chatId);
            if (chat != null && chat.photo != null && chat.photo.dc_id > 0) {
                return chat.photo.dc_id;
            }
        }
        return 0;
    }

    public static String getDcText(int account, long userId, long chatId) {
        final int dc = getDc(account, userId, chatId);
        if (dc <= 0) {
            return null;
        }
        final String name = getDcName(dc);
        return name != null ? String.format(Locale.US, "DC%d, %s", dc, name) : String.format(Locale.US, "DC%d", dc);
    }

    public static boolean copyDc(BaseFragment fragment, long userId, long chatId) {
        return copy(fragment, getDcText(fragment.getCurrentAccount(), userId, chatId), R.string.ProfileDcCopied);
    }

    private static String getDcName(int dc) {
        switch (dc) {
            case 1:
                return "Miami (pluto)";
            case 2:
                return "Amsterdam (venus)";
            case 3:
                return "Miami (aurora)";
            case 4:
                return "Amsterdam (vesta)";
            case 5:
                return "Singapore (flora)";
            default:
                return null;
        }
    }

    private static boolean copy(BaseFragment fragment, String text, int doneText) {
        if (TextUtils.isEmpty(text)) {
            return false;
        }
        AndroidUtilities.addToClipboard(text);
        BulletinFactory.of(fragment).createCopyBulletin(LocaleController.getString(doneText), fragment.getResourceProvider()).show();
        return true;
    }
}
