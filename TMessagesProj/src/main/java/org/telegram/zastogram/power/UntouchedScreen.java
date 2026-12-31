package org.telegram.zastogram.power;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import androidx.annotation.AnyThread;
import androidx.annotation.UiThread;
import androidx.annotation.WorkerThread;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.ui.Components.RLottieDrawable;
import org.telegram.ui.LaunchActivity;

import java.lang.ref.WeakReference;
import java.util.ArrayList;

/**
 * Endless emoji and stickers rest while nobody touches the screen: each plays its round to the end and stands, a touch
 * starts it again.
 * <p>
 * Telegram repeats them for as long as they are on the screen, and one emoji in the name of a folder draws the whole window
 * anew with every frame. The owner's phone, 2026-12-31: the chat list open and untouched for 15 minutes, 32 frames a second,
 * 27 % of a core.
 */
public final class UntouchedScreen {

    private static final String KEY = "zsg_rest_untouched";
    private static final long REST_AFTER = 15_000;

    private static volatile Boolean on;
    private static volatile long lastTouch = SystemClock.uptimeMillis();
    private static final ArrayList<WeakReference<RLottieDrawable>> resting = new ArrayList<>();  // main thread

    private UntouchedScreen() {
    }

    @AnyThread
    public static boolean isOn() {
        Boolean value = on;
        if (value == null) {
            on = value = preferences().getBoolean(KEY, false);
        }
        return value;
    }

    @UiThread
    public static void setOn(boolean value) {
        on = value;
        preferences().edit().putBoolean(KEY, value).apply();
        touched();
    }

    /** A round of an endless animation is over. True: it stands from now on, until the next touch. */
    @WorkerThread
    public static boolean rests(RLottieDrawable drawable) {
        if (!isOn() || isTouched() || !isWindowInFront()) {
            return false;
        }
        AndroidUtilities.runOnUIThread(() -> {
            resting.add(new WeakReference<>(drawable));
            if (isTouched()) {  // meanwhile; the last frame of the round goes first
                AndroidUtilities.runOnUIThread(() -> wake(true), 100);
            }
        });
        return true;
    }

    /** From onUserInteraction() of the activity: a touch or a key. */
    @UiThread
    public static void touched() {
        lastTouch = SystemClock.uptimeMillis();
        wake(true);
    }

    /** @param again a drawable may be still showing the last frame of its round: look at it once more */
    private static void wake(boolean again) {
        if (resting.isEmpty()) {
            return;
        }
        final ArrayList<WeakReference<RLottieDrawable>> drawables = new ArrayList<>(resting);
        resting.clear();
        for (WeakReference<RLottieDrawable> reference : drawables) {
            final RLottieDrawable drawable = reference.get();
            if (drawable == null || !drawable.hasBitmap()) {
                continue;
            }
            if (!drawable.isRunning()) {
                drawable.start();
            } else if (again) {
                resting.add(reference);
            }
        }
        if (!resting.isEmpty()) {
            AndroidUtilities.runOnUIThread(() -> wake(false), 100);
        }
    }

    private static boolean isTouched() {
        return SystemClock.uptimeMillis() - lastTouch < REST_AFTER;
    }

    /** Touches of a dialog or a menu do not come to the activity, so under them nothing rests. */
    private static boolean isWindowInFront() {
        final LaunchActivity activity = LaunchActivity.instance;
        return activity != null && activity.hasWindowFocus();
    }

    private static SharedPreferences preferences() {
        return ApplicationLoader.applicationContext.getSharedPreferences("systemConfig", Context.MODE_PRIVATE);
    }
}
