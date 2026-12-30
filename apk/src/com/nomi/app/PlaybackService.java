package com.nomi.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.net.wifi.WifiManager;
import android.os.PowerManager;
import android.os.SystemClock;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Foreground narration engine: loads a book chapter, builds its script (offline, or AI-rewritten for
 * 三人视角解说 / 哄睡故事), then speaks segment by segment with the system TTS or a user-configured
 * cloud TTS provider. Also runs the sleep ambience and updates a media control notification.
 */
public final class PlaybackService extends Service {

    public static final String ACTION_PLAY = "com.nomi.app.action.PLAY";
    public static final String ACTION_TOGGLE = "com.nomi.app.action.TOGGLE";
    public static final String ACTION_STOP = "com.nomi.app.action.STOP";
    public static final String ACTION_NEXT = "com.nomi.app.action.NEXT";
    public static final String ACTION_PREV = "com.nomi.app.action.PREV";
    public static final String ACTION_TIMER_STOPPED = "com.nomi.app.action.TIMER_STOPPED";
    public static final String ACTION_TIMER_EXIT = "com.nomi.app.action.TIMER_EXIT";

    public static final String EXTRA_BOOK_ID = "bookId";
    public static final String EXTRA_CHAPTER = "chapter";
    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_SEG = "seg";

    private static final String CHANNEL_ID = "nomi_playback";
    private static final int NOTIF_ID = 1001;
    private static final int REQ_CONTENT = 11;
    private static final int REQ_TOGGLE = 12;
    private static final int REQ_STOP = 13;
    private static final int REQ_PREV = 14;
    private static final int REQ_NEXT = 15;

    // ------------------------------------------------------------ static state (read by activities)

    public static volatile String stateBookId = "";
    public static volatile String stateBookTitle = "";
    public static volatile String stateChapterTitle = "";
    public static volatile String stateMode = ScriptBuilder.MODE_READ;
    public static volatile int stateChapter = 0;
    public static volatile int stateSeg = 0;
    public static volatile int stateSegCount = 0;
    public static volatile boolean statePlaying = false;
    public static volatile boolean statePreparing = false;
    public static volatile boolean statePaused = true;
    public static volatile ScriptBuilder.ChapterScript stateScript = null;
    public static volatile String status = "";
    public static volatile String notice = "";
    public static volatile String noticeKey = "";

    private static volatile PlaybackService instance;

    public static PlaybackService get() {
        return instance;
    }

    /** Start (or switch) narration; the service loads the chapter in the background. */
    public static void play(Context c, String bookId, int chapter, String mode, int startSeg) {
        if (c == null || bookId == null || bookId.length() == 0) {
            return;
        }
        Context app = c.getApplicationContext();
        Intent i = new Intent(app, PlaybackService.class);
        i.setAction(ACTION_PLAY);
        i.putExtra(EXTRA_BOOK_ID, bookId);
        i.putExtra(EXTRA_CHAPTER, chapter);
        i.putExtra(EXTRA_MODE, mode == null ? ScriptBuilder.MODE_READ : mode);
        i.putExtra(EXTRA_SEG, startSeg);
        try {
            app.startForegroundService(i);
        } catch (Throwable t) {
            try {
                app.startService(i);
            } catch (Throwable ignored) {
            }
        }
    }

    /** Called by SleepTimer when the countdown reaches zero. */
    public static void timerFired(Context c) {
        final PlaybackService svc = instance;
        if (svc != null) {
            svc.main.post(new Runnable() {
                @Override
                public void run() {
                    svc.onSleepTimerFired();
                }
            });
        } else if (c != null) {
            Context app = c.getApplicationContext();
            Prefs.setSleepChapterEnd(app, false);
            if (Prefs.timerExit(app)) {
                Prefs.setTimerExitPending(app, true);
                // v0.9.3: the timer stops EVERY audio layer (narration is not running here, but music /
                // noise may be) and clears the pure-music foreground notification.
                Ambience.stop();
                MusicService.send(app, MusicService.ACTION_SYNC);
                sendTimerBroadcast(app, ACTION_TIMER_EXIT);
            } else {
                Prefs.setPendingRepeat(app, true);
                if (Prefs.sleepFade(app)) {
                    // fadeOutAndStop stops music + noise and notifies MusicService via MusicListener.
                    Ambience.fadeOutAndStop(8000);
                } else {
                    Ambience.stop();
                    MusicService.send(app, MusicService.ACTION_SYNC);
                }
                sendTimerBroadcast(app, ACTION_TIMER_STOPPED);
            }
        }
    }

