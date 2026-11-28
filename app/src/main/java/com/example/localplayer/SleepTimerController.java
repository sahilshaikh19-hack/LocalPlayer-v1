package com.example.localplayer;

import android.os.Handler;

public class SleepTimerController {

    public interface OnSleepTriggeredListener {
        void onSleepSoftPause();
        void onSleepWaitForTrackEnd();
        void onSleepTimerUpdated(long remainingMs, boolean playToEnd, boolean waitingForTrackEnd);
    }

    private final Handler handler;
    private final OnSleepTriggeredListener listener;

    private long targetEndWallMs = 0L;
    private boolean playToEnd = false;
    private boolean waitingForTrackEnd = false;

    private final Runnable expireTask = new Runnable() {
        @Override
        public void run() {
            targetEndWallMs = 0L;
            if (playToEnd) {
                waitingForTrackEnd = true;
                if (listener != null) {
                    listener.onSleepWaitForTrackEnd();
                    listener.onSleepTimerUpdated(0L, true, true);
                }
            } else {
                waitingForTrackEnd = false;
                if (listener != null) {
                    listener.onSleepTimerUpdated(0L, false, false);
                    listener.onSleepSoftPause();
                }
            }
        }
    };

    public SleepTimerController(Handler cmdHandler, OnSleepTriggeredListener listener) {
        this.handler = cmdHandler;
        this.listener = listener;
    }

    public void schedule(int minutes, boolean playLastTrackToEnd) {
        clear();
        if (minutes <= 0) {
            return;
        }
        this.playToEnd = playLastTrackToEnd;
        this.waitingForTrackEnd = false;
        long delayMs = minutes * 60_000L;
        this.targetEndWallMs = System.currentTimeMillis() + delayMs;
        handler.postDelayed(expireTask, delayMs);

        if (listener != null) {
            listener.onSleepTimerUpdated(delayMs, playToEnd, false);
        }
    }

    public boolean consumePendingTrackEndPause() {
        if (!waitingForTrackEnd) {
            return false;
        }
        clear();
        if (listener != null) {
            listener.onSleepSoftPause();
        }
        return true;
    }

    public boolean isWaitingForTrackEnd() {
        return waitingForTrackEnd;
    }

    public boolean isPlayToEnd() {
        return playToEnd;
    }

    public long getRemainingMs() {
        if (targetEndWallMs <= 0L) return 0L;
        return Math.max(0L, targetEndWallMs - System.currentTimeMillis());
    }

    public boolean isActive() {
        return waitingForTrackEnd || getRemainingMs() > 0L;
    }

    public void clear() {
        handler.removeCallbacks(expireTask);
        targetEndWallMs = 0L;
        playToEnd = false;
        waitingForTrackEnd = false;
        if (listener != null) {
            listener.onSleepTimerUpdated(0L, false, false);
        }
    }
}
