package org.telegram.zastogram.chat;

import android.util.SparseArray;

import org.telegram.messenger.ChatObject;
import org.telegram.messenger.MessageObject;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;

/** Messages the other side has deleted stay in the open chat, with a mark. */
public final class DeletedMarks {

    private DeletedMarks() {
    }

    /**
     * NotificationCenter.zastoMessagesMarkedDeleted: ids, id of the channel. The channel is checked as in
     * ChatActivity.processDeletedMessages, so that a deletion in another chat marks nothing here.
     *
     * @return true: something in the chat has changed
     */
    @SuppressWarnings("unchecked")
    public static boolean set(Object[] args, TLRPC.Chat chat, long mergeDialogId, long dialogId, SparseArray<MessageObject>[] messages) {
        final ArrayList<Integer> ids = (ArrayList<Integer>) args[0];
        final long channelId = (Long) args[1];
        int index = 0;
        if (ChatObject.isChannel(chat)) {
            if (channelId == 0 && mergeDialogId != 0) {
                index = 1;
            } else if (channelId != -dialogId) {
                return false;
            }
        } else if (channelId != 0) {
            return false;
        }
        boolean changed = false;
        for (int id : ids) {
            final MessageObject message = messages[index].get(id);
            if (message != null) {
                message.deletedBySender = true;
                message.forceUpdate = true; // the mark is drawn now, not only when the row is bound again
                changed = true;
            }
        }
        return changed;
    }
}
