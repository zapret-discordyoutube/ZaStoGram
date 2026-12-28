package org.telegram.zastogram.app;

import android.app.NotificationManager;
import android.content.SharedPreferences;

import org.telegram.messenger.BuildVars;
import org.telegram.messenger.FileLog;

import java.util.Map;

/** Notification channels remembered in the settings: one chat may have several, all of them go away together. */
public final class StoredChannels {

    private StoredChannels() {
    }

    public static void delete(NotificationManager systemNotificationManager, SharedPreferences preferences, SharedPreferences.Editor editor, String baseKey, String excludedPrefix) {
        Map<String, ?> values = preferences.getAll();
        for (Map.Entry<String, ?> entry : values.entrySet()) {
            String key = entry.getKey();
            boolean matchesBase = key.equals(baseKey) || key.startsWith(baseKey + "_");
            boolean excluded = excludedPrefix != null && key.startsWith(excludedPrefix);
            if (key.endsWith("_s") || !matchesBase || excluded) {
                continue;
            }
            editor.remove(key).remove(key + "_s");
            Object value = entry.getValue();
            if (value instanceof String) {
                try {
                    systemNotificationManager.deleteNotificationChannel((String) value);
                } catch (Exception e) {
                    FileLog.e(e);
                }
                if (BuildVars.LOGS_ENABLED) {
                    FileLog.d("delete stored notification channel " + value + " for " + key);
                }
            }
        }
    }
}
