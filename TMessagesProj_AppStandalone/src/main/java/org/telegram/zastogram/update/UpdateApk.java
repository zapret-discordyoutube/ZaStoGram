package org.telegram.zastogram.update;

import android.os.Build;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.plugins.PluginsController;

import java.util.ArrayList;
import java.util.List;

/** The names of the APK an update may be taken from: one for each ABI of the device, the best one first. */
public final class UpdateApk {

    private UpdateApk() {
    }

    public static List<String> names() {
        final List<String> names = new ArrayList<>();
        // No way back to the usual APK: it has no Python, the plugins would be gone. Better no update from a place
        // without the right file (the Telegram channel) than that one.
        final String suffix = wantsPlugins() ? "-plugins.apk" : ".apk";
        for (String abi : Build.SUPPORTED_ABIS) {
            names.add("ZaStoGram-standalone-" + abi + suffix);
        }
        return names;
    }

    /** The person chose the APK with the plugins, or has some installed. */
    private static boolean wantsPlugins() {
        final String edition = ApplicationLoader.applicationContext.getString(org.telegram.messenger.web.R.string.ZastoEdition);
        return "plugins".equals(edition) || !PluginsController.getInstance().getPlugins().isEmpty();
    }
}
