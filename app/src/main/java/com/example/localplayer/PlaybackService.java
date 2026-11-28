package com.example.localplayer;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Binder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

public class PlaybackService extends Service implements AudioManager.OnAudioFocusChangeListener {

    public interface PlaybackListener {
        void onTrackChanged(Track track, int index, int total, boolean inQueueMode, int pendingQueue);
        void onPlaybackStateChanged(boolean isPlaying);
        void onModesChanged(boolean shuffleEnabled, int repeatMode, int pendingQueue);
        void onSleepTimerChanged(long remainingMs, boolean playToEnd, boolean waitingForTrackEnd);
    }

    public class LocalBinder extends Binder {
        public PlaybackService getService() {
            return PlaybackService.this;
        }
    }

    private static final int NOTIFICATION_ID = 101;
    private static final int FADE_DURATION_MS = 150;
    private static final int FADE_STEPS = 10;
    private static final int FADE_STEP_DELAY_MS = FADE_DURATION_MS / FADE_STEPS;

    private final IBinder binder = new LocalBinder();
    private HandlerThread cmdThread;
    private Handler cmdHandler;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private AudioManager audioManager;
    private NotificationManager notificationManager;
    private LibraryDbHelper dbHelper;
    private PlaybackQueueManager queueManager;
    private MediaSessionController mediaSessionController;
    private SleepTimerController sleepTimerController;

    private MediaPlayer currentPlayer;
    private MediaPlayer nextPlayer;
    private Bitmap currentArtBitmap;

    private boolean isPrepared = false;
    private boolean isPlayingState = false;
    private boolean hasAudioFocus = false;
    private boolean resumeOnFocusGain = false;
    private long pendingRestorePosMs = 0L;

    private Runnable activeFadeRunnable;
    private PlaybackListener listener;

