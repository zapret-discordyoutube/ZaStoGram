package org.telegram.zastogram.send;

import android.text.TextUtils;

import org.telegram.messenger.EditableForwardDraft;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagePreviewParams;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;

/** The "edit before forwarding" part of a forward preview: the draft and the preview built from it. */
public final class EditableForwarding {

    private final MessagePreviewParams params;
    private EditableForwardDraft draft;
    private long dialogId;

    public EditableForwarding(MessagePreviewParams params) {
        this.params = params;
    }

    /** The preview got another list of messages to forward (null: none). */
    public void onForwardUpdated(ArrayList<MessageObject> messages, long dialogId) {
        this.dialogId = dialogId;
        if (messages == null) {
            draft = null;
        } else if (isEnabled()) {
            draft = new EditableForwardDraft(messages, params.forwardMessages != null ? params.forwardMessages.selectedIds : null, params.hideCaption);
            rebuildPreview();
        }
    }

    public boolean isEnabled() {
        return draft != null && draft.isEnabled();
    }

    public boolean enable(boolean hideCaptions) {
        if (params.forwardMessages == null || params.forwardMessages.messages == null || params.forwardMessages.messages.isEmpty()) {
            return false;
        }
        draft = new EditableForwardDraft(params.forwardMessages.messages, params.forwardMessages.selectedIds, hideCaptions);
        params.hideForwardSendersName = true;
        rebuildPreview();
        return true;
    }

    public void disable() {
        if (draft == null) {
            return;
        }
        ArrayList<MessageObject> messages = draft.getSourceMessages();
        draft = null;
        params.updateForward(messages, dialogId);
    }

    /** The draft to send, or null when the messages are forwarded the usual way. */
    public EditableForwardDraft getDraftForSend() {
        if (!isEnabled() || params.forwardMessages == null) {
            return null;
        }
        draft.syncSelectedIds(params.forwardMessages.selectedIds);
        return draft;
    }

    public EditableForwardDraft.Item findItem(int messageId) {
        return isEnabled() ? draft.findItem(messageId) : null;
    }

    public void editCaption(int messageId, String caption, ArrayList<TLRPC.MessageEntity> entities) {
        if (isEnabled() && draft.setCaption(messageId, caption, entities)) {
            rebuildPreview();
        }
    }

    public boolean isSeparatePosts() {
        return isEnabled() && draft.getGroupingMode() == EditableForwardDraft.GroupingMode.SEPARATE_POSTS;
    }

    public void setSeparatePosts(boolean separate) {
        if (isEnabled()) {
            draft.setGroupingMode(separate ? EditableForwardDraft.GroupingMode.SEPARATE_POSTS : EditableForwardDraft.GroupingMode.ALBUM);
            rebuildPreview();
        }
    }

    public void rebuildPreview() {
        if (!isEnabled() || params.forwardMessages == null) {
            return;
        }
        draft.syncSelectedIds(params.forwardMessages.selectedIds);
        ArrayList<MessageObject> messages = params.forwardMessages.messages;
        int account = messages != null && !messages.isEmpty() ? messages.get(0).currentAccount : UserConfig.selectedAccount;
        replacePreview(params.forwardMessages, draft.buildPreviewMessages(account, dialogId, params));
    }

    private void replacePreview(MessagePreviewParams.Messages target, ArrayList<MessageObject> newPreviewMessages) {
        target.previewMessages.clear();
        target.groupedMessagesMap.clear();
        target.pollChosenAnswers.clear();
        target.hasSpoilers = false;
        target.hasText = false;
        if (newPreviewMessages == null) {
            return;
        }
        for (int i = 0; i < newPreviewMessages.size(); i++) {
            MessageObject previewMessage = newPreviewMessages.get(i);
            if (previewMessage == null) {
                continue;
            }
            previewMessage.messageOwner.dialog_id = dialogId;
            if (!target.hasSpoilers) {
                for (TLRPC.MessageEntity e : previewMessage.messageOwner.entities) {
                    if (e instanceof TLRPC.TL_messageEntitySpoiler) {
                        target.hasSpoilers = true;
                        break;
                    }
                }
            }
            if (previewMessage.getGroupId() != 0) {
                MessageObject.GroupedMessages groupedMessages = target.groupedMessagesMap.get(previewMessage.getGroupId(), null);
                if (groupedMessages == null) {
                    groupedMessages = new MessageObject.GroupedMessages();
                    target.groupedMessagesMap.put(previewMessage.getGroupId(), groupedMessages);
                }
                groupedMessages.messages.add(previewMessage);
            }
            target.previewMessages.add(previewMessage);
        }
        for (int i = 0; i < target.groupedMessagesMap.size(); i++) {
            target.groupedMessagesMap.valueAt(i).calculate();
        }
        if (target.groupedMessagesMap != null && target.groupedMessagesMap.size() > 0) {
            MessageObject.GroupedMessages group = target.groupedMessagesMap.valueAt(0);
            target.hasText = group.findCaptionMessageObject() != null;
        } else if (target.previewMessages.size() == 1) {
            MessageObject msg = target.previewMessages.get(0);
            if (msg.type == MessageObject.TYPE_TEXT || msg.type == MessageObject.TYPE_EMOJIS) {
                target.hasText = !TextUtils.isEmpty(msg.messageText);
            } else {
                target.hasText = !TextUtils.isEmpty(msg.caption);
            }
        }
    }
}
