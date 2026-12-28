package org.telegram.zastogram.send;

import org.telegram.messenger.AccountInstance;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.SendMessagesHelper;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.ZaStoPrivacy;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.zastogram.media.MediaSave;

import java.io.File;
import java.util.ArrayList;

/**
 * Content marked non-forwardable can't be forwarded by reference (the server returns CHAT_FORWARDS_RESTRICTED), so it
 * is sent again as NEW messages, the way the forward to an encrypted chat already does it.
 */
public final class ProtectedResend {

    private ProtectedResend() {
    }

    /** Sends the protected messages as copies; returns the rest, or the same list when there was nothing to copy. */
    public static ArrayList<MessageObject> takeProtected(SendMessagesHelper helper, int account, ArrayList<MessageObject> messages, long peer) {
        if (!ZaStoPrivacy.ALLOW_SAVE_PROTECTED) {
            return messages;
        }
        ArrayList<MessageObject> copies = null, rest = null;
        for (int i = 0; i < messages.size(); i++) {
            MessageObject m = messages.get(i);
            boolean isProtected = m != null && m.messageOwner != null && m.getId() > 0 && (m.messageOwner.noforwards || m.isZastoKeptEphemeral()) && canResendAsCopy(m);
            if (isProtected) {
                if (copies == null) {
                    copies = new ArrayList<>();
                    rest = new ArrayList<>(messages.subList(0, i));
                }
                copies.add(m);
            } else if (rest != null) {
                rest.add(m);
            }
        }
        if (copies == null) {
            return messages;
        }
        for (int i = 0; i < copies.size(); i++) {
            resend(helper, account, copies.get(i), peer);
        }
        return rest;
    }

    // Only divert message kinds that processForwardFromMyName resends as a NEW message WITHOUT
    // its forwardMessages fallback (which would re-enter the divert and recurse → StackOverflow).
    // Exotic media (poll/dice/story/giveaway/geo-live/unsupported/game/invoice) is left to the normal path.
    private static boolean canResendAsCopy(MessageObject m) {
        TLRPC.Message owner = m.messageOwner;
        TLRPC.MessageMedia media = owner.media;
        if (media == null || media instanceof TLRPC.TL_messageMediaEmpty || media instanceof TLRPC.TL_messageMediaWebPage) {
            return owner.message != null && owner.message.length() > 0;
        }
        return media.photo instanceof TLRPC.TL_photo
            || media.document instanceof TLRPC.TL_document
            || media instanceof TLRPC.TL_messageMediaVenue
            || media instanceof TLRPC.TL_messageMediaGeo
            || media.phone_number != null;
    }

    // Resend a protected (noforwards) message as a NEW message. Sending media by reference is
    // rejected by the server (CHAT_FORWARDS_RESTRICTED) — that's the red "!" error — so media bytes are
    // RE-UPLOADED from the local (decrypted) file instead.
    private static void resend(SendMessagesHelper helper, int account, MessageObject m, long peer) {
        TLRPC.MessageMedia media = m.messageOwner.media;
        if (media == null || media instanceof TLRPC.TL_messageMediaEmpty || media instanceof TLRPC.TL_messageMediaWebPage
                || media instanceof TLRPC.TL_messageMediaVenue || media instanceof TLRPC.TL_messageMediaGeo || media.phone_number != null) {
            // text / location / contact: no file to upload — resend as new directly.
            helper.processForwardFromMyName(m, peer, 0, 0, null);
            return;
        }
        Utilities.globalQueue.postRunnable(() -> {
            File f = MediaSave.plaintextFile(account, m);
            if (f != null && f.exists()) {
                final String path = f.getAbsolutePath();
                AndroidUtilities.runOnUIThread(() -> sendCopyFromPath(helper, account, m, peer, path));
            } else {
                // not on disk yet — start a download so a second attempt succeeds.
                AndroidUtilities.runOnUIThread(() -> {
                    TLRPC.Document doc = m.getDocument();
                    if (doc != null) {
                        FileLoader.getInstance(account).loadFile(doc, m, FileLoader.PRIORITY_HIGH, m.shouldEncryptPhotoOrVideo() ? 2 : 0);
                    }
                });
            }
        });
    }

    private static void sendCopyFromPath(SendMessagesHelper helper, int account, MessageObject m, long peer, String path) {
        try {
            TLRPC.Message owner = m.messageOwner;
            ArrayList<TLRPC.MessageEntity> entities = owner.entities;
            TLRPC.Document doc = m.getDocument();
            if (doc instanceof TLRPC.TL_document) {
                // video / voice / round / gif / sticker / music / file: clone the document with a zeroed
                // reference so the bytes at `path` are uploaded fresh; original attributes are preserved.
                TLRPC.TL_document clone = new TLRPC.TL_document();
                clone.id = 0;
                clone.access_hash = 0;
                clone.file_reference = new byte[0];
                clone.dc_id = 0;
                clone.mime_type = doc.mime_type;
                clone.size = doc.size;
                clone.date = ConnectionsManager.getInstance(account).getCurrentTime();
                clone.attributes = new ArrayList<>(doc.attributes);
                clone.thumbs = new ArrayList<>(doc.thumbs);
                SendMessagesHelper.SendMessageParams params = SendMessagesHelper.SendMessageParams.of(clone, null, path, peer, null, null, owner.message, entities, null, null, true, 0, 0, 0, m, null, false);
                helper.sendMessage(params);
            } else {
                // photo
                SendMessagesHelper.prepareSendingPhoto(AccountInstance.getInstance(account), path, null, peer, null, null, null, owner.message, entities, null, null, 0, null, true, 0, 0, null);
            }
        } catch (Throwable t) {
            FileLog.e(t);
        }
    }
}
