package org.telegram.zastogram.chat;

import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.widget.Toast;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MediaController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.messenger.SendMessagesHelper;
import org.telegram.messenger.ZaStoAppendMedia;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.BulletinFactory;
import java.util.ArrayList;

/** "Add media" to an own message with a photo or a video: in place, or as a new album. The work itself is in ZaStoAppendMedia. */
public final class AppendMediaMode {

    private final ChatActivity chat;
    private final Runnable createAttachView, openAttachMenu;

    /** Not null while the attach menu picks what is added. */
    public ZaStoAppendMedia.Session current;

    public AppendMediaMode(ChatActivity chat, Runnable createAttachView, Runnable openAttachMenu) {
        this.chat = chat;
        this.createAttachView = createAttachView;
        this.openAttachMenu = openAttachMenu;
    }

    /** The choice in the attach menu does not fit: says why, the menu stays open. */
    public boolean refuses(int button, boolean forceDocument, int scheduleDate) {
        if (current == null || button != 8 && button != 7 && button != 4 || chat.chatAttachAlert.getPhotoLayout().getSelectedPhotos().isEmpty()) {
            return false;
        }
        boolean hasTtl = false;
        for (Object entry : chat.chatAttachAlert.getPhotoLayout().getSelectedPhotos().values()) {
            if (entry instanceof MediaController.PhotoEntry && ((MediaController.PhotoEntry) entry).ttl > 0) {
                hasTtl = true;
                break;
            }
        }
        final int error = ZaStoAppendMedia.validateNew(current, chat.chatAttachAlert.getPhotoLayout().getSelectedPhotos().size(), button == 4 || forceDocument, scheduleDate != 0, hasTtl);
        if (error != 0) {
            toast(ZaStoAppendMedia.message(error, current));
        }
        return error != 0;
    }

    public boolean isOffered() {
        return chat.editingMessageObject != null && chat.getChatMode() == ChatActivity.MODE_DEFAULT && chat.getCurrentEncryptedChat() == null
                && chat.editingMessageObject.isOutOwner() && ZaStoAppendMedia.isPhotoOrVideo(chat.editingMessageObject);
    }

    public void toast(CharSequence text) {
        if (chat.getParentActivity() != null && !TextUtils.isEmpty(text)) {
            Toast.makeText(chat.getParentActivity(), text, Toast.LENGTH_LONG).show();
        }
    }

    public void end() {
        current = null;
        if (chat.chatAttachAlert != null) {
            chat.chatAttachAlert.setZaPhotoVideoOnly(false);
        }
    }

    public void choose(Runnable onReplace) {
        if (chat.getParentActivity() == null || chat.editingMessageObject == null) {
            onReplace.run();
            return;
        }
        final BottomSheet.Builder builder = new BottomSheet.Builder(chat.getParentActivity(), false, chat.themeDelegate);
        builder.setTitle(LocaleController.getString(R.string.ZaStoAppendMediaChoiceTitle));
        builder.setItems(new CharSequence[]{
                LocaleController.getString(chat.editingMessageObject.isVideo() ? R.string.EditMessageReplaceVideo : R.string.EditMessageReplacePhoto),
                LocaleController.getString(R.string.ZaStoAppendInPlace),
                LocaleController.getString(R.string.ZaStoAppendMediaResend)
        }, new int[]{R.drawable.msg_replace, R.drawable.msg_addphoto, R.drawable.msg_photos}, (dialog, which) -> {
            AndroidUtilities.runOnUIThread(() -> {
                if (which == 0) {
                    onReplace.run();
                } else {
                    start(which == 1);
                }
            });
        });
        chat.showDialog(builder.create());
    }

    /** Дополнить на месте нельзя: объясняем почему и предлагаем отправить заново альбомом. */
    private void offerResend(CharSequence reason, Runnable resend) {
        if (chat.getParentActivity() == null) {
            return;
        }
        final AlertDialog.Builder builder = new AlertDialog.Builder(chat.getParentActivity(), chat.themeDelegate);
        builder.setTitle(LocaleController.getString(R.string.ZaStoAppendInPlace));
        builder.setMessage(TextUtils.concat(reason, "\n\n", LocaleController.getString(R.string.ZaStoAppendInPlaceOfferResend)));
        builder.setPositiveButton(LocaleController.getString(R.string.ZaStoAppendMediaResend), (d, w) -> resend.run());
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        chat.showDialog(builder.create());
    }

