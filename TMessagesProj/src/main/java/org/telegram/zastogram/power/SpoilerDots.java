package org.telegram.zastogram.power;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;

import androidx.annotation.NonNull;
import androidx.annotation.UiThread;

import org.telegram.messenger.utils.Choreographer60FpsContent;
import org.telegram.ui.Components.spoilers.SpoilerEffect;
import org.telegram.ui.Components.spoilers.SpoilerEffectBitmapFactory;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;

/**
 * The moving dots over a hidden text.
 * <p>
 * Telegram draws the picture of them, some thousands of dots, with Canvas.drawPoints() into a bitmap, 30 times a second for
 * as long as such a text is on the screen: every round dot is a path of its own there, 11 ms a picture, a third of a core.
 * Here a dot is a ready stamp put into an array of bytes. And the window was drawn at 60 fps, every picture twice.
 */
public final class SpoilerDots extends Canvas {

    private static final int PHASES = 4;  // places of a dot between two pixels
    private static final int SAMPLES = 8;

    private final int width, height, stride;
    private final byte[] pixels;
    private final ArrayList<Stamp> stamps = new ArrayList<>();

    /** @param like a bitmap of the kind the dots go to: its size, ALPHA_8 */
    public SpoilerDots(@NonNull Bitmap like) {
        width = like.getWidth();
        height = like.getHeight();
        stride = like.getRowBytes();
        pixels = new byte[stride * height];
    }

    /** From draw() of the effect: its next frame, when there are new dots to show. */
    @UiThread
    public static void next(SpoilerEffect effect) {
        if (!UntouchedScreen.standsStill(effect)) {
            Choreographer60FpsContent.getInstance().postInvalidateDrawable30fps(effect);
            SpoilerEffectBitmapFactory.getInstance().checkUpdate();
        }
    }

    @Override
    public void drawPoints(float[] points, int offset, int count, @NonNull Paint paint) {
        final Stamp stamp = stamp(paint.getStrokeWidth(), paint.getAlpha());
        final int size = stamp.size;
        for (int i = offset, end = offset + count - 1; i < end; i += 2) {
            final int x = Math.round((points[i] - stamp.radius) * PHASES), y = Math.round((points[i + 1] - stamp.radius) * PHASES);
            final int left = Math.floorDiv(x, PHASES), top = Math.floorDiv(y, PHASES);
            final int[] mask = stamp.masks[Math.floorMod(y, PHASES) * PHASES + Math.floorMod(x, PHASES)];
            for (int row = Math.max(0, -top), rows = Math.min(size, height - top); row < rows; row++) {
                final int line = (top + row) * stride + left;
                for (int column = Math.max(0, -left), columns = Math.min(size, width - left); column < columns; column++) {
                    final int alpha = mask[row * size + column];
                    if (alpha != 0) {
                        pixels[line + column] = (byte) (alpha + (pixels[line + column] & 0xFF) * (255 - alpha) / 255);
                    }
                }
            }
        }
    }

    /** What has been drawn goes to the bitmap, and here it is empty again. */
    public void moveTo(@NonNull Bitmap bitmap) {
        bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(pixels));
        Arrays.fill(pixels, (byte) 0);
    }

    private Stamp stamp(float diameter, int alpha) {
        for (int i = 0; i < stamps.size(); i++) {
            final Stamp stamp = stamps.get(i);
            if (stamp.diameter == diameter && stamp.alpha == alpha) {
                return stamp;
            }
        }
        final Stamp stamp = new Stamp(diameter, alpha);
        stamps.add(stamp);
        return stamp;
    }

    /** A round dot with smooth edges, drawn beforehand at each of its places between the pixels. */
    private static final class Stamp {
        final float diameter, radius;
        final int alpha, size;
        final int[][] masks = new int[PHASES * PHASES][];

        Stamp(float diameter, int alpha) {
            this.diameter = diameter;
            this.radius = diameter / 2;
            this.alpha = alpha;
            this.size = (int) Math.ceil(diameter) + 1;
            for (int i = 0; i < masks.length; i++) {
                masks[i] = mask(radius + (float) (i % PHASES) / PHASES, radius + (float) (i / PHASES) / PHASES);
            }
        }

        private int[] mask(float centerX, float centerY) {
            final int[] mask = new int[size * size];
            for (int i = 0; i < mask.length; i++) {
                int inside = 0;
                for (int sample = 0; sample < SAMPLES * SAMPLES; sample++) {
                    final float dx = i % size + (sample % SAMPLES + 0.5f) / SAMPLES - centerX;
                    final float dy = i / size + (sample / SAMPLES + 0.5f) / SAMPLES - centerY;
                    if (dx * dx + dy * dy <= radius * radius) {
                        inside++;
                    }
                }
                mask[i] = alpha * inside / (SAMPLES * SAMPLES);
            }
            return mask;
        }
    }
}
