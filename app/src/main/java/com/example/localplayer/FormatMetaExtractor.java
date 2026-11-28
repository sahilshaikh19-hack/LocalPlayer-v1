package com.example.localplayer;

import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;

import java.util.Locale;

public class FormatMetaExtractor {

    public static final int HAS_TAG = 1;
    public static final int HAS_PROPERTIES = 2;
    public static final int HAS_AA = 4;
    public static final int HAS_LYRICS = 8;

    public static final class AudioInfo {
        public String codec = "AUDIO";
        public int sampleRateHz = 0;
        public int bitrateKbps = 0;
        public int channels = 2;
        public int flags = 0;

        public String toBadgeString() {
            String rate = sampleRateHz > 0
                    ? String.format(Locale.US, "%.1f kHz", sampleRateHz / 1000.0)
                    : "-- kHz";
            String br = bitrateKbps > 0 ? (bitrateKbps + " kbps") : "VBR";
            String ch = (channels == 1) ? "Mono" : (channels > 2 ? (channels + " ch") : "Stereo");
            return codec + "  •  " + rate + "  •  " + br + "  •  " + ch;
        }
    }

    public static AudioInfo extract(String filePath, Track fallbackTrack) {
        AudioInfo info = new AudioInfo();
        if (fallbackTrack != null) {
            if (fallbackTrack.codec != null && !fallbackTrack.codec.isEmpty()) {
                info.codec = fallbackTrack.codec;
            }
            info.sampleRateHz = fallbackTrack.sampleRate;
            if (fallbackTrack.bitrate > 0) {
                info.bitrateKbps = fallbackTrack.bitrate / 1000;
            }
        }

        if (filePath == null || filePath.isEmpty()) {
            return info;
        }

        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(filePath);
            int count = extractor.getTrackCount();
            for (int i = 0; i < count; i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    info.codec = mapMimeToCodec(mime, info.codec);
                    if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        info.sampleRateHz = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    }
                    if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        info.channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    }
                    info.flags |= HAS_PROPERTIES;
                    break;
                }
            }
        } catch (Exception ignored) {
        } finally {
            try {
                extractor.release();
            } catch (Exception ignored) {
            }
        }

        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(filePath);
            String title = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
            if (title != null && !title.isEmpty()) {
                info.flags |= HAS_TAG;
            }
            String br = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE);
            if (br != null) {
                int parsed = Integer.parseInt(br);
                if (parsed > 0) {
                    info.bitrateKbps = parsed / 1000;
                }
            }
            if (mmr.getEmbeddedPicture() != null) {
                info.flags |= HAS_AA;
            }
        } catch (Exception ignored) {
        } finally {
            try {
                mmr.release();
            } catch (Exception ignored) {
            }
        }

        return info;
    }

    private static String mapMimeToCodec(String mime, String fallback) {
        String lower = mime.toLowerCase(Locale.US);
        if (lower.contains("flac")) return "FLAC";
        if (lower.contains("mpeg")) return "MP3";
        if (lower.contains("mp4a") || lower.contains("aac")) return "AAC";
        if (lower.contains("vorbis") || lower.contains("ogg")) return "OGG";
        if (lower.contains("opus")) return "OPUS";
        if (lower.contains("raw") || lower.contains("wav")) return "WAV";
        return fallback;
    }
}
