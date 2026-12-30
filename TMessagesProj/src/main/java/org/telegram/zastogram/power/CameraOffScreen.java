package org.telegram.zastogram.power;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.AndroidUtilities;

/**
 * The camera of the QR scanner while nobody sees it: closed when the activity stops and opened again when it starts.
 * <p>
 * Telegram went on looking for a code behind a locked screen: 2026-12-30, a scanner of a mini app, 812 s of the processor
 * in 47 minutes. The visibility of the window is not enough: it does not change when only the screen goes off.
 */
public final class CameraOffScreen extends View implements Application.ActivityLifecycleCallbacks {

    private final Runnable close, open;
    @Nullable
    private Activity activity;  // while attached
    private boolean closed;

    private CameraOffScreen(Context context, Runnable close, Runnable open) {
        super(context);
        this.close = close;
        this.open = open;
        setWillNotDraw(true);
    }

    public static void watch(ViewGroup page, Runnable close, Runnable open) {
        page.addView(new CameraOffScreen(page.getContext(), close, open), new ViewGroup.LayoutParams(0, 0));
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        activity = AndroidUtilities.findActivity(getContext());
        if (activity != null) {
            activity.getApplication().registerActivityLifecycleCallbacks(this);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (activity != null) {
            activity.getApplication().unregisterActivityLifecycleCallbacks(this);
            activity = null;
        }
    }

    @Override
    public void onActivityStarted(@NonNull Activity started) {
        if (started == activity && closed) {
            closed = false;
            open.run();
        }
    }

    @Override
    public void onActivityStopped(@NonNull Activity stopped) {
        if (stopped == activity && !closed) {
            closed = true;
            close.run();
        }
    }

    @Override
    public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle state) {
    }

    @Override
    public void onActivityResumed(@NonNull Activity activity) {
    }

    @Override
    public void onActivityPaused(@NonNull Activity activity) {
    }

    @Override
    public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle state) {
    }

    @Override
    public void onActivityDestroyed(@NonNull Activity activity) {
    }
}
