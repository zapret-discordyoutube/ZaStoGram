package org.telegram.zastogram.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.os.Build;

import androidx.profileinstaller.DeviceProfileWriter;
import androidx.profileinstaller.ProfileInstaller;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.Utilities;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * An update of this app, installed so that Android compiles it at once.
 * <p>
 * An APK opened in the installer of the system is only checked: its code runs in the interpreter until the phone spends
 * a night on the charger. The profile inside the APK (the list of the code that every start and scroll needs) can be
 * handed over next to it, in a .dm file of an install session, and then that code is compiled during the installation.
 */
public final class ApkInstall {

    private static final String ACTION_STATUS = "org.telegram.zastogram.INSTALL_STATUS";
    private static final String PROFILE = "dexopt/baseline.prof", PROFILE_META = "dexopt/baseline.profm";
    private static final String KEY_UPDATING = "installedByItself";

    private static BroadcastReceiver receiver;

    private ApkInstall() {
    }

    /**
     * @param usualWay opens the APK in the installer of the system: for a phone where the session does not work
     * @return true: the APK is an update of this app and is being installed
     */
    public static boolean update(File apk, Activity activity, Runnable usualWay) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || activity == null || !isThisApp(apk)) {
            return false;
        }
        Utilities.globalQueue.postRunnable(() -> {
            try {
                install(apk, activity, usualWay);
            } catch (Throwable e) {
                FileLog.e(e);
                AndroidUtilities.runOnUIThread(usualWay);
            }
        });
        return true;
    }

    /** The app was replaced by update(): the installer of the system offers to open it, a session does not. */
    public static boolean takeUpdated(Context context) {
        final SharedPreferences preferences = preferences(context);
        final boolean updated = preferences.getBoolean(KEY_UPDATING, false);
        if (updated) {
            preferences.edit().remove(KEY_UPDATING).apply();
        }
        return updated;
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("zastogram_install", Context.MODE_PRIVATE);
    }

    private static boolean isThisApp(File apk) {
        try {
            final PackageInfo info = ApplicationLoader.applicationContext.getPackageManager().getPackageArchiveInfo(apk.getAbsolutePath(), 0);
            return info != null && ApplicationLoader.applicationContext.getPackageName().equals(info.packageName);
        } catch (Throwable e) {
            FileLog.e(e);
            return false;
        }
    }

    private static void install(File apk, Activity activity, Runnable usualWay) throws IOException {
        final Context context = ApplicationLoader.applicationContext;
        final byte[] profile = readProfile(apk);
        if (profile == null) {
            AndroidUtilities.runOnUIThread(usualWay);
            return;
        }
        final PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        final PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(context.getPackageName());
        params.setSize(apk.length() + profile.length);
        final int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (InputStream in = new FileInputStream(apk); OutputStream out = session.openWrite("base.apk", 0, apk.length())) {
                copy(in, out);
                session.fsync(out);
            }
            try (OutputStream out = session.openWrite("base.dm", 0, profile.length)) {
                out.write(profile);
                session.fsync(out);
            }
            listen(context, activity, usualWay);
            preferences(context).edit().putBoolean(KEY_UPDATING, true).commit();
            final int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? PendingIntent.FLAG_MUTABLE : 0);
            session.commit(PendingIntent.getBroadcast(context, id, new Intent(ACTION_STATUS).setPackage(context.getPackageName()), flags).getIntentSender());
        } catch (IOException | RuntimeException e) {
            installer.abandonSession(id);
            throw e;
        }
    }

    private static void listen(Context context, Activity activity, Runnable usualWay) {
        if (receiver != null) {
            context.unregisterReceiver(receiver);
        }
        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                final int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    final Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                    try {
                        activity.startActivity(confirm);
                        return;
                    } catch (Throwable e) {
                        FileLog.e(e);
                    }
                }
                context.unregisterReceiver(this);
                receiver = null;
                preferences(context).edit().remove(KEY_UPDATING).apply();
                FileLog.d("update install: status " + status + " " + intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
                if (status != PackageInstaller.STATUS_SUCCESS && status != PackageInstaller.STATUS_FAILURE_ABORTED) {
                    usualWay.run();
                }
            }
        };
        final IntentFilter filter = new IntentFilter(ACTION_STATUS);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            context.registerReceiver(receiver, filter);
        }
    }

    /** The profile of the APK as a .dm file, in the format of this Android; null when there is none. */
    @SuppressLint("RestrictedApi") // the only code that knows the formats; the library writes the same profile after the first start
    private static byte[] readProfile(File apk) throws IOException {
        final Context context = ApplicationLoader.applicationContext;
        final PackageManager packages = context.getPackageManager();
        final PackageInfo info = packages.getPackageArchiveInfo(apk.getAbsolutePath(), 0);
        final File file = File.createTempFile("update", ".prof", context.getCacheDir());
        try {
            info.applicationInfo.sourceDir = info.applicationInfo.publicSourceDir = apk.getAbsolutePath();
            final AssetManager assets = packages.getResourcesForApplication(info.applicationInfo).getAssets();
            final DeviceProfileWriter writer = new DeviceProfileWriter(assets, Runnable::run, new ProfileInstaller.DiagnosticsCallback() {
                @Override
                public void onDiagnosticReceived(int code, Object data) {
                }

                @Override
                public void onResultReceived(int code, Object data) {
                    if (code != ProfileInstaller.RESULT_INSTALL_SUCCESS) {
                        FileLog.d("update install: no profile, " + code + " " + data);
                    }
                }
            }, "base.apk", PROFILE, PROFILE_META, file);
            if (!writer.deviceAllowsProfileInstallerAotWrites() || !writer.read().transcodeIfNeeded().write()) {
                return null;
            }
            final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ZipOutputStream out = new ZipOutputStream(bytes); InputStream in = new FileInputStream(file)) {
                out.putNextEntry(new ZipEntry("primary.prof"));
                copy(in, out);
                out.closeEntry();
            }
            return bytes.toByteArray();
        } catch (PackageManager.NameNotFoundException e) {
            throw new IOException(e);
        } finally {
            file.delete();
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        final byte[] buffer = new byte[256 * 1024];
        int read;
        while ((read = in.read(buffer)) > 0) {
            out.write(buffer, 0, read);
        }
    }
}
