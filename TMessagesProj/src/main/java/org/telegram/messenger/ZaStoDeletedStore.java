package org.telegram.messenger;

import org.telegram.zastogram.chat.HistoryDb;

import java.util.Collection;
import java.util.Set;

/**
 * Persists "deleted by sender" marks for the anti-delete feature.
 *
 * When the remote side deletes a message we keep it in the DB and only record a mark here so the
 * UI can show it as deleted and the mark survives an app restart. Stored in our own database, {@link HistoryDb}, to avoid
 * touching the messages_v2 schema / DB migrations.
 *
 * Key convention mirrors {@code MessagesController.processUpdateArray} accumulation:
 *   - regular chats (users + basic groups) use the global message-id space -> stored under key 0;
 *   - channels use a per-channel id space -> stored under the channel dialog id ({@code -channel_id}).
 */
public final class ZaStoDeletedStore {

    public static void mark(int account, long dialogId, Collection<Integer> mids) {
        if (mids == null || mids.isEmpty()) {
            return;
        }
        HistoryDb.addDeleted(account, dialogId, mids);
    }

    private ZaStoDeletedStore() {
    }

    /**
     * Restores the "deleted by sender" mark of loaded messages. Channels and secret chats number their messages
     * themselves (key = dialogId), everything else shares one numbering (key 0).
     */
    static void markDeleted(MessagesController controller, long dialogId, java.util.ArrayList<MessageObject> messages) {
        if (!ZaStoPrivacy.KEEP_DELETED || messages == null || messages.isEmpty()) {
            return;
        }
        boolean ownNumbers = ChatObject.isChannel(controller.getChat(-dialogId)) || DialogObject.isEncryptedDialog(dialogId);
        int first = Integer.MAX_VALUE;
        int last = Integer.MIN_VALUE;
        for (int i = 0; i < messages.size(); i++) {
            if (messages.get(i) != null) {
                first = Math.min(first, messages.get(i).getId());
                last = Math.max(last, messages.get(i).getId());
            }
        }
        Set<Integer> deleted = HistoryDb.getDeleted(controller.currentAccount, ownNumbers ? dialogId : 0, first, last);
        if (deleted.isEmpty()) {
            return;
        }
        for (int i = 0; i < messages.size(); i++) {
            MessageObject message = messages.get(i);
            if (message != null && deleted.contains(message.getId())) {
                message.deletedBySender = true;
            }
        }
    }
}
