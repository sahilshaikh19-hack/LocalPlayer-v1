package com.example.localplayer;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;

public class MediaSessionController {

    public static final String ACTION_PREV = "com.example.localplayer.ACTION_PREV";
    public static final String ACTION_TOGGLE = "com.example.localplayer.ACTION_TOGGLE";
    public static final String ACTION_NEXT = "com.example.localplayer.ACTION_NEXT";
    public static final String ACTION_CLOSE = "com.example.localplayer.ACTION_CLOSE";

    private static final long HEADSET_MULTI_TAP_WINDOW_MS = 380L;

    private final Context context;
    private final PlaybackService service;
    private final MediaSession mediaSession;
    private final Handler tapHandler = new Handler(Looper.getMainLooper());
    private int headsetTapCount = 0;

    private final Runnable headsetTapDispatcher = new Runnable() {
        @Override
        public void run() {
            int taps = headsetTapCount;
            headsetTapCount = 0;
            if (taps == 1) {
                service.togglePlayPause();
            } else if (taps == 2) {
                service.playNext();
            } else if (taps >= 3) {
                service.playPrevious();
            }
        }
    };

    public MediaSessionController(Context context, PlaybackService service) {
        this.context = context.getApplicationContext();
        this.service = service;

        this.mediaSession = new MediaSession(this.context, "LocalPlayerSession");
        this.mediaSession.setFlags(
                MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                        | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
        );

        this.mediaSession.setCallback(new MediaSession.Callback() {
            @Override
            public boolean onMediaButtonEvent(Intent mediaButtonIntent) {
                if (mediaButtonIntent == null) {
                    return super.onMediaButtonEvent(mediaButtonIntent);
                }
                KeyEvent event = mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                if (event == null) {
                    return super.onMediaButtonEvent(mediaButtonIntent);
                }
                if (event.getAction() != KeyEvent.ACTION_DOWN || event.getRepeatCount() > 0) {
                    return true;
                }

                int keyCode = event.getKeyCode();
                switch (keyCode) {
                    case KeyEvent.KEYCODE_HEADSETHOOK:
                    case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                        registerHeadsetTap();
                        return true;
                    case KeyEvent.KEYCODE_MEDIA_PLAY:
                        if (!service.isPlaying()) {
                            service.togglePlayPause();
                        }
                        return true;
                    case KeyEvent.KEYCODE_MEDIA_PAUSE:
                        if (service.isPlaying()) {
                            service.togglePlayPause();
                        }
                        return true;
                    case KeyEvent.KEYCODE_MEDIA_NEXT:
                        service.playNext();
                        return true;
                    case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                        service.playPrevious();
                        return true;
                    case KeyEvent.KEYCODE_MEDIA_STOP:
                        service.stopPlayback();
                        return true;
                    default:
                        return super.onMediaButtonEvent(mediaButtonIntent);
                }
            }

            @Override
            public void onPlay() {
                if (!service.isPlaying()) {
                    service.togglePlayPause();
                }
            }

            @Override
            public void onPause() {
                if (service.isPlaying()) {
                    service.togglePlayPause();
                }
            }

            @Override
            public void onStop() {
                service.stopPlayback();
            }

            @Override
            public void onSkipToNext() {
                service.playNext();
            }

            @Override
            public void onSkipToPrevious() {
                service.playPrevious();
            }

            @Override
            public void onSeekTo(long pos) {
                service.seekTo((int) pos);
            }
        });

        this.mediaSession.setActive(true);
    }

    private void registerHeadsetTap() {
        headsetTapCount++;
        tapHandler.removeCallbacks(headsetTapDispatcher);
        if (headsetTapCount >= 3) {
            headsetTapDispatcher.run();
        } else {
            tapHandler.postDelayed(headsetTapDispatcher, HEADSET_MULTI_TAP_WINDOW_MS);
        }
    }

    public void updateMetadata(Track track, Bitmap albumArt) {
        if (track == null) {
            mediaSession.setMetadata(null);
            return;
        }
        MediaMetadata.Builder builder = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, track.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, track.artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, track.album)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, track.durationMs);

        if (albumArt != null) {
            builder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, albumArt);
        }
        mediaSession.setMetadata(builder.build());
    }

    public void updatePlaybackState(boolean isPlaying, long positionMs) {
        long actions = PlaybackState.ACTION_PLAY
                | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SKIP_TO_NEXT
                | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_SEEK_TO
                | PlaybackState.ACTION_STOP;

        int state = isPlaying ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        float speed = isPlaying ? 1.0f : 0.0f;

        PlaybackState playbackState = new PlaybackState.Builder()
                .setActions(actions)
                .setState(state, Math.max(0L, positionMs), speed)
                .build();
        mediaSession.setPlaybackState(playbackState);
    }

    public Notification buildMediaNotification(Track track, Bitmap albumArt, boolean isPlaying) {
        Intent openIntent = new Intent(context, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentPi = PendingIntent.getActivity(
                context, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT
        );

        PendingIntent prevPi = createServiceAction(ACTION_PREV, 1);
        PendingIntent togglePi = createServiceAction(ACTION_TOGGLE, 2);
        PendingIntent nextPi = createServiceAction(ACTION_NEXT, 3);
        PendingIntent closePi = createServiceAction(ACTION_CLOSE, 4);

        String title = track != null ? track.title : context.getString(R.string.app_name);
        String artist = track != null ? track.artist : "";
        String subText = track != null ? track.album : "";

        Notification.MediaStyle style = new Notification.MediaStyle()
                .setMediaSession(mediaSession.getSessionToken())
                .setShowActionsInCompactView(0, 1, 2);

        Notification.Builder builder = new Notification.Builder(context)
                .setSmallIcon(isPlaying ? R.drawable.ic_play : R.drawable.ic_pause)
                .setContentTitle(title)
                .setContentText(artist)
                .setSubText(subText)
                .setContentIntent(contentPi)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(isPlaying)
                .setShowWhen(false)
                .setStyle(style)
                .addAction(R.drawable.ic_prev, "Previous", prevPi)
                .addAction(isPlaying ? R.drawable.ic_pause : R.drawable.ic_play,
                        isPlaying ? "Pause" : "Play", togglePi)
                .addAction(R.drawable.ic_next, "Next", nextPi)
                .addAction(R.drawable.ic_close, "Close", closePi);

        if (albumArt != null) {
            builder.setLargeIcon(albumArt);
        }

        return builder.build();
    }

    private PendingIntent createServiceAction(String action, int requestCode) {
        Intent intent = new Intent(context, PlaybackService.class);
        intent.setAction(action);
        return PendingIntent.getService(
                context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT
        );
    }

    public void release() {
        tapHandler.removeCallbacks(headsetTapDispatcher);
        mediaSession.setActive(false);
        mediaSession.release();
    }
}
