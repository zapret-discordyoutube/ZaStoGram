package org.telegram.zastogram.power;

import android.view.View;

import org.telegram.messenger.LiteMode;
import org.telegram.messenger.utils.Choreographer60FpsContent;

import me.vkryl.core.reference.ReferenceList;

/**
 * The next frame of an endless animation (a spinner, a placeholder, the clock of a message being sent), asked for from
 * onDraw() instead of invalidate(). That one goes at the full rate of the display, 120 Hz and more; here it is 60 fps,
 * and with all the effects off the animation goes in steps, twice a second.
 */
public final class LoadingFrames {

    private static final int FPS = 60, STEP_FPS = 2;
    /** How far a step moves an animation that counts the time of its frames, ms. */
    private static final int STEP_TIME = 250;

    private static final ReferenceList<View> views = new ReferenceList<>();
    private static final ReferenceList<View> steppedViews = new ReferenceList<>();
    // fields: the choreographer keeps weak references
    private static final Runnable flush = () -> invalidate(views);
    private static final Runnable flushStepped = () -> invalidate(steppedViews);

    private LoadingFrames() {
    }

    public static void next(View view) {
        final boolean stepped = LiteMode.getValue() == 0;
        final ReferenceList<View> list = stepped ? steppedViews : views;
        final boolean first = !list.hasReferences();
        list.add(view);
        if (first) {
            Choreographer60FpsContent.getInstance().addFrameCallbackOnce(stepped ? flushStepped : flush, stepped ? STEP_FPS : FPS);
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
