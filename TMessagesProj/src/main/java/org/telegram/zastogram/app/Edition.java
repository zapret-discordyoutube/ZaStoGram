package org.telegram.zastogram.app;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.AlertDialog;

import android.content.Context;

/** Which APK this is: the usual light one, or the one that carries Python for the plugins. */
public final class Edition {

    private static final String RELEASES = "https://git.zapret.moe/zastogram/ZaStoGram/releases";

    private static Boolean hasPlugins;

    private Edition() {
    }

    public static synchronized boolean hasPlugins() {
        if (hasPlugins == null) {
            try {
                final String[] files = ApplicationLoader.applicationContext.getAssets().list("chaquopy");
                hasPlugins = files != null && files.length > 0;
            } catch (Throwable ignore) {
                hasPlugins = false;
            }
        }
        return hasPlugins;
    }

    /** @return true: this APK has no plugins and the person was told where they are */
    public static boolean explainNoPlugins(Context context) {
        if (hasPlugins()) {
            return false;
        }
        if (context != null) {
            new AlertDialog.Builder(context)
                .setTitle("Плагины")
                .setMessage("В этой сборке плагинов нет: без них приложение легче. Они есть в отдельной сборке, в её имени есть слово plugins. Она ставится поверх этой, аккаунты и настройки остаются.")
                .setPositiveButton("Открыть загрузки", (dialog, which) -> Browser.openUrl(context, RELEASES))
                .setNegativeButton("Закрыть", null)
                .show();
        }
        return true;
    }
}