    private void start(boolean inPlace) {
        final MessageObject editing = chat.editingMessageObject;
        if (editing == null || chat.getParentActivity() == null) {
            return;
        }
        final ArrayList<MessageObject> sources = new ArrayList<>();
        final MessageObject.GroupedMessages group = chat.getValidGroupedMessage(editing);
        if (group != null) {
            sources.addAll(group.messages);
        } else if (editing.getGroupId() == 0) {
            sources.add(editing);
        }
        final int error = ZaStoAppendMedia.validateSources(chat.getCurrentAccount(), chat.getCurrentChat(), chat.getCurrentEncryptedChat() != null, chat.getChatMode(), sources);
        if (error != 0) {
            toast(ZaStoAppendMedia.message(error, null));
            return;
        }
        if (inPlace) {
            final int blocker = ZaStoAppendMedia.inPlaceBlocker(
                    ZaStoAppendMedia.createSession(chat.getCurrentAccount(), chat.getDialogId(), sources, chat.getThreadMessage(), (int) chat.getTopicId()), chat.getCurrentChat());
            if (blocker != 0) {
                offerResend(LocaleController.getString(blocker), () -> start(false));
                return;
            }
        }
        final AlertDialog.Builder builder = new AlertDialog.Builder(chat.getParentActivity(), chat.themeDelegate);
        builder.setTitle(LocaleController.getString(inPlace ? R.string.ZaStoAppendInPlace : R.string.ZaStoAppendMediaResend));
        builder.setMessage(LocaleController.getString(inPlace ? R.string.ZaStoAppendInPlaceConfirm : R.string.ZaStoAppendMediaConfirm));
        builder.setPositiveButton(LocaleController.getString(R.string.Continue), (dialog, which) -> begin(editing, sources, inPlace));
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        chat.showDialog(builder.create());
    }

    /** Отправить заново альбомом — запасной путь, когда дополнить на месте не вышло. */
    public void resendAlbum(ZaStoAppendMedia.Session session, ArrayList<SendMessagesHelper.SendingMediaInfo> infos,
                                  boolean notify, long effectId, boolean invertMedia, long payStars) {
        final int error = ZaStoAppendMedia.send(chat.getAccountInstance(), session, infos, notify, effectId, invertMedia, payStars, chat.getSendMonoForumPeerId(), chat.getMessageChatSendParams());
        if (error != 0) {
            toast(ZaStoAppendMedia.message(error, session));
        }
    }

    public void appendInPlace(ZaStoAppendMedia.Session session, ArrayList<ZaStoAppendMedia.NewItem> items,
                                    CharSequence caption, ArrayList<SendMessagesHelper.SendingMediaInfo> infos,
                                    boolean notify, long effectId, boolean invertMedia, long payStars) {
        final Runnable resend = () -> resendAlbum(session, infos, notify, effectId, invertMedia, payStars);
        final int error = ZaStoAppendMedia.validateInPlace(items);
        if (error != 0) {
            offerResend(LocaleController.getString(error), resend);
            return;
        }
        final AlertDialog progress = chat.getParentActivity() != null ? new AlertDialog(chat.getParentActivity(), AlertDialog.ALERT_TYPE_SPINNER) : null;
        if (progress != null) {
            progress.setCanCancel(false);
            chat.showDialog(progress);
        }
        ZaStoAppendMedia.appendInPlace(session, items, caption, new ZaStoAppendMedia.InPlaceListener() {
            @Override
            public void onEditSent() {
                if (progress != null) {
                    progress.dismiss();
                }
            }

            @Override
            public void onDone() {
                if (chat.getParentActivity() != null) {
                    BulletinFactory.of(chat).createSimpleBulletin(R.raw.contact_check, LocaleController.getString(R.string.ZaStoAppendInPlaceDone)).show();
                }
            }

            @Override
            public void onFailed(String reason) {
                if (progress != null) {
                    progress.dismiss();
                }
                offerResend(LocaleController.formatString(R.string.ZaStoAppendInPlaceFailed, reason == null ? "" : reason), resend);
            }
        });
    }

    private void begin(MessageObject editing, ArrayList<MessageObject> sources, boolean inPlace) {
        if (chat.editingMessageObject != editing || chat.getParentActivity() == null || chat.getChatActivityEnterView() == null) {
            return;
        }
        final ZaStoAppendMedia.Session session = ZaStoAppendMedia.createSession(chat.getCurrentAccount(), chat.getDialogId(), sources, chat.getThreadMessage(), (int) chat.getTopicId());
        if (session == null) {
            toast(LocaleController.getString(R.string.ZaStoAppendMediaUnsupported));
            return;
        }
        session.inPlace = inPlace;
        // Подпись берём из поля ввода (там текущий текст редактирования), потом выходим из режима редактирования.
        final CharSequence fieldText = chat.getChatActivityEnterView().getFieldText();
        final CharSequence caption = fieldText != null ? new SpannableStringBuilder(fieldText) : null;
        chat.showFieldPanel(false, null, null, null, null, true, 0, null, true, 0, true);

        current = session;
        createAttachView.run();
        if (chat.chatAttachAlert == null) {
            current = null;
            return;
        }
        chat.chatAttachAlert.setEditingMessageObject(0, null);
        chat.chatAttachAlert.setZaPhotoVideoOnly(true);
        openAttachMenu.run();
        if (chat.chatAttachAlert == null || !chat.chatAttachAlert.isShowing()) {
            end();
            return;
        }
        if (!TextUtils.isEmpty(caption)) {
            chat.chatAttachAlert.getCommentView().setText(caption);
        }
    }
}
