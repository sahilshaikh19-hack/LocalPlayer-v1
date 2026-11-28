package com.example.localplayer;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.util.LruCache;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class PeakScanner {

    public interface Callback {
        void onPeaksDecoded(long trackId, float[] peaks);
    }

    public static final int BAR_COUNT = 200;
    private static final long DECODE_TIMEOUT_US = 8_000L;
    private static final int MAX_DECODE_ITERATIONS_PER_SLOT = 4;

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final LruCache<Long, float[]> MEMORY_CACHE = new LruCache<>(64);

    public static void scanAsync(final long trackId,
                                 final String filePath,
                                 final LibraryDbHelper dbHelper,
                                 final Callback callback) {
        if (filePath == null || filePath.isEmpty()) {
            if (callback != null) {
                callback.onPeaksDecoded(trackId, createFallbackPeaks(String.valueOf(trackId)));
            }
            return;
        }

        float[] memCached = MEMORY_CACHE.get(trackId);
        if (memCached != null && memCached.length == BAR_COUNT) {
            if (callback != null) {
                callback.onPeaksDecoded(trackId, memCached);
            }
            return;
        }

        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                float[] cached = null;
                if (dbHelper != null) {
                    try {
                        cached = dbHelper.getWaveformPeaks(filePath);
                    } catch (Exception ignored) {
                    }
                }

                if (cached != null && cached.length == BAR_COUNT) {
                    MEMORY_CACHE.put(trackId, cached);
                    if (callback != null) {
                        callback.onPeaksDecoded(trackId, cached);
                    }
                    return;
                }

                float[] decoded = decodePeaks(filePath);
                MEMORY_CACHE.put(trackId, decoded);

                if (dbHelper != null) {
                    try {
                        dbHelper.saveWaveformPeaks(filePath, decoded);
                    } catch (Exception ignored) {
                    }
                }

                if (callback != null) {
                    callback.onPeaksDecoded(trackId, decoded);
                }
            }
        });
    }

    public static void clearMemoryCache() {
        MEMORY_CACHE.evictAll();
    }

    private static float[] decodePeaks(String path) {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            extractor.setDataSource(path);
            int audioTrackIndex = -1;
            MediaFormat format = null;
            int trackCount = extractor.getTrackCount();
            for (int i = 0; i < trackCount; i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    audioTrackIndex = i;
                    format = f;
                    break;
                }
            }

            if (audioTrackIndex < 0 || format == null) {
                return createFallbackPeaks(path);
            }

            extractor.selectTrack(audioTrackIndex);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime == null) {
                return createFallbackPeaks(path);
            }

            long durationUs = format.containsKey(MediaFormat.KEY_DURATION)
                    ? format.getLong(MediaFormat.KEY_DURATION)
                    : 180_000_000L;
            if (durationUs <= 0L) {
                durationUs = 180_000_000L;
            }

            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();

            float[] peaks = new float[BAR_COUNT];
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long stepUs = Math.max(1L, durationUs / BAR_COUNT);
            float maxObserved = 0.0001f;
            int validSlots = 0;

            for (int slot = 0; slot < BAR_COUNT; slot++) {
                long targetUs = slot * stepUs;
                extractor.seekTo(targetUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                try {
                    codec.flush();
                } catch (IllegalStateException ignored) {
                }

                float slotPeak = 0f;
                for (int iter = 0; iter < MAX_DECODE_ITERATIONS_PER_SLOT; iter++) {
                    int inIndex = codec.dequeueInputBuffer(DECODE_TIMEOUT_US);
                    if (inIndex >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIndex);
                        if (inBuf != null) {
                            inBuf.clear();
                            int sampleSize = extractor.readSampleData(inBuf, 0);
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                break;
                            } else {
                                long pts = extractor.getSampleTime();
                                codec.queueInputBuffer(inIndex, 0, sampleSize, Math.max(0L, pts), 0);
                                extractor.advance();
                            }
                        }
                    }

                    int outIndex = codec.dequeueOutputBuffer(info, DECODE_TIMEOUT_US);
                    if (outIndex >= 0) {
                        ByteBuffer outBuf = codec.getOutputBuffer(outIndex);
                        if (outBuf != null && info.size > 0) {
                            float amp = extractPeakFromPcm16(outBuf, info.offset, info.size);
                            if (amp > slotPeak) {
                                slotPeak = amp;
                            }
                        }
                        codec.releaseOutputBuffer(outIndex, false);
                        if (slotPeak > 0f) {
                            break;
                        }
                    }
                }

                if (slotPeak > 0f) {
                    validSlots++;
                    if (slotPeak > maxObserved) {
                        maxObserved = slotPeak;
                    }
                }
                peaks[slot] = slotPeak;
            }

            if (validSlots < BAR_COUNT / 10) {
                return createFallbackPeaks(path);
            }

            for (int i = 0; i < BAR_COUNT; i++) {
                float normalized = peaks[i] / maxObserved;
                peaks[i] = Math.max(0.08f, Math.min(1.0f, (float) Math.pow(normalized, 0.85)));
            }
            return peaks;
        } catch (Throwable ignored) {
            return createFallbackPeaks(path);
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Exception ignored) {
                }
                try {
                    codec.release();
                } catch (Exception ignored) {
                }
            }
            try {
                extractor.release();
            } catch (Exception ignored) {
            }
        }
    }

    private static float extractPeakFromPcm16(ByteBuffer buffer, int offset, int size) {
        int start = Math.max(0, offset);
        int end = Math.min(buffer.capacity(), start + size);
        int sampleCount = (end - start) / 2;
        if (sampleCount <= 0) return 0f;

        ByteBuffer slice = buffer.duplicate();
        slice.order(ByteOrder.LITTLE_ENDIAN);
        slice.position(start);

        int stride = Math.max(1, sampleCount / 256);
        int maxAbs = 0;
        for (int i = 0; i < sampleCount; i += stride) {
            int pos = start + (i * 2);
            if (pos + 2 > end) break;
            int sample = Math.abs(slice.getShort(pos));
            if (sample > maxAbs) {
                maxAbs = sample;
            }
        }
        return maxAbs / 32768f;
    }

    public static float[] createFallbackPeaks(String seedKey) {
        float[] bars = new float[BAR_COUNT];
        long seed = seedKey != null ? seedKey.hashCode() : 1337L;
        for (int i = 0; i < BAR_COUNT; i++) {
            seed = (seed * 1103515245L + 12345L) & 0x7fffffffL;
            float noise = (seed % 1000) / 1000f;
            float envelope = (float) (0.55 + 0.35 * Math.sin(i * 0.14) * Math.cos(i * 0.05));
            bars[i] = Math.max(0.12f, Math.min(0.95f, envelope * (0.55f + 0.45f * noise)));
        }
        return bars;
    }
}
