package org.telegram.zastogram.promo;

import android.os.SystemClock;

import androidx.collection.LongSparseArray;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.ZaStoPrivacy;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;
import org.telegram.ui.Adapters.DialogsAdapter;
import org.telegram.ui.Cells.DialogCell;
import org.telegram.ui.DialogsActivity;

import java.util.ArrayList;

/** The channel of ZaStoGram pinned at the top of the chat list; people turn it off in the privacy settings. */
public final class PromoRow {

    public static final String USERNAME = "zastogram";
    /** Far from the numbers of DialogsAdapter, so that new rows of Telegram never meet it. */
    public static final int VIEW_TYPE = 1000;
    private static final long POST_REFRESH_INTERVAL = 60_000L;

    private final DialogsAdapter adapter;
    private final DialogsActivity fragment;
    private final int currentAccount;
    private final int folderId;
    private final boolean onlySelect;

    private boolean resolving;
    private long dialogId;
    private int position = -1;
    private boolean postRequested;
    private boolean postRefreshScheduled;
    private long postRequestTime;
    private MessageObject post;
    private final Runnable postRefresh = this::refreshPost;

    public PromoRow(DialogsAdapter adapter, DialogsActivity fragment, int account, int folderId, boolean onlySelect) {
        this.adapter = adapter;
        this.fragment = fragment;
        this.currentAccount = account;
        this.folderId = folderId;
        this.onlySelect = onlySelect;
    }

    private boolean isShown() {
        return ZaStoPrivacy.SHOW_ZASTOGRAM_PROMO &&
                folderId == 0 &&
                adapter.getDialogsType() == DialogsActivity.DIALOGS_TYPE_DEFAULT &&
                !onlySelect &&
                fragment != null &&
                !fragment.isArchive();
    }

    /** Is the row at this position of the list the pinned channel. */
    public boolean isAt(int position) {
        return isShown() && dialogId != 0 && position >= 0 && position < adapter.getItemCount() && adapter.getItemViewType(position) == VIEW_TYPE;
    }

    /** Position in the list -> position among the chats: the pinned row is not one of them. */
    public int skip(int position) {
        return this.position >= 0 && position > this.position ? position - 1 : position;
    }

    /** The chats without sponsored ones and without the channel itself, which has its own row. Starts a new list. */
    public ArrayList<TLGen_Dialog> withoutPromo(ArrayList<TLGen_Dialog> dialogs, MessagesController messagesController) {
        position = -1;
        boolean noSponsors = ZaStoPrivacy.DISABLE_ADS || messagesController.promoDialogType == MessagesController.PROMO_TYPE_PROXY;
        boolean shown = isShown();
        long id = shown ? getDialogId(messagesController) : 0;
        ArrayList<TLGen_Dialog> result = null;
        for (int i = 0; i < dialogs.size(); i++) {
            TLGen_Dialog dialog = dialogs.get(i);
            boolean skip = false;
            if (dialog != null) {
                skip = noSponsors && messagesController.isAnyPromoDialog(dialog.id, true);
                if (!skip && shown && (dialog.id == id || isPromoPeer(dialog.id, messagesController))) {
                    dialogId = dialog.id;
                    skip = true;
                }
            }
            if (skip) {
                if (result == null) {
                    result = new ArrayList<>(dialogs.subList(0, i));
                }
            } else if (result != null) {
                result.add(dialog);
            }
        }
        return result != null ? result : dialogs;
    }

    /**
     * Where the row goes: before the first chat, after the archive.
     *
     * @param chatAt the chat of a row, null for other rows
     * @return -1 when there is no row
     */
    public int place(int rows, Utilities.CallbackReturn<Integer, TLGen_Dialog> chatAt) {
        if (!isShown() || getDialogId(MessagesController.getInstance(currentAccount)) == 0) {
            return -1;
        }
        position = 0;
        for (int i = 0; i < rows; i++) {
            TLGen_Dialog dialog = chatAt.run(i);
            if (dialog != null) {
                boolean archive = dialog instanceof TLGen_Dialog_dialogFolder || DialogObject.isFolderDialogId(dialog.id);
                position = archive ? i + 1 : i;
                break;
            }
        }
        return position;
    }

    public void bind(DialogCell cell) {
        MessagesController messagesController = MessagesController.getInstance(currentAccount);
        long id = getDialogId(messagesController);
        TLGen_Dialog dialog = id != 0 ? messagesController.dialogs_dict.get(id) : null;

        cell.useSeparator = false;
        cell.fullSeparator = false;
        cell.setChecked(false, false);
        cell.setCustomMessage(null);
        cell.setZastogramPromo(true);
        if (dialog != null) {
            cell.setDialog(dialog, adapter.getDialogsType(), folderId);
        } else if (id != 0) {
            requestPost(messagesController);
            cell.setDialog(dialogId, post, post != null ? post.messageOwner.date : 0, false, false);
        }
        cell.checkHeight();
    }

