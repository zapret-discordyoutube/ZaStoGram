package org.telegram.zastogram.chat;

import android.text.TextUtils;
import android.util.TypedValue;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.messenger.ZaStoEditHistoryStore;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.PhotoViewer;
import java.util.ArrayList;
import java.util.List;

/** The versions of an edited message that were seen on this device. */
public final class EditHistoryDialog {

    private EditHistoryDialog() {
    }

    public static void show(ChatActivity chat, MessageObject msg) {
        if (msg == null || chat.getParentActivity() == null) {
            return;
        }
        List<ZaStoEditHistoryStore.Version> all =
            new ArrayList<>(ZaStoEditHistoryStore.get(chat.getCurrentAccount(), msg.getDialogId(), msg.getId()));
        all.add(new ZaStoEditHistoryStore.Version(
            msg.messageOwner.edit_date != 0 ? msg.messageOwner.edit_date : msg.messageOwner.date,
            msg.messageOwner.message == null ? "" : msg.messageOwner.message));
        LinearLayout ll = new LinearLayout(chat.getParentActivity());
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(AndroidUtilities.dp(22), AndroidUtilities.dp(8), AndroidUtilities.dp(22), 0);
        for (int i = 0; i < all.size(); i++) {
            ZaStoEditHistoryStore.Version v = all.get(i);
            boolean last = i == all.size() - 1;
            TextView date = new TextView(chat.getParentActivity());
            date.setTextColor(chat.getThemedColor(Theme.key_dialogTextGray3));
            date.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            String label = LocaleController.formatSmallDateChat(v.date) + ", " + LocaleController.getInstance().getFormatterDay().format((long) v.date * 1000);
            date.setText(last ? (label + " · текущая") : label);
            ll.addView(date, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, i == 0 ? 0 : 12, 0, 2));
            TextView body = new TextView(chat.getParentActivity());
            body.setTextColor(chat.getThemedColor(Theme.key_dialogTextBlack));
            body.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
            body.setText(TextUtils.isEmpty(v.text) ? "(без текста)" : v.text);
            ll.addView(body, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
            if (v.message != null && v.message.media instanceof TLRPC.TL_messageMediaPhoto && v.message.media.photo != null) {
                final MessageObject zoldMsg = new MessageObject(chat.getCurrentAccount(), v.message, false, false);
                final TLRPC.Photo zphoto = v.message.media.photo;
                BackupImageView zthumb = new BackupImageView(chat.getParentActivity());
                zthumb.setRoundRadius(AndroidUtilities.dp(6));
                TLRPC.PhotoSize zbig = FileLoader.getClosestPhotoSizeWithSize(zphoto.sizes, AndroidUtilities.dp(140));
                TLRPC.PhotoSize zsmall = FileLoader.getClosestPhotoSizeWithSize(zphoto.sizes, 50);
                zthumb.setImage(ImageLocation.getForPhoto(zbig, zphoto), "140_140", ImageLocation.getForPhoto(zsmall, zphoto), "50_50", 0, zoldMsg);
                zthumb.setOnClickListener(view -> {
                    PhotoViewer.getInstance().setParentActivity(chat, chat.themeDelegate);
                    PhotoViewer.getInstance().openPhoto(zoldMsg, null, 0, 0, 0, new PhotoViewer.EmptyPhotoViewerProvider() {});
                });
                ll.addView(zthumb, LayoutHelper.createLinear(140, 140, 0, 4, 0, 2));
            } else if (v.message != null && v.message.media instanceof TLRPC.TL_messageMediaDocument) {
                TextView zmediaLabel = new TextView(chat.getParentActivity());
                zmediaLabel.setTextColor(chat.getThemedColor(Theme.key_dialogTextGray3));
                zmediaLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
                zmediaLabel.setText("📎 вложение (заменено)");
                ll.addView(zmediaLabel, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 2));
            }
        }
        ScrollView sv = new ScrollView(chat.getParentActivity());
        sv.addView(ll);
        AlertDialog.Builder builder = new AlertDialog.Builder(chat.getParentActivity(), chat.themeDelegate);
        builder.setTitle("История изменений");
        builder.setView(sv);
        builder.setNegativeButton(LocaleController.getString(R.string.Close), null);
        chat.showDialog(builder.create());
    }
}
