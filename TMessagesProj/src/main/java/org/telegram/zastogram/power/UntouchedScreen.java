package org.telegram.zastogram.power;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;
import android.view.Window;

import androidx.annotation.AnyThread;
import androidx.annotation.UiThread;
import androidx.annotation.WorkerThread;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.utils.Choreographer60FpsContent;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.AnimatedFileDrawable;
import org.telegram.ui.Components.RLottieDrawable;
import org.telegram.ui.DialogsActivity;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.MainTabsActivity;
import org.telegram.ui.TopicsFragment;

import java.lang.ref.WeakReference;
import java.util.ArrayList;

import me.vkryl.core.reference.ReferenceList;

/**
 * Endless emoji, stickers and the dots over a hidden text rest while nobody touches the screen: each plays its round to the end and stands, a touch
 * starts it again.
 * <p>
 * Telegram repeats them for as long as they are on the screen, and one emoji in the name of a folder draws the whole window
 * anew with every frame. The owner's phone, 2026-12-31: the chat list open and untouched for 15 minutes, 32 frames a second,
 * 27 % of a core. What comes by itself meanwhile, a new message, a counter, "typing", is shown at once, without its
 * animation: one frame instead of 30-50 at the 120 Hz of the display. On by default since the owner said so the same day. A GIF or a video in a chat is not an emoji: it plays on.
 */
public final class UntouchedScreen {

    private static final String KEY = "zsg_rest_untouched";
    private static final long REST_AFTER = 15_000;

    private static volatile Boolean on;
    private static volatile long lastTouch = SystemClock.uptimeMillis();
    private static final ArrayList<WeakReference<Animatable>> resting = new ArrayList<>();  // main thread
    private static final ReferenceList<Drawable> still = new ReferenceList<>();
    private static final ReferenceList<View> stillViews = new ReferenceList<>();
    private static final ReferenceList<Runnable> waiting = new ReferenceList<>();
    private static final Runnable stopMotion = UntouchedScreen::stopMotion;
    private static boolean stopMotionPosted;
    private static boolean motionStopped;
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
    public static boolean standsStill(Drawable drawable) {
        if (!isResting()) {
            return false;
        }
        still.add(drawable);
        return true;
    }

    /** The same for a view. */
    @UiThread
    static boolean standsStill(View view) {
        if (!isResting()) {
            return false;
        }
        stillViews.add(view);
        return true;
    }

    /**
     * For a timer that watches what the person looks at: true, and it need not go on, the next touch or the return of the app
     * runs it. Keep it in a field.
     */
    @UiThread
    public static boolean waitsForTouch(Runnable timer) {
        if (!isResting() && !isAppHidden()) {
            return false;
        }
        waiting.add(timer);
        return true;
    }

    /** Nobody sees anything of the app. */
    @AnyThread
    public static boolean isAppHidden() {
        return ApplicationLoader.mainInterfacePaused && ApplicationLoader.externalInterfacePaused;
    }

    /**
     * For heavy work only the screen needs: it goes on when the app is there again. A panel of animated emoji opened and left
     * took 36 s of the processor in the background to prepare pictures nobody was going to see (2027-01-01).
     */
    @WorkerThread
    public static void waitUntilShown() {
        synchronized (touch) {
            while (isAppHidden()) {
                try {
                    touch.wait(); // for touched(), Motion calls it when an activity has come back
                } catch (InterruptedException ignore) {
                    return;
                }
            }
        }
    }

    /** Animations of a chat list or of a chat take no time now, see {@link Motion}. */
    static boolean isMotionStopped() {
        return motionStopped;
    }

    /** 15 s after the last touch. */
    private static void stopMotion() {
        stopMotionPosted = false;
        final long left = lastTouch + REST_AFTER - SystemClock.uptimeMillis();
        if (left > 0) {
            postStopMotion(left);
        } else if (isResting() && isListOnTop()) {
            motionStopped = true;
            Motion.apply();
        }
    }

    private static void postStopMotion(long delay) {
        if (!stopMotionPosted) {
            stopMotionPosted = true;
            AndroidUtilities.runOnUIThread(stopMotion, delay);
        }
    }

    /** Not a story, a call or an editor: those move by themselves. */
    private static boolean isListOnTop() {
        final BaseFragment fragment = LaunchActivity.getLastFragment();
        return fragment instanceof MainTabsActivity || fragment instanceof DialogsActivity || fragment instanceof ChatActivity || fragment instanceof TopicsFragment;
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

    /** From onUserInteraction() of the activity: a touch or a key; from the touches of the dialogs; and when the app comes back. */
    @UiThread
    public static void touched() {
        synchronized (touch) {
            lastTouch = SystemClock.uptimeMillis();
            touch.notifyAll();
        }
        Choreographer60FpsContent.onAppShown();
        if (motionStopped) {
            motionStopped = false;
            Motion.apply();
        }
        postStopMotion(REST_AFTER);
        for (Drawable drawable : still) {
            drawable.invalidateSelf();
        }
        still.clear();
        for (View view : stillViews) {
            view.invalidate();
        }
        stillViews.clear();
        final ArrayList<Runnable> timers = new ArrayList<>();
        for (Runnable timer : waiting) {
            timers.add(timer);
        }
        waiting.clear();
        for (Runnable timer : timers) {
            timer.run();
        }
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

    static boolean isResting() {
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
