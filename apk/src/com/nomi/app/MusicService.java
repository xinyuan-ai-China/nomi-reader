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
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

/**
 * Foreground service for the PURE MUSIC layer (v0.7.0): gives the imported-music playlist its own
 * MediaSession + MediaStyle notification so the OS (lock screen, notification shade, Bluetooth, headset)
 * can see and control it independently from narration. Stopping narration never stops this music;
 * stopping the music (here or in the music player sheet) never stops narration.
 */
public final class MusicService extends Service {

    public static final String ACTION_PLAY = "com.nomi.app.action.MUSIC_PLAY";
    public static final String ACTION_TOGGLE = "com.nomi.app.action.MUSIC_TOGGLE";
    public static final String ACTION_NEXT = "com.nomi.app.action.MUSIC_NEXT";
    public static final String ACTION_PREV = "com.nomi.app.action.MUSIC_PREV";
    public static final String ACTION_STOP = "com.nomi.app.action.MUSIC_STOP";
    /** v0.9.3: seek the current track; pass the target position (ms) in {@link #EXTRA_SEEK_MS}. */
    public static final String ACTION_SEEK = "com.nomi.app.action.MUSIC_SEEK";
    public static final String EXTRA_SEEK_MS = "seekMs";
    /** No-op on the audio layer: just starts the service if needed and refreshes notification/session. */
    public static final String ACTION_SYNC = "com.nomi.app.action.MUSIC_SYNC";

    private static final String CHANNEL_ID = "nomi_music";
    private static final int NOTIF_ID = 1002;
    private static final int REQ_CONTENT = 31;
    private static final int REQ_TOGGLE = 32;
    private static final int REQ_STOP = 33;
    private static final int REQ_PREV = 34;
    private static final int REQ_NEXT = 35;

    private final Handler main = new Handler(Looper.getMainLooper());
    private NotificationManager nm;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private MediaSession session;
    private BroadcastReceiver noisyReceiver;
    private boolean noisyRegistered = false;

    private final Ambience.MusicListener musicListener = new Ambience.MusicListener() {
        @Override
        public void onMusicStateChanged() {
            main.post(new Runnable() {
                @Override
                public void run() {
                    refreshFromState();
                }
            });
        }
    };

    private final MediaSession.Callback sessionCallback = new MediaSession.Callback() {
        @Override
        public void onPlay() {
            Ambience.playMusic(MusicService.this, Prefs.musicVolume(MusicService.this));
        }

        @Override
        public void onPause() {
            if (Ambience.musicPlaying()) {
                Ambience.toggleMusic(MusicService.this);
            }
        }

        @Override
        public void onStop() {
            Ambience.stopMusic();
        }

        @Override
        public void onSkipToNext() {
            Ambience.nextMusic(MusicService.this);
        }

        @Override
        public void onSkipToPrevious() {
            Ambience.prevMusic(MusicService.this);
        }

        @Override
        public void onSeekTo(long pos) {
            Ambience.seekMusic((int) Math.max(0L, Math.min(Integer.MAX_VALUE, pos)));
        }
    };

    private static volatile MusicService instance;

