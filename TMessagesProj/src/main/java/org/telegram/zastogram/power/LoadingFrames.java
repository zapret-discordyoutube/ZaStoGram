package org.telegram.zastogram.power;

import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;

import org.telegram.messenger.LiteMode;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.utils.Choreographer60FpsContent;
import org.telegram.tgnet.ConnectionsManager;

import me.vkryl.core.reference.ReferenceList;

/**
 * The next frame of an endless animation (a spinner, a placeholder, the clock of a message being sent), asked for from
 * onDraw() instead of invalidate(). That one goes at the full rate of the display, 120 Hz and more; here it is 60 fps,
 * and with all the effects off the animation goes in steps, twice a second. Without a connection it stands still: nothing
 * is being loaded then, and that can last for hours. With the effects on it does so after 10 s, not at every start.
 */
public final class LoadingFrames {

    private static final int FPS = 60, PICTURE_FPS = 30, SPARKS_FPS = 15, STEP_FPS = 2;
    /** How far a step moves an animation that counts the time of its frames, ms. */
    private static final int STEP_TIME = 250;
    private static final long GONE_AFTER = 10_000;

    private static final ReferenceList<View> views = new ReferenceList<>();
    private static final ReferenceList<View> pictureViews = new ReferenceList<>();
    private static final ReferenceList<View> steppedViews = new ReferenceList<>();
    private static final ReferenceList<Drawable> steppedDrawables = new ReferenceList<>();
    // fields: the choreographer keeps weak references
    private static final Runnable flush = () -> invalidate(views);
    private static final Runnable flushPictures = () -> invalidate(pictureViews);
    private static final Runnable flushStepped = () -> flushStepped(false);

    /** No connection: the next step comes with it. The two lists keep who has asked. */
    private static boolean held;
    private static long waitingSince;
    private static final NotificationCenter.NotificationCenterDelegate onConnectionState = (id, account, args) -> flushStepped(true);

    private LoadingFrames() {
    }

    public static void next(View view) {
        if (LiteMode.getValue() == 0 || isConnectionGone()) {
            steppedViews.add(view);
            step();
            return;
        }
        final boolean first = !views.hasReferences();
        views.add(view);
        if (first) {
            Choreographer60FpsContent.getInstance().addFrameCallbackOnce(flush, FPS);
        }
    }

    /**
     * For a view that draws a picture moving by itself at 30 fps, "typing" or the dots over a hidden photo, and must be drawn
     * with it. It rests while nobody touches the screen and stands with the effects off.
     * @return false: it stands now. What moves by its own draws must not move then: a new message or a GIF beside it draws it too
     */
    public static boolean nextPicture(View view) {
        if (LiteMode.getValue() == 0 || UntouchedScreen.standsStill(view)) {
            return false;
        }
        final boolean first = !pictureViews.hasReferences();
        pictureViews.add(view);
        if (first) {
            Choreographer60FpsContent.getInstance().addFrameCallbackOnce(flushPictures, PICTURE_FPS);
        }
        return true;
    }

    /**
     * For sparks around an emoji or a button: 15 fps, asked for from every draw, so they end with the last of them. Telegram
     * subscribed them for good and unsubscribed in the next draw, which a hidden window never gets: one status with sparks woke
     * the main thread 80 times a second all night. They rest while nobody touches the screen.
     * @param invalidate kept in a field
     */
    public static void nextSparks(Runnable invalidate) {
        if (LiteMode.getValue() != 0 && !UntouchedScreen.waitsForTouch(invalidate)) {
            Choreographer60FpsContent.getInstance().addFrameCallbackOnce(invalidate, SPARKS_FPS);
        }
    }

    public static void next(Drawable drawable) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            drawable.invalidateSelf();
        } else if (LiteMode.getValue() != 0 && !isConnectionGone()) {
            Choreographer60FpsContent.getInstance().postInvalidateDrawable(drawable);
        } else {
            steppedDrawables.add(drawable);
            step();
        }
    }

    private static void step() {
        if (!held || !isWaitingForConnection()) { // the account may have been changed meanwhile
            Choreographer60FpsContent.getInstance().addFrameCallbackOnce(flushStepped, STEP_FPS);
        }
    }

    private static void flushStepped(boolean connectionChanged) {
        if (connectionChanged && !held) {
            return;
        }
        final boolean hold = isWaitingForConnection();
        if (hold != held) {
            held = hold;
            for (int account = 0; account < UserConfig.MAX_ACCOUNT_COUNT; account++) {
                final NotificationCenter center = NotificationCenter.getInstance(account);
                if (hold) {
                    center.addObserver(onConnectionState, NotificationCenter.didUpdateConnectionState);
                } else {
                    center.removeObserver(onConnectionState, NotificationCenter.didUpdateConnectionState);
                }
            }
        }
        if (hold) {
            return;
        }
        invalidate(steppedViews);
        for (Drawable drawable : steppedDrawables) {
            drawable.invalidateSelf();
        }
        steppedDrawables.clear();
    }

    /** For 10 s and more. Asked again and again by what waits for it; main thread. */
    static boolean isConnectionGone() {
        if (!isWaitingForConnection()) {
            waitingSince = 0;
            return false;
        }
        final long now = SystemClock.uptimeMillis();
        if (waitingSince == 0) {
            waitingSince = now;
        }
        return now - waitingSince >= GONE_AFTER;
    }

    private static boolean isWaitingForConnection() {
        final int account = UserConfig.selectedAccount;
        if (!UserConfig.getInstance(account).isClientActivated()) {
            return false; // the login screen: its spinner says that the button was pressed
        }
        final int state = ConnectionsManager.getInstance(account).getConnectionState();
        return state != ConnectionsManager.ConnectionStateConnected && state != ConnectionsManager.ConnectionStateUpdating;
    }

    /** For an animation that means nothing standing still: with all the effects off it does not move. */
    public static void nextUnlessStill(View view) {
        if (LiteMode.getValue() != 0) {
            next(view);
        }
    }

    /** The same for a thread that draws by itself; with the effects on it rests while nobody touches the screen. */
    public static void pauseThread() {
        if (LiteMode.getValue() == 0) {
            SystemClock.sleep(1000 / STEP_FPS);
        } else {
            UntouchedScreen.pauseThread();
        }
    }

    /** The time a frame moves the animation by, for a long one after a pause or a step. */
    public static long limitFrameTime(long dt) {
        return dt <= 34 ? dt : LiteMode.getValue() == 0 ? Math.min(dt, STEP_TIME) : 17;
    }

    private static void invalidate(ReferenceList<View> list) {
        for (View view : list) {
            view.invalidate();
        }
        list.clear();
    }
}
