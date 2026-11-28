package com.example.localplayer;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

public class LibraryDbHelper extends SQLiteOpenHelper {

    private static final String DB_NAME = "local_library.db";
    private static final int DB_VERSION = 3;

    public static final String TABLE_FOLDER_FILES = "folder_files";
    public static final String TABLE_QUEUE = "queue";
    public static final String TABLE_WAVEFORM_CACHE = "waveform_cache";

    public static final class FolderEntry {
        public final String folderPath;
        public final String folderName;
        public final int trackCount;

        public FolderEntry(String folderPath, String folderName, int trackCount) {
            this.folderPath = folderPath;
            this.folderName = folderName;
            this.trackCount = trackCount;
        }
    }

    public LibraryDbHelper(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + TABLE_FOLDER_FILES + " ("
                + "_id INTEGER PRIMARY KEY AUTOINCREMENT, "
                + "path TEXT UNIQUE NOT NULL, "
                + "folder_path TEXT NOT NULL, "
                + "title TEXT, "
                + "artist TEXT, "
                + "album TEXT, "
                + "duration_ms INTEGER DEFAULT 0, "
                + "codec TEXT, "
                + "sample_rate INTEGER DEFAULT 0, "
                + "bitrate INTEGER DEFAULT 0, "
                + "last_pos INTEGER DEFAULT 0, "
                + "played_times INTEGER DEFAULT 0, "
                + "played_at INTEGER DEFAULT 0"
                + ")");

        db.execSQL("CREATE TABLE " + TABLE_QUEUE + " ("
                + "_id INTEGER PRIMARY KEY AUTOINCREMENT, "
                + "folder_file_id INTEGER NOT NULL, "
                + "created_at INTEGER NOT NULL, "
                + "played INTEGER DEFAULT 0"
                + ")");

        db.execSQL("CREATE TABLE " + TABLE_WAVEFORM_CACHE + " ("
                + "path TEXT PRIMARY KEY NOT NULL, "
                + "peaks BLOB NOT NULL"
                + ")");

