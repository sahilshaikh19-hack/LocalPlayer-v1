package com.example.localplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

public class WaveformSeekView extends View {

    public interface OnScrubListener {
        void onScrubStart();
        void onScrubMove(float fraction);
        void onScrubCommit(float fraction);
    }

    public static final int MODE_SCROLLING = 0;
    public static final int MODE_STATIC = 1;

    private final Paint playedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint unplayedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cursorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF barRect = new RectF();

    private float[] peaks = new float[PeakScanner.BAR_COUNT];
    private float progressFraction = 0f;
    private int renderMode = MODE_SCROLLING;

    private boolean isTracking = false;
    private float dragStartX = 0f;
    private float dragStartFraction = 0f;
    private OnScrubListener scrubListener;

    private final float barWidthPx;
    private final float barGapPx;
    private final float barStridePx;
    private final float barCornerPx;
    private final float minBarHeightPx;

    public WaveformSeekView(Context context) {
        this(context, null);
    }

    public WaveformSeekView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public WaveformSeekView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        float density = context.getResources().getDisplayMetrics().density;
        barWidthPx = 3f * density;
        barGapPx = 2f * density;
        barStridePx = barWidthPx + barGapPx;
        barCornerPx = 1.5f * density;
        minBarHeightPx = 3f * density;

        playedPaint.setColor(0xFF0077FF);
        unplayedPaint.setColor(0xFF3A3F47);
        cursorPaint.setColor(0xFFFFFFFF);
        cursorPaint.setStrokeWidth(2f * density);

