package org.telegram.zastogram.power;

import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.messenger.ApplicationLoader;

/**
 * Telegram downloads the media of every new message by the auto-download settings, also of chats nobody opens, in every
 * account and in the background: 3 GB a day on a phone with four accounts, most of it never seen. Off here: a file is
 * downloaded, by the same settings, when its message comes on the screen.
 */
public final class AheadDownloads {

    private static final String KEY = "zsg_download_ahead";

    private static volatile Boolean on;

    private AheadDownloads() {
    }

    public static boolean isOn() {
        Boolean value = on;
        if (value == null) {
            on = value = preferences().getBoolean(KEY, false);
        }
        return value;
    }

    public static void setOn(boolean value) {
        on = value;
        preferences().edit().putBoolean(KEY, value).apply();
    }

    private static SharedPreferences preferences() {
        return ApplicationLoader.applicationContext.getSharedPreferences("systemConfig", Context.MODE_PRIVATE);
    }
}
