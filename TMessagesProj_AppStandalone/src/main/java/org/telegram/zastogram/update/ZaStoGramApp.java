package org.telegram.zastogram.update;

import android.app.Activity;
import android.content.Context;
import android.text.TextUtils;
import android.view.ViewGroup;

import org.telegram.messenger.ApplicationLoaderImpl;
import org.telegram.messenger.BetaUpdate;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ForgejoUpdaterController;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.web.R;
import org.telegram.plugins.PluginsController;
import org.telegram.ui.Components.ForgejoUpdateAlertDialog;
import org.telegram.ui.Components.ForgejoUpdateLayout;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.IUpdateLayout;

import java.io.File;

/** The application of the manifest: Telegram's standalone one, with the updates and the version of ZaStoGram. */
public class ZaStoGramApp extends ApplicationLoaderImpl {

    @Override
    protected String onGetApplicationId() {
        return getPackageName();
    }

    @Override
    public boolean isCustomUpdate() {
        return true;
    }

    @Override
    public void checkUpdate(boolean force, Runnable whenDone) {
        ForgejoUpdaterController.getInstance().checkForUpdate(force, whenDone);
    }

    @Override
    public BetaUpdate getUpdate() {
        return ForgejoUpdaterController.getInstance().getUpdate();
    }

    @Override
    public void downloadUpdate() {
        ForgejoUpdaterController.getInstance().downloadUpdate();
    }

    @Override
    public void cancelDownloadingUpdate() {
        ForgejoUpdaterController.getInstance().cancelDownloadingUpdate();
    }

    @Override
    public boolean isDownloadingUpdate() {
        return ForgejoUpdaterController.getInstance().isDownloading();
    }

    @Override
    public float getDownloadingUpdateProgress() {
        return ForgejoUpdaterController.getInstance().getDownloadingProgress();
    }

    @Override
    public File getDownloadedUpdateFile() {
        return ForgejoUpdaterController.getInstance().getDownloadedFile();
    }

    @Override
    public boolean lastUpdateCheckFailed() {
        return ForgejoUpdaterController.getInstance().lastCheckFailed();
    }

    @Override
    public void onPasscodeUnlocked() {
        ForgejoUpdaterController.getInstance().onPasscodeUnlocked();
    }

    @Override
    public boolean showCustomUpdateAppPopup(Context context, BetaUpdate update, int account) {
        // The offer came on resume exactly while the passcode screen was up: the digits typed then dismissed it and the
        // offer was snoozed (tester report 2026-12-17). It waits for the unlock instead.
        if (ForgejoUpdaterController.passcodeShown()) {
            ForgejoUpdaterController.getInstance().holdPopupForPasscode();
            return false;
        }
        try {
            boolean shown = ForgejoUpdateAlertDialog.show(context, update);
            if (shown) {
                ForgejoUpdaterController.getInstance().markUpdatePopupShown();
            }
            return shown;
        } catch (Exception e) {
            FileLog.e(e);
        }
        return false;
    }

    @Override
    public boolean allowCustomUpdateAppPopup(boolean force, boolean updateChanged) {
        return ForgejoUpdaterController.getInstance().shouldShowUpdatePopup(force);
    }

    @Override
    public String getCustomBuildVersionInfo() {
        String releaseTag = getString(R.string.ZastoReleaseTag).trim();
        if (TextUtils.isEmpty(releaseTag)) {
            releaseTag = getString(R.string.ZastoUpdateChannel).trim();
        }
        int buildNumber = getResources().getInteger(R.integer.ZastoBuildNumber);
        return LocaleController.formatString(org.telegram.messenger.R.string.ZaStoGramVersion, releaseTag, buildNumber);
    }

    @Override
    public IUpdateLayout takeUpdateLayout(Activity activity, ViewGroup sideMenuContainer) {
        return new ForgejoUpdateLayout(activity, sideMenuContainer);
    }

    /** The items of the plugins in the menu of the chat list come first. */
    @Override
    public void addItemOptions(ItemOptions itemOptions) {
        try {
            PluginsController.getInstance().addDrawerMenuItems(itemOptions);
        } catch (Throwable e) {
            FileLog.e(e);
        }
        super.addItemOptions(itemOptions);
    }
}
