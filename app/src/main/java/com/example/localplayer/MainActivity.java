package com.example.localplayer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements PlaybackService.PlaybackListener {

    private static final int SCENE_PLAYING = 0;
    private static final int SCENE_LIBRARY = 1;
    private static final int SCENE_SEARCH = 2;
    private static final int SCENE_LYRICS = 3;

    private static final int LIB_MODE_FOLDERS = 0;
    private static final int LIB_MODE_FOLDER_TRACKS = 1;
    private static final int LIB_MODE_ALL_SONGS = 2;
    private static final int LIB_MODE_PLAYLISTS = 3;
    private static final int LIB_MODE_PLAYLIST_TRACKS = 4;

    private static final int SCENE_ANIM_MS = 180;
    private static final int SWIPE_THRESHOLD_PX = 100;
    private static final int SWIPE_VELOCITY_THRESHOLD = 120;

    private PlaybackService playbackService;
    private LibraryDbHelper dbHelper;
    private AlbumArtHelper albumArtHelper;

    private boolean isBound = false;
    private boolean isUserScrubbing = false;
    private boolean isScanning = false;
    private boolean isTransitioning = false;

    private int activeScene = SCENE_PLAYING;
    private int libraryMode = LIB_MODE_FOLDERS;
    private String activeFolderPath = null;
    private File activePlaylistFile = null;
    private long loadedTrackId = -1L;

    private LyricsParser.SyncedLyrics activeLyrics = null;
    private int highlightedLyricIndex = -1;

    private final List<LibraryDbHelper.FolderEntry> displayedFolders = new ArrayList<>();
    private final List<File> displayedPlaylists = new ArrayList<>();
    private final List<Track> displayedTracks = new ArrayList<>();
    private final List<Track> searchResults = new ArrayList<>();

    private View scenePlaying;
    private View sceneLibrary;
    private View sceneSearch;
    private View sceneLyrics;
    private View aaBounds;
    private View libraryHeaderBar;
    private ImageView ivBlurredBackdrop;
    private ImageView ivAlbumArt;

    private TextView tvQueueStatus;
    private TextView tvTitle;
    private TextView tvArtist;
    private TextView tvElapsed;
    private TextView tvDuration;
    private TextView btnWaveMode;
    private TextView tvFormatBadge;
    private TextView btnShuffle;
    private TextView btnRepeat;
    private TextView btnLyrics;
    private TextView btnSleepTimer;
    private WaveformSeekView waveformSeek;
    private ImageButton btnPrev;
    private ImageButton btnPlayPause;
    private ImageButton btnNext;

    private Button btnTabFolders;
    private Button btnTabAllSongs;
    private Button btnTabPlaylists;
    private Button btnUpFolder;
    private Button btnExportM3u;
    private TextView tvFolderPath;
    private ListView lvLibrary;
    private LibraryListAdapter libraryAdapter;

    private EditText etSearchQuery;
    private TextView tvSearchStatus;
    private ListView lvSearchResults;
    private SearchListAdapter searchAdapter;

    private TextView tvLyricsHeader;
    private TextView tvLyricsEmpty;
    private ListView lvLyrics;
    private LyricsAdapter lyricsAdapter;

    private GestureDetector artGestureDetector;
    private GestureDetector libraryDismissDetector;

    private final ExecutorService bgExecutor = Executors.newSingleThreadExecutor();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    private final Runnable progressPoller = new Runnable() {
        @Override
        public void run() {
            if (isBound && playbackService != null && !isUserScrubbing) {
                int pos = playbackService.getCurrentPositionMs();
                int dur = playbackService.getDurationMs();
                if (dur > 0) {
                    float fraction = Math.max(0f, Math.min(1f, (float) pos / (float) dur));
                    waveformSeek.setProgressFraction(fraction);
                    tvElapsed.setText(formatTime(pos));
                    tvDuration.setText(formatTime(dur));
                }
                if (activeScene == SCENE_LYRICS && activeLyrics != null && activeLyrics.isSynced) {
                    int idx = activeLyrics.findActiveLineIndex(pos);
                    if (idx != highlightedLyricIndex) {
                        highlightedLyricIndex = idx;
                        lyricsAdapter.notifyDataSetChanged();
                        if (idx >= 0) {
                            lvLyrics.smoothScrollToPositionFromTop(idx, lvLyrics.getHeight() / 3, 220);
                        }
                    }
                }
            }
            uiHandler.postDelayed(this, 80);
        }
    };

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            PlaybackService.LocalBinder binder = (PlaybackService.LocalBinder) service;
            playbackService = binder.getService();
            isBound = true;
            playbackService.setPlaybackListener(MainActivity.this);
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            isBound = false;
            playbackService = null;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        dbHelper = new LibraryDbHelper(this);
        albumArtHelper = new AlbumArtHelper();

        bindViews();
        wireControls();
        wireGestures();

        Intent serviceIntent = new Intent(this, PlaybackService.class);
        startService(serviceIntent);
        bindService(serviceIntent, serviceConnection, Context.BIND_AUTO_CREATE);

        loadLibraryOrScan();
    }

    @Override
    protected void onResume() {
        super.onResume();
        uiHandler.removeCallbacks(progressPoller);
        uiHandler.post(progressPoller);
    }

    @Override
    protected void onPause() {
        super.onPause();
        uiHandler.removeCallbacks(progressPoller);
    }

    @Override
    protected void onDestroy() {
        uiHandler.removeCallbacks(progressPoller);
        if (isBound && playbackService != null) {
            playbackService.setPlaybackListener(null);
            unbindService(serviceConnection);
            isBound = false;
        }
        bgExecutor.shutdownNow();
        if (albumArtHelper != null) {
            albumArtHelper.clearCache();
        }
        if (dbHelper != null) {
            dbHelper.close();
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (activeScene == SCENE_SEARCH || activeScene == SCENE_LYRICS) {
            switchToScene(SCENE_PLAYING);
            return;
        }
        if (activeScene == SCENE_LIBRARY) {
            if (libraryMode == LIB_MODE_FOLDER_TRACKS) {
                showFoldersView(false);
            } else if (libraryMode == LIB_MODE_PLAYLIST_TRACKS) {
                showPlaylistsView();
            } else {
                switchToScene(SCENE_PLAYING);
            }
            return;
        }
        super.onBackPressed();
    }

    private void bindViews() {
        ivBlurredBackdrop = (ImageView) findViewById(R.id.iv_blurred_backdrop);
        scenePlaying = findViewById(R.id.scene_playing);
        sceneLibrary = findViewById(R.id.scene_library);
        sceneSearch = findViewById(R.id.scene_search);
        sceneLyrics = findViewById(R.id.scene_lyrics);
        aaBounds = findViewById(R.id.aa_bounds);
        libraryHeaderBar = findViewById(R.id.library_header_bar);

        ivAlbumArt = (ImageView) findViewById(R.id.iv_album_art);
        tvQueueStatus = (TextView) findViewById(R.id.tv_queue_status);
        tvTitle = (TextView) findViewById(R.id.tv_track_title);
        tvArtist = (TextView) findViewById(R.id.tv_track_artist);
        tvElapsed = (TextView) findViewById(R.id.tv_elapsed);
        tvDuration = (TextView) findViewById(R.id.tv_duration);
        btnWaveMode = (TextView) findViewById(R.id.btn_wave_mode);
        tvFormatBadge = (TextView) findViewById(R.id.tv_format_badge);
        btnShuffle = (TextView) findViewById(R.id.btn_shuffle);
        btnRepeat = (TextView) findViewById(R.id.btn_repeat);
        btnLyrics = (TextView) findViewById(R.id.btn_lyrics);
        btnSleepTimer = (TextView) findViewById(R.id.btn_sleep_timer);
        waveformSeek = (WaveformSeekView) findViewById(R.id.waveform_seek);

        btnPrev = (ImageButton) findViewById(R.id.btn_prev);
        btnPlayPause = (ImageButton) findViewById(R.id.btn_play_pause);
        btnNext = (ImageButton) findViewById(R.id.btn_next);

        btnTabFolders = (Button) findViewById(R.id.btn_tab_folders);
        btnTabAllSongs = (Button) findViewById(R.id.btn_tab_all_songs);
        btnTabPlaylists = (Button) findViewById(R.id.btn_tab_playlists);
        btnUpFolder = (Button) findViewById(R.id.btn_up_folder);
        btnExportM3u = (Button) findViewById(R.id.btn_export_m3u);
        tvFolderPath = (TextView) findViewById(R.id.tv_folder_path);
        lvLibrary = (ListView) findViewById(R.id.lv_library);

        etSearchQuery = (EditText) findViewById(R.id.et_search_query);
        tvSearchStatus = (TextView) findViewById(R.id.tv_search_status);
        lvSearchResults = (ListView) findViewById(R.id.lv_search_results);

        tvLyricsHeader = (TextView) findViewById(R.id.tv_lyrics_header);
        tvLyricsEmpty = (TextView) findViewById(R.id.tv_lyrics_empty);
        lvLyrics = (ListView) findViewById(R.id.lv_lyrics);

        tvTitle.setSelected(true);
        ivBlurredBackdrop.setImageDrawable(new ColorDrawable(0xFF000000));

        libraryAdapter = new LibraryListAdapter();
        lvLibrary.setAdapter(libraryAdapter);

        searchAdapter = new SearchListAdapter();
        lvSearchResults.setAdapter(searchAdapter);

        lyricsAdapter = new LyricsAdapter();
        lvLyrics.setAdapter(lyricsAdapter);
    }

    private void wireControls() {
        findViewById(R.id.btn_open_library).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openLibraryAtPlayingTrack();
            }
        });

        findViewById(R.id.btn_open_search).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchToScene(SCENE_SEARCH);
            }
        });

        findViewById(R.id.btn_close_library).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchToScene(SCENE_PLAYING);
            }
        });

        findViewById(R.id.btn_close_search).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchToScene(SCENE_PLAYING);
            }
        });

        findViewById(R.id.btn_close_lyrics).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchToScene(SCENE_PLAYING);
            }
        });

        findViewById(R.id.btn_rescan).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runFullScan();
            }
        });

        btnTabFolders.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showFoldersView(false);
            }
        });

        btnTabAllSongs.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAllSongsView(false);
            }
        });

        btnTabPlaylists.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showPlaylistsView();
            }
        });

        btnUpFolder.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (libraryMode == LIB_MODE_PLAYLIST_TRACKS) {
                    showPlaylistsView();
                } else {
                    showFoldersView(false);
                }
            }
        });

        btnExportM3u.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                promptExportCurrentListToM3u();
            }
        });

        btnWaveMode.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int mode = waveformSeek.toggleRenderMode();
                btnWaveMode.setText(mode == WaveformSeekView.MODE_SCROLLING
                        ? R.string.wave_mode_scroll
                        : R.string.wave_mode_static);
            }
        });

        btnShuffle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (isBound && playbackService != null) {
                    playbackService.toggleShuffle();
                }
            }
        });

        btnRepeat.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (isBound && playbackService != null) {
                    playbackService.cycleRepeatMode();
                }
            }
        });

        btnLyrics.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openLyricsOverlay();
            }
        });

        btnSleepTimer.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSleepTimerDialog();
            }
        });

        waveformSeek.setOnScrubListener(new WaveformSeekView.OnScrubListener() {
            @Override
            public void onScrubStart() {
                isUserScrubbing = true;
            }

            @Override
            public void onScrubMove(float fraction) {
                if (isBound && playbackService != null) {
                    int dur = playbackService.getDurationMs();
                    if (dur > 0) {
                        tvElapsed.setText(formatTime((int) (fraction * dur)));
                    }
                }
            }

            @Override
            public void onScrubCommit(float fraction) {
                isUserScrubbing = false;
                if (isBound && playbackService != null) {
                    int dur = playbackService.getDurationMs();
                    if (dur > 0) {
                        int targetMs = (int) (fraction * dur);
                        playbackService.seekTo(targetMs);
                        tvElapsed.setText(formatTime(targetMs));
                    }
                }
            }
        });

        btnPrev.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (isBound && playbackService != null) {
                    playbackService.playPrevious();
                }
            }
        });

        btnPrev.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                if (isBound && playbackService != null) {
                    playbackService.seekRelative(-10_000);
                }
                return true;
            }
        });

        btnPlayPause.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (isBound && playbackService != null) {
                    playbackService.togglePlayPause();
                }
            }
        });

        btnPlayPause.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                if (isBound && playbackService != null) {
                    playbackService.stopPlayback();
                    waveformSeek.setProgressFraction(0f);
                    tvElapsed.setText("0:00");
                    Toast.makeText(MainActivity.this, "Playback stopped", Toast.LENGTH_SHORT).show();
                }
                return true;
            }
        });

        btnNext.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (isBound && playbackService != null) {
                    playbackService.playNext();
                }
            }
        });

        btnNext.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                if (isBound && playbackService != null) {
                    playbackService.seekRelative(10_000);
                }
                return true;
            }
        });

        lvLibrary.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (isTransitioning) return;
                if (libraryMode == LIB_MODE_FOLDERS) {
                    if (position >= 0 && position < displayedFolders.size()) {
                        openFolderTracks(displayedFolders.get(position).folderPath, false);
                    }
                } else if (libraryMode == LIB_MODE_PLAYLISTS) {
                    if (position >= 0 && position < displayedPlaylists.size()) {
                        openPlaylistTracks(displayedPlaylists.get(position));
                    }
                } else {
                    if (position >= 0 && position < displayedTracks.size() && isBound && playbackService != null) {
                        String srcType = (libraryMode == LIB_MODE_FOLDER_TRACKS)
                                ? PlaybackQueueManager.SOURCE_FOLDER
                                : (libraryMode == LIB_MODE_ALL_SONGS
                                        ? PlaybackQueueManager.SOURCE_ALL
                                        : PlaybackQueueManager.SOURCE_CUSTOM);
                        String srcKey = (libraryMode == LIB_MODE_FOLDER_TRACKS && activeFolderPath != null)
                                ? activeFolderPath : "";
                        playbackService.setQueueAndPlay(displayedTracks, position, srcType, srcKey);
                        switchToScene(SCENE_PLAYING);
                    }
                }
            }
        });

        lvLibrary.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                if (libraryMode == LIB_MODE_FOLDER_TRACKS
                        || libraryMode == LIB_MODE_ALL_SONGS
                        || libraryMode == LIB_MODE_PLAYLIST_TRACKS) {
                    if (position >= 0 && position < displayedTracks.size()) {
                        showTrackActionDialog(displayedTracks.get(position));
                        return true;
                    }
                }
                return false;
            }
        });

        lvSearchResults.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (isTransitioning) return;
                if (position >= 0 && position < searchResults.size() && isBound && playbackService != null) {
                    playbackService.setQueueAndPlay(
                            searchResults, position, PlaybackQueueManager.SOURCE_CUSTOM, ""
                    );
                    switchToScene(SCENE_PLAYING);
                }
            }
        });

        lvSearchResults.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < searchResults.size()) {
                    showTrackActionDialog(searchResults.get(position));
                    return true;
                }
                return false;
            }
        });

        lvLyrics.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (activeLyrics != null && activeLyrics.isSynced
                        && position >= 0 && position < activeLyrics.syncLyricsTimestamps.length
                        && isBound && playbackService != null) {
                    playbackService.seekTo(activeLyrics.syncLyricsTimestamps[position]);
                }
            }
        });

        etSearchQuery.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                runLiveSearch(s != null ? s.toString() : "");
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
    }

    private void wireGestures() {
        artGestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                if (e1 == null || e2 == null || isTransitioning) return false;
                float diffX = e2.getX() - e1.getX();
                float diffY = e2.getY() - e1.getY();

                if (Math.abs(diffX) > Math.abs(diffY)) {
                    if (Math.abs(diffX) > SWIPE_THRESHOLD_PX && Math.abs(velocityX) > SWIPE_VELOCITY_THRESHOLD) {
                        if (isBound && playbackService != null) {
                            if (diffX < 0) {
                                playbackService.playNext();
                            } else {
                                playbackService.playPrevious();
                            }
                        }
                        return true;
                    }
                } else {
                    if (Math.abs(diffY) > SWIPE_THRESHOLD_PX && Math.abs(velocityY) > SWIPE_VELOCITY_THRESHOLD) {
                        if (diffY < 0) {
                            openLibraryAtPlayingTrack();
                            return true;
                        } else {
                            switchToScene(SCENE_SEARCH);
                            return true;
                        }
                    }
                }
                return false;
            }
        });

        aaBounds.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                return artGestureDetector.onTouchEvent(event);
            }
        });

        libraryDismissDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                if (e1 == null || e2 == null || isTransitioning) return false;
                float diffY = e2.getY() - e1.getY();
                if (diffY > SWIPE_THRESHOLD_PX && Math.abs(velocityY) > SWIPE_VELOCITY_THRESHOLD) {
                    switchToScene(SCENE_PLAYING);
                    return true;
                }
                return false;
            }
        });

        libraryHeaderBar.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                return libraryDismissDetector.onTouchEvent(event);
            }
        });
    }

    private void switchToScene(final int targetScene) {
        if (isTransitioning || activeScene == targetScene) return;

        isTransitioning = true;
        lvLibrary.setEnabled(false);
        lvSearchResults.setEnabled(false);

        if (activeScene == SCENE_SEARCH && targetScene != SCENE_SEARCH) {
            hideKeyboard();
        }

        final View outgoing = getSceneView(activeScene);
        final View incoming = getSceneView(targetScene);
        activeScene = targetScene;

        incoming.setAlpha(0f);
        incoming.setVisibility(View.VISIBLE);
        incoming.animate()
                .alpha(1f)
                .setDuration(SCENE_ANIM_MS)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (outgoing != incoming) {
                            outgoing.setVisibility(View.GONE);
                            outgoing.setAlpha(1f);
                        }
                        isTransitioning = false;
                        lvLibrary.setEnabled(true);
                        lvSearchResults.setEnabled(true);

                        if (targetScene == SCENE_SEARCH) {
                            etSearchQuery.requestFocus();
                            showKeyboard(etSearchQuery);
                        }
                    }
                })
                .start();
    }

    private View getSceneView(int scene) {
        if (scene == SCENE_LIBRARY) return sceneLibrary;
        if (scene == SCENE_SEARCH) return sceneSearch;
        if (scene == SCENE_LYRICS) return sceneLyrics;
        return scenePlaying;
    }

    private void openLibraryAtPlayingTrack() {
        Track activeTrack = (isBound && playbackService != null) ? playbackService.getCurrentTrack() : null;
        if (activeTrack != null && activeTrack.folderPath != null) {
            openFolderTracks(activeTrack.folderPath, true);
        } else if (displayedFolders.isEmpty() && displayedTracks.isEmpty()) {
            showFoldersView(false);
        }
        switchToScene(SCENE_LIBRARY);
    }

    private void openLyricsOverlay() {
        Track current = (isBound && playbackService != null) ? playbackService.getCurrentTrack() : null;
        if (current == null) {
            Toast.makeText(this, R.string.no_track, Toast.LENGTH_SHORT).show();
            return;
        }
        tvLyricsHeader.setText(current.title);
        highlightedLyricIndex = -1;
        switchToScene(SCENE_LYRICS);

        final String path = current.path;
        final long trackId = current.id;
        bgExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final LyricsParser.SyncedLyrics parsed = LyricsParser.loadLyrics(path);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (loadedTrackId != trackId) return;
                        activeLyrics = parsed;
                        if (parsed == null || parsed.syncLyricsLines.length == 0) {
                            lvLyrics.setVisibility(View.GONE);
                            tvLyricsEmpty.setVisibility(View.VISIBLE);
                        } else {
                            tvLyricsEmpty.setVisibility(View.GONE);
                            lvLyrics.setVisibility(View.VISIBLE);
                            lyricsAdapter.notifyDataSetChanged();
                        }
                    }
                });
            }
        });
    }

    private void showSleepTimerDialog() {
        if (!isBound || playbackService == null) return;

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (18 * getResources().getDisplayMetrics().density);
        container.setPadding(pad, pad / 2, pad, pad / 2);

        final CheckBox cbPlayToEnd = new CheckBox(this);
        cbPlayToEnd.setText("Play current track to end");
        cbPlayToEnd.setChecked(true);
        container.addView(cbPlayToEnd);

        final String[] options = {"15 minutes", "30 minutes", "45 minutes", "60 minutes", "Cancel Sleep Timer"};
        final int[] minutesValues = {15, 30, 45, 60, 0};

        new AlertDialog.Builder(this)
                .setTitle("Sleep Timer")
                .setView(container)
                .setItems(options, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        int mins = minutesValues[which];
                        if (mins <= 0) {
                            playbackService.cancelSleepTimer();
                            Toast.makeText(MainActivity.this, "Sleep timer canceled", Toast.LENGTH_SHORT).show();
                        } else {
                            boolean toEnd = cbPlayToEnd.isChecked();
                            playbackService.scheduleSleepTimer(mins, toEnd);
                            Toast.makeText(
                                    MainActivity.this,
                                    "Sleep timer set for " + mins + " min" + (toEnd ? " (finish track)" : ""),
                                    Toast.LENGTH_SHORT
                            ).show();
                        }
                    }
                })
                .show();
    }

    private void showTrackActionDialog(final Track track) {
        final String[] actions = {"Add to Queue", "Add to M3U Playlist"};
        new AlertDialog.Builder(this)
                .setTitle(track.title)
                .setItems(actions, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            if (isBound && playbackService != null) {
                                playbackService.enqueueTrack(track.id);
                                Toast.makeText(
                                        MainActivity.this,
                                        "Queued: " + track.title,
                                        Toast.LENGTH_SHORT
                                ).show();
                            }
                        } else if (which == 1) {
                            promptAddTrackToPlaylist(track);
                        }
                    }
                })
                .show();
    }

    private void promptAddTrackToPlaylist(final Track track) {
        final List<File> playlists = M3uPlaylistManager.listPlaylists(this);
        final String[] names = new String[playlists.size() + 1];
        for (int i = 0; i < playlists.size(); i++) {
            names[i] = playlists.get(i).getName();
        }
        names[playlists.size()] = "+ Create New Playlist...";

        new AlertDialog.Builder(this)
                .setTitle("Add to M3U Playlist")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == playlists.size()) {
                            List<Track> single = new ArrayList<>();
                            single.add(track);
                            promptCreateM3uWithTracks(single);
                        } else {
                            final File target = playlists.get(which);
                            bgExecutor.execute(new Runnable() {
                                @Override
                                public void run() {
                                    try {
                                        M3uPlaylistManager.appendTrackToPlaylist(target, track);
                                        runOnUiThread(new Runnable() {
                                            @Override
                                            public void run() {
                                                Toast.makeText(
                                                        MainActivity.this,
                                                        "Added to " + target.getName(),
                                                        Toast.LENGTH_SHORT
                                                ).show();
                                            }
                                        });
                                    } catch (Exception e) {
                                        runOnUiThread(new Runnable() {
                                            @Override
                                            public void run() {
                                                Toast.makeText(
                                                        MainActivity.this,
                                                        "Failed to update playlist",
                                                        Toast.LENGTH_SHORT
                                                ).show();
                                            }
                                        });
                                    }
                                }
                            });
                        }
                    }
                })
                .show();
    }

    private void promptExportCurrentListToM3u() {
        if (displayedTracks.isEmpty()) {
            Toast.makeText(this, "No tracks to export", Toast.LENGTH_SHORT).show();
            return;
        }
        promptCreateM3uWithTracks(new ArrayList<>(displayedTracks));
    }

    private void promptCreateM3uWithTracks(final List<Track> tracksToSave) {
        final EditText input = new EditText(this);
        input.setHint("Playlist name (e.g. Favorites)");
        input.setSingleLine(true);

        new AlertDialog.Builder(this)
                .setTitle("Save M3U Playlist")
                .setView(input)
                .setPositiveButton("Save", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        final String name = input.getText().toString();
                        bgExecutor.execute(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    final File saved = M3uPlaylistManager.exportPlaylist(
                                            MainActivity.this, name, tracksToSave
                                    );
                                    runOnUiThread(new Runnable() {
                                        @Override
                                        public void run() {
                                            Toast.makeText(
                                                    MainActivity.this,
                                                    "Saved: " + saved.getName(),
                                                    Toast.LENGTH_SHORT
                                            ).show();
                                            if (libraryMode == LIB_MODE_PLAYLISTS) {
                                                showPlaylistsView();
                                            }
                                        }
                                    });
                                } catch (Exception e) {
                                    runOnUiThread(new Runnable() {
                                        @Override
                                        public void run() {
                                            Toast.makeText(
                                                    MainActivity.this,
                                                    "Failed to save M3U",
                                                    Toast.LENGTH_SHORT
                                            ).show();
                                        }
                                    });
                                }
                            }
                        });
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void loadLibraryOrScan() {
        bgExecutor.execute(new Runnable() {
            @Override
            public void run() {
                int count = dbHelper.getTrackCount();
                if (count == 0) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            runFullScan();
                        }
                    });
                } else {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            showFoldersView(false);
                        }
                    });
                }
            }
        });
    }

    private void runFullScan() {
        if (isScanning) return;
        isScanning = true;
        tvFolderPath.setText(getString(R.string.scanning_status));
        Toast.makeText(this, R.string.scanning_status, Toast.LENGTH_SHORT).show();

        bgExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final List<Track> scanned = TwoStageScanner.scanAndIndex(dbHelper);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        isScanning = false;
                        Toast.makeText(
                                MainActivity.this,
                                "Indexed " + scanned.size() + " tracks",
                                Toast.LENGTH_SHORT
                        ).show();
                        if (libraryMode == LIB_MODE_ALL_SONGS) {
                            showAllSongsView(false);
                        } else if (libraryMode == LIB_MODE_PLAYLISTS) {
                            showPlaylistsView();
                        } else {
                            showFoldersView(false);
                        }
                    }
                });
            }
        });
    }

    private void setTabHighlight(int tabIndex) {
        int active = getResources().getColor(R.color.accent_primary);
        int inactive = getResources().getColor(R.color.text_secondary);
        btnTabFolders.setTextColor(tabIndex == 0 ? active : inactive);
        btnTabAllSongs.setTextColor(tabIndex == 1 ? active : inactive);
        btnTabPlaylists.setTextColor(tabIndex == 2 ? active : inactive);
    }

    private void showFoldersView(final boolean scrollToActiveFolder) {
        libraryMode = LIB_MODE_FOLDERS;
        activeFolderPath = null;
        activePlaylistFile = null;
        setTabHighlight(0);
        btnUpFolder.setVisibility(View.GONE);
        btnExportM3u.setVisibility(View.GONE);

        bgExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final List<LibraryDbHelper.FolderEntry> folders = dbHelper.getFolders();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        displayedFolders.clear();
                        displayedFolders.addAll(folders);
                        tvFolderPath.setText("Folders (" + folders.size() + ")");
                        libraryAdapter.notifyDataSetChanged();

                        if (scrollToActiveFolder && isBound && playbackService != null) {
                            Track current = playbackService.getCurrentTrack();
                            if (current != null && current.folderPath != null) {
                                for (int i = 0; i < displayedFolders.size(); i++) {
                                    if (current.folderPath.equals(displayedFolders.get(i).folderPath)) {
                                        lvLibrary.setSelection(i);
                                        break;
                                    }
                                }
                            }
                        }
                    }
                });
            }
        });
    }

    private void openFolderTracks(final String folderPath, final boolean scrollToActiveTrack) {
        libraryMode = LIB_MODE_FOLDER_TRACKS;
        activeFolderPath = folderPath;
        activePlaylistFile = null;
        setTabHighlight(0);
        btnUpFolder.setVisibility(View.VISIBLE);
        btnExportM3u.setVisibility(View.VISIBLE);

        bgExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final List<Track> tracks = dbHelper.getTracksInFolder(folderPath);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        displayedTracks.clear();
                        displayedTracks.addAll(tracks);
                        tvFolderPath.setText(folderPath + " (" + tracks.size() + ")");
                        libraryAdapter.notifyDataSetChanged();

                        if (scrollToActiveTrack) {
                            scrollListToPlayingTrack();
                        }
                    }
                });
            }
        });
    }

    private void showAllSongsView(final boolean scrollToActiveTrack) {
        libraryMode = LIB_MODE_ALL_SONGS;
        activeFolderPath = null;
        activePlaylistFile = null;
        setTabHighlight(1);
        btnUpFolder.setVisibility(View.GONE);
        btnExportM3u.setVisibility(View.VISIBLE);

        bgExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final List<Track> tracks = dbHelper.getAllTracks();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        displayedTracks.clear();
                        displayedTracks.addAll(tracks);
                        tvFolderPath.setText("All Songs (" + tracks.size() + ")");
                        libraryAdapter.notifyDataSetChanged();

                        if (scrollToActiveTrack) {
                            scrollListToPlayingTrack();
                        }
                    }
                });
            }
        });
    }

    private void showPlaylistsView() {
        libraryMode = LIB_MODE_PLAYLISTS;
        activeFolderPath = null;
        activePlaylistFile = null;
        setTabHighlight(2);
        btnUpFolder.setVisibility(View.GONE);
        btnExportM3u.setVisibility(View.GONE);

        bgExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final List<File> playlists = M3uPlaylistManager.listPlaylists(MainActivity.this);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        displayedPlaylists.clear();
                        displayedPlaylists.addAll(playlists);
                        tvFolderPath.setText("M3U Playlists (" + playlists.size() + ")");
                        libraryAdapter.notifyDataSetChanged();
                    }
                });
            }
        });
    }

    private void openPlaylistTracks(final File m3uFile) {
        libraryMode = LIB_MODE_PLAYLIST_TRACKS;
        activePlaylistFile = m3uFile;
        setTabHighlight(2);
        btnUpFolder.setVisibility(View.VISIBLE);
        btnExportM3u.setVisibility(View.GONE);

        bgExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final List<Track> tracks = M3uPlaylistManager.loadPlaylistTracks(m3uFile, dbHelper);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        displayedTracks.clear();
                        displayedTracks.addAll(tracks);
                        tvFolderPath.setText(m3uFile.getName() + " (" + tracks.size() + ")");
                        libraryAdapter.notifyDataSetChanged();
                    }
                });
            }
        });
    }

    private void scrollListToPlayingTrack() {
        if (!isBound || playbackService == null) return;
        Track current = playbackService.getCurrentTrack();
        if (current == null) return;
        for (int i = 0; i < displayedTracks.size(); i++) {
            if (displayedTracks.get(i).id == current.id) {
                final int targetIdx = i;
                lvLibrary.post(new Runnable() {
                    @Override
                    public void run() {
                        lvLibrary.setSelection(targetIdx);
                    }
                });
                break;
            }
        }
    }

    private void runLiveSearch(final String query) {
        if (query == null || query.trim().isEmpty()) {
            searchResults.clear();
            tvSearchStatus.setText("Type to search local library");
            searchAdapter.notifyDataSetChanged();
            return;
        }

        bgExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final List<Track> matches = dbHelper.searchTracks(query);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        searchResults.clear();
                        searchResults.addAll(matches);
                        tvSearchStatus.setText("Found " + matches.size() + " tracks");
                        searchAdapter.notifyDataSetChanged();
                    }
                });
            }
        });
    }

    @Override
    public void onTrackChanged(final Track track,
                               final int index,
                               final int total,
                               final boolean inQueueMode,
                               final int pendingQueue) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (track == null) {
                    tvQueueStatus.setText("LOCAL LIBRARY");
                    tvTitle.setText(R.string.no_track);
                    tvArtist.setText(R.string.select_song_hint);
                    tvElapsed.setText("0:00");
                    tvDuration.setText("0:00");
                    tvFormatBadge.setText(R.string.format_badge_placeholder);
                    waveformSeek.setProgressFraction(0f);
                    ivAlbumArt.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                    ivAlbumArt.setImageResource(R.drawable.ic_album_placeholder);
                    AlbumArtHelper.crossfadeBitmap(MainActivity.this, ivBlurredBackdrop, null, 240);
                    loadedTrackId = -1L;
                    activeLyrics = null;
                    return;
                }

                String prefix = inQueueMode ? "QUEUE" : track.folderName.toUpperCase(Locale.US);
                String queueNote = (!inQueueMode && pendingQueue > 0) ? ("  •  Q:" + pendingQueue) : "";
                tvQueueStatus.setText(String.format(
                        Locale.US, "%s  •  %d / %d%s", prefix, index + 1, Math.max(1, total), queueNote
                ));
                tvTitle.setText(track.title);
                tvTitle.setSelected(true);
                tvArtist.setText(track.artist + "  •  " + track.album);
                if (track.durationMs > 0) {
                    tvDuration.setText(formatTime((int) track.durationMs));
                }

                if (loadedTrackId != track.id) {
                    loadedTrackId = track.id;
                    activeLyrics = null;
                    highlightedLyricIndex = -1;
                    loadTrackVisualsAndPeaksAsync(track);
                }
            }
        });
    }

    @Override
    public void onPlaybackStateChanged(final boolean isPlaying) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                btnPlayPause.setImageResource(isPlaying ? R.drawable.ic_pause : R.drawable.ic_play);
            }
        });
    }

    @Override
    public void onModesChanged(final boolean shuffleEnabled, final int repeatMode, final int pendingQueue) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                int active = getResources().getColor(R.color.accent_primary);
                int inactive = getResources().getColor(R.color.text_secondary);

                btnShuffle.setText(shuffleEnabled ? R.string.shuffle_on : R.string.shuffle_off);
                btnShuffle.setTextColor(shuffleEnabled ? active : inactive);

                if (repeatMode == PlaybackQueueManager.REPEAT_OFF) {
                    btnRepeat.setText(R.string.repeat_off);
                    btnRepeat.setTextColor(inactive);
                } else if (repeatMode == PlaybackQueueManager.REPEAT_SONG) {
                    btnRepeat.setText(R.string.repeat_song);
                    btnRepeat.setTextColor(active);
                } else {
                    btnRepeat.setText(R.string.repeat_list);
                    btnRepeat.setTextColor(active);
                }
            }
        });
    }

    @Override
    public void onSleepTimerChanged(final long remainingMs,
                                    final boolean playToEnd,
                                    final boolean waitingForTrackEnd) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                int active = getResources().getColor(R.color.accent_primary);
                int inactive = getResources().getColor(R.color.text_secondary);

                if (waitingForTrackEnd) {
                    btnSleepTimer.setText("END TRACK");
                    btnSleepTimer.setTextColor(active);
                } else if (remainingMs > 0L) {
                    int mins = Math.max(1, (int) ((remainingMs + 59_999L) / 60_000L));
                    btnSleepTimer.setText("SLEEP " + mins + "M");
                    btnSleepTimer.setTextColor(active);
                } else {
                    btnSleepTimer.setText(R.string.sleep_btn);
                    btnSleepTimer.setTextColor(inactive);
                }
            }
        });
    }

    private void loadTrackVisualsAndPeaksAsync(final Track track) {
        PeakScanner.scanAsync(track.id, track.path, dbHelper, new PeakScanner.Callback() {
            @Override
            public void onPeaksDecoded(final long decodedTrackId, final float[] peaks) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (loadedTrackId == decodedTrackId) {
                            waveformSeek.setPeaks(peaks);
                        }
                    }
                });
            }
        });

        bgExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final AlbumArtHelper.ArtResult artResult =
                        albumArtHelper.loadForTrack(MainActivity.this, track.id, track.path, 540);
                final FormatMetaExtractor.AudioInfo audioInfo =
                        FormatMetaExtractor.extract(track.path, track);

                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (loadedTrackId != track.id) return;

                        tvFormatBadge.setText(audioInfo.toBadgeString());

                        if (artResult.cover != null) {
                            ivAlbumArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
                            AlbumArtHelper.crossfadeBitmap(MainActivity.this, ivAlbumArt, artResult.cover, 240);
                        } else {
                            ivAlbumArt.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                            AlbumArtHelper.crossfadeDrawable(
                                    ivAlbumArt,
                                    getResources().getDrawable(R.drawable.ic_album_placeholder),
                                    240
                            );
                        }

                        AlbumArtHelper.crossfadeBitmap(
                                MainActivity.this, ivBlurredBackdrop, artResult.blurredBackdrop, 300
                        );
                    }
                });
            }
        });
    }

    private void showKeyboard(View target) {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        View focus = getCurrentFocus();
        if (imm != null && focus != null) {
            imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
        }
    }

    private static String formatTime(int ms) {
        if (ms <= 0) return "0:00";
        int totalSec = ms / 1000;
        int min = totalSec / 60;
        int sec = totalSec % 60;
        return String.format(Locale.US, "%d:%02d", min, sec);
    }

    private class LibraryListAdapter extends BaseAdapter {

        @Override
        public int getCount() {
            if (libraryMode == LIB_MODE_FOLDERS) return displayedFolders.size();
            if (libraryMode == LIB_MODE_PLAYLISTS) return displayedPlaylists.size();
            return displayedTracks.size();
        }

        @Override
        public Object getItem(int position) {
            if (libraryMode == LIB_MODE_FOLDERS) return displayedFolders.get(position);
            if (libraryMode == LIB_MODE_PLAYLISTS) return displayedPlaylists.get(position);
            return displayedTracks.get(position);
        }

        @Override
        public long getItemId(int position) {
            if (libraryMode == LIB_MODE_FOLDERS || libraryMode == LIB_MODE_PLAYLISTS) {
                return position;
            }
            return displayedTracks.get(position).id;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            ViewHolder vh;
            if (convertView == null) {
                convertView = LayoutInflater.from(MainActivity.this)
                        .inflate(R.layout.item_library_row, parent, false);
                vh = new ViewHolder();
                vh.icon = (ImageView) convertView.findViewById(R.id.iv_row_icon);
                vh.title = (TextView) convertView.findViewById(R.id.tv_row_title);
                vh.subtitle = (TextView) convertView.findViewById(R.id.tv_row_subtitle);
                vh.meta = (TextView) convertView.findViewById(R.id.tv_row_meta);
                convertView.setTag(vh);
            } else {
                vh = (ViewHolder) convertView.getTag();
            }

            if (libraryMode == LIB_MODE_FOLDERS) {
                LibraryDbHelper.FolderEntry entry = displayedFolders.get(position);
                vh.icon.setImageResource(R.drawable.ic_folder);
                vh.title.setText(entry.folderName);
                vh.title.setTextColor(getResources().getColor(R.color.text_primary));
                vh.subtitle.setText(entry.folderPath);
                vh.meta.setText(entry.trackCount + " tracks");
            } else if (libraryMode == LIB_MODE_PLAYLISTS) {
                File m3u = displayedPlaylists.get(position);
                vh.icon.setImageResource(R.drawable.ic_folder);
                vh.title.setText(m3u.getName());
                vh.title.setTextColor(getResources().getColor(R.color.text_primary));
                vh.subtitle.setText(m3u.getAbsolutePath());
                vh.meta.setText("M3U");
            } else {
                Track track = displayedTracks.get(position);
                boolean isActive = (loadedTrackId == track.id);
                vh.icon.setImageResource(R.drawable.ic_music_note);
                vh.title.setText(track.title);
                vh.title.setTextColor(getResources().getColor(
                        isActive ? R.color.accent_primary : R.color.text_primary
                ));
                vh.subtitle.setText(track.artist + "  •  " + track.codec);
                vh.meta.setText(formatTime((int) track.durationMs));
            }

            return convertView;
        }

        private class ViewHolder {
            ImageView icon;
            TextView title;
            TextView subtitle;
            TextView meta;
        }
    }

    private class SearchListAdapter extends BaseAdapter {

        @Override
        public int getCount() {
            return searchResults.size();
        }

        @Override
        public Object getItem(int position) {
            return searchResults.get(position);
        }

        @Override
        public long getItemId(int position) {
            return searchResults.get(position).id;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            ViewHolder vh;
            if (convertView == null) {
                convertView = LayoutInflater.from(MainActivity.this)
                        .inflate(R.layout.item_library_row, parent, false);
                vh = new ViewHolder();
                vh.icon = (ImageView) convertView.findViewById(R.id.iv_row_icon);
                vh.title = (TextView) convertView.findViewById(R.id.tv_row_title);
                vh.subtitle = (TextView) convertView.findViewById(R.id.tv_row_subtitle);
                vh.meta = (TextView) convertView.findViewById(R.id.tv_row_meta);
                convertView.setTag(vh);
            } else {
                vh = (ViewHolder) convertView.getTag();
            }

            Track track = searchResults.get(position);
            vh.icon.setImageResource(R.drawable.ic_music_note);
            vh.title.setText(track.title);
            vh.title.setTextColor(getResources().getColor(
                    loadedTrackId == track.id ? R.color.accent_primary : R.color.text_primary
            ));
            vh.subtitle.setText(track.artist + "  •  " + track.folderName);
            vh.meta.setText(formatTime((int) track.durationMs));
            return convertView;
        }

        private class ViewHolder {
            ImageView icon;
            TextView title;
            TextView subtitle;
            TextView meta;
        }
    }

    private class LyricsAdapter extends BaseAdapter {

        @Override
        public int getCount() {
            return (activeLyrics != null && activeLyrics.syncLyricsLines != null)
                    ? activeLyrics.syncLyricsLines.length : 0;
        }

        @Override
        public Object getItem(int position) {
            return activeLyrics.syncLyricsLines[position];
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView tv;
            if (convertView == null) {
                tv = new TextView(MainActivity.this);
                int padH = (int) (8 * getResources().getDisplayMetrics().density);
                int padV = (int) (10 * getResources().getDisplayMetrics().density);
                tv.setPadding(padH, padV, padH, padV);
                tv.setGravity(Gravity.CENTER_HORIZONTAL);
            } else {
                tv = (TextView) convertView;
            }

            boolean isHighlighted = activeLyrics.isSynced && (position == highlightedLyricIndex);
            tv.setText(activeLyrics.syncLyricsLines[position]);
            tv.setTextSize(isHighlighted ? 18f : 14f);
            tv.setTypeface(null, isHighlighted ? Typeface.BOLD : Typeface.NORMAL);
            tv.setTextColor(getResources().getColor(
                    isHighlighted ? R.color.accent_primary : R.color.text_secondary
            ));
            return tv;
        }
    }
}
