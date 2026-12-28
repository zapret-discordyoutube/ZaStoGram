package org.telegram.zastogram.app;

import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Build;

import androidx.annotation.NonNull;

import org.telegram.messenger.BuildVars;
import org.telegram.messenger.DeviceResourcePolicy;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationsService;
import org.telegram.messenger.ProcessExitDiagnostics;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.ZaStoPrivacy;
import org.telegram.plugins.PluginsController;

/** What ZaStoGram adds to the start of the process, called from ApplicationLoader. */
public final class AppStart {

    private AppStart() {
    }

    /** First of all, before anybody reads the settings and before the first line of the log. */
    public static void beforeLogs(Context context) {
        ZaStoPrivacy.load();
        // The plugins are only looked up here; Python starts in afterInit() and only for an enabled one.
        try {
            PluginsController.getInstance().init(context);
        } catch (Throwable t) {
            FileLog.e(t);
        }
        if (BuildVars.LOGS_ENABLED) {
            FileLog.cleanupLogs();
        }
    }

    public static void afterLogs(Context context) {
        if (BuildVars.LOGS_ENABLED) {
            DeviceResourcePolicy.logConfiguration();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ProcessExitDiagnostics.logPreviousExit(context);
            }
            ProcessExitDiagnostics.logPreviousCrashStack(context);
        } else {
            // The stable build runs without a log, so the previous crash goes to a small report file that the Logs
            // screen lists. Must precede the recorder below.
            ProcessExitDiagnostics.recordPreviousDeathWithoutLogs(context);
        }
        ProcessExitDiagnostics.installCrashRecorder(context);
        context.registerComponentCallbacks(new MemoryCallbacks());
    }

    /** After Telegram's accounts and databases. */
    public static void afterInit() {
        try {
            PluginsController.getInstance().startEnabledPlugins();
        } catch (Throwable t) {
            FileLog.e(t);
        }
    }

    /**
     * The service that keeps the background connection, in place of Telegram's start of it: on Android 8 and newer it
     * must be a foreground one.
     *
     * @return true: done
     */
    public static boolean startPushService(Context context) {
        final Intent intent = new Intent(context, NotificationsService.class);
        if (!isPushServiceEnabled()) {
            context.stopService(intent);
            return true;
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (Throwable error) {
            FileLog.e(error);
        }
        return true;
    }

    private static boolean isPushServiceEnabled() {
        final SharedPreferences preferences = MessagesController.getGlobalNotificationsSettings();
        if (preferences.contains("pushService")) {
            return preferences.getBoolean("pushService", true);
        }
        final SharedPreferences account = MessagesController.getNotificationsSettings(UserConfig.selectedAccount);
        if (account.contains("pushService")) {
            // Older versions kept it per account; there is one service of the process, so the setting is global.
            final boolean enabled = account.getBoolean("pushService", false);
            preferences.edit().putBoolean("pushService", enabled).commit();
            return enabled;
        }
        return MessagesController.getMainSettings(UserConfig.selectedAccount).getBoolean("keepAliveService", false);
    }

    /** Not registered in the isolated process of the widgets: it has no accounts and no settings, the policy crashed there. */
    private static final class MemoryCallbacks implements ComponentCallbacks2 {
        @Override
        public void onTrimMemory(int level) {
            DeviceResourcePolicy.onTrimMemory(level);
        }

        @Override
        public void onLowMemory() {
            DeviceResourcePolicy.onLowMemory();
        }

        @Override
        public void onConfigurationChanged(@NonNull Configuration configuration) {
        }
    }
}
