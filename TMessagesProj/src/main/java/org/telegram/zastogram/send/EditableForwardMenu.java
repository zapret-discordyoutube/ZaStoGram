package org.telegram.zastogram.send;

import android.content.Context;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.EditableForwardDraft;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagePreviewParams;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBarMenuSubItem;
import org.telegram.ui.ActionBar.ActionBarPopupWindow;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;

/** Two rows of the forward preview menu ("edit before forwarding", album or separate posts) and the caption editor. */
public final class EditableForwardMenu {

    private final EditableForwarding forwarding;
    private final ActionBarMenuSubItem modeView;
    private final ActionBarMenuSubItem groupingView;

    /** @param onChanged the preview has to be shown anew */
    public EditableForwardMenu(MessagePreviewParams params, Context context, Theme.ResourcesProvider resourcesProvider, Runnable onChanged) {
        forwarding = params.editableForwarding;

        modeView = new ActionBarMenuSubItem(context, true, false, false, resourcesProvider);
        modeView.setTextAndIcon(LocaleController.getString(R.string.EditableForwardMode), R.drawable.msg_edit);
        modeView.setOnClickListener(view -> {
            if (forwarding.isEnabled()) {
                forwarding.disable();
            } else {
                forwarding.enable(params.hideCaption);
            }
            update();
            onChanged.run();
        });

        groupingView = new ActionBarMenuSubItem(context, true, false, false, resourcesProvider);
        groupingView.setOnClickListener(view -> {
            if (!forwarding.isEnabled() && !forwarding.enable(params.hideCaption)) {
                return;
            }
            forwarding.setSeparatePosts(!forwarding.isSeparatePosts());
            update();
            onChanged.run();
        });
        update();
    }

    /** The menu by its own type: its addView() that puts an item under the others is an overload a ViewGroup does not have. */
    public void addTo(ActionBarPopupWindow.ActionBarPopupWindowLayout menu) {
        menu.addView(modeView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48));
        menu.addView(groupingView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48));
    }

    private void update() {
        boolean enabled = forwarding.isEnabled();
        boolean separate = forwarding.isSeparatePosts();
        modeView.setChecked(enabled);
        groupingView.setEnabled(enabled);
        groupingView.setAlpha(enabled ? 1f : 0.45f);
        groupingView.setChecked(separate);
        groupingView.setTextAndIcon(
            LocaleController.getString(separate ? R.string.EditableForwardSeparatePosts : R.string.EditableForwardAlbum),
            separate ? R.drawable.msg_ungroup : R.drawable.msg_media_gallery
        );
    }

    /** A tap on a message of the preview: opens the caption editor and returns true while editing is on. */
    public static boolean editCaption(MessagePreviewParams params, MessageObject messageObject, Context context, Theme.ResourcesProvider resourcesProvider, Runnable onChanged) {
        EditableForwarding forwarding = params.editableForwarding;
        if (!forwarding.isEnabled()) {
            return false;
        }
        EditableForwardDraft.Item item = messageObject != null ? forwarding.findItem(messageObject.getId()) : null;
        if (item == null) {
            return true;
        }
        if (!item.supported) {
            new AlertDialog.Builder(context, resourcesProvider)
                .setTitle(LocaleController.getString(R.string.EditableForwardEditCaption))
                .setMessage(LocaleController.getString(R.string.EditableForwardUnsupported))
                .setPositiveButton(LocaleController.getString(R.string.OK), null)
                .show();
            return true;
        }
        FrameLayout container = new FrameLayout(context);
        EditTextBoldCursor editText = new EditTextBoldCursor(context);
        editText.setText(item.caption == null ? "" : item.caption);
        editText.setSelection(editText.length());
        editText.setHint(LocaleController.getString(R.string.EditableForwardCaptionHint));
        editText.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, resourcesProvider));
        editText.setHintTextColor(Theme.getColor(Theme.key_dialogTextHint, resourcesProvider));
        editText.setSingleLine(false);
        editText.setMinLines(3);
        editText.setMaxLines(6);
        editText.setImeOptions(EditorInfo.IME_ACTION_DONE);
        container.addView(editText, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP, 24, 8, 24, 8));

        AlertDialog dialog = new AlertDialog.Builder(context, resourcesProvider)
            .setTitle(LocaleController.getString(R.string.EditableForwardEditCaption))
            .setView(container)
            .setPositiveButton(LocaleController.getString(R.string.ApplyChanges), (alertDialog, which) -> {
                forwarding.editCaption(messageObject.getId(), editText.getText().toString(), null);
                onChanged.run();
            })
            .setNegativeButton(LocaleController.getString(R.string.Cancel), null)
            .create();
        dialog.setOnShowListener(dialogInterface -> {
            editText.requestFocus();
            AndroidUtilities.showKeyboard(editText);
        });
        dialog.show();
        return true;
    }
}
