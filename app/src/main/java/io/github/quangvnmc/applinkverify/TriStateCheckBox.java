package io.github.quangvnmc.applinkverify;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import android.view.animation.OvershootInterpolator;
import android.widget.CheckBox;

/**
 * Material 2 style checkbox with an indeterminate (partially enabled) state.
 *
 * Checked   = fully enabled
 * Unchecked = fully disabled
 * Partial   = some links enabled, some disabled (filled box with a dash)
 */
public class TriStateCheckBox extends CheckBox {

    public static final int UNCHECKED = 0;
    public static final int CHECKED = 1;
    public static final int PARTIAL = 2;

    private final Context context;
    private final TriStateDrawable box;
    private int triState = UNCHECKED;

    public TriStateCheckBox(Context context, int accentColor) {
        super(context);
        this.context = context;
        float density = density(context);
        box = new TriStateDrawable(accentColor, density);
        setButtonDrawable(box);
        setButtonTintList(null);
        updateStateDescription();
    }

    private static float density(Context context) {
        return context.getResources().getDisplayMetrics().density;
    }

    public void setTriState(int state) {
        triState = state;
        super.setChecked(state == CHECKED);
        box.setState(state);
        updateStateDescription();
        invalidate();
    }

    public int getTriState() {
        return triState;
    }

    @Override
    public void setChecked(boolean checked) {
        triState = checked ? CHECKED : UNCHECKED;
        super.setChecked(checked);
        if (box != null) {
            box.setState(triState);
        }
        updateStateDescription();
        invalidate();
    }

    private void updateStateDescription() {
        if (context == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            int label;
            if (triState == PARTIAL) {
                label = R.string.state_partial;
            } else if (triState == CHECKED) {
                label = R.string.state_enabled;
            } else {
                label = R.string.state_disabled;
            }
            setStateDescription(context.getString(label));
        }
    }

    @Override
    public void toggle() {
        if (triState == PARTIAL) {
            // Clicking a partially enabled app enables all of its links.
            setChecked(true);
        } else {
            super.toggle();
        }
        popTick();
    }

    /** Bounces the checkbox box without moving/scaling the "Enable" label. */
    public void popTick() {
        if (box != null) {
            box.playPop();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (box != null) {
            box.cancelPop();
        }
    }

    // The custom state drawable already paints its own accent/contrast colors.
    @Override
    public void setButtonTintList(ColorStateList tint) {
    }

    @Override
    public void setButtonTintMode(android.graphics.PorterDuff.Mode tintMode) {
    }

    private static final class TriStateDrawable extends Drawable {

        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint markPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path checkPath = new Path();
        private final RectF rect = new RectF();

        private final int accentColor;
        private final int markColor;
        private final int boxSize;
        private final int drawableWidth;
        private final float strokeWidth;
        private final float cornerRadius;
        private int state = UNCHECKED;
        private float boxScale = 1f;
        private ValueAnimator popAnimator;

        TriStateDrawable(int accentColor, float density) {
            this.accentColor = accentColor;
            this.markColor = contrastColor(accentColor);
            this.boxSize = Math.round(20f * density);
            // Extra transparent width on the right adds a small gap before the label.
            this.drawableWidth = boxSize + Math.round(4f * density);
            this.strokeWidth = 2f * density;
            this.cornerRadius = 2f * density;

            fillPaint.setStyle(Paint.Style.FILL);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(strokeWidth);
            strokePaint.setColor(0xFFB0B0B0);
            markPaint.setStyle(Paint.Style.STROKE);
            markPaint.setStrokeWidth(2.1f * density);
            markPaint.setStrokeCap(Paint.Cap.ROUND);
            markPaint.setStrokeJoin(Paint.Join.ROUND);
            markPaint.setColor(markColor);
        }

        private static int contrastColor(int color) {
            double luminance = (0.299 * Color.red(color)
                    + 0.587 * Color.green(color)
                    + 0.114 * Color.blue(color)) / 255.0;
            return luminance > 0.6 ? 0xFF121212 : 0xFFFFFFFF;
        }

        void setState(int state) {
            if (this.state != state) {
                this.state = state;
                invalidateSelf();
            }
        }

        void playPop() {
            if (popAnimator != null) {
                popAnimator.cancel();
            }
            popAnimator = ValueAnimator.ofFloat(0.72f, 1f);
            popAnimator.setDuration(240);
            popAnimator.setInterpolator(new OvershootInterpolator(2.4f));
            popAnimator.addUpdateListener(animation -> {
                boxScale = (float) animation.getAnimatedValue();
                invalidateSelf();
            });
            popAnimator.start();
        }

        void cancelPop() {
            if (popAnimator != null) {
                popAnimator.cancel();
                popAnimator = null;
            }
            boxScale = 1f;
            invalidateSelf();
        }

        @Override
        public int getIntrinsicWidth() {
            return drawableWidth;
        }

        @Override
        public int getIntrinsicHeight() {
            return boxSize;
        }

        @Override
        public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            float boxLeft = bounds.left;
            float boxTop = bounds.top;
            float boxRight = Math.min(bounds.right, boxLeft + boxSize);
            float boxBottom = Math.min(bounds.bottom, boxTop + boxSize);
            float inset = strokeWidth;
            float left = boxLeft + inset;
            float top = boxTop + inset;
            float right = boxRight - inset;
            float bottom = boxBottom - inset;
            if (right <= left || bottom <= top) {
                return;
            }
            rect.set(left, top, right, bottom);

            canvas.save();
            canvas.scale(boxScale, boxScale,
                    (boxLeft + boxRight) / 2f, (boxTop + boxBottom) / 2f);
            if (state == CHECKED || state == PARTIAL) {
                fillPaint.setColor(accentColor);
                canvas.drawRoundRect(rect, cornerRadius, cornerRadius, fillPaint);

                float width = right - left;
                float height = bottom - top;
                if (state == CHECKED) {
                    checkPath.reset();
                    checkPath.moveTo(left + width * 0.22f, top + height * 0.52f);
                    checkPath.lineTo(left + width * 0.43f, top + height * 0.73f);
                    checkPath.lineTo(left + width * 0.78f, top + height * 0.30f);
                    canvas.drawPath(checkPath, markPaint);
                } else {
                    // Partially enabled: Material 2 indeterminate dash.
                    float y = top + height * 0.5f;
                    canvas.drawLine(left + width * 0.26f, y,
                            left + width * 0.74f, y, markPaint);
                }
            } else {
                canvas.drawRoundRect(rect, cornerRadius, cornerRadius, strokePaint);
            }
            canvas.restore();
        }

        @Override
        public void setAlpha(int alpha) {
            fillPaint.setAlpha(alpha);
            strokePaint.setAlpha(alpha);
            markPaint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            fillPaint.setColorFilter(colorFilter);
            strokePaint.setColorFilter(colorFilter);
            markPaint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
