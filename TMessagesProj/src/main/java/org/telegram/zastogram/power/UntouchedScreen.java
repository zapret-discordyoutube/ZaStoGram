package org.telegram.zastogram.power;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.Window;

import androidx.annotation.AnyThread;
import androidx.annotation.UiThread;
import androidx.annotation.WorkerThread;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.ui.Components.AnimatedFileDrawable;
import org.telegram.ui.Components.RLottieDrawable;
import org.telegram.ui.LaunchActivity;

import java.lang.ref.WeakReference;
import java.util.ArrayList;

import me.vkryl.core.reference.ReferenceList;

/**
 * Endless emoji, stickers and the dots over a hidden text rest while nobody touches the screen: each plays its round to the end and stands, a touch
 * starts it again.
 * <p>
 * Telegram repeats them for as long as they are on the screen, and one emoji in the name of a folder draws the whole window
 * anew with every frame. The owner's phone, 2026-12-31: the chat list open and untouched for 15 minutes, 32 frames a second,
 * 27 % of a core. On by default since the owner said so the same day. A GIF or a video in a chat is not an emoji: it plays on.
 */
public final class UntouchedScreen {

    private static final String KEY = "zsg_rest_untouched";
    private static final long REST_AFTER = 15_000;

    private static volatile Boolean on;
    private static volatile long lastTouch = SystemClock.uptimeMillis();
    private static final ArrayList<WeakReference<Animatable>> resting = new ArrayList<>();  // main thread
    private static final ReferenceList<Drawable> still = new ReferenceList<>();
    private static final Object touch = new Object();
    private static volatile WeakReference<Dialog> lastDialog;

    private UntouchedScreen() {
    }

    @AnyThread
    public static boolean isOn() {
        Boolean value = on;
        if (value == null) {
            on = value = preferences().getBoolean(KEY, true);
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
    @AnyThread
    public static boolean rests(Animatable drawable) {
        if (!isResting()) {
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

    /** For what asks for its next frame by itself: true, and it need not, the next touch draws it. */
    @UiThread
    static boolean standsStill(Drawable drawable) {
        if (!isResting()) {
            return false;
        }
        still.add(drawable);
        return true;
    }

    /** For a thread that draws by itself: a frame a second, until the next touch. */
    @WorkerThread
    static void pauseThread() {
        synchronized (touch) {
            if (isResting()) {
                try {
                    touch.wait(1000);
                } catch (InterruptedException ignore) {
                }
            }
        }
    }

    /**
     * From show() of a dialog that calls {@link #touched()} from its touches: under it the emoji rest too. The offer of an
     * update comes by itself and may lie on the chat list for hours.
     */
    @UiThread
    public static void shown(Dialog dialog) {
        lastDialog = new WeakReference<>(dialog);
    }

    /** From onUserInteraction() of the activity: a touch or a key; and from the touches of the dialogs. */
    @UiThread
    public static void touched() {
        synchronized (touch) {
            lastTouch = SystemClock.uptimeMillis();
            touch.notifyAll();
        }
        for (Drawable drawable : still) {
            drawable.invalidateSelf();
        }
        still.clear();
        wake(true);
    }

    /** @param again a drawable may be still showing the last frame of its round: look at it once more */
    private static void wake(boolean again) {
        if (resting.isEmpty()) {
            return;
        }
        final ArrayList<WeakReference<Animatable>> drawables = new ArrayList<>(resting);
        resting.clear();
        for (WeakReference<Animatable> reference : drawables) {
            final Animatable drawable = reference.get();
            if (drawable == null || !hasBitmap(drawable)) {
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

    /** No bitmap: it has been recycled, or nothing shows it. */
    private static boolean hasBitmap(Animatable drawable) {
        return drawable instanceof RLottieDrawable ? ((RLottieDrawable) drawable).hasBitmap()
            : drawable instanceof AnimatedFileDrawable && ((AnimatedFileDrawable) drawable).hasBitmap();
    }

    private static boolean isResting() {
        return isOn() && !isTouched() && isWindowInFront();
    }

    private static boolean isTouched() {
        return SystemClock.uptimeMillis() - lastTouch < REST_AFTER;
    }

    /** Touches of other windows, a menu or a full-screen photo, come neither to the activity nor here: under them nothing rests. */
    private static boolean isWindowInFront() {
        final LaunchActivity activity = LaunchActivity.instance;
        if (activity != null && activity.hasWindowFocus()) {
            return true;
        }
        final WeakReference<Dialog> reference = lastDialog;
        final Dialog dialog = reference == null ? null : reference.get();
        final Window window = dialog == null || !dialog.isShowing() ? null : dialog.getWindow();
        return window != null && window.getDecorView().hasWindowFocus();
    }

    private static SharedPreferences preferences() {
        return ApplicationLoader.applicationContext.getSharedPreferences("systemConfig", Context.MODE_PRIVATE);
    }
}
