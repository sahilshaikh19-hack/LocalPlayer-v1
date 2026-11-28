package com.example.localplayer;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class PlaybackQueueManager {

    public static final int REPEAT_OFF = 0;
    public static final int REPEAT_LIST = 1;
    public static final int REPEAT_SONG = 2;

    public static final String SOURCE_ALL = "ALL";
    public static final String SOURCE_FOLDER = "FOLDER";
    public static final String SOURCE_CUSTOM = "CUSTOM";

    private static final String PREFS_NAME = "player_state_prefs";
    private static final String KEY_SHUFFLE = "shuffle";
    private static final String KEY_REPEAT = "repeat";
    private static final String KEY_LAST_TRACK_ID = "last_track_id";
    private static final String KEY_SOURCE_TYPE = "source_type";
    private static final String KEY_SOURCE_KEY = "source_key";

    public static final class RestoredSession {
        public final Track track;
        public final long lastPosMs;

        public RestoredSession(Track track, long lastPosMs) {
            this.track = track;
            this.lastPosMs = lastPosMs;
        }
    }

    private final SharedPreferences prefs;
    private final LibraryDbHelper db;

    private final List<Track> entityTracks = new ArrayList<>();
    private final List<Integer> playOrder = new ArrayList<>();
    private int orderCursor = -1;

    private boolean shuffleEnabled;
    private int repeatMode;
    private boolean inQueueMode = false;
    private Track activeQueuedTrack = null;

    private String sourceType = SOURCE_ALL;
    private String sourceKey = "";

    public PlaybackQueueManager(Context context, LibraryDbHelper db) {
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.db = db;
        this.shuffleEnabled = prefs.getBoolean(KEY_SHUFFLE, false);
        this.repeatMode = prefs.getInt(KEY_REPEAT, REPEAT_LIST);
    }

    public void setEntityList(List<Track> tracks, int startTrackIndex, String sourceType, String sourceKey) {
        entityTracks.clear();
        if (tracks != null) {
            entityTracks.addAll(tracks);
        }
        this.sourceType = sourceType != null ? sourceType : SOURCE_CUSTOM;
        this.sourceKey = sourceKey != null ? sourceKey : "";
        this.inQueueMode = false;
        this.activeQueuedTrack = null;

        if (entityTracks.isEmpty()) {
            playOrder.clear();
            orderCursor = -1;
            return;
        }

        int clamped = Math.max(0, Math.min(startTrackIndex, entityTracks.size() - 1));
        rebuildPlayOrder(clamped);
        saveSessionState();
    }

    public boolean toggleShuffle() {
        shuffleEnabled = !shuffleEnabled;
        prefs.edit().putBoolean(KEY_SHUFFLE, shuffleEnabled).apply();
        int anchorEntityIndex = getActiveEntityIndex();
        rebuildPlayOrder(Math.max(0, anchorEntityIndex));
        return shuffleEnabled;
    }

    public int cycleRepeatMode() {
        repeatMode = (repeatMode + 1) % 3;
        prefs.edit().putInt(KEY_REPEAT, repeatMode).apply();
        return repeatMode;
    }

    public boolean isShuffleEnabled() {
        return shuffleEnabled;
    }

    public int getRepeatMode() {
        return repeatMode;
    }

    public boolean isInQueueMode() {
        return inQueueMode;
    }

    public int getPendingQueueCount() {
        return db.getPendingQueueCount();
    }

    public void enqueueTrack(long folderFileId) {
        db.enqueueTrack(folderFileId);
    }

    public void clearQueue() {
        db.clearPendingQueue();
        inQueueMode = false;
        activeQueuedTrack = null;
    }

    public Track getCurrentTrack() {
        if (inQueueMode && activeQueuedTrack != null) {
            return activeQueuedTrack;
        }
        int entityIdx = getActiveEntityIndex();
        if (entityIdx >= 0 && entityIdx < entityTracks.size()) {
            return entityTracks.get(entityIdx);
        }
        return null;
    }

    public int getDisplayIndex() {
        return inQueueMode ? 0 : Math.max(0, orderCursor);
    }

    public int getDisplayTotal() {
        if (inQueueMode) {
            return 1 + db.getPendingQueueCount();
        }
        return entityTracks.size();
    }

    public boolean isEmpty() {
        return entityTracks.isEmpty() && activeQueuedTrack == null && db.getPendingQueueCount() == 0;
    }

    public Track peekNextTrack(boolean isAutoAdvance) {
        Track current = getCurrentTrack();
        if (isAutoAdvance && repeatMode == REPEAT_SONG && current != null) {
            return current;
        }

        Track queued = db.peekNextQueuedTrack();
        if (queued != null) {
            return queued;
        }

        if (playOrder.isEmpty()) {
            return null;
        }

        int nextCursor = orderCursor + 1;
        if (nextCursor < playOrder.size()) {
            return entityTracks.get(playOrder.get(nextCursor));
        }

        if (repeatMode == REPEAT_LIST) {
            return entityTracks.get(playOrder.get(0));
        }
        return null;
    }

    public Track advanceToNext(boolean isAutoAdvance) {
        Track current = getCurrentTrack();
        if (isAutoAdvance && repeatMode == REPEAT_SONG && current != null) {
            return current;
        }

        Track queued = db.popNextQueuedTrack();
        if (queued != null) {
            inQueueMode = true;
            activeQueuedTrack = queued;
            saveSessionState();
            return queued;
        }

        inQueueMode = false;
        activeQueuedTrack = null;

        if (playOrder.isEmpty()) {
            return null;
        }

        int nextCursor = orderCursor + 1;
        if (nextCursor < playOrder.size()) {
            orderCursor = nextCursor;
            saveSessionState();
            return getCurrentTrack();
        }

        if (repeatMode == REPEAT_LIST) {
            if (shuffleEnabled && entityTracks.size() > 1) {
                rebuildPlayOrder(-1);
                orderCursor = 0;
            } else {
                orderCursor = 0;
            }
            saveSessionState();
            return getCurrentTrack();
        }

        return null;
    }

    public Track moveToPrevious() {
        if (inQueueMode) {
            inQueueMode = false;
            activeQueuedTrack = null;
            if (orderCursor >= 0 && orderCursor < playOrder.size()) {
                saveSessionState();
                return getCurrentTrack();
            }
        }

        if (playOrder.isEmpty()) {
            return null;
        }

        if (orderCursor > 0) {
            orderCursor--;
        } else if (repeatMode == REPEAT_LIST) {
            orderCursor = playOrder.size() - 1;
        } else {
            orderCursor = 0;
        }

        saveSessionState();
        return getCurrentTrack();
    }

    public void saveSessionState() {
        Track current = getCurrentTrack();
        SharedPreferences.Editor ed = prefs.edit();
        ed.putBoolean(KEY_SHUFFLE, shuffleEnabled);
        ed.putInt(KEY_REPEAT, repeatMode);
        ed.putString(KEY_SOURCE_TYPE, sourceType);
        ed.putString(KEY_SOURCE_KEY, sourceKey);
        if (current != null && current.id > 0) {
            ed.putLong(KEY_LAST_TRACK_ID, current.id);
        }
        ed.apply();
    }

    public RestoredSession restoreLastSession() {
        long lastId = prefs.getLong(KEY_LAST_TRACK_ID, -1L);
        String savedType = prefs.getString(KEY_SOURCE_TYPE, SOURCE_ALL);
        String savedKey = prefs.getString(KEY_SOURCE_KEY, "");

        if (lastId <= 0L) {
            return null;
        }

        List<Track> tracks;
        if (SOURCE_FOLDER.equals(savedType) && savedKey != null && !savedKey.isEmpty()) {
            tracks = db.getTracksInFolder(savedKey);
        } else {
            tracks = db.getAllTracks();
        }

        if (tracks.isEmpty()) {
            tracks = db.getAllTracks();
            savedType = SOURCE_ALL;
            savedKey = "";
        }

        int foundIdx = -1;
        for (int i = 0; i < tracks.size(); i++) {
            if (tracks.get(i).id == lastId) {
                foundIdx = i;
                break;
            }
        }

        if (foundIdx < 0) {
            return null;
        }

        entityTracks.clear();
        entityTracks.addAll(tracks);
        this.sourceType = savedType;
        this.sourceKey = savedKey;
        this.inQueueMode = false;
        this.activeQueuedTrack = null;
        rebuildPlayOrder(foundIdx);

        Track restored = getCurrentTrack();
        long savedPos = restored != null ? db.getTrackLastPos(restored.id) : 0L;
        return restored != null ? new RestoredSession(restored, savedPos) : null;
    }

    private int getActiveEntityIndex() {
        if (orderCursor >= 0 && orderCursor < playOrder.size()) {
            return playOrder.get(orderCursor);
        }
        return -1;
    }

    private void rebuildPlayOrder(int anchorEntityIndex) {
        playOrder.clear();
        int size = entityTracks.size();
        if (size == 0) {
            orderCursor = -1;
            return;
        }

        for (int i = 0; i < size; i++) {
            playOrder.add(i);
        }

        if (shuffleEnabled && size > 1) {
            if (anchorEntityIndex >= 0 && anchorEntityIndex < size) {
                playOrder.remove(Integer.valueOf(anchorEntityIndex));
                Collections.shuffle(playOrder);
                playOrder.add(0, anchorEntityIndex);
                orderCursor = 0;
            } else {
                Collections.shuffle(playOrder);
                orderCursor = 0;
            }
        } else {
            orderCursor = (anchorEntityIndex >= 0 && anchorEntityIndex < size) ? anchorEntityIndex : 0;
        }
    }
}