    private void refreshPost() {
        postRefreshScheduled = false;
        if (fragment != null && fragment.isPaused()) {
            return;
        }
        requestPost(MessagesController.getInstance(currentAccount));
    }

    private long getDialogId(MessagesController messagesController) {
        TLObject object = messagesController.getUserOrChat(USERNAME);
        if (object instanceof TLGen_User) {
            dialogId = ((TLGen_User) object).id;
        } else if (object instanceof TLGen_Chat) {
            dialogId = -((TLGen_Chat) object).id;
        }
        if (dialogId == 0) {
            resolve(messagesController);
        }
        return dialogId;
    }

    private static boolean isPromoPeer(long id, MessagesController messagesController) {
        TLObject object = id > 0 ? messagesController.getUser(id) : messagesController.getChat(-id);
        return isPromoObject(object);
    }

    private static boolean isPromoObject(TLObject object) {
        if (object instanceof TLGen_User) {
            TLGen_User user = (TLGen_User) object;
            return isPromoUsername(user.username) || hasPromoUsername(user.usernames);
        } else if (object instanceof TLGen_Chat) {
            TLGen_Chat chat = (TLGen_Chat) object;
            return isPromoUsername(chat.username) || hasPromoUsername(chat.usernames);
        }
        return false;
    }

    private static boolean hasPromoUsername(ArrayList<TLGen_Username> usernames) {
        if (usernames == null) {
            return false;
        }
        for (int i = 0; i < usernames.size(); i++) {
            TLGen_Username username = usernames.get(i);
            if (username != null && username.active && isPromoUsername(username.username)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPromoUsername(String username) {
        return username != null && USERNAME.equalsIgnoreCase(username);
    }

    private void resolve(MessagesController messagesController) {
        if (resolving) {
            return;
        }
        resolving = true;
        messagesController.getUserNameResolver().resolve(USERNAME, id -> {
            resolving = false;
            if (id == null || id == Long.MAX_VALUE) {
                return;
            }
            dialogId = id;
            adapter.notifyDataSetChanged();
        });
    }

    private void schedulePostRefresh(long delay) {
        if (postRefreshScheduled || !isShown()) {
            return;
        }
        postRefreshScheduled = true;
        AndroidUtilities.runOnUIThread(postRefresh, Math.max(0, delay));
    }

    private void requestPost(MessagesController messagesController) {
        if (dialogId == 0 || postRequested) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (postRequestTime != 0) {
            long elapsed = now - postRequestTime;
            if (elapsed < POST_REFRESH_INTERVAL) {
                schedulePostRefresh(POST_REFRESH_INTERVAL - elapsed);
                return;
            }
        }
        TLGen_InputPeer inputPeer = messagesController.getInputPeer(dialogId);
        if (inputPeer == null) {
            return;
        }
        postRequested = true;
        postRequestTime = now;

        TLMethod_messages_getHistory request = new TLMethod_messages_getHistory();
        request.peer = inputPeer;
        request.limit = 1;
        ConnectionsManager.getInstance(currentAccount).sendRequest(request, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            postRequested = false;
            schedulePostRefresh(POST_REFRESH_INTERVAL);
            if (!(response instanceof TLGen_messages_Messages)) {
                return;
            }
            TLGen_messages_Messages messages = (TLGen_messages_Messages) response;
            messagesController.putUsers(messages.users, false);
            messagesController.putChats(messages.chats, false);
            if (messages.messages.isEmpty()) {
                return;
            }
            LongSparseArray<TLGen_User> users = new LongSparseArray<>();
            LongSparseArray<TLGen_Chat> chats = new LongSparseArray<>();
            for (int i = 0; i < messages.users.size(); i++) {
                TLGen_User user = messages.users.get(i);
                users.put(user.id, user);
            }
            for (int i = 0; i < messages.chats.size(); i++) {
                TLGen_Chat chat = messages.chats.get(i);
                chats.put(chat.id, chat);
            }
            TLRPC.Message message = messages.messages.get(0);
            message.dialog_id = dialogId;
            int previousId = post != null ? post.getId() : 0;
            post = new MessageObject(currentAccount, message, users, chats, false, true);
            if (post.getId() == previousId) {
                return;
            }
            adapter.notifyDataSetChanged();
        }));
    }
}
