package com.example.localplayer;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.TransitionDrawable;
import android.renderscript.Allocation;
import android.renderscript.Element;
import android.renderscript.RenderScript;
import android.renderscript.ScriptIntrinsicBlur;
import android.util.LruCache;
import android.widget.ImageView;

public class AlbumArtHelper {

    public static final class ArtResult {
        public final Bitmap cover;
        public final Bitmap blurredBackdrop;

        public ArtResult(Bitmap cover, Bitmap blurredBackdrop) {
            this.cover = cover;
            this.blurredBackdrop = blurredBackdrop;
        }
    }

    private static final float DEFAULT_BLUR_RADIUS = 20f;
    private static final int BLUR_SCALE_SIZE = 96;
    private static final int DARK_SCRIM_COLOR = 0xB8000000;

    private final LruCache<Long, Bitmap> coverCache;
    private final LruCache<Long, Bitmap> backdropCache;

    public AlbumArtHelper() {
        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024L);
        int coverCacheKb = Math.max(2048, Math.min(12288, maxKb / 10));
        int backdropCacheKb = Math.max(1024, Math.min(4096, maxKb / 24));

        coverCache = new LruCache<Long, Bitmap>(coverCacheKb) {
            @Override
            protected int sizeOf(Long key, Bitmap value) {
                return value.getByteCount() / 1024;
            }
        };

        backdropCache = new LruCache<Long, Bitmap>(backdropCacheKb) {
            @Override
            protected int sizeOf(Long key, Bitmap value) {
                return value.getByteCount() / 1024;
            }
        };
    }

    public ArtResult loadForTrack(Context context, long trackId, String filePath, int targetCoverPx) {
        Bitmap cover = coverCache.get(trackId);
        Bitmap backdrop = backdropCache.get(trackId);

        if (cover == null) {
            cover = TwoStageScanner.loadEmbeddedArt(filePath, targetCoverPx);
            if (cover != null) {
                coverCache.put(trackId, cover);
            }
        }

        if (cover != null && backdrop == null) {
            backdrop = createDarkBlurredBackdrop(context, cover, DEFAULT_BLUR_RADIUS);
            if (backdrop != null) {
                backdropCache.put(trackId, backdrop);
            }
        }

        return new ArtResult(cover, backdrop);
    }

    public void clearCache() {
        coverCache.evictAll();
        backdropCache.evictAll();
    }

    public static Bitmap createDarkBlurredBackdrop(Context context, Bitmap source, float radius) {
        if (source == null) return null;

        Bitmap small = Bitmap.createScaledBitmap(source, BLUR_SCALE_SIZE, BLUR_SCALE_SIZE, true);
        Bitmap out = Bitmap.createBitmap(small.getWidth(), small.getHeight(), Bitmap.Config.ARGB_8888);

        RenderScript rs = null;
        try {
            rs = RenderScript.create(context.getApplicationContext());
            Allocation inAlloc = Allocation.createFromBitmap(rs, small);
            Allocation outAlloc = Allocation.createFromBitmap(rs, out);
            ScriptIntrinsicBlur blur = ScriptIntrinsicBlur.create(rs, Element.U8_4(rs));
            blur.setRadius(Math.max(1f, Math.min(25f, radius)));
            blur.setInput(inAlloc);
            blur.forEach(outAlloc);
            outAlloc.copyTo(out);
            blur.destroy();
            inAlloc.destroy();
            outAlloc.destroy();
        } catch (Throwable ignored) {
            Canvas fallbackCanvas = new Canvas(out);
            fallbackCanvas.drawBitmap(small, 0f, 0f, null);
        } finally {
            if (rs != null) {
                try {
                    rs.destroy();
                } catch (Exception ignored) {
                }
            }
            if (small != source && !small.isRecycled()) {
                small.recycle();
            }
        }

        Canvas scrimCanvas = new Canvas(out);
        scrimCanvas.drawColor(DARK_SCRIM_COLOR);
        return out;
    }

    public static void crossfadeBitmap(Context context, ImageView target, Bitmap nextBitmap, int durationMs) {
        Drawable nextDrawable = (nextBitmap != null)
                ? new BitmapDrawable(context.getResources(), nextBitmap)
                : new ColorDrawable(0xFF000000);
        crossfadeDrawable(target, nextDrawable, durationMs);
    }

    public static void crossfadeDrawable(ImageView target, Drawable nextDrawable, int durationMs) {
        Drawable current = target.getDrawable();
        if (current instanceof TransitionDrawable) {
            TransitionDrawable oldTd = (TransitionDrawable) current;
            if (oldTd.getNumberOfLayers() > 1) {
                current = oldTd.getDrawable(1);
            }
        }

        if (current == null) {
            target.setImageDrawable(nextDrawable);
            return;
        }

        TransitionDrawable td = new TransitionDrawable(new Drawable[]{current, nextDrawable});
        td.setCrossFadeEnabled(true);
        target.setImageDrawable(td);
        td.startTransition(durationMs);
    }
}