        for (int i = 0; i < peaks.length; i++) {
            peaks[i] = 0.22f;
        }
    }

    public void setOnScrubListener(OnScrubListener listener) {
        this.scrubListener = listener;
    }

    public void setPeaks(float[] newPeaks) {
        if (newPeaks != null && newPeaks.length > 0) {
            this.peaks = newPeaks;
            invalidate();
        }
    }

    public void setProgressFraction(float fraction) {
        if (isTracking) return;
        float clamped = clamp(fraction);
        if (Math.abs(clamped - progressFraction) > 0.0005f) {
            progressFraction = clamped;
            invalidate();
        }
    }

    public int getRenderMode() {
        return renderMode;
    }

    public void setRenderMode(int mode) {
        this.renderMode = (mode == MODE_STATIC) ? MODE_STATIC : MODE_SCROLLING;
        invalidate();
    }

    public int toggleRenderMode() {
        renderMode = (renderMode == MODE_SCROLLING) ? MODE_STATIC : MODE_SCROLLING;
        invalidate();
        return renderMode;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (peaks == null || peaks.length == 0) return;

        int padLeft = getPaddingLeft();
        int padRight = getPaddingRight();
        int padTop = getPaddingTop();
        int padBottom = getPaddingBottom();

        int viewWidth = getWidth();
        int viewHeight = getHeight();
        float contentW = viewWidth - padLeft - padRight;
        float contentH = viewHeight - padTop - padBottom;
        if (contentW <= 0f || contentH <= 0f) return;

        int save = canvas.save();
        canvas.clipRect(padLeft, padTop, viewWidth - padRight, viewHeight - padBottom);

        float centerY = padTop + (contentH * 0.5f);
        float maxBarH = contentH * (isPressed() ? 0.94f : 0.84f);

        if (renderMode == MODE_SCROLLING) {
            drawScrollingMode(canvas, padLeft, padTop, contentW, contentH, centerY, maxBarH);
        } else {
            drawStaticMode(canvas, padLeft, padTop, contentW, contentH, centerY, maxBarH);
        }

        canvas.restoreToCount(save);
    }

    private void drawScrollingMode(Canvas canvas,
                                   int padLeft,
                                   int padTop,
                                   float contentW,
                                   float contentH,
                                   float centerY,
                                   float maxBarH) {
        float cursorX = padLeft + (contentW * 0.5f);
        float totalWaveWidth = peaks.length * barStridePx;
        float currentWaveX = progressFraction * totalWaveWidth;
        float originX = cursorX - currentWaveX;

        int firstVisible = Math.max(0, (int) Math.floor((padLeft - originX) / barStridePx) - 1);
        int lastVisible = Math.min(
                peaks.length - 1,
                (int) Math.ceil(((padLeft + contentW) - originX) / barStridePx) + 1
        );

        for (int i = firstVisible; i <= lastVisible; i++) {
            float x = originX + (i * barStridePx);
            float barH = Math.max(minBarHeightPx, peaks[i] * maxBarH);
            float top = centerY - (barH * 0.5f);
            float bottom = centerY + (barH * 0.5f);

            barRect.set(x, top, x + barWidthPx, bottom);
            Paint p = (x + (barWidthPx * 0.5f) <= cursorX) ? playedPaint : unplayedPaint;
            canvas.drawRoundRect(barRect, barCornerPx, barCornerPx, p);
        }

        canvas.drawLine(cursorX, padTop + 2f, cursorX, padTop + contentH - 2f, cursorPaint);
    }

    private void drawStaticMode(Canvas canvas,
                                int padLeft,
                                int padTop,
                                float contentW,
                                float contentH,
                                float centerY,
                                float maxBarH) {
        int maxBarsForWidth = Math.max(1, (int) (contentW / barStridePx));
        int drawCount = Math.min(peaks.length, maxBarsForWidth);
        float stride = contentW / drawCount;
        float width = Math.max(2f, stride - barGapPx);
        float playheadX = padLeft + (progressFraction * contentW);

        for (int i = 0; i < drawCount; i++) {
            int peakIdx = (int) ((i / (float) drawCount) * peaks.length);
            if (peakIdx >= peaks.length) peakIdx = peaks.length - 1;

            float x = padLeft + (i * stride);
            float barH = Math.max(minBarHeightPx, peaks[peakIdx] * maxBarH);
            float top = centerY - (barH * 0.5f);
            float bottom = centerY + (barH * 0.5f);

            barRect.set(x, top, x + width, bottom);
            Paint p = (x + (width * 0.5f) <= playheadX) ? playedPaint : unplayedPaint;
            canvas.drawRoundRect(barRect, barCornerPx, barCornerPx, p);
        }

        canvas.drawLine(playheadX, padTop + 2f, playheadX, padTop + contentH - 2f, cursorPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;

        int action = event.getActionMasked();
        float x = event.getX();
        float y = event.getY();

        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                if (x < getPaddingLeft() || x > getWidth() - getPaddingRight()
                        || y < getPaddingTop() || y > getHeight() - getPaddingBottom()) {
                    return false;
                }
                isTracking = true;
                setPressed(true);
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                dragStartX = x;
                dragStartFraction = progressFraction;

                if (scrubListener != null) {
                    scrubListener.onScrubStart();
                }
                if (renderMode == MODE_STATIC) {
                    updateStaticFractionFromX(x);
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (!isTracking) return false;
                if (renderMode == MODE_SCROLLING) {
                    float totalWaveWidth = Math.max(1f, peaks.length * barStridePx);
                    float dx = x - dragStartX;
                    progressFraction = clamp(dragStartFraction - (dx / totalWaveWidth));
                    if (scrubListener != null) {
                        scrubListener.onScrubMove(progressFraction);
                    }
                } else {
                    updateStaticFractionFromX(x);
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (!isTracking) return false;
                isTracking = false;
                setPressed(false);
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(false);
                }
                if (scrubListener != null) {
                    scrubListener.onScrubCommit(progressFraction);
                }
                invalidate();
                return true;
            }
            default:
                return super.onTouchEvent(event);
        }
    }

    private void updateStaticFractionFromX(float x) {
        float contentW = Math.max(1f, getWidth() - getPaddingLeft() - getPaddingRight());
        progressFraction = clamp((x - getPaddingLeft()) / contentW);
        if (scrubListener != null) {
            scrubListener.onScrubMove(progressFraction);
        }
    }

    private static float clamp(float value) {
        return Math.max(0f, Math.min(1f, value));
    }
}
