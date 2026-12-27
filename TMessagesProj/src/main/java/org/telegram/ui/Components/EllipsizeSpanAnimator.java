package org.telegram.ui.Components;

import android.text.SpannableString;
import android.text.TextPaint;
import android.text.style.CharacterStyle;
import android.view.View;

import org.telegram.zastogram.power.StatusDots;

import java.util.ArrayList;

public class EllipsizeSpanAnimator {

    private final TextAlphaSpan[] ellSpans = new TextAlphaSpan[]{new TextAlphaSpan(), new TextAlphaSpan(), new TextAlphaSpan()};

    boolean attachedToWindow;
    public ArrayList<View> ellipsizedViews = new ArrayList<>();

    // ZaStoGram: 15 fps instead of an animator at the full rate of the display
    private final StatusDots dots = new StatusDots(ellSpans, ellipsizedViews);

    public EllipsizeSpanAnimator(View parentView) {
    }

    public void wrap(SpannableString string, int start) {
        string.setSpan(ellSpans[0], start, start + 1, 0);
        string.setSpan(ellSpans[1], start + 1, start + 2, 0);
        string.setSpan(ellSpans[2], start + 2, start + 3, 0);
    }

    public void onAttachedToWindow() {
        attachedToWindow = true;
        dots.setAttached(true);
    }

    public void onDetachedFromWindow() {
        attachedToWindow = false;
        dots.setAttached(false);
    }

    public void reset() {
        for (TextAlphaSpan s : ellSpans) {
            s.setAlpha(0);
        }
    }

    public void addView(View view) {
        if (!ellipsizedViews.contains(view)) {
            ellipsizedViews.add(view);
        }
        dots.update();
    }

    public void removeView(View view) {
        ellipsizedViews.remove(view);
        dots.update();
    }

    public static class TextAlphaSpan extends CharacterStyle {
        private int alpha;

        public TextAlphaSpan() {
            this.alpha = 0;
        }
        public TextAlphaSpan(float alpha) {
            this.alpha = (int) (alpha * 255f);
        }

        public TextAlphaSpan(int alpha) {
            this.alpha = alpha;
        }

        public void setAlpha(int alpha) {
            this.alpha = alpha;
        }

        @Override
        public void updateDrawState(TextPaint tp) {
            tp.setAlpha((int) (tp.getAlpha() * (alpha / 255f)));
        }
    }
}