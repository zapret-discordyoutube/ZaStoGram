package org.telegram.zastogram.power;

import android.os.SystemClock;
import android.view.View;

import org.telegram.messenger.LiteMode;
import org.telegram.messenger.utils.Choreographer60FpsContent;
import org.telegram.ui.Components.CubicBezierInterpolator;
import org.telegram.ui.Components.EllipsizeSpanAnimator;
import org.telegram.ui.Components.Reactions.HwEmojis;

import java.util.List;

/**
 * The clock of the three dots of "Connecting...", "Updating..." and alike ({@link EllipsizeSpanAnimator}).
 * <p>
 * They fade at 15 fps, and stand still with all the effects off or after 10 s without a connection. Telegram animates them with a ValueAnimator, at the full
 * rate of the display: with the network blocked the title says "Connecting..." for hours, and the whole window was drawn
 * 60-120 times a second for these dots (measured 2026-12-27: 435 wakeups a second and 20 % of a core, now 8 and 0.2 %).
 */
public final class StatusDots {

    private static final int FPS = 15;

    /** The dots come one by one, stay, go together, and it repeats after a pause. */
    private static final int APPEAR_DELAY = 150, APPEAR_DURATION = 300;
    private static final int DISAPPEAR_START = 1000, DISAPPEAR_DURATION = 400;
    private static final int CYCLE_DURATION = 1700;

    private final EllipsizeSpanAnimator.TextAlphaSpan[] dots;
    private final int[] alphas;
    private final List<View> views;

    private boolean attached;
    private boolean running;
    private long startTime;
    // a field: the choreographer keeps weak references
    private final Runnable tick = this::onTick;

    /** @param views the views that show the dots now, kept by the caller */
    public StatusDots(EllipsizeSpanAnimator.TextAlphaSpan[] dots, List<View> views) {
        this.dots = dots;
        this.alphas = new int[dots.length];
        this.views = views;
    }

    public void setAttached(boolean attached) {
        this.attached = attached;
        update();
    }

    /** After a change of the attach state or of the views. */
    public void update() {
        final boolean run = attached && !views.isEmpty();
        if (!run) {
            stop();
        } else if (!running) {
            running = true;
            startTime = SystemClock.uptimeMillis();
            onTick();
            if (running) {
                Choreographer60FpsContent.getInstance().addFrameCallback(tick, FPS);
            }
        }
    }

    private void stop() {
        if (running) {
            running = false;
            Choreographer60FpsContent.getInstance().removeFrameCallback(tick);
        }
    }

    private void onTick() {
        final boolean still = LiteMode.getValue() == 0 || LoadingFrames.isConnectionGone();
        final int t = (int) ((SystemClock.uptimeMillis() - startTime) % CYCLE_DURATION);
        boolean changed = false;
        for (int i = 0; i < dots.length; i++) {
            final float progress;
            if (still) {
                progress = 1f;
            } else if (t < DISAPPEAR_START) {
                progress = getProgress(t - i * APPEAR_DELAY, APPEAR_DURATION);
            } else {
                progress = 1f - getProgress(t - DISAPPEAR_START, DISAPPEAR_DURATION);
            }
            final int alpha = (int) (255 * progress);
            if (alphas[i] != alpha) {
                alphas[i] = alpha;
                changed = true;
            }
            dots[i].setAlpha(alpha);
        }
        if (still || changed && !HwEmojis.isHwEnabled()) {
            for (int i = 0; i < views.size(); i++) {
                views.get(i).invalidate();
            }
        }
        if (still) {
            // nothing more to show; the next change of the views looks at the effects again
            stop();
        }
    }

    private static float getProgress(int time, int duration) {
        return CubicBezierInterpolator.DEFAULT.getInterpolation(Math.max(0f, Math.min(1f, time / (float) duration)));
    }
}
