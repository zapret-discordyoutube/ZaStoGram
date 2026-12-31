package org.telegram.zastogram.power;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Application;
import android.os.Build;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.SharedConfig;

import java.lang.reflect.Method;

/**
 * The "Animations" switch of the settings, made to turn off every animation.
 * <p>
 * Telegram looks at it only when a screen opens or closes: menus, sheets, tabs, counters and rows of a list keep moving,
 * each of them redraws the window 10-20 times. Here the animators of this process get the duration scale 0, as with
 * "Remove animations" in the settings of Android: they finish in their first frame, the endless ones too. The battery saver
 * of Android does the same by itself, so while it is on the scale stays 0.
 */
public final class Motion {

    private static Method setDurationScale;
    private static boolean unavailable;

    private Motion() {
    }

    /** No animations: a changed value is shown at once. */
    public static boolean isOff() {
        return UntouchedScreen.isMotionStopped() || !SharedConfig.animationsEnabled() || SystemPowerSave.isOn();
    }

    /** For an animation that counts its frames: how far a frame moves it. */
    public static float step(float step) {
        return isOff() ? 1f : step;
    }

    public static void init(Application application) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ValueAnimator.registerDurationScaleChangeListener(scale -> {
                if (scale != 0f && isOff()) {
                    apply();
                }
            });
        }
        application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityResumed(@NonNull Activity activity) {
                // The first window of the process takes the scale of the system, so ours goes in after it is attached.
                activity.getWindow().getDecorView().post(() -> {
                    apply();
                    UntouchedScreen.touched();
                });
            }

            @Override
            public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle state) {
            }

            @Override
            public void onActivityStarted(@NonNull Activity activity) {
            }

            @Override
            public void onActivityPaused(@NonNull Activity activity) {
            }

            @Override
            public void onActivityStopped(@NonNull Activity activity) {
            }

            @Override
            public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle state) {
            }

            @Override
            public void onActivityDestroyed(@NonNull Activity activity) {
            }
        });
    }

    /** After a change of the switch, and after the system has set its own scale. */
    public static void apply() {
        if (unavailable) {
            return;
        }
        try {
            if (setDurationScale == null) {
                setDurationScale = ValueAnimator.class.getMethod("setDurationScale", float.class);
            }
            setDurationScale.invoke(null, isOff() ? 0f : AndroidUtilities.getAnimatorDurationScale());
        } catch (Throwable e) {
            // not on this Android: the animations stay as they are
            unavailable = true;
            FileLog.e(e);
        }
    }
}