        db.execSQL("CREATE INDEX idx_folder_files_folder ON " + TABLE_FOLDER_FILES + "(folder_path)");
        db.execSQL("CREATE INDEX idx_folder_files_title ON " + TABLE_FOLDER_FILES + "(title)");
        db.execSQL("CREATE INDEX idx_queue_file_id ON " + TABLE_QUEUE + "(folder_file_id)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_WAVEFORM_CACHE + " ("
                    + "path TEXT PRIMARY KEY NOT NULL, "
                    + "peaks BLOB NOT NULL"
                    + ")");
        }
        if (oldVersion < 3) {
            try {
                db.execSQL("ALTER TABLE " + TABLE_QUEUE + " ADD COLUMN played INTEGER DEFAULT 0");
            } catch (Exception ignored) {
            }
        }
    }

    public void replaceAllTracks(List<Track> tracks) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete(TABLE_FOLDER_FILES, null, null);
            ContentValues cv = new ContentValues();
            for (Track t : tracks) {
                cv.clear();
                cv.put("path", t.path);
                cv.put("folder_path", t.folderPath);
                cv.put("title", t.title);
                cv.put("artist", t.artist);
                cv.put("album", t.album);
                cv.put("duration_ms", t.durationMs);
                cv.put("codec", t.codec);
                cv.put("sample_rate", t.sampleRate);
                cv.put("bitrate", t.bitrate);
                cv.put("last_pos", t.lastPos);
                cv.put("played_times", t.playedTimes);
                cv.put("played_at", t.playedAt);
                db.insertWithOnConflict(TABLE_FOLDER_FILES, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public int getTrackCount() {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery("SELECT COUNT(*) FROM " + TABLE_FOLDER_FILES, null);
        try {
            return c.moveToFirst() ? c.getInt(0) : 0;
        } finally {
            c.close();
        }
    }

    public List<Track> getAllTracks() {
        return queryTracks(
                "SELECT _id, path, folder_path, title, artist, album, duration_ms, "
                        + "codec, sample_rate, bitrate, last_pos, played_times, played_at "
                        + "FROM " + TABLE_FOLDER_FILES + " ORDER BY title COLLATE NOCASE ASC",
                null
        );
    }

    public List<Track> getTracksInFolder(String folderPath) {
        return queryTracks(
                "SELECT _id, path, folder_path, title, artist, album, duration_ms, "
                        + "codec, sample_rate, bitrate, last_pos, played_times, played_at "
                        + "FROM " + TABLE_FOLDER_FILES
                        + " WHERE folder_path = ? ORDER BY title COLLATE NOCASE ASC",
                new String[]{folderPath}
        );
    }

    public Track getTrackByPath(String path) {
        List<Track> list = queryTracks(
                "SELECT _id, path, folder_path, title, artist, album, duration_ms, "
                        + "codec, sample_rate, bitrate, last_pos, played_times, played_at "
                        + "FROM " + TABLE_FOLDER_FILES + " WHERE path = ? LIMIT 1",
                new String[]{path}
        );
        return list.isEmpty() ? null : list.get(0);
    }

    public List<Track> searchTracks(String rawQuery) {
        if (rawQuery == null || rawQuery.trim().isEmpty()) {
            return new ArrayList<>();
        }
        String pattern = "%" + rawQuery.trim() + "%";
        return queryTracks(
                "SELECT _id, path, folder_path, title, artist, album, duration_ms, "
                        + "codec, sample_rate, bitrate, last_pos, played_times, played_at "
                        + "FROM " + TABLE_FOLDER_FILES
                        + " WHERE title LIKE ? COLLATE NOCASE"
                        + " OR artist LIKE ? COLLATE NOCASE"
                        + " OR album LIKE ? COLLATE NOCASE"
                        + " OR folder_path LIKE ? COLLATE NOCASE"
                        + " ORDER BY title COLLATE NOCASE ASC LIMIT 120",
                new String[]{pattern, pattern, pattern, pattern}
        );
    }

    public List<FolderEntry> getFolders() {
        List<FolderEntry> result = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT folder_path, COUNT(*) AS cnt FROM " + TABLE_FOLDER_FILES
                        + " GROUP BY folder_path ORDER BY folder_path COLLATE NOCASE ASC",
                null
        );
        try {
            while (c.moveToNext()) {
                String path = c.getString(0);
                int count = c.getInt(1);
                String name = new java.io.File(path).getName();
                if (name == null || name.isEmpty()) {
                    name = path;
                }
                result.add(new FolderEntry(path, name, count));
            }
        } finally {
            c.close();
        }
        return result;
    }

    public void updateLastPos(long trackId, long posMs, boolean incrementPlayed) {
        if (trackId <= 0L) return;
        SQLiteDatabase db = getWritableDatabase();
        if (incrementPlayed) {
            db.execSQL(
                    "UPDATE " + TABLE_FOLDER_FILES
                            + " SET last_pos = ?, played_times = played_times + 1, played_at = ? WHERE _id = ?",
                    new Object[]{posMs, System.currentTimeMillis(), trackId}
            );
        } else {
            db.execSQL(
                    "UPDATE " + TABLE_FOLDER_FILES + " SET last_pos = ? WHERE _id = ?",
                    new Object[]{posMs, trackId}
            );
        }
    }

    public long getTrackLastPos(long trackId) {
        if (trackId <= 0L) return 0L;
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT last_pos FROM " + TABLE_FOLDER_FILES + " WHERE _id = ? LIMIT 1",
                new String[]{String.valueOf(trackId)}
        );
        try {
            return c.moveToFirst() ? c.getLong(0) : 0L;
        } finally {
            c.close();
        }
    }

    public void enqueueTrack(long folderFileId) {
        if (folderFileId <= 0L) return;
        ContentValues cv = new ContentValues();
        cv.put("folder_file_id", folderFileId);
        cv.put("created_at", System.currentTimeMillis());
        cv.put("played", 0);
        getWritableDatabase().insert(TABLE_QUEUE, null, cv);
    }

    public int getPendingQueueCount() {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT COUNT(*) FROM " + TABLE_QUEUE + " WHERE played = 0",
                null
        );
        try {
            return c.moveToFirst() ? c.getInt(0) : 0;
        } finally {
            c.close();
        }
    }

    public Track peekNextQueuedTrack() {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT f._id, f.path, f.folder_path, f.title, f.artist, f.album, f.duration_ms, "
                        + "f.codec, f.sample_rate, f.bitrate, f.last_pos, f.played_times, f.played_at "
                        + "FROM " + TABLE_QUEUE + " q "
                        + "INNER JOIN " + TABLE_FOLDER_FILES + " f ON f._id = q.folder_file_id "
                        + "WHERE q.played = 0 ORDER BY q._id ASC LIMIT 1",
                null
        );
        try {
            if (c.moveToFirst()) {
                return readTrackFromCursor(c, 0);
            }
            return null;
        } finally {
            c.close();
        }
    }

    public Track popNextQueuedTrack() {
        SQLiteDatabase db = getWritableDatabase();
        Cursor c = db.rawQuery(
                "SELECT q._id, f._id, f.path, f.folder_path, f.title, f.artist, f.album, f.duration_ms, "
                        + "f.codec, f.sample_rate, f.bitrate, f.last_pos, f.played_times, f.played_at "
                        + "FROM " + TABLE_QUEUE + " q "
                        + "INNER JOIN " + TABLE_FOLDER_FILES + " f ON f._id = q.folder_file_id "
                        + "WHERE q.played = 0 ORDER BY q._id ASC LIMIT 1",
                null
        );
        try {
            if (c.moveToFirst()) {
                long qId = c.getLong(0);
                Track track = readTrackFromCursor(c, 1);
                db.execSQL("UPDATE " + TABLE_QUEUE + " SET played = 1 WHERE _id = ?", new Object[]{qId});
                return track;
            }
            return null;
        } finally {
            c.close();
        }
    }

    public void clearPendingQueue() {
        getWritableDatabase().delete(TABLE_QUEUE, "played = 0", null);
    }

    public void saveWaveformPeaks(String filePath, float[] peaks) {
        if (filePath == null || peaks == null || peaks.length == 0) return;
        ByteBuffer bb = ByteBuffer.allocate(peaks.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (float v : peaks) {
            bb.putFloat(v);
        }
        ContentValues cv = new ContentValues();
        cv.put("path", filePath);
        cv.put("peaks", bb.array());
        getWritableDatabase().insertWithOnConflict(
                TABLE_WAVEFORM_CACHE, null, cv, SQLiteDatabase.CONFLICT_REPLACE
        );
    }

    public float[] getWaveformPeaks(String filePath) {
        if (filePath == null) return null;
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT peaks FROM " + TABLE_WAVEFORM_CACHE + " WHERE path = ? LIMIT 1",
                new String[]{filePath}
        );
        try {
            if (!c.moveToFirst()) return null;
            byte[] blob = c.getBlob(0);
            if (blob == null || blob.length == 0 || (blob.length % 4) != 0) return null;
            int count = blob.length / 4;
            float[] out = new float[count];
            ByteBuffer bb = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < count; i++) {
                out[i] = bb.getFloat();
            }
            return out;
        } finally {
            c.close();
        }
    }

    private List<Track> queryTracks(String sql, String[] args) {
        List<Track> list = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(sql, args);
        try {
            while (c.moveToNext()) {
                list.add(readTrackFromCursor(c, 0));
            }
        } finally {
            c.close();
        }
        return list;
    }

    private Track readTrackFromCursor(Cursor c, int offset) {
        return new Track(
                c.getLong(offset),
                c.getString(offset + 1),
                c.getString(offset + 2),
                c.getString(offset + 3),
                c.getString(offset + 4),
                c.getString(offset + 5),
                c.getLong(offset + 6),
                c.getString(offset + 7),
                c.getInt(offset + 8),
                c.getInt(offset + 9),
                c.getLong(offset + 10),
                c.getInt(offset + 11),
                c.getLong(offset + 12)
        );
    }
}