    /** Ask the music service to perform an action (starts it in the foreground when needed). */
    public static void send(Context c, String action) {
        if (c == null || action == null) {
            return;
        }
        Context app = c.getApplicationContext();
        Intent i = new Intent(app, MusicService.class);
        i.setAction(action);
        boolean wantStart = ACTION_PLAY.equals(action) || ACTION_TOGGLE.equals(action) || ACTION_SYNC.equals(action)
                || Ambience.musicPlaying() || Ambience.isMusicPaused();
        try {
            if (wantStart) {
                app.startForegroundService(i);
            } else {
                app.startService(i);
            }
        } catch (Throwable t) {
            try {
                app.startService(i);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        createChannel();
        initSession();
        Ambience.setMusicListener(musicListener);
        try {
            startForeground(NOTIF_ID, buildNotification());
        } catch (Throwable ignored) {
        }
        syncSession();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null || intent.getAction() == null ? "" : intent.getAction();
        if (ACTION_PLAY.equals(action)) {
            Ambience.playMusic(this, Prefs.musicVolume(this));
        } else if (ACTION_TOGGLE.equals(action)) {
            Ambience.toggleMusic(this);
        } else if (ACTION_NEXT.equals(action)) {
            Ambience.nextMusic(this);
        } else if (ACTION_PREV.equals(action)) {
            Ambience.prevMusic(this);
        } else if (ACTION_STOP.equals(action)) {
            Ambience.stopMusic();
        } else if (ACTION_SEEK.equals(action)) {
            int ms = intent.getIntExtra(EXTRA_SEEK_MS, -1);
            if (ms >= 0) {
                Ambience.seekMusic(ms);
            }
        } else if (action.length() == 0) {
            // v1.1.0: recreated by the system (sticky) after the process was killed while the screen was off.
            if (!Ambience.musicPlaying() && !Ambience.isMusicPaused() && Prefs.musicActive(this)) {
                Ambience.playMusic(this, Prefs.musicVolume(this));
                if (Prefs.musicPausedState(this) && Ambience.musicPlaying()) {
                    Ambience.toggleMusic(this);
                }
            }
        }
        refreshFromState();
        return START_STICKY;
    }

    /** v1.1.0: keep CPU + Wi-Fi awake while the pure-music layer is actually playing. */
    private void updateLocks(boolean playing) {
        try {
            if (playing) {
                if (wakeLock == null) {
                    PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                    if (pm != null) {
                        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nomi:music");
                        wakeLock.setReferenceCounted(false);
                    }
                }
                if (wakeLock != null) {
                    wakeLock.acquire(12 * 60 * 60 * 1000L);
                }
                if (wifiLock == null) {
                    WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                    if (wm != null) {
                        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "nomi:music-wifi");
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
    public void onTaskRemoved(Intent rootIntent) {
        // Keep playing even when the task is swiped away from recents.
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        Ambience.setMusicListener(null);
        if (Ambience.musicPlaying() || Ambience.isMusicPaused()) {
            Ambience.stopMusic();
        }
        if (noisyReceiver != null && noisyRegistered) {
            try {
                unregisterReceiver(noisyReceiver);
            } catch (Throwable ignored) {
            }
        }
        noisyRegistered = false;
        try {
            if (session != null) {
                session.setActive(false);
                session.release();
            }
        } catch (Throwable ignored) {
        }
        session = null;
        updateLocks(false);
        if (instance == this) {
            instance = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "纯音乐播放", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("纯音乐播放器的媒体控制通知");
            ch.setShowBadge(false);
            ch.setSound(null, null);
            ch.enableVibration(false);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ch);
        }
    }

    private void initSession() {
        try {
            session = new MediaSession(this, "NomiMusic");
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
                        if (Ambience.musicPlaying()) {
                            Ambience.toggleMusic(MusicService.this);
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

    private void refreshFromState() {
        if (instance != this) {
            return;
        }
        boolean active = Ambience.musicPlaying() || Ambience.isMusicPaused();
        if (!active) {
            updateLocks(false);
            shutdownSelf();
            return;
        }
        updateLocks(Ambience.musicPlaying());
        syncSession();
        if (nm != null) {
            try {
                nm.notify(NOTIF_ID, buildNotification());
            } catch (Throwable ignored) {
            }
        }
    }

    private void shutdownSelf() {
        try {
            if (session != null) {
                session.setActive(false);
            }
        } catch (Throwable ignored) {
        }
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable ignored) {
            try {
                stopForeground(true);
            } catch (Throwable ignored2) {
            }
        }
        try {
            if (nm != null) {
                nm.cancel(NOTIF_ID);
            }
        } catch (Throwable ignored) {
        }
        stopSelf();
    }

    private void syncSession() {
        if (session == null) {
            return;
        }
        try {
            boolean playing = Ambience.musicPlaying();
            long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                    | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_STOP
                    | PlaybackState.ACTION_SEEK_TO;
            PlaybackState ps = new PlaybackState.Builder()
                    .setActions(actions)
                    .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                            Ambience.musicPosition(), playing ? 1.0f : 0.0f)
                    .build();
            session.setPlaybackState(ps);
            String name = Ambience.currentMusicName();
            if (name == null || name.length() == 0) {
                name = "纯音乐";
            }
            MediaMetadata.Builder mb = new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, name)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "诺眠 · 纯音乐")
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, "纯音乐播放器")
                    .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, name)
                    .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, "纯音乐播放器 · 诺眠");
            int dur = Ambience.musicDuration();
            if (dur > 0) {
                mb.putLong(MediaMetadata.METADATA_KEY_DURATION, dur);
            }
            session.setMetadata(mb.build());
        } catch (Throwable ignored) {
        }
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.putExtra("openMusic", true);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent openPi = PendingIntent.getActivity(this, REQ_CONTENT, open, piFlags);
        PendingIntent prevPi = PendingIntent.getService(this, REQ_PREV,
                new Intent(this, MusicService.class).setAction(ACTION_PREV), piFlags);
        PendingIntent togglePi = PendingIntent.getService(this, REQ_TOGGLE,
                new Intent(this, MusicService.class).setAction(ACTION_TOGGLE), piFlags);
        PendingIntent nextPi = PendingIntent.getService(this, REQ_NEXT,
                new Intent(this, MusicService.class).setAction(ACTION_NEXT), piFlags);
        PendingIntent stopPi = PendingIntent.getService(this, REQ_STOP,
                new Intent(this, MusicService.class).setAction(ACTION_STOP), piFlags);

        boolean playing = Ambience.musicPlaying();
        String name = Ambience.currentMusicName();
        if (name == null || name.length() == 0) {
            name = "纯音乐";
        }
        String text = playing ? "诺眠 · 纯音乐播放器 · 正在播放" : "已暂停 · 点击继续";
        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID);
        b.setSmallIcon(R.drawable.ic_stat);
        b.setContentTitle(name);
        b.setContentText(text);
        b.setContentIntent(openPi);
        b.setOngoing(playing);
        b.setOnlyAlertOnce(true);
        b.setShowWhen(false);
        b.setVisibility(Notification.VISIBILITY_PUBLIC);
        b.setCategory(Notification.CATEGORY_TRANSPORT);
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        b.addAction(new Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_media_previous), "上一首", prevPi).build());
        b.addAction(new Notification.Action.Builder(Icon.createWithResource(this, playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play), playing ? "暂停" : "播放", togglePi).build());
        b.addAction(new Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_media_next), "下一首", nextPi).build());
        b.addAction(new Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "停止", stopPi).build());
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
}