    private final BroadcastReceiver noisyReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) {
                hardPause();
            }
        }
    };

    private final MediaPlayer.OnCompletionListener completionListener = new MediaPlayer.OnCompletionListener() {
        @Override
        public void onCompletion(MediaPlayer mp) {
            cmdHandler.post(new Runnable() {
                @Override
                public void run() {
                    handleGaplessCompletionLocked(mp);
                }
            });
        }
    };

    private final MediaPlayer.OnErrorListener errorListener = new MediaPlayer.OnErrorListener() {
        @Override
        public boolean onError(MediaPlayer mp, int what, int extra) {
            cmdHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (mp == currentPlayer) {
                        Track next = queueManager.advanceToNext(true);
                        if (next != null) {
                            startTrackLocked(next, 0L);
                        } else {
                            stopLocked();
                        }
                    } else if (mp == nextPlayer) {
                        releaseNextPlayerLocked();
                    }
                }
            });
            return true;
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        notificationManager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        dbHelper = new LibraryDbHelper(this);
        queueManager = new PlaybackQueueManager(this, dbHelper);
        mediaSessionController = new MediaSessionController(this, this);

        cmdThread = new HandlerThread("PlaybackCmdThread");
        cmdThread.start();
        cmdHandler = new Handler(cmdThread.getLooper());

        sleepTimerController = new SleepTimerController(cmdHandler, new SleepTimerController.OnSleepTriggeredListener() {
            @Override
            public void onSleepSoftPause() {
                softPauseLocked();
                showToastOnMain("Sleep timer: playback paused");
            }

            @Override
            public void onSleepWaitForTrackEnd() {
                releaseNextPlayerLocked();
                showToastOnMain("Sleep timer: pausing after current track");
            }

            @Override
            public void onSleepTimerUpdated(long remainingMs, boolean playToEnd, boolean waitingForTrackEnd) {
                notifySleepTimerLocked(remainingMs, playToEnd, waitingForTrackEnd);
            }
        });

        registerReceiver(noisyReceiver, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));

        cmdHandler.post(new Runnable() {
            @Override
            public void run() {
                restoreSavedSessionLocked();
            }
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getAction() != null) {
            String action = intent.getAction();
            if (MediaSessionController.ACTION_PREV.equals(action)) {
                playPrevious();
            } else if (MediaSessionController.ACTION_TOGGLE.equals(action)) {
                togglePlayPause();
            } else if (MediaSessionController.ACTION_NEXT.equals(action)) {
                playNext();
            } else if (MediaSessionController.ACTION_CLOSE.equals(action)) {
                stopPlayback();
            }
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onDestroy() {
        try {
            unregisterReceiver(noisyReceiver);
        } catch (Exception ignored) {
        }

        if (sleepTimerController != null) {
            sleepTimerController.clear();
        }
        if (cmdHandler != null) {
            cmdHandler.post(new Runnable() {
                @Override
                public void run() {
                    persistCurrentPositionLocked(false);
                    queueManager.saveSessionState();
                    stopLocked();
                    abandonAudioFocusLocked();
                }
            });
        }
        if (mediaSessionController != null) {
            mediaSessionController.release();
        }
        if (cmdThread != null) {
            cmdThread.quitSafely();
        }
        if (dbHelper != null) {
            dbHelper.close();
        }
        super.onDestroy();
    }

    public void setPlaybackListener(PlaybackListener l) {
        this.listener = l;
        cmdHandler.post(new Runnable() {
            @Override
            public void run() {
                notifyTrackChangedLocked();
                notifyPlaybackStateLocked();
                notifyModesChangedLocked();
                notifySleepTimerLocked(
                        sleepTimerController.getRemainingMs(),
                        sleepTimerController.isPlayToEnd(),
                        sleepTimerController.isWaitingForTrackEnd()
                );
            }
        });
    }

    public void setQueueAndPlay(final List<Track> tracks,
                                final int startIndex,
                                final String sourceType,
                                final String sourceKey) {
        final List<Track> copy = tracks != null ? new ArrayList<>(tracks) : new ArrayList<Track>();
        cmdHandler.post(new Runnable() {
            @Override
            public void run() {
                persistCurrentPositionLocked(false);
                queueManager.setEntityList(copy, startIndex, sourceType, sourceKey);
                Track active = queueManager.getCurrentTrack();
                if (active == null) {
                    stopLocked();
                    return;
                }
                startTrackLocked(active, 0L);
            }
        });
    }

    public void enqueueTrack(final long trackId) {
        cmdHandler.post(new Runnable() {
            @Override
            public void run() {
                queueManager.enqueueTrack(trackId);
                prepareNextPlayerLocked();
                notifyModesChangedLocked();
                notifyTrackChangedLocked();
            }
        });
    }

    public void toggleShuffle() {
        cmdHandler.post(new Runnable() {
            @Override
            public void run() {
                queueManager.toggleShuffle();
                prepareNextPlayerLocked();
                notifyModesChangedLocked();
                notifyTrackChangedLocked();
            }
        });
    }

    public void cycleRepeatMode() {
        cmdHandler.post(new Runnable() {
            @Override
            public void run() {
                queueManager.cycleRepeatMode();
                prepareNextPlayerLocked();
                notifyModesChangedLocked();
            }
        });
    }

    public void scheduleSleepTimer(final int minutes, final boolean playToEnd) {
        cmdHandler.post(new Runnable() {
            @Override
            public void run() {
                sleepTimerController.schedule(minutes, playToEnd);
                if (!sleepTimerController.isWaitingForTrackEnd()) {
                    prepareNextPlayerLocked();
                }
            }
        });
    }

    public void cancelSleepTimer() {
        cmdHandler.post(new Runnable() {
            @Override
            public void run() {
                sleepTimerController.clear();
                prepareNextPlayerLocked();
            }
        });
    }

    public void togglePlayPause() {
        cmdHandler.post(new Runnable() {
            @Override
            public void run() {
                if (queueManager.isEmpty()) return;

                if (currentPlayer == null || !isPrepared) {
                    Track active = queueManager.getCurrentTrack();
                    if (active != null) {
                        long resumePos = pendingRestorePosMs;
                        pendingRestorePosMs = 0L;
                        startTrackLocked(active, resumePos);
                    }
                    return;
                }

                if (isPlayingState) {
                    softPauseLocked();
                } else {
                    softResumeLocked();
                }
            }
        });
    }

    public void hardPause() {
        cmdHandler.post(new Runnable() {
            @Override
            public void run() {
                hardPauseLocked();
            }
        });
    }

    public void playNext() {
        cmdHandler.post(new Runnable() {
            @Override
            public void run() {
                if (queueManager.isEmpty()) return;
                persistCurrentPositionLocked(false);
                Track next = queueManager.advanceToNext(false);
                if (next != null) {
                    startTrackLocked(next, 0L);
                } else {
                    stopLocked();
                }
            }
        });
    }

    public void playPrevious() {
        cmdHandler.post(new Runnable() {
            @Override
            public void run() {
                if (queueManager.isEmpty()) return;
                if (currentPlayer != null && isPrepared) {
                    try {
                        if (currentPlayer.getCurrentPosition() > 3000) {
                            currentPlayer.seekTo(0);
                            mediaSessionController.updatePlaybackState(isPlayingState, 0L);
                            return;
                        }
                    } catch (IllegalStateException ignored) {
                    }
                }
                persistCurrentPositionLocked(false);
                Track prev = queueManager.moveToPrevious();
                if (prev != null) {
                    startTrackLocked(prev, 0L);
                }
            }
        });
    }

    public void seekTo(final int positionMs) {
        cmdHandler.post(new Runnable() {
            @Override
            public void run() {
                if (currentPlayer != null && isPrepared) {
                    try {
                        int dur = currentPlayer.getDuration();
                        int target = Math.max(0, dur > 0 ? Math.min(positionMs, dur) : positionMs);
                        currentPlayer.seekTo(target);
                        mediaSessionController.updatePlaybackState(isPlayingState, target);
                    } catch (IllegalStateException ignored) {
                    }
                } else {
                    pendingRestorePosMs = Math.max(0, positionMs);
                }
            }
        });
    }

    public void seekRelative(final int deltaMs) {
        cmdHandler.post(new Runnable() {
            @Override
            public void run() {
                if (currentPlayer != null && isPrepared) {
                    try {
                        int dur = currentPlayer.getDuration();
                        int pos = currentPlayer.getCurrentPosition();
                        int target = Math.max(0, dur > 0 ? Math.min(pos + deltaMs, dur) : pos + deltaMs);
                        currentPlayer.seekTo(target);
                        mediaSessionController.updatePlaybackState(isPlayingState, target);
                    } catch (IllegalStateException ignored) {
                    }
                }
            }
        });
    }

    public void stopPlayback() {
        cmdHandler.post(new Runnable() {
            @Override
            public void run() {
                stopLocked();
                abandonAudioFocusLocked();
            }
        });
    }

    public int getCurrentPositionMs() {
        MediaPlayer mp = currentPlayer;
        if (mp != null && isPrepared) {
            try {
                return mp.getCurrentPosition();
            } catch (IllegalStateException ignored) {
            }
        }
        return (int) pendingRestorePosMs;
    }

    public int getDurationMs() {
        MediaPlayer mp = currentPlayer;
        if (mp != null && isPrepared) {
            try {
                return mp.getDuration();
            } catch (IllegalStateException ignored) {
            }
        }
        Track t = queueManager.getCurrentTrack();
        return t != null ? (int) t.durationMs : 0;
    }

    public boolean isPlaying() {
        return isPlayingState;
    }

    public Track getCurrentTrack() {
        return queueManager.getCurrentTrack();
    }

    public boolean isShuffleEnabled() {
        return queueManager.isShuffleEnabled();
    }

    public int getRepeatMode() {
        return queueManager.getRepeatMode();
    }

    public boolean isSleepTimerActive() {
        return sleepTimerController.isActive();
    }

    private void restoreSavedSessionLocked() {
        PlaybackQueueManager.RestoredSession restored = queueManager.restoreLastSession();
        if (restored != null && restored.track != null) {
            pendingRestorePosMs = Math.max(0L, restored.lastPosMs);
            currentArtBitmap = TwoStageScanner.loadEmbeddedArt(restored.track.path, 384);
            mediaSessionController.updateMetadata(restored.track, currentArtBitmap);
            mediaSessionController.updatePlaybackState(false, pendingRestorePosMs);
            notifyTrackChangedLocked();
            notifyModesChangedLocked();
        }
    }

    private void startTrackLocked(Track track, long seekPosMs) {
        cancelFadeLocked();
        if (track == null) {
            stopLocked();
            return;
        }
        if (!requestAudioFocusLocked()) {
            return;
        }

        releaseAllPlayersLocked();

        MediaPlayer mp = new MediaPlayer();
        try {
            mp.setWakeMode(getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
            mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
            mp.setDataSource(track.path);
            mp.prepare();
            mp.setOnCompletionListener(completionListener);
            mp.setOnErrorListener(errorListener);

            int dur = mp.getDuration();
            if (seekPosMs > 0L && (dur <= 0 || seekPosMs < dur - 500L)) {
                mp.seekTo((int) seekPosMs);
            }

            mp.setVolume(0f, 0f);
            mp.start();

            currentPlayer = mp;
            isPrepared = true;
            isPlayingState = true;
            resumeOnFocusGain = false;
            pendingRestorePosMs = 0L;

            fadeVolumeLocked(currentPlayer, 0f, 1f, null);
            prepareNextPlayerLocked();

            currentArtBitmap = TwoStageScanner.loadEmbeddedArt(track.path, 384);
            mediaSessionController.updateMetadata(track, currentArtBitmap);
            mediaSessionController.updatePlaybackState(true, seekPosMs);

            Notification notif = mediaSessionController.buildMediaNotification(track, currentArtBitmap, true);
            startForeground(NOTIFICATION_ID, notif);

            queueManager.saveSessionState();
            notifyTrackChangedLocked();
            notifyPlaybackStateLocked();
            notifyModesChangedLocked();
        } catch (Exception e) {
            try {
                mp.release();
            } catch (Exception ignored) {
            }
            isPrepared = false;
            isPlayingState = false;
            notifyPlaybackStateLocked();
        }
    }

    private void prepareNextPlayerLocked() {
        releaseNextPlayerLocked();
        if (currentPlayer == null || !isPrepared) return;
        if (sleepTimerController != null && sleepTimerController.isWaitingForTrackEnd()) {
            return;
        }

        Track nextTrack = queueManager.peekNextTrack(true);
        if (nextTrack == null) {
            return;
        }

        MediaPlayer np = new MediaPlayer();
        try {
            np.setWakeMode(getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
            np.setAudioStreamType(AudioManager.STREAM_MUSIC);
            np.setDataSource(nextTrack.path);
            np.prepare();
            np.setOnErrorListener(errorListener);
            currentPlayer.setNextMediaPlayer(np);
            nextPlayer = np;
        } catch (Exception e) {
            try {
                np.release();
            } catch (Exception ignored) {
            }
            nextPlayer = null;
        }
    }

    private void handleGaplessCompletionLocked(MediaPlayer finishedPlayer) {
        if (finishedPlayer != currentPlayer) {
            return;
        }

        persistCurrentPositionLocked(true);

        if (sleepTimerController.consumePendingTrackEndPause()) {
            try {
                finishedPlayer.setOnCompletionListener(null);
                finishedPlayer.setOnErrorListener(null);
                finishedPlayer.release();
            } catch (Exception ignored) {
            }
            releaseNextPlayerLocked();
            currentPlayer = null;
            isPrepared = false;
            isPlayingState = false;
            stopForeground(false);
            updatePausedNotificationLocked();
            notifyPlaybackStateLocked();
            return;
        }

        MediaPlayer promoted = nextPlayer;
        nextPlayer = null;

        try {
            finishedPlayer.setOnCompletionListener(null);
            finishedPlayer.setOnErrorListener(null);
            finishedPlayer.release();
        } catch (Exception ignored) {
        }

        boolean wasInQueueMode = queueManager.isInQueueMode();
        Track nextTrack = queueManager.advanceToNext(true);

        if (wasInQueueMode && !queueManager.isInQueueMode()) {
            showToastOnMain("Queue finished — returning to library");
        }

        if (promoted != null && nextTrack != null) {
            currentPlayer = promoted;
            currentPlayer.setOnCompletionListener(completionListener);
            currentPlayer.setOnErrorListener(errorListener);
            isPrepared = true;
            isPlayingState = true;

            prepareNextPlayerLocked();

            currentArtBitmap = TwoStageScanner.loadEmbeddedArt(nextTrack.path, 384);
            mediaSessionController.updateMetadata(nextTrack, currentArtBitmap);
            mediaSessionController.updatePlaybackState(true, 0L);

            Notification notif = mediaSessionController.buildMediaNotification(nextTrack, currentArtBitmap, true);
            startForeground(NOTIFICATION_ID, notif);

            notifyTrackChangedLocked();
            notifyPlaybackStateLocked();
            notifyModesChangedLocked();
        } else if (nextTrack != null) {
            startTrackLocked(nextTrack, 0L);
        } else {
            currentPlayer = null;
            isPrepared = false;
            isPlayingState = false;
            stopForeground(false);
            updatePausedNotificationLocked();
            notifyPlaybackStateLocked();
        }
    }

    private void softPauseLocked() {
        cancelFadeLocked();
        if (currentPlayer == null || !isPrepared || !isPlayingState) return;

        isPlayingState = false;
        notifyPlaybackStateLocked();
        persistCurrentPositionLocked(false);

        final long pausedPos = getCurrentPositionMs();
        mediaSessionController.updatePlaybackState(false, pausedPos);

        final MediaPlayer target = currentPlayer;
        fadeVolumeLocked(target, 1f, 0f, new Runnable() {
            @Override
            public void run() {
                if (target == currentPlayer && !isPlayingState) {
                    try {
                        if (target.isPlaying()) {
                            target.pause();
                        }
                    } catch (IllegalStateException ignored) {
                    }
                    stopForeground(false);
                    updatePausedNotificationLocked();
                }
            }
        });
    }

    private void softResumeLocked() {
        cancelFadeLocked();
        if (currentPlayer == null || !isPrepared || isPlayingState) return;
        if (!requestAudioFocusLocked()) return;

        try {
            currentPlayer.setVolume(0f, 0f);
            currentPlayer.start();
            isPlayingState = true;
            resumeOnFocusGain = false;

            fadeVolumeLocked(currentPlayer, 0f, 1f, null);
            mediaSessionController.updatePlaybackState(true, getCurrentPositionMs());

            Notification notif = mediaSessionController.buildMediaNotification(
                    queueManager.getCurrentTrack(), currentArtBitmap, true
            );
            startForeground(NOTIFICATION_ID, notif);
            notifyPlaybackStateLocked();
        } catch (IllegalStateException ignored) {
        }
    }

    private void hardPauseLocked() {
        cancelFadeLocked();
        if (currentPlayer != null && isPrepared) {
            try {
                if (currentPlayer.isPlaying()) {
                    currentPlayer.pause();
                }
                currentPlayer.setVolume(1f, 1f);
            } catch (IllegalStateException ignored) {
            }
        }
        persistCurrentPositionLocked(false);
        isPlayingState = false;
        mediaSessionController.updatePlaybackState(false, getCurrentPositionMs());
        stopForeground(false);
        updatePausedNotificationLocked();
        notifyPlaybackStateLocked();
    }

    private void stopLocked() {
        cancelFadeLocked();
        persistCurrentPositionLocked(false);
        releaseAllPlayersLocked();
        isPrepared = false;
        isPlayingState = false;
        resumeOnFocusGain = false;
        mediaSessionController.updatePlaybackState(false, 0L);
        stopForeground(true);
        notificationManager.cancel(NOTIFICATION_ID);
        notifyPlaybackStateLocked();
    }

    private void updatePausedNotificationLocked() {
        Track track = queueManager.getCurrentTrack();
        if (track != null) {
            Notification notif = mediaSessionController.buildMediaNotification(track, currentArtBitmap, false);
            notificationManager.notify(NOTIFICATION_ID, notif);
        }
    }

    private void fadeVolumeLocked(final MediaPlayer mp,
                                  final float startVol,
                                  final float endVol,
                                  final Runnable onDone) {
        final int[] step = {0};
        activeFadeRunnable = new Runnable() {
            @Override
            public void run() {
                if (mp != currentPlayer || !isPrepared) {
                    return;
                }
                step[0]++;
                float fraction = (float) step[0] / (float) FADE_STEPS;
                float vol = startVol + (endVol - startVol) * fraction;
                try {
                    mp.setVolume(vol, vol);
                } catch (IllegalStateException ignored) {
                    return;
                }

                if (step[0] < FADE_STEPS) {
                    cmdHandler.postDelayed(this, FADE_STEP_DELAY_MS);
                } else {
                    activeFadeRunnable = null;
                    if (onDone != null) {
                        onDone.run();
                    }
                }
            }
        };
        cmdHandler.postDelayed(activeFadeRunnable, FADE_STEP_DELAY_MS);
    }

    private void cancelFadeLocked() {
        if (activeFadeRunnable != null) {
            cmdHandler.removeCallbacks(activeFadeRunnable);
            activeFadeRunnable = null;
        }
    }

    private void releaseNextPlayerLocked() {
        if (currentPlayer != null && isPrepared) {
            try {
                currentPlayer.setNextMediaPlayer(null);
            } catch (Exception ignored) {
            }
        }
        if (nextPlayer != null) {
            try {
                nextPlayer.setOnCompletionListener(null);
                nextPlayer.setOnErrorListener(null);
                nextPlayer.release();
            } catch (Exception ignored) {
            }
            nextPlayer = null;
        }
    }

    private void releaseAllPlayersLocked() {
        releaseNextPlayerLocked();
        if (currentPlayer != null) {
            try {
                currentPlayer.setOnCompletionListener(null);
                currentPlayer.setOnErrorListener(null);
                if (isPrepared && currentPlayer.isPlaying()) {
                    currentPlayer.stop();
                }
                currentPlayer.release();
            } catch (Exception ignored) {
            }
            currentPlayer = null;
        }
    }

    private void persistCurrentPositionLocked(boolean trackCompleted) {
        Track t = queueManager.getCurrentTrack();
        if (t == null || t.id <= 0L) return;

        long pos = 0L;
        if (!trackCompleted && currentPlayer != null && isPrepared) {
            try {
                pos = currentPlayer.getCurrentPosition();
            } catch (IllegalStateException ignored) {
            }
        }
        try {
            dbHelper.updateLastPos(t.id, pos, trackCompleted);
        } catch (Exception ignored) {
        }
    }

    private boolean requestAudioFocusLocked() {
        if (hasAudioFocus) return true;
        int res = audioManager.requestAudioFocus(
                this,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
        );
        hasAudioFocus = (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        return hasAudioFocus;
    }

    private void abandonAudioFocusLocked() {
        if (hasAudioFocus) {
            audioManager.abandonAudioFocus(this);
            hasAudioFocus = false;
        }
    }

    @Override
    public void onAudioFocusChange(final int focusChange) {
        cmdHandler.post(new Runnable() {
            @Override
            public void run() {
                switch (focusChange) {
                    case AudioManager.AUDIOFOCUS_LOSS:
                        hasAudioFocus = false;
                        resumeOnFocusGain = false;
                        hardPauseLocked();
                        break;
                    case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                        if (isPlayingState) {
                            resumeOnFocusGain = true;
                            hardPauseLocked();
                        }
                        break;
                    case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                        if (currentPlayer != null && isPrepared && isPlayingState) {
                            try {
                                currentPlayer.setVolume(0.25f, 0.25f);
                            } catch (IllegalStateException ignored) {
                            }
                        }
                        break;
                    case AudioManager.AUDIOFOCUS_GAIN:
                        hasAudioFocus = true;
                        if (resumeOnFocusGain) {
                            resumeOnFocusGain = false;
                            softResumeLocked();
                        } else if (currentPlayer != null && isPrepared && isPlayingState) {
                            try {
                                currentPlayer.setVolume(1f, 1f);
                            } catch (IllegalStateException ignored) {
                            }
                        }
                        break;
                }
            }
        });
    }

    private void showToastOnMain(final String msg) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(PlaybackService.this, msg, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void notifyTrackChangedLocked() {
        PlaybackListener l = listener;
        if (l != null) {
            l.onTrackChanged(
                    queueManager.getCurrentTrack(),
                    queueManager.getDisplayIndex(),
                    queueManager.getDisplayTotal(),
                    queueManager.isInQueueMode(),
                    queueManager.getPendingQueueCount()
            );
        }
    }

    private void notifyPlaybackStateLocked() {
        PlaybackListener l = listener;
        if (l != null) {
            l.onPlaybackStateChanged(isPlayingState);
        }
    }

    private void notifyModesChangedLocked() {
        PlaybackListener l = listener;
        if (l != null) {
            l.onModesChanged(
                    queueManager.isShuffleEnabled(),
                    queueManager.getRepeatMode(),
                    queueManager.getPendingQueueCount()
            );
        }
    }

    private void notifySleepTimerLocked(long remainingMs, boolean playToEnd, boolean waitingForTrackEnd) {
        PlaybackListener l = listener;
        if (l != null) {
            l.onSleepTimerChanged(remainingMs, playToEnd, waitingForTrackEnd);
        }
    }
}
