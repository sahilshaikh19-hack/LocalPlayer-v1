package com.example.localplayer;

import android.content.Context;
import android.os.Environment;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

public class M3uPlaylistManager {

    public static File getPlaylistsDirectory(Context context) {
        File publicDir = new File(Environment.getExternalStorageDirectory(), "Music/Playlists");
        if (publicDir.exists() || publicDir.mkdirs()) {
            return publicDir;
        }
        File fallback = context.getExternalFilesDir("Playlists");
        if (fallback != null && (fallback.exists() || fallback.mkdirs())) {
            return fallback;
        }
        File internal = new File(context.getFilesDir(), "Playlists");
        if (!internal.exists()) {
            internal.mkdirs();
        }
        return internal;
    }

    public static List<File> listPlaylists(Context context) {
        List<File> results = new ArrayList<>();
        File dir = getPlaylistsDirectory(context);
        File[] files = dir.listFiles();
        if (files == null) return results;

        Arrays.sort(files, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });

        for (File f : files) {
            if (f.isFile()) {
                String lower = f.getName().toLowerCase(Locale.US);
                if (lower.endsWith(".m3u") || lower.endsWith(".m3u8")) {
                    results.add(f);
                }
            }
        }
        return results;
    }

    public static File exportPlaylist(Context context, String rawName, List<Track> tracks) throws Exception {
        String safeName = sanitizeName(rawName);
        File dir = getPlaylistsDirectory(context);
        File outFile = new File(dir, safeName + ".m3u");

        BufferedWriter bw = null;
        try {
            bw = new BufferedWriter(new FileWriter(outFile, false));
            bw.write("#EXTM3U");
            bw.newLine();
            if (tracks != null) {
                for (Track t : tracks) {
                    long sec = Math.max(0L, t.durationMs / 1000L);
                    bw.write("#EXTINF:" + sec + "," + t.artist + " - " + t.title);
                    bw.newLine();
                    bw.write(t.path);
                    bw.newLine();
                }
            }
            bw.flush();
        } finally {
            if (bw != null) {
                try {
                    bw.close();
                } catch (Exception ignored) {
                }
            }
        }
        return outFile;
    }

    public static void appendTrackToPlaylist(File m3uFile, Track track) throws Exception {
        if (m3uFile == null || track == null) return;
        boolean needsHeader = !m3uFile.exists() || m3uFile.length() == 0L;

        BufferedWriter bw = null;
        try {
            bw = new BufferedWriter(new FileWriter(m3uFile, true));
            if (needsHeader) {
                bw.write("#EXTM3U");
                bw.newLine();
            }
            long sec = Math.max(0L, track.durationMs / 1000L);
            bw.write("#EXTINF:" + sec + "," + track.artist + " - " + track.title);
            bw.newLine();
            bw.write(track.path);
            bw.newLine();
            bw.flush();
        } finally {
            if (bw != null) {
                try {
                    bw.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    public static List<Track> loadPlaylistTracks(File m3uFile, LibraryDbHelper dbHelper) {
        List<Track> tracks = new ArrayList<>();
        if (m3uFile == null || !m3uFile.exists()) return tracks;

        File parentDir = m3uFile.getParentFile();
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader(m3uFile));
            String line;
            while ((line = br.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }

                File candidate = new File(trimmed);
                if (!candidate.isAbsolute() && parentDir != null) {
                    candidate = new File(parentDir, trimmed);
                }

                String absPath = candidate.getAbsolutePath();
                Track fromDb = dbHelper != null ? dbHelper.getTrackByPath(absPath) : null;
                if (fromDb != null) {
                    tracks.add(fromDb);
                } else if (candidate.exists() && candidate.isFile()) {
                    File folder = candidate.getParentFile();
                    String folderPath = folder != null ? folder.getAbsolutePath() : "/";
                    String title = stripExtension(candidate.getName());
                    tracks.add(new Track(
                            -1L, absPath, folderPath, title, "Unknown Artist",
                            folder != null ? folder.getName() : "Playlist",
                            0L, "AUDIO", 0, 0, 0L, 0, 0L
                    ));
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (br != null) {
                try {
                    br.close();
                } catch (Exception ignored) {
                }
            }
        }
        return tracks;
    }

    private static String sanitizeName(String name) {
        if (name == null) return "Playlist";
        String cleaned = name.trim().replaceAll("[^a-zA-Z0-9 _-]", "");
        return cleaned.isEmpty() ? "Playlist" : cleaned;
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
