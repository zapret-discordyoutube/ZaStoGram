package org.telegram.zastogram.power;

import android.os.SystemClock;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LiteMode;
import org.telegram.messenger.utils.Choreographer60FpsContent;

/**
 * The cursor of a text field that nobody types in. It blinks for ever and the window is drawn twice a second for it: that is
 * all an open chat does. With all the effects off, and while nobody touches the screen, it stays visible after a few seconds,
 * and blinks again with the next key or touch.
 */
public final class StillCursor {

    private static final long IDLE_MS = 5000;
    private static final int PERIOD_MS = 1000, FPS = 2;
    /** android.widget.Editor shows the cursor in the first half of the period. */
    private static final int VISIBLE_MS = PERIOD_MS / 2, FRAME_MARGIN_MS = 50;

    private long started;
    private Runnable blink;
    private boolean blinking, stopped;
    // a field: the choreographer keeps weak references
    private final Runnable tick = () -> {
        blinking = true;
        blink.run();
        blinking = false;
    };

    /** Editor.Blink asks for its next turn. */
    public void schedule(Runnable blink) {
        this.blink = blink;
        final long time = SystemClock.uptimeMillis() - started;
        if (LiteMode.getValue() != 0 && !UntouchedScreen.isResting() || time < IDLE_MS) {
            stopped = false;
            Choreographer60FpsContent.getInstance().addFrameCallbackOnce(tick, FPS);
            return;
        }
        stopped = time % PERIOD_MS < VISIBLE_MS - FRAME_MARGIN_MS;
        if (!stopped) { // the last frame comes when the cursor is visible again
            AndroidUtilities.runOnUIThread(tick, PERIOD_MS - time % PERIOD_MS + FRAME_MARGIN_MS);
        } else if (LiteMode.getValue() != 0) {
            UntouchedScreen.waitsForTouch(tick);
        }
    }

    /** Editor takes Blink back: at every blink, when a key is pressed, when the field loses the focus. */
    public void remove() {
        Choreographer60FpsContent.getInstance().removeFrameCallbackOnce(tick);
        AndroidUtilities.cancelRunOnUIThread(tick);
        if (!blinking) {
            started = SystemClock.uptimeMillis();
            stopped = false;
        }
    }

    /** The field is drawn for another reason, in the half of the period without a cursor: it blinks until it is visible. */
    public void onDraw() {
        if (stopped && (SystemClock.uptimeMillis() - started) % PERIOD_MS >= VISIBLE_MS) {
            stopped = false;
            Choreographer60FpsContent.getInstance().addFrameCallbackOnce(tick, FPS);
        }
    }
}
