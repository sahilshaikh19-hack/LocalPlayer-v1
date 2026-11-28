package com.example.localplayer;

import java.io.File;

public class Track {
    public final long id;
    public final String path;
    public final String folderPath;
    public final String folderName;
    public final String title;
    public final String artist;
    public final String album;
    public final long durationMs;
    public final String codec;
    public final int sampleRate;
    public final int bitrate;
    public final long lastPos;
    public final int playedTimes;
    public final long playedAt;

    public Track(long id,
                 String path,
                 String folderPath,
                 String title,
                 String artist,
                 String album,
                 long durationMs,
                 String codec,
                 int sampleRate,
                 int bitrate,
                 long lastPos,
                 int playedTimes,
                 long playedAt) {
        this.id = id;
        this.path = path;
        this.folderPath = folderPath;
        this.folderName = extractFolderName(folderPath);
        this.title = title;
        this.artist = artist;
        this.album = album;
        this.durationMs = durationMs;
        this.codec = codec;
        this.sampleRate = sampleRate;
        this.bitrate = bitrate;
        this.lastPos = lastPos;
        this.playedTimes = playedTimes;
        this.playedAt = playedAt;
    }

    private static String extractFolderName(String folderPath) {
        if (folderPath == null || folderPath.isEmpty()) {
            return "Storage";
        }
        String name = new File(folderPath).getName();
        return (name == null || name.isEmpty()) ? folderPath : name;
    }
}