    private static void sendTimerBroadcast(Context app, String action) {
        try {
            Intent i = new Intent(action);
            i.setPackage(app.getPackageName());
            app.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    /** Change global narration speed (0.5..2.0); restarts the current segment when playing. */
    public static void setSpeed(Context c, float v) {
        Prefs.setPlaybackSpeed(c, v);
        applyAudioPrefs(c);
    }

    /** Change global voice tone / pitch multiplier (Prefs.PITCH_MIN..PITCH_MAX = 0.30..3.00); restarts the current segment when playing. */
    public static void setVoicePitch(Context c, float v) {
        Prefs.setVoicePitch(c, v);
        applyAudioPrefs(c);
    }

    /** Change narration volume (0..100); re-applies the current segment when playing. */
    public static void setNarrationVolume(Context c, int v) {
        Prefs.setNarrationVolume(c, v);
        applyAudioPrefs(c);
    }

    public static void applyAudioPrefs(Context c) {
        final PlaybackService svc = instance;
        if (svc != null) {
            svc.main.post(new Runnable() {
                @Override
                public void run() {
                    svc.onAudioPrefsChanged();
                }
            });
        }
    }

    /** Jump to a segment of the currently loaded script, or restart the last book at that segment. */
    public static void seekToSeg(Context c, int seg) {
        final PlaybackService svc = instance;
        if (svc != null && svc.script != null && !svc.script.segs.isEmpty()) {
            final int target = Math.max(0, Math.min(seg, svc.script.segs.size() - 1));
            svc.main.post(new Runnable() {
                @Override
                public void run() {
                    if (svc.script != null) {
                        svc.startAt(target);
                    }
                }
            });
        } else if (c != null) {
            String bid = Prefs.lastBookId(c);
            if (bid != null && bid.length() > 0) {
                play(c, bid, Prefs.lastPlayChapter(c), Prefs.lastPlayMode(c), Math.max(0, seg));
            }
        }
    }

    // ------------------------------------------------------------ instance state

    private final Handler main = new Handler(Looper.getMainLooper());
    private final SystemSpeaker.Listener sysListener = new SystemSpeaker.Listener() {
        @Override
        public void onReady(boolean ok) {
            if (!ok) {
                sysInitFailed = true;
                if (speakingLocal || playingRemote) {
                    return;
                }
                String detail = sys != null ? sys.lastError() : "";
                if (statePlaying || statePreparing) {
                    handleSystemFailure(detail);
                }
            } else {
                sysInitFailed = false;
                consecutiveErrors = 0;
                lastSysError = "";
            }
        }

        @Override
        public void onStart(String uttId) {
            if (uttId != null && uttId.equals(currentUttId)) {
                consecutiveErrors = 0;
            }
        }

        @Override
        public void onDone(String uttId) {
            if (uttId != null && uttId.equals(currentUttId) && statePlaying && !paused && !playingRemote && !speakingLocal) {
                consecutiveErrors = 0;
                onSegmentDone();
            }
        }

        @Override
        public void onError(String uttId, String message) {
            if (uttId != null && uttId.equals(currentUttId) && statePlaying && !paused && !playingRemote && !speakingLocal) {
                consecutiveErrors++;
                lastSysError = message == null ? "" : message;
                if (consecutiveErrors >= 3) {
                    handleSystemFailure(lastSysError);
                } else {
                    onSegmentDone();
                }
            }
        }
    };

    private final LocalTts.Listener localListener = new LocalTts.Listener() {
        @Override
        public void onReady(boolean ok, String error) {
            if (!ok) {
                localFailed = true;
                lastLocalError = error == null ? "" : error;
                if (statePlaying && !paused && speakingLocal && !playingRemote) {
                    handleLocalFailure(lastLocalError);
                }
            } else {
                localFailed = false;
            }
        }

        @Override
        public void onStart(String uttId) {
            if (uttId != null && uttId.equals(currentLocalUtt)) {
                consecutiveErrors = 0;
            }
        }

        @Override
        public void onDone(String uttId) {
            if (uttId != null && uttId.equals(currentLocalUtt) && statePlaying && !paused
                    && !playingRemote && speakingLocal) {
                consecutiveErrors = 0;
                speakingLocal = false;
                onSegmentDone();
            }
        }

        @Override
        public void onError(String uttId, String message) {
            if (uttId != null && uttId.equals(currentLocalUtt) && statePlaying && !paused
                    && !playingRemote && speakingLocal) {
                consecutiveErrors++;
                lastLocalError = message == null ? "" : message;
                if (consecutiveErrors >= 3) {
                    handleLocalFailure(lastLocalError);
                } else {
                    speakingLocal = false;
                    onSegmentDone();
                }
            }
        }
    };

    private ExecutorService bg;
    private ExecutorService net;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private NotificationManager nm;

    private volatile int token = 0;
    private volatile int segToken = 0;
    private String currentUttId = "";
    private int uttSeq = 0;
    private int consecutiveErrors = 0;

    private Library.Book book;
    private BookParser.BookContent content;
    private List<Characters.CharacterInfo> chars = new ArrayList<>();
    private String mode = ScriptBuilder.MODE_READ;
    private int chapter = 0;
    private ScriptBuilder.ChapterScript script;
    /** v1.2: realtime chunked adaptation stream for the loaded chapter. */
    private NarrationGenerator.Stream stream;
    private boolean waitingStream = false;
    private int segIndex = 0;
    private boolean paused = false;
    private boolean remoteBroken = false;

    private SystemSpeaker sys;
    private boolean sysInitFailed = false;
    private boolean systemBroken = false;
    private String lastSysError = "";

    private LocalTts local;
    private boolean localFailed = false;
    private boolean speakingLocal = false;
    private String currentLocalUtt = "";
    private int localUttSeq = 0;
    private String lastLocalError = "";
    private ScriptBuilder.Seg currentSeg;
    private int currentSegToken = -1;
    private boolean fallbackNoticed = false;
    /** True when the segment currently being played was rendered by the built-in offline voice. */
    private boolean currentIsLocal = false;

    private MediaPlayer remotePlayer;
    private boolean playingRemote = false;

    private Runnable delayedStop;

    // ---- system media session / audio focus / headphone unplug (v0.5.0)
    private MediaSession session;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private boolean focusHeld = false;
    private boolean pausedByFocus = false;
    private BroadcastReceiver noisyReceiver;
    private boolean noisyRegistered = false;

    private final AudioManager.OnAudioFocusChangeListener focusListener = new AudioManager.OnAudioFocusChangeListener() {
        @Override
        public void onAudioFocusChange(final int change) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (change == AudioManager.AUDIOFOCUS_LOSS) {
                        pausedByFocus = false;
                        if (statePlaying && !paused) {
                            togglePause();
                        }
                    } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        if (statePlaying && !paused) {
                            pausedByFocus = true;
                            togglePause();
                        }
                    } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
                        if (pausedByFocus) {
                            pausedByFocus = false;
                            if (paused && script != null && !script.segs.isEmpty()) {
                                togglePause();
                            }
                        }
                    }
                }
            });
        }
    };

    private final MediaSession.Callback sessionCallback = new MediaSession.Callback() {
        @Override
        public void onPlay() {
            onMediaPlay();
        }

        @Override
        public void onPause() {
            if (statePlaying && !paused) {
                togglePause();
            }
        }

        @Override
        public void onStop() {
            stopAll();
        }

        @Override
        public void onSkipToNext() {
            nextSeg();
        }

        @Override
        public void onSkipToPrevious() {
            prevSeg();
        }

        @Override
        public void onSeekTo(long pos) {
            if (script != null && !script.segs.isEmpty()) {
                startAt(Math.max(0, Math.min((int) pos, script.segs.size() - 1)));
            }
        }
    };

    private void onMediaPlay() {
        if (statePreparing) {
            return;
        }
        if (script != null && !script.segs.isEmpty()) {
            if (paused || !statePlaying) {
                togglePause();
            }
            return;
        }
        String bid = stateBookId != null && stateBookId.length() > 0 ? stateBookId : Prefs.lastBookId(this);
        if (bid != null && bid.length() > 0 && Library.get(this, bid) != null) {
            play(this, bid, Prefs.lastPlayChapter(this), Prefs.lastPlayMode(this), Prefs.lastPlaySeg(this));
        }
    }

    private void initMediaSession() {
        try {
            audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        } catch (Throwable ignored) {
            audioManager = null;
        }
        try {
            session = new MediaSession(this, "NomiPlayback");
            session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
            session.setCallback(sessionCallback);
            session.setActive(true);
        } catch (Throwable t) {
            session = null;
        }
        try {
            noisyReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent != null && AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) {
                        if (statePlaying && !paused) {
                            togglePause();
                        }
                    }
                }
            };
            IntentFilter f = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(noisyReceiver, f, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(noisyReceiver, f);
            }
            noisyRegistered = true;
        } catch (Throwable ignored) {
        }
    }

    private void releaseMediaSession() {
        if (noisyReceiver != null && noisyRegistered) {
            try {
                unregisterReceiver(noisyReceiver);
            } catch (Throwable ignored) {
            }
        }
        noisyRegistered = false;
        abandonFocus();
        try {
            if (session != null) {
                session.setActive(false);
                session.release();
            }
        } catch (Throwable ignored) {
        }
        session = null;
    }

    private void requestFocus() {
        if (focusHeld) {
            return;
        }
        try {
            if (audioManager == null) {
                audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
            }
            if (audioManager == null) {
                return;
            }
            if (focusRequest == null) {
                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build();
                focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(attrs)
                        .setWillPauseWhenDucked(false)
                        .setOnAudioFocusChangeListener(focusListener)
                        .build();
            }
            int r = audioManager.requestAudioFocus(focusRequest);
            focusHeld = r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        } catch (Throwable ignored) {
            focusHeld = false;
        }
    }

    private void abandonFocus() {
        try {
            if (audioManager != null && focusRequest != null) {
                audioManager.abandonAudioFocusRequest(focusRequest);
            }
        } catch (Throwable ignored) {
        }
        focusHeld = false;
        pausedByFocus = false;
    }

    /** Push the current transport state + metadata to the system (lock screen, notification shade, Bluetooth, Wear). */
    private void syncMediaState() {
        if (session == null) {
            return;
        }
        try {
            long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                    | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                    | PlaybackState.ACTION_STOP | PlaybackState.ACTION_SEEK_TO;
            int st;
            if (statePreparing) {
                st = PlaybackState.STATE_BUFFERING;
            } else if (statePlaying && !paused) {
                st = PlaybackState.STATE_PLAYING;
            } else if (script != null) {
                st = PlaybackState.STATE_PAUSED;
            } else {
                st = PlaybackState.STATE_STOPPED;
            }
            PlaybackState ps = new PlaybackState.Builder()
                    .setActions(actions)
                    .setState(st, stateSeg, Prefs.playbackSpeed(this))
                    .build();
            session.setPlaybackState(ps);

            String title = stateBookTitle == null || stateBookTitle.length() == 0 ? "诺眠" : stateBookTitle;
            String chap = stateChapterTitle == null ? "" : stateChapterTitle;
            MediaMetadata.Builder mb = new MediaMetadata.Builder();
            mb.putString(MediaMetadata.METADATA_KEY_TITLE, title);
            mb.putString(MediaMetadata.METADATA_KEY_ARTIST, chap.length() > 0 ? chap : ScriptBuilder.modeLabel(stateMode));
            mb.putString(MediaMetadata.METADATA_KEY_ALBUM, "诺眠 · " + ScriptBuilder.modeLabel(stateMode));
            mb.putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, title);
            mb.putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, chap);
            mb.putLong(MediaMetadata.METADATA_KEY_TRACK_NUMBER, stateChapter + 1);
            if (content != null) {
                mb.putLong(MediaMetadata.METADATA_KEY_NUM_TRACKS, content.chapters.size());
            }
            session.setMetadata(mb.build());
        } catch (Throwable ignored) {
        }
    }

    /** Speed / tone preference changed: restart the current segment so the new voice settings apply immediately. */
    private void onAudioPrefsChanged() {
        if (statePlaying && !paused && script != null && !script.segs.isEmpty()
                && segIndex >= 0 && segIndex < script.segs.size()) {
            startAt(segIndex);
        } else {
            if (playingRemote && remotePlayer != null) {
                applyRemoteSpeed(remotePlayer);
                applyRemoteVolume(remotePlayer);
            }
            updateNotification();
        }
    }

    private void applyRemoteSpeed(MediaPlayer mp) {
        try {
            PlaybackParams pp = mp.getPlaybackParams();
            pp.setSpeed(Prefs.playbackSpeed(this));
            mp.setPlaybackParams(pp);
        } catch (Throwable ignored) {
        }
    }

    private void applyRemoteVolume(MediaPlayer mp) {
        try {
            float v = Math.max(0f, Math.min(1f, Prefs.narrationVolume(this) / 100f));
            mp.setVolume(v, v);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ lifecycle

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        bg = Executors.newSingleThreadExecutor();
        net = Executors.newCachedThreadPool();
        nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        createChannel();
        initMediaSession();
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nomi:playback");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(8 * 60 * 60 * 1000L);
            }
        } catch (Throwable ignored) {
        }
        try {
            startForeground(NOTIF_ID, buildNotification("准备朗读…"));
        } catch (Throwable ignored) {
        }
        updatePlaybackLocks();
    }

    /** v1.1.0: keep CPU (and Wi-Fi for remote TTS) awake only while actually playing/preparing. */
    private void updatePlaybackLocks() {
        boolean need = statePlaying || statePreparing;
        try {
            if (need) {
                if (wakeLock == null) {
                    PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                    if (pm != null) {
                        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nomi:playback");
                        wakeLock.setReferenceCounted(false);
                    }
                }
                if (wakeLock != null) {
                    // Refresh the timeout on every state change so long listening sessions never lose the lock.
                    wakeLock.acquire(12 * 60 * 60 * 1000L);
                }
                if (wifiLock == null) {
                    WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                    if (wm != null) {
                        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "nomi:playback-wifi");
                        wifiLock.setReferenceCounted(false);
                    }
                }
                if (wifiLock != null && !wifiLock.isHeld()) {
                    wifiLock.acquire();
                }
            } else {
                if (wakeLock != null && wakeLock.isHeld()) {
                    wakeLock.release();
                }
                if (wifiLock != null && wifiLock.isHeld()) {
                    wifiLock.release();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null || intent.getAction() == null ? "" : intent.getAction();
        if (ACTION_PLAY.equals(action)) {
            String bookId = intent.getStringExtra(EXTRA_BOOK_ID);
            int ch = intent.getIntExtra(EXTRA_CHAPTER, 0);
            String m = intent.getStringExtra(EXTRA_MODE);
            int seg = intent.getIntExtra(EXTRA_SEG, 0);
            if (m == null || m.length() == 0) {
                m = ScriptBuilder.MODE_READ;
            }
            beginPlay(bookId, ch, m, seg);
        } else if (ACTION_TOGGLE.equals(action)) {
            togglePause();
        } else if (ACTION_STOP.equals(action)) {
            stopAll();
        } else if (ACTION_NEXT.equals(action)) {
            nextSeg();
        } else if (ACTION_PREV.equals(action)) {
            prevSeg();
        } else if (action.length() == 0) {
            // v1.1.0: the system recreated the sticky service after the process was killed while
            // the screen was off. Resume narration from the persisted position.
            if (!statePlaying && !statePreparing && script == null) {
                String bid = Prefs.lastBookId(this);
                if (bid != null && bid.length() > 0 && Library.get(this, bid) != null) {
                    beginPlay(bid, Prefs.lastPlayChapter(this), Prefs.lastPlayMode(this), Prefs.lastPlaySeg(this));
                }
            }
        }
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Swiping the app from recents must not interrupt narration; keep the foreground service alive.
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        token++;
        cancelDelayedStop();
        stopAudio();
        if (sys != null) {
            sys.shutdown();
            sys = null;
        }
        if (local != null) {
            local.release();
            local = null;
        }
        speakingLocal = false;
        markPlaying(false);
        statePreparing = false;
        statePaused = true;
        stateScript = null;
        stateSegCount = 0;
        stateChapterTitle = "";
        releaseMediaSession();
        // v0.7.0: the music layer is independent (its own MusicService); only the noise layer belongs to narration.
        Ambience.stopNoise();
        if (wakeLock != null && wakeLock.isHeld()) {
            try {
                wakeLock.release();
            } catch (Throwable ignored) {
            }
        }
        if (wifiLock != null && wifiLock.isHeld()) {
            try {
                wifiLock.release();
            } catch (Throwable ignored) {
            }
        }
        if (bg != null) {
            bg.shutdownNow();
        }
        if (net != null) {
            net.shutdownNow();
        }
        if (instance == this) {
            instance = null;
        }
        try {
            if (nm != null) {
                nm.cancel(NOTIF_ID);
            }
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ------------------------------------------------------------ loading

    private void beginPlay(final String bookId, final int chapterIdx, final String md, final int startSeg) {
        if (bookId == null || bookId.length() == 0) {
            stopAll();
            return;
        }
        cancelDelayedStop();
        token++;
        final int myToken = token;
        // v1.3: 「AI 哄睡对话」资产严格锁定为「哄睡故事」模式，无论从哪个入口播放都不允许切换为其他模式。
        final String mdEff = Library.isChatBook(Library.get(this, bookId)) ? ScriptBuilder.MODE_BEDTIME : md;
        stopAudio();
        paused = false;
        remoteBroken = false;
        consecutiveErrors = 0;
        lastSysError = "";
        systemBroken = false;
        localFailed = false;
        lastLocalError = "";
        currentLocalUtt = "";
        currentSeg = null;
        currentSegToken = -1;
        fallbackNoticed = false;
        currentIsLocal = false;
        script = null;
        // v1.2: a mode / book / voice switch restarts the realtime adaptation stream and re-prefetches cache.
        stream = null;
        waitingStream = false;
        book = null;
        content = null;
        this.mode = mdEff;
        CacheManager.maybeAutoClean(this);
        this.chapter = chapterIdx;
        this.segIndex = Math.max(0, startSeg);
        stateBookId = bookId;
        stateBookTitle = "";
        stateChapterTitle = "";
        stateMode = mdEff;
        stateChapter = chapterIdx;
        stateSeg = Math.max(0, startSeg);
        stateSegCount = 0;
        stateScript = null;
        markPlaying(false);
        statePreparing = true;
        updatePlaybackLocks();
        statePaused = false;
        status = "正在准备…";
        Prefs.setLastPlay(this, bookId, chapterIdx, Math.max(0, startSeg), mdEff);
        Prefs.setLastMode(this, mdEff);
        updateNotification();
        bg.execute(new Runnable() {
            @Override
            public void run() {
                loadInitial(bookId, chapterIdx, mdEff, startSeg, myToken);
            }
        });
    }

    private static String gendersText(BookParser.BookContent bc) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < bc.chapters.size() && sb.length() < 120000; i++) {
            sb.append(bc.chapters.get(i).text).append('\n');
        }
        return sb.toString();
    }

    /** Background thread: read book, make sure characters exist, then build the chapter script. */
    private void loadInitial(String bookId, int chapterIdx, String md, int startSeg, int myToken) {
        try {
            if (isStale(myToken)) {
                return;
            }
            Library.Book b = Library.get(this, bookId);
            if (b == null) {
                throw new IOException("找不到这本书，可能已被删除");
            }
            BookParser.BookContent bc = Library.parseBook(this, b);
            if (chapterIdx < 0 || chapterIdx >= bc.chapters.size()) {
                throw new IOException("章节不存在（第 " + (chapterIdx + 1) + " 章）");
            }
            List<Characters.CharacterInfo> cs = Characters.load(this, bookId);
            if (cs.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < bc.chapters.size() && sb.length() < 80000; i++) {
                    sb.append(bc.chapters.get(i).text).append('\n');
                }
                String sample = sb.toString();
                LlmClient.LlmConfig llm = Prefs.llm(this);
                if (llm != null && llm.ok()) {
                    try {
                        List<Characters.CharacterInfo> ai = LlmClient.extractCharacters(llm, sample);
                        if (ai != null && !ai.isEmpty()) {
                            cs = ai;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (cs.isEmpty()) {
                    cs = Characters.extract(sample);
                }
                if (!cs.isEmpty()) {
                    Characters.save(this, bookId, cs);
                }
            } else if (Characters.fillGenders(cs, gendersText(bc))) {
                // Older saved character lists have no gender: infer it once so 他/她 pronoun resolution
                // and role voice selection work for existing books too.
                Characters.save(this, bookId, cs);
            }
            loadScriptFor(b, bc, cs, bc.chapters.get(chapterIdx).title, bookId, chapterIdx, md, startSeg, myToken);
        } catch (final Throwable t) {
            postLoadError(myToken, t);
        }
    }

    private void loadScriptFor(final Library.Book bFinal, final BookParser.BookContent bcFinal,
                               final List<Characters.CharacterInfo> csFinal, final String chapterTitle,
                               final String bookId, final int chapterIdx, final String md,
                               final int startSeg, final int myToken) {
        try {
            if (isStale(myToken)) {
                return;
            }
            LlmClient.bind(this);
            boolean aiMode = NarrationGenerator.aiAvailable(this);
            if (aiMode) {
                String st = ScriptBuilder.MODE_TRANSLATE.equals(md) ? "正在把当前段翻译为中文…"
                        : ScriptBuilder.MODE_THREE.equals(md) ? "正在把当前段改编为说书文…"
                        : ScriptBuilder.MODE_BEDTIME.equals(md) ? "正在把当前段改编为哄睡故事…"
                        : ScriptBuilder.MODE_ROLE.equals(md) ? "正在整理文稿并区分旁白与人物…"
                        : "正在整理当前段文稿…";
                postStatus(myToken, st);
            }
            // v1.2: realtime chunked adaptation — only the first small units are prepared before playback;
            // the rest are generated on demand and prefetched as playback advances.
            final NarrationGenerator.Stream st = NarrationGenerator.open(this, bFinal, bcFinal, chapterIdx, md, csFinal);
            if (isStale(myToken)) {
                return;
            }
            if (st.hasMore()) {
                st.generateNext(Math.min(2, st.totalUnits()));
                while (st.script.segs.isEmpty() && st.hasMore()) {
                    st.generateNext(1);
                }
            }
            final ScriptBuilder.ChapterScript sc = st.script;
            if (sc.note == null || sc.note.length() == 0) {
                String ln = st.lastNote();
                if (ln != null && ln.length() > 0) {
                    sc.note = ln;
                }
            }
            if (sc.segs.isEmpty()) {
                throw new IOException("本章没有可朗读的内容");
            }
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (myToken != token || instance != PlaybackService.this) {
                        return;
                    }
                    book = bFinal;
                    content = bcFinal;
                    chars = csFinal;
                    chapter = chapterIdx;
                    mode = md;
                    script = sc;
                    stream = st;
                    waitingStream = false;
                    stateBookId = bookId;
                    stateBookTitle = bFinal.title == null ? "" : bFinal.title;
                    stateChapterTitle = chapterTitle == null ? "" : chapterTitle;
                    stateScript = sc;
                    stateSegCount = sc.segs.size();
                    statePreparing = false;
                    if (sc.note != null && sc.note.length() > 0) {
                        setNotice(sc.note);
                    }
                    if (Prefs.ambEnabled(PlaybackService.this)) {
                        Ambience.playNoise(PlaybackService.this, Prefs.ambTrack(PlaybackService.this), Prefs.ambVolume(PlaybackService.this));
                    } else if (Ambience.noisePlaying()) {
                        Ambience.stopNoise();
                    }
                    if (Prefs.musicEnabled(PlaybackService.this)) {
                        Ambience.playMusic(PlaybackService.this, Prefs.musicVolume(PlaybackService.this));
                        MusicService.send(PlaybackService.this, MusicService.ACTION_SYNC);
                    }
                    startAt(Math.max(0, Math.min(startSeg, sc.segs.size() - 1)));
                }
            });
        } catch (final Throwable t) {
            postLoadError(myToken, t);
        }
    }

    private void postLoadError(final int myToken, final Throwable t) {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (myToken != token || instance != PlaybackService.this) {
                    return;
                }
                token++;
                stopAudio();
                paused = true;
                statePaused = true;
                script = null;
                stream = null;
                waitingStream = false;
                stateScript = null;
                stateSegCount = 0;
                statePreparing = false;
                markPlaying(false);
                updatePlaybackLocks();
                status = "加载失败：" + shortMsg(t);
                setNotice(status);
                updateNotification();
                scheduleStop(4000);
            }
        });
    }

    private void postStatus(final int myToken, final String text) {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (myToken != token || instance != PlaybackService.this) {
                    return;
                }
                status = text;
                updateNotification();
            }
        });
    }

    private boolean isStale(int myToken) {
        return myToken != token || instance != this;
    }

    private String shortMsg(Throwable t) {
        String m = t == null ? "" : (t.getMessage() == null ? t.toString() : t.getMessage());
        m = m.replaceAll("\\s+", " ").trim();
        return m.length() > 100 ? m.substring(0, 100) + "…" : m;
    }

    // ------------------------------------------------------------ playback

    /** Must run on the main thread. */
    private void startAt(int idx) {
        if (script == null || script.segs.isEmpty()) {
            status = "没有可朗读的内容";
            markPlaying(false);
            updateNotification();
            return;
        }
        if (idx >= script.segs.size()) {
            if (stream != null && stream.hasMore()) {
                // Realtime adaptation: generate the next small unit(s) on demand, then resume here.
                requestMoreSegments(idx);
                return;
            }
            if (stream != null && waitingStream) {
                return; // already generating the next unit
            }
            chapterFinished();
            return;
        }
        if (idx < 0) {
            idx = 0;
        }
        waitingStream = false;
        cancelDelayedStop();
        paused = false;
        segToken++;
        final int mySegToken = segToken;
        final int targetIdx = idx;
        segIndex = idx;
        stateSeg = idx;
        markPlaying(true);
        statePreparing = false;
        statePaused = false;
        status = "";
        final ScriptBuilder.Seg seg = script.segs.get(idx);
        final String bid = book != null ? book.id : stateBookId;
        final int chIdx = chapter;
        Prefs.setLastPlay(this, bid, chIdx, targetIdx, mode);
        requestFocus();
        final String recTitle = stateBookTitle == null ? "" : stateBookTitle;
        final String recChap = stateChapterTitle == null ? "" : stateChapterTitle;
        net.execute(new Runnable() {
            @Override
            public void run() {
                Library.updateProgress(getApplicationContext(), bid, chIdx, targetIdx);
                History.record(getApplicationContext(), bid, recTitle, chIdx, targetIdx, recChap, "listen");
                if (targetIdx == 0 || targetIdx % 5 == 0) {
                    SyncClient.schedulePush(getApplicationContext());
                }
            }
        });
        updateNotification();
        final TtsProviders.Provider p0 = Prefs.activeProvider(this);
        TtsProviders.Provider picked = p0;
        // v1.2: 扮演读书不支持系统 TTS（无法区分角色声线），遇到系统引擎时强制改用内置离线多声线。
        if (ScriptBuilder.MODE_ROLE.equals(mode) && picked != null && "system".equals(picked.type)) {
            picked = TtsProviders.builtinProvider();
            setNotice("「扮演读书」不支持系统 TTS，已自动改用内置离线多声线");
        }
        final TtsProviders.Provider p = picked;
        currentSeg = seg;
        currentSegToken = mySegToken;
        // v1.2: realtime AI modes prefetch the next small unit into cache while this segment plays.
        prefetchStreamAhead();
        if (p != null && "builtin".equals(p.type)) {
            speakLocal(seg, mySegToken, p, false);
            // Warm up the next segment on the synthesis thread while the current one plays.
            // Delayed slightly so the current segment's synthesis request is always queued first.
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (mySegToken != segToken || !statePlaying || paused || script == null) {
                            return;
                        }
                        if (local != null && targetIdx + 1 < script.segs.size()) {
                            ScriptBuilder.Seg nextSeg = script.segs.get(targetIdx + 1);
                            VoiceParams nvp = voiceParams(nextSeg, p);
                            local.prepare(nextSeg.text, parseSid(nvp.voice), nvp.rate);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, 120L);
        } else if (p != null && !"system".equals(p.type) && !remoteBroken) {
            final VoiceParams vp = voiceParams(seg, p);
            net.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        final File f = TtsProviders.synthesize(getApplicationContext(), p, seg.text, vp.voice, vp.rate, seg.emotion, vp.pitch);
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                if (mySegToken != segToken || !statePlaying || paused || script == null) {
                                    return;
                                }
                                playRemoteFile(f, mySegToken, seg);
                            }
                        });
                    } catch (final Throwable t) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                if (mySegToken != segToken || !statePlaying || paused || script == null) {
                                    return;
                                }
                                remoteBroken = true;
                                String msg = shortMsg(t);
                                if (msg.length() > 70) {
                                    msg = msg.substring(0, 70) + "…";
                                }
                                setNotice("云端朗读失败，已自动切换为本地朗读：" + msg);
                                speakSystemOrLocal(seg, mySegToken, p);
                            }
                        });
                    }
                }
            });
        } else {
            speakSystemOrLocal(seg, mySegToken, p);
        }
    }

    /**
     * Realtime adaptation gate: when playback reaches the end of the already-generated segments,
     * generate the next small unit on a background thread (cache-first), then jump to {@code idx}.
     */
    private void requestMoreSegments(final int idx) {
        final NarrationGenerator.Stream st = stream;
        if (st == null || script == null) {
            chapterFinished();
            return;
        }
        if (waitingStream) {
            return;
        }
        if (!st.hasMore()) {
            chapterFinished();
            return;
        }
        waitingStream = true;
        segIndex = Math.max(0, idx);
        stateSeg = segIndex;
        statePreparing = true;
        status = ScriptBuilder.MODE_TRANSLATE.equals(mode) ? "正在实时翻译下一段外文…"
                : ScriptBuilder.MODE_THREE.equals(mode) ? "正在实时改编下一段说书文…"
                : ScriptBuilder.MODE_BEDTIME.equals(mode) ? "正在实时改编下一段哄睡故事…"
                : ScriptBuilder.MODE_ROLE.equals(mode) ? "正在整理下一段旁白与人物…"
                : "正在整理下一段文稿…";
        updateNotification();
        final int myToken = token;
        final int mySegToken = segToken;
        bg.execute(new Runnable() {
            @Override
            public void run() {
                int added = 0;
                Throwable err = null;
                try {
                    added = st.generateNext(2);
                } catch (Throwable t) {
                    err = t;
                }
                final int fAdded = added;
                final Throwable fErr = err;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (myToken != token || script != st.script) {
                            return;
                        }
                        waitingStream = false;
                        stateSegCount = script.segs.size();
                        String note = st.lastNote();
                        if (note != null && note.length() > 0) {
                            setNotice(note);
                        }
                        if (fErr != null && fAdded == 0) {
                            statePreparing = false;
                            status = "实时改编失败：" + shortMsg(fErr);
                            setNotice(status);
                            markPlaying(false);
                            paused = true;
                            statePaused = true;
                            updateNotification();
                            return;
                        }
                        if (idx < script.segs.size()) {
                            statePreparing = false;
                            if (statePlaying && !paused) {
                                startAt(idx);
                            }
                        } else if (st.hasMore()) {
                            requestMoreSegments(idx);
                        } else {
                            statePreparing = false;
                            chapterFinished();
                        }
                    }
                });
            }
        });
    }

    /** Warm the AI cache for upcoming units in the background while the current segment plays. */
    private void prefetchStreamAhead() {
        final NarrationGenerator.Stream st = stream;
        if (st == null || !st.hasMore()) {
            return;
        }
        final int myToken = token;
        try {
            bg.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (myToken != token || stream != st) {
                            return;
                        }
                        // cache-first: only fetch one small unit ahead (keeps token usage low)
                        if (st.hasMore()) {
                            st.generateNext(1);
                        }
                    } catch (Throwable ignored) {
                    }
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (myToken == token && script == st.script) {
                                stateSegCount = script.segs.size();
                            }
                        }
                    });
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static class VoiceParams {
        float pitch = 1.0f;
        float rate = 1.0f;
        float volume = 1.0f;
        String voice = "";
    }

    private VoiceParams voiceParams(ScriptBuilder.Seg seg, TtsProviders.Provider p) {
        VoiceParams vp = new VoiceParams();
        double pitch;
        double rate;
        double vol = 1.0;
        String md = mode;
        int sp = seg.speaker;
        if (ScriptBuilder.MODE_ROLE.equals(md)) {
            if (sp == Characters.NARRATOR) {
                pitch = 0.96;
                rate = 0.92;
            } else if (sp > 0) {
                Characters.CharacterInfo ci = Characters.byId(sp, chars);
                if (ci != null) {
                    pitch = ci.pitch > 0 ? ci.pitch : 1.0;
                    rate = ci.rate > 0 ? ci.rate : 1.0;
                } else {
                    pitch = 1.0;
                    rate = 1.0;
                }
            } else {
                pitch = 1.0;
                rate = 1.0;
            }
        } else if (ScriptBuilder.MODE_THREE.equals(md)) {
            // 说书：单一说书人声线，靠节奏与语气起伏表现抑扬顿挫
            if (sp == Characters.ANALYST) {
                pitch = 1.02;
                rate = 1.02;
            } else if (sp == Characters.COMPANION) {
                pitch = 1.06;
                rate = 0.98;
            } else {
                pitch = 0.95;
                rate = 0.98;
            }
        } else if (ScriptBuilder.MODE_BEDTIME.equals(md)) {
            pitch = 0.92;
            rate = 0.82;
        } else if (ScriptBuilder.MODE_TRANSLATE.equals(md)) {
            // 翻译听：译文为中文，使用自然中文叙事节奏
            pitch = 0.96;
            rate = 0.94;
        } else {
            // 通读：默认使用选定的单一声线连贯朗读（不按角色切声线）
            pitch = 0.96;
            rate = 0.94;
        }
        // 按题材（悬疑 / 恐怖 / 爱情 / 史诗 / 史料等）微调推进声线的音高与语速。
        String genre = stream != null ? stream.genre : "";
        if (genre == null || genre.length() == 0) {
            genre = NarrationGenerator.cachedGenre(this, stateBookId);
        }
        if (genre != null && genre.length() > 0 && !ScriptBuilder.MODE_ROLE.equals(md)) {
            double[] mood = LlmClient.genreVoiceMood(genre);
            pitch *= mood[0] / 0.96;
            rate *= mood[1] / 0.94;
        }
        String em = seg.emotion == null ? "neutral" : seg.emotion;
        if ("angry".equals(em)) {
            pitch += 0.10;
            rate += 0.10;
        } else if ("sad".equals(em)) {
            pitch -= 0.06;
            rate -= 0.12;
        } else if ("warm".equals(em)) {
            pitch += 0.03;
            rate -= 0.04;
        } else if ("whisper".equals(em)) {
            pitch -= 0.02;
            rate -= 0.08;
            vol = 0.65;
        } else if ("fear".equals(em)) {
            pitch += 0.12;
            rate += 0.08;
        } else if ("urgent".equals(em)) {
            pitch += 0.05;
            rate += 0.12;
        } else if ("happy".equals(em)) {
            pitch += 0.06;
            rate += 0.04;
        }
        // v0.5.0: user-adjustable global speed & voice tone (applied on top of mode / character / emotion).
        pitch *= Prefs.voicePitch(this);
        rate *= Prefs.playbackSpeed(this);
        // v1.2 Pro 声线自定义：在选定基础声线之上叠加音高 / 语速 / 温暖度（为后续 VIP 人声模拟预留）。
        if (MeTab.isProActive(this) && Prefs.voiceCustomEnabled(this)) {
            pitch *= Prefs.voiceCustomPitch(this);
            rate *= Prefs.voiceCustomRate(this);
            vol *= 1.0 + 0.12 * Prefs.voiceCustomWarmth(this);
        }
        // Wide tone range (0.30..3.00, ~3.3 octaves) and speed range (0.25×..4.00×) so
        // male / female / young / old can be clearly distinguished, especially with the built-in
        // Kokoro v1.1-zh voices (LocalTts applies independent speed + pitch with a WSOLA fallback).
        pitch = Math.max(Prefs.PITCH_MIN, Math.min(Prefs.PITCH_MAX, pitch));
        rate = Math.max(Prefs.SPEED_MIN, Math.min(Prefs.SPEED_MAX, rate));
        // v0.6.0: user-adjustable narration volume (0..100) scales every voice engine.
        vol *= Prefs.narrationVolume(this) / 100.0;
        if (vol < 0.0) {
            vol = 0.0;
        }
        if (vol > 1.5) {
            vol = 1.5;
        }
        vp.pitch = (float) pitch;
        vp.rate = (float) rate;
        vp.volume = (float) vol;
        if (p != null) {
            String v = p.voice == null ? "" : p.voice.trim();
            boolean builtin = "builtin".equals(p.type);
            boolean system = "system".equals(p.type);
            // v1.2: 「声线选择」仅对内置离线 TTS / Pro TTS 开放；系统 TTS 禁用内置声线，只保留语速/音高，
            // 云端自定义引擎仍按自己的 voice 参数工作。
            if (system) {
                v = "";
            } else if (ScriptBuilder.MODE_ROLE.equals(md) && sp > 0) {
                Characters.CharacterInfo ci = Characters.byId(sp, chars);
                String cv = ci != null && ci.voice != null ? ci.voice.trim() : "";
                if (cv.length() > 0) {
                    v = cv;
                } else if (builtin) {
                    v = Characters.defaultVoiceId(sp);
                }
            }
            vp.voice = v;
        }
        // 各模式选定的声线（通读/说书/哄睡）或全局默认旁白声线；仅对内置离线 / Pro / 云端生效。
        boolean narratorLike = sp == Characters.NARRATOR
                || ((ScriptBuilder.MODE_ROLE.equals(md) || ScriptBuilder.MODE_READ.equals(md)) && sp == Characters.UNKNOWN);
        if (narratorLike && p != null && !"system".equals(p.type)) {
            String mv = Prefs.modeVoice(this, md);
            if (mv != null && mv.trim().length() > 0) {
                vp.voice = mv.trim();
            } else if (Prefs.hasNarratorVoice(this)) {
                vp.voice = Prefs.narratorVoice(this);
            } else if ("builtin".equals(p.type)
                    && (vp.voice == null || vp.voice.trim().length() == 0)) {
                // 说书默认使用更沉稳的男声，通读/哄睡/翻译听默认知夏
                vp.voice = ScriptBuilder.MODE_THREE.equals(md) ? "4" : "0";
            }
        }
        // 翻译听小开关（或旧内部翻译模式）：译文是中文，自动匹配中文 TTS 声线；
        // 若当前选中的是英文离线声线（8/9/10）则回退为中文声线。
        boolean translateOn = ScriptBuilder.MODE_TRANSLATE.equals(md)
                || (ScriptBuilder.MODE_READ.equals(md) && Prefs.translateListen(this) && NarrationGenerator.aiAvailable(this));
        if (translateOn && p != null && "builtin".equals(p.type)) {
            String tv = vp.voice == null ? "" : vp.voice.trim();
            int sid = parseSid(tv);
            if (tv.length() == 0 || sid >= 8) {
                vp.voice = "0";
            }
        }
        return vp;
    }

    /** Try the system TTS engine first; the built-in offline voice takes over when it is unusable. */
    private void speakSystemOrLocal(ScriptBuilder.Seg seg, int mySegToken, TtsProviders.Provider p) {
        currentIsLocal = false;
        if (p != null && "builtin".equals(p.type)) {
            speakLocal(seg, mySegToken, p, false);
            return;
        }
        if (systemBroken) {
            // Already failed in this playback session: go straight to the fallback path.
            handleSystemFailure(lastSysError);
            return;
        }
        if (sys == null) {
            sys = new SystemSpeaker(this, sysListener);
        }
        if (sysInitFailed || sys.isFailed()) {
            handleSystemFailure(sys != null ? sys.lastError() : "");
            return;
        }
        VoiceParams vp = voiceParams(seg, null);
        uttSeq++;
        String id = "u" + mySegToken + "_" + uttSeq;
        currentUttId = id;
        speakingLocal = false;
        boolean ok = sys.speak(seg.text, vp.pitch, vp.rate, vp.volume, id);
        if (!ok) {
            handleSystemFailure(sys != null ? sys.lastError() : "");
        }
    }

    private static int parseSid(String voice) {
        if (voice == null) {
            return 0;
        }
        try {
            int n = Integer.parseInt(voice.trim());
            if (n >= 0 && n < LocalTts.SPEAKER_COUNT) {
                return n;
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    /** Speak with the built-in offline engine. Returns false when the engine is unavailable. */
    private boolean speakLocal(ScriptBuilder.Seg seg, int mySegToken, TtsProviders.Provider p, boolean fromFallback) {
        if (localFailed) {
            if (!fromFallback) {
                handleLocalFailure(lastLocalError);
                return false;
            }
            return false;
        }
        if (local == null) {
            local = new LocalTts(this, localListener);
        }
        VoiceParams vp = voiceParams(seg, p);
        localUttSeq++;
        String id = "l" + mySegToken + "_" + localUttSeq;
        currentLocalUtt = id;
        speakingLocal = true;
        if (sys != null) {
            sys.stop();
        }
        int sid = parseSid(vp.voice);
        boolean ok = local.speak(seg.text, sid, vp.pitch, vp.rate, vp.volume, id);
        if (!ok) {
            currentIsLocal = false;
            handleLocalFailure(local.lastError());
            return false;
        }
        currentIsLocal = true;
        if (fromFallback && !fallbackNoticed) {
            fallbackNoticed = true;
            setNotice("系统朗读未能启动，已自动改用诺眠离线语音（内置，离线可用）");
        }
        return true;
    }

    private void resetSystemSpeaker() {
        if (sys != null) {
            sys.shutdown();
            sys = null;
        }
        sysInitFailed = false;
        consecutiveErrors = 0;
        lastSysError = "";
    }

    /**
     * System TTS could not start or kept failing. Reset it and silently fall back to the built-in
     * offline voice for the current segment; if that is unavailable too, publish the failure and
     * keep the script so "播放" acts as a retry button.
     */
    private void handleSystemFailure(String detail) {
        String extra = detail == null ? "" : detail.trim();
        if (extra.length() == 0 && sys != null) {
            extra = sys.lastError();
        }
        systemBroken = true;
        resetSystemSpeaker();
        if (speakingLocal || playingRemote) {
            return;
        }
        if (!localFailed && currentSeg != null && currentSegToken == segToken
                && statePlaying && !paused && LocalTts.modelAvailable(this)) {
            if (speakLocal(currentSeg, currentSegToken, Prefs.activeProvider(this), true)) {
                return;
            }
            // speakLocal already reported the built-in failure through handleLocalFailure().
            return;
        }
        speakingLocal = false;
        String msg = "系统朗读不可用";
        if (extra != null && extra.length() > 0) {
            msg = msg + "：" + extra;
        }
        setNotice(msg + "。请启用系统 TTS 引擎 / 下载中文语音，或在「设置 → 朗读引擎」选择「诺眠离线语音（内置）」/ 添加云端朗读后重试。");
        markPlaying(false);
        statePreparing = false;
        paused = true;
        statePaused = true;
        status = "系统朗读不可用 · 点播放重试，或更换朗读引擎";
        updateNotification();
    }

    /** The built-in offline engine failed to initialise or kept failing; report and allow retry. */
    private void handleLocalFailure(String detail) {
        String extra = detail == null ? "" : detail.trim();
        if (extra.length() == 0 && local != null) {
            extra = local.lastError();
        }
        if (local != null) {
            local.release();
            local = null;
        }
        speakingLocal = false;
        currentLocalUtt = "";
        localFailed = false; // released above: the next play attempt starts a fresh engine
        consecutiveErrors = 0;
        String msg = "内置离线语音暂时不可用";
        if (extra != null && extra.length() > 0) {
            msg = msg + "：" + extra;
        }
        setNotice(msg + "。可在「设置 → 朗读引擎」改用系统朗读或添加云端朗读后重试。");
        markPlaying(false);
        statePreparing = false;
        paused = true;
        statePaused = true;
        status = "内置离线语音不可用 · 点播放重试";
        updateNotification();
    }

    private void playRemoteFile(final File f, final int mySegToken, final ScriptBuilder.Seg seg) {
        currentIsLocal = false;
        stopRemotePlayer();
        MediaPlayer mp = null;
        try {
            mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            mp.setDataSource(f.getAbsolutePath());
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer m) {
                    if (mySegToken == segToken && statePlaying && !paused && playingRemote) {
                        onSegmentDone();
                    }
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer m, int what, int extra) {
                    if (mySegToken == segToken && statePlaying && !paused) {
                        stopRemotePlayer();
                        remoteBroken = true;
                        setNotice("云端语音播放出错，已自动切换为本地朗读");
                        speakSystemOrLocal(seg, mySegToken, Prefs.activeProvider(PlaybackService.this));
                    }
                    return true;
                }
            });
            try {
                mp.setWakeMode(getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
            } catch (Throwable ignored) {
            }
            mp.prepare();
            mp.start();
            remotePlayer = mp;
            playingRemote = true;
            applyRemoteSpeed(mp);
            applyRemoteVolume(mp);
        } catch (Throwable t) {
            if (mp != null) {
                try {
                    mp.release();
                } catch (Throwable ignored) {
                }
            }
            remotePlayer = null;
            playingRemote = false;
            remoteBroken = true;
            setNotice("云端语音播放失败，已自动切换为本地朗读");
            speakSystemOrLocal(seg, mySegToken, Prefs.activeProvider(this));
        }
    }

    private void stopAudio() {
        segToken++;
        currentUttId = "";
        currentLocalUtt = "";
        speakingLocal = false;
        currentIsLocal = false;
        if (sys != null) {
            sys.stop();
        }
        if (local != null) {
            local.stop();
        }
        stopRemotePlayer();
    }

    private void stopRemotePlayer() {
        playingRemote = false;
        if (remotePlayer != null) {
            try {
                remotePlayer.stop();
            } catch (Throwable ignored) {
            }
            try {
                remotePlayer.reset();
            } catch (Throwable ignored) {
            }
            try {
                remotePlayer.release();
            } catch (Throwable ignored) {
            }
            remotePlayer = null;
        }
    }

    private void onSegmentDone() {
        if (!statePlaying || paused || script == null) {
            return;
        }
        consecutiveErrors = 0;
        currentUttId = "";
        ScriptBuilder.Seg seg = segIndex >= 0 && segIndex < script.segs.size() ? script.segs.get(segIndex) : null;
        long delay;
        boolean localVoice = currentIsLocal;
        if (localVoice) {
            // Built-in offline voice: the next segment's PCM is pre-synthesised and cached, so
            // only a short breath is needed between segments (no long engine start-up gap).
            delay = seg != null && seg.newPara ? 130 : 12;
        } else if (seg != null && seg.newPara) {
            if (ScriptBuilder.MODE_BEDTIME.equals(mode)) {
                delay = 1600;
            } else if (ScriptBuilder.MODE_ROLE.equals(mode)) {
                delay = 700;
            } else if (ScriptBuilder.MODE_THREE.equals(mode)) {
                delay = 600;
            } else {
                delay = 500;
            }
        } else {
            int len = seg == null || seg.text == null ? 0 : seg.text.length();
            delay = 180 + Math.min(170, len / 3);
        }
        final int expectToken = segToken;
        final int next = segIndex + 1;
        float spd = Prefs.playbackSpeed(this);
        if (spd < 0.5f) {
            spd = 0.5f;
        }
        delay = Math.max(localVoice ? 8L : 60L, (long) (delay / spd));
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (expectToken != segToken || !statePlaying || paused || script == null) {
                    return;
                }
                if (script == null || (next >= script.segs.size() && (stream == null || !stream.hasMore()))) {
                    chapterFinished();
                } else {
                    startAt(next);
                }
            }
        }, delay);
    }

    private void chapterFinished() {
        if (Prefs.sleepChapterEnd(this)) {
            Prefs.setSleepChapterEnd(this, false);
            onChapterEndSleep();
            return;
        }
        if (content == null || book == null) {
            finishPlayback("朗读结束");
            return;
        }
        final int nextCh = chapter + 1;
        if (nextCh >= content.chapters.size()) {
            finishPlayback("全书已播完");
            return;
        }
        cancelDelayedStop();
        token++;
        final int myToken = token;
        stopAudio();
        paused = false;
        script = null;
        stream = null;
        waitingStream = false;
        segIndex = 0;
        stateChapter = nextCh;
        stateSeg = 0;
        stateSegCount = 0;
        markPlaying(false);
        statePreparing = true;
        updatePlaybackLocks();
        stateScript = null;
        status = "正在准备下一章…";
        updateNotification();
        final Library.Book bFinal = book;
        final BookParser.BookContent bcFinal = content;
        final List<Characters.CharacterInfo> csFinal = chars;
        final String md = mode;
        final String bid = bFinal.id;
        final String chTitle = nextCh < bcFinal.chapters.size() ? bcFinal.chapters.get(nextCh).title : "";
        bg.execute(new Runnable() {
            @Override
            public void run() {
                loadScriptFor(bFinal, bcFinal, csFinal, chTitle, bid, nextCh, md, 0, myToken);
            }
        });
    }

    private void finishPlayback(String msg) {
        cancelDelayedStop();
        token++;
        stopAudio();
        paused = true;
        statePaused = true;
        script = null;
        stream = null;
        waitingStream = false;
        stateScript = null;
        stateSegCount = 0;
        markPlaying(false);
        statePreparing = false;
        updatePlaybackLocks();
        status = msg;
        updateNotification();
        scheduleStop(2600);
    }

    // ------------------------------------------------------------ public controls (main thread)

    private long playStartRealtime = 0L;

    /** 维护真实播放时长统计：开始播放记起点，暂停/停止时累计到本月聆听时长。 */
    private void markPlaying(boolean on) {
        if (on) {
            if (!statePlaying || playStartRealtime <= 0L) {
                playStartRealtime = SystemClock.elapsedRealtime();
            }
            statePlaying = true;
        } else {
            flushListenTime();
            statePlaying = false;
        }
        // v1.2 动态平衡音量：朗读时压低背景音乐，暂停/结束后平滑恢复。
        try {
            Ambience.setNarrationDucked(on && Prefs.balanceVolume(this));
        } catch (Throwable ignored) {
        }
        updatePlaybackLocks();
    }

    private void flushListenTime() {
        if (playStartRealtime <= 0L) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        long d = now - playStartRealtime;
        playStartRealtime = 0L;
        if (d > 0L) {
            try {
                Prefs.addListenMs(getApplicationContext(), Math.min(d, 12L * 60L * 60L * 1000L));
            } catch (Throwable ignored) {
            }
        }
    }

    public void togglePause() {
        if (statePreparing && script == null) {
            setNotice("正在准备内容，稍等一下");
            return;
        }
        if (script == null || script.segs.isEmpty()) {
            return;
        }
        if (paused) {
            consecutiveErrors = 0;
            lastSysError = "";
            lastLocalError = "";
            localFailed = false;
            sysInitFailed = false;
            systemBroken = false;
            startAt(segIndex);
        } else if (statePlaying) {
            paused = true;
            statePaused = true;
            markPlaying(false);
            status = "已暂停";
            stopAudio();
            updateNotification();
        } else {
            startAt(segIndex);
        }
    }

    public void nextSeg() {
        if (script == null || script.segs.isEmpty()) {
            return;
        }
        if (segIndex + 1 >= script.segs.size() && (stream == null || !stream.hasMore())) {
            chapterFinished();
        } else {
            startAt(segIndex + 1);
        }
    }

    public void prevSeg() {
        if (script == null || script.segs.isEmpty()) {
            return;
        }
        startAt(Math.max(0, segIndex - 1));
    }

    public void stopAll() {
        cancelDelayedStop();
        token++;
        stopAudio();
        paused = true;
        statePaused = true;
        script = null;
        stream = null;
        waitingStream = false;
        stateScript = null;
        stateSegCount = 0;
        markPlaying(false);
        statePreparing = false;
        updatePlaybackLocks();
        stateChapterTitle = "";
        status = "已停止";
        SleepTimer.cancel();
        Prefs.setSleepChapterEnd(this, false);
        Prefs.setPendingRepeat(this, false);
        abandonFocus();
        // Only narration + white noise stop here; imported pure music keeps playing in its own service.
        Ambience.stopNoise();
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable ignored) {
        }
        stopSelf();
    }

    /** Sleep timer reached zero. Two user-selectable behaviours (设置: 计时结束): stop & ask, or exit the app. */
    public void onSleepTimerFired() {
        if (instance != this) {
            return;
        }
        cancelDelayedStop();
        token++;
        stopAudio();
        paused = true;
        statePaused = true;
        script = null;
        stream = null;
        waitingStream = false;
        stateScript = null;
        stateSegCount = 0;
        markPlaying(false);
        statePreparing = false;
        updatePlaybackLocks();
        status = "睡眠定时已到，晚安";
        setNotice("睡眠定时已到，晚安");
        SleepTimer.cancel();
        Prefs.setSleepChapterEnd(this, false);
        abandonFocus();
        if (Prefs.timerExit(this)) {
            Prefs.setTimerExitPending(this, true);
            // v0.9.3: timer stops EVERYTHING — narration + music + noise; also clear the music service.
            Ambience.stop();
            MusicService.send(this, MusicService.ACTION_SYNC);
            updateNotification();
            sendTimerBroadcast(getApplicationContext(), ACTION_TIMER_EXIT);
            try {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } catch (Throwable ignored) {
            }
            stopSelf();
        } else {
            Prefs.setPendingRepeat(this, true);
            if (Prefs.sleepFade(this)) {
                Ambience.fadeOutAndStop(8000);
                // make sure the pure-music notification is gone even if no listener was attached
                main.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        MusicService.send(getApplicationContext(), MusicService.ACTION_SYNC);
                    }
                }, 8500L);
            } else {
                Ambience.stop();
                MusicService.send(this, MusicService.ACTION_SYNC);
            }
            updateNotification();
            sendTimerBroadcast(getApplicationContext(), ACTION_TIMER_STOPPED);
            scheduleStop(16000);
        }
    }

    /** "本章播完停止" (sleepChapterEnd): stop after this chapter like a timer, but never asks to repeat / exit. */
    private void onChapterEndSleep() {
        if (instance != this) {
            return;
        }
        cancelDelayedStop();
        token++;
        stopAudio();
        paused = true;
        statePaused = true;
        script = null;
        stream = null;
        waitingStream = false;
        stateScript = null;
        stateSegCount = 0;
        markPlaying(false);
        statePreparing = false;
        updatePlaybackLocks();
        status = "本章播完，晚安";
        setNotice("本章播完，晚安");
        SleepTimer.cancel();
        abandonFocus();
        if (Prefs.sleepFade(this)) {
            Ambience.fadeOutAndStop(8000);
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    MusicService.send(getApplicationContext(), MusicService.ACTION_SYNC);
                }
            }, 8500L);
        } else {
            Ambience.stop();
            MusicService.send(this, MusicService.ACTION_SYNC);
        }
        updateNotification();
        scheduleStop(12000);
    }

    private void scheduleStop(long ms) {
        cancelDelayedStop();
        delayedStop = new Runnable() {
            @Override
            public void run() {
                delayedStop = null;
                if (instance == PlaybackService.this) {
                    stopSelf();
                }
            }
        };
        main.postDelayed(delayedStop, ms);
    }

    private void cancelDelayedStop() {
        if (delayedStop != null) {
            main.removeCallbacks(delayedStop);
            delayedStop = null;
        }
    }

    private void setNotice(String text) {
        if (text == null || text.length() == 0) {
            return;
        }
        notice = text;
        noticeKey = SystemClock.uptimeMillis() + ":" + text.hashCode();
    }

    // ------------------------------------------------------------ notification

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                    getString(R.string.channel_playback), NotificationManager.IMPORTANCE_LOW);
            ch.setDescription(getString(R.string.channel_desc));
            ch.setShowBadge(false);
            ch.setSound(null, null);
            ch.enableVibration(false);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            if (nm != null) {
                nm.createNotificationChannel(ch);
            }
        }
    }

    private String notificationText() {
        if (status != null && status.length() > 0) {
            return status;
        }
        if (statePreparing) {
            return "正在准备…";
        }
        String chap = "";
        if (script != null && script.title != null && script.title.length() > 0) {
            chap = script.title + " · ";
        }
        String snip = "";
        if (script != null && segIndex >= 0 && segIndex < script.segs.size()) {
            String t = script.segs.get(segIndex).text;
            if (t != null) {
                snip = t.replaceAll("\\s+", " ").trim();
            }
        }
        if (snip.length() > 38) {
            snip = snip.substring(0, 38) + "…";
        }
        return chap + snip;
    }

    private Notification buildNotification(String forceText) {
        Intent open = new Intent(this, MainActivity.class);
        open.putExtra("tab", "player");
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent openPi = PendingIntent.getActivity(this, REQ_CONTENT, open, piFlags);
        PendingIntent prevPi = PendingIntent.getService(this, REQ_PREV,
                new Intent(this, PlaybackService.class).setAction(ACTION_PREV), piFlags);
        PendingIntent togglePi = PendingIntent.getService(this, REQ_TOGGLE,
                new Intent(this, PlaybackService.class).setAction(ACTION_TOGGLE), piFlags);
        PendingIntent nextPi = PendingIntent.getService(this, REQ_NEXT,
                new Intent(this, PlaybackService.class).setAction(ACTION_NEXT), piFlags);
        PendingIntent stopPi = PendingIntent.getService(this, REQ_STOP,
                new Intent(this, PlaybackService.class).setAction(ACTION_STOP), piFlags);

        String title = stateBookTitle == null || stateBookTitle.length() == 0 ? "诺眠" : "诺眠 · " + stateBookTitle;
        String text = forceText != null ? forceText : notificationText();
        boolean playingNow = statePlaying && !paused;
        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID);
        b.setSmallIcon(R.drawable.ic_stat);
        b.setContentTitle(title);
        b.setContentText(text);
        b.setContentIntent(openPi);
        b.setOngoing(statePreparing || statePlaying);
        b.setOnlyAlertOnce(true);
        b.setShowWhen(false);
        b.setVisibility(Notification.VISIBILITY_PUBLIC);
        b.setCategory(Notification.CATEGORY_TRANSPORT);
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        b.addAction(new Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_media_previous),
                "上一段", prevPi).build());
        b.addAction(new Notification.Action.Builder(
                Icon.createWithResource(this, playingNow ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play),
                playingNow ? "暂停" : "继续", togglePi).build());
        b.addAction(new Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_media_next),
                "下一段", nextPi).build());
        b.addAction(new Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                "停止", stopPi).build());
        if (session != null) {
            try {
                b.setStyle(new Notification.MediaStyle()
                        .setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
            } catch (Throwable ignored) {
            }
        }
        return b.build();
    }

    private void updateNotification() {
        syncMediaState();
        if (nm == null) {
            return;
        }
        try {
            nm.notify(NOTIF_ID, buildNotification(null));
        } catch (Throwable ignored) {
        }
    }
}
