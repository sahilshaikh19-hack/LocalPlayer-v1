package com.example.localplayer;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.os.Environment;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

public class TwoStageScanner {

    private static final String[] SUPPORTED_EXTENSIONS = {
            ".mp3", ".flac", ".wav", ".m4a", ".ogg"
    };

    public static List<Track> scanAndIndex(LibraryDbHelper dbHelper) {
        List<File> audioFiles = new ArrayList<>();
        File root = Environment.getExternalStorageDirectory();
        if (root != null && root.exists() && root.isDirectory()) {
            walkDirectory(root, audioFiles);
        }

        Collections.sort(audioFiles, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getAbsolutePath().compareToIgnoreCase(b.getAbsolutePath());
            }
        });

        List<Track> indexed = new ArrayList<>(audioFiles.size());
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            for (File file : audioFiles) {
                String path = file.getAbsolutePath();
                File parent = file.getParentFile();
                String folderPath = parent != null ? parent.getAbsolutePath() : "/";
                String folderName = parent != null ? parent.getName() : "Storage";

                String title = stripExtension(file.getName());
                String artist = "Unknown Artist";
                String album = folderName;
                long durationMs = 0L;
                int bitrate = 0;

                try {
                    mmr.setDataSource(path);
                    String t = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
                    String a = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
                    String al = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);
                    String dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                    String br = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE);

                    if (t != null && !t.trim().isEmpty()) title = t.trim();
                    if (a != null && !a.trim().isEmpty()) artist = a.trim();
                    if (al != null && !al.trim().isEmpty()) album = al.trim();
                    if (dur != null) durationMs = Long.parseLong(dur);
                    if (br != null) bitrate = Integer.parseInt(br);
                } catch (Exception ignored) {
                }

                String codec = extensionToCodec(file.getName());
                int sampleRate = 0;

                MediaExtractor extractor = new MediaExtractor();
                try {
                    extractor.setDataSource(path);
                    int trackCount = extractor.getTrackCount();
                    for (int i = 0; i < trackCount; i++) {
                        MediaFormat format = extractor.getTrackFormat(i);
                        String mime = format.getString(MediaFormat.KEY_MIME);
                        if (mime != null && mime.startsWith("audio/")) {
                            codec = mimeToCodec(mime, codec);
                            if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                            }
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

                indexed.add(new Track(
                        0L,
                        path,
                        folderPath,
                        title,
                        artist,
                        album,
                        durationMs,
                        codec,
                        sampleRate,
                        bitrate,
                        0L,
                        0,
                        0L
                ));
            }
        } finally {
            try {
                mmr.release();
            } catch (Exception ignored) {
            }
        }

        dbHelper.replaceAllTracks(indexed);
        return dbHelper.getAllTracks();
    }

    public static Bitmap loadEmbeddedArt(String filePath, int targetSizePx) {
        if (filePath == null || filePath.isEmpty()) {
            return null;
        }
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(filePath);
            byte[] artBytes = mmr.getEmbeddedPicture();
            if (artBytes == null || artBytes.length == 0) {
                return null;
            }
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(artBytes, 0, artBytes.length, bounds);

            int sampleSize = 1;
            int maxDim = Math.max(bounds.outWidth, bounds.outHeight);
            while (maxDim / sampleSize > targetSizePx * 2) {
                sampleSize *= 2;
            }

            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            decodeOpts.inSampleSize = sampleSize;
            return BitmapFactory.decodeByteArray(artBytes, 0, artBytes.length, decodeOpts);
        } catch (Exception ignored) {
            return null;
        } finally {
            try {
                mmr.release();
            } catch (Exception ignored) {
            }
        }
    }

    private static void walkDirectory(File dir, List<File> out) {
        if (dir == null || !dir.isDirectory()) return;

        String name = dir.getName();
        if (name.startsWith(".")) return;
        if ("Android".equals(name)) return;

        File nomedia = new File(dir, ".nomedia");
        if (nomedia.exists()) return;

        File[] children = dir.listFiles();
        if (children == null) return;

        for (File child : children) {
            if (child.isDirectory()) {
                walkDirectory(child, out);
            } else if (child.isFile() && isSupportedAudio(child.getName())) {
                out.add(child);
            }
        }
    }

    private static boolean isSupportedAudio(String fileName) {
        String lower = fileName.toLowerCase(Locale.US);
        for (String ext : SUPPORTED_EXTENSIONS) {
            if (lower.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }

    private static String stripExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    private static String extensionToCodec(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot > 0 && dot < fileName.length() - 1) {
            return fileName.substring(dot + 1).toUpperCase(Locale.US);
        }
        return "AUDIO";
    }

    private static String mimeToCodec(String mime, String fallback) {
        String lower = mime.toLowerCase(Locale.US);
        if (lower.contains("flac")) return "FLAC";
        if (lower.contains("mpeg")) return "MP3";
        if (lower.contains("mp4a") || lower.contains("aac")) return "AAC";
        if (lower.contains("vorbis") || lower.contains("ogg")) return "OGG";
        if (lower.contains("raw") || lower.contains("wav")) return "WAV";
        return fallback;
    }
}
