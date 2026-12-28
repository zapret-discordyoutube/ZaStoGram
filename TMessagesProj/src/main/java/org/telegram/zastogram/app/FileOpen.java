package org.telegram.zastogram.app;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import androidx.core.content.FileProvider;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.Utilities;
import org.telegram.plugins.ElyxArchive;
import org.telegram.plugins.PluginsController;
import org.telegram.ui.Plugins.PluginsActivity;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/** Files that do not go to another app the usual way. */
public final class FileOpen {

    private static final String APK_MIME_TYPE = "application/vnd.android.package-archive";

    private FileOpen() {
    }

    /** A plugin may claim a file extension; a plugin itself opens the review-and-install dialog. */
    public static boolean byPlugins(File f, String fileName, Activity activity) {
        if (PluginsController.fileHandlersActive && PluginsController.getInstance().dispatchFileOpen(f, fileName, activity)) {
            return true;
        }
        return fileName != null
                && (fileName.toLowerCase(Locale.ROOT).endsWith(".plugin") || ElyxArchive.isElyxFileName(fileName))
                && PluginsActivity.offerInstall(activity, f);
    }

    /**
     * The Xiaomi (MIUI/HyperOS) installer fails with "package parse error" on an APK handed over from our FileProvider,
     * while the same file installs from Downloads. Copies it there first and opens the MediaStore entry instead.
     */
    public static boolean apkThroughDownloads(File f, String fileName, Activity activity) {
        final boolean throughDownloads = Build.VERSION.SDK_INT >= 29 && activity != null && "xiaomi".equalsIgnoreCase(Build.MANUFACTURER);
        return ApkInstall.update(f, activity, () -> {
            if (throughDownloads) {
                copyToDownloads(f, fileName, activity);
            } else {
                openInstaller(null, f, activity);
            }
        }) || throughDownloads && copyToDownloads(f, fileName, activity);
    }

    private static boolean copyToDownloads(File f, String fileName, Activity activity) {
        final String name = fileName != null && fileName.toLowerCase(Locale.ROOT).endsWith(".apk") ? fileName : f.getName();
        Utilities.globalQueue.postRunnable(() -> {
            final ContentResolver resolver = ApplicationLoader.applicationContext.getContentResolver();
            Uri saved = null;
            try {
                final ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + File.separator + "ZaStoGram" + File.separator);
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                values.put(MediaStore.MediaColumns.MIME_TYPE, APK_MIME_TYPE);
                saved = resolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
                if (saved != null) {
                    try (InputStream in = new FileInputStream(f); OutputStream out = resolver.openOutputStream(saved)) {
                        if (out == null) {
                            throw new IOException("no output stream for " + saved);
                        }
                        final byte[] buffer = new byte[64 * 1024];
                        int read;
                        while ((read = in.read(buffer)) > 0) {
                            out.write(buffer, 0, read);
                        }
                    }
                }
            } catch (Exception e) {
                FileLog.e(e);
                if (saved != null) {
                    try {
                        resolver.delete(saved, null, null);
                    } catch (Exception ignore) {
                    }
                }
                saved = null;
            }
            final Uri uri = saved;
            AndroidUtilities.runOnUIThread(() -> openInstaller(uri, f, activity));
        });
        return true;
    }

    private static void openInstaller(Uri uri, File f, Activity activity) {
        final Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.setDataAndType(uri != null ? uri : FileProvider.getUriForFile(activity, ApplicationLoader.getApplicationId() + ".provider", f), APK_MIME_TYPE);
        try {
            activity.startActivityForResult(intent, 500);
        } catch (Exception e) {
            FileLog.e(e);
        }
    }
}
