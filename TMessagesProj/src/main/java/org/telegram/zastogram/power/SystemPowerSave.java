package org.telegram.zastogram.power;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.PowerManager;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LiteMode;

/**
 * The battery saver of Android. Telegram knows only its own one, by the charge, and draws every effect while the phone is
 * told to save. With this on the effects and animations of the app stop with the battery saver and come back after it.
 */
public final class SystemPowerSave {

    private static final String KEY = "zsg_follow_power_save";

    private static volatile boolean loaded;
    private static volatile boolean on;  // read for every frame

    private SystemPowerSave() {
    }

    /** The phone saves the battery and the person did not ask for effects all the same. */
    public static boolean isOn() {
        if (!loaded) {
            load();
        }
        return on;
    }

    public static boolean isFollowed() {
        return preferences().getBoolean(KEY, true);
    }

    public static void setFollowed(boolean followed) {
        preferences().edit().putBoolean(KEY, followed).apply();
        update();
    }

    private static synchronized void load() {
        final Context context = ApplicationLoader.applicationContext;
        if (loaded || context == null) {
            return;
        }
        try {
            context.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    update();
                }
            }, new IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED));
            on = isFollowed() && isSaving(context);
        } catch (Throwable e) {
            FileLog.e(e);
        }
        loaded = true;
    }

    private static void update() {
        final boolean now = isFollowed() && isSaving(ApplicationLoader.applicationContext);
        if (on == now) {
            return;
        }
        on = now;
        AndroidUtilities.runOnUIThread(() -> {
            LiteMode.getValue();  // tells the open screens that the effects have changed
            Motion.apply();
        });
    }

    private static boolean isSaving(Context context) {
        return ((PowerManager) context.getSystemService(Context.POWER_SERVICE)).isPowerSaveMode();
    }

    private static SharedPreferences preferences() {
        return ApplicationLoader.applicationContext.getSharedPreferences("systemConfig", Context.MODE_PRIVATE);
    }
}
