package com.glasstube.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/** Foreground mediaPlayback service with native MediaSession (Prev / Play-Pause / Next / Stop) for lock screen & shade. */
public class PlaybackService extends Service {
    static final String ACTION_START = "com.glasstube.app.ACTION_BG_START";
    static final String ACTION_UPDATE = "com.glasstube.app.ACTION_BG_UPDATE";
    static final String ACTION_PREV = "com.glasstube.app.ACTION_BG_PREV";
    static final String ACTION_TOGGLE = "com.glasstube.app.ACTION_BG_TOGGLE";
    static final String ACTION_NEXT = "com.glasstube.app.ACTION_BG_NEXT";
    static final String ACTION_STOP = "com.glasstube.app.ACTION_BG_STOP";
    static final String EXTRA_TITLE = "title";
    static final String EXTRA_ARTIST = "artist";
    static final String EXTRA_PLAYING = "playing";

    private static final String CHANNEL_ID = "glasstube_playback";
    private static final int NOTIF_ID = 1001;

    interface ControlListener {
        void onPrev();
        void onTogglePlay();
        void onNext();
        void onStopPlayback();
    }

    private static volatile ControlListener controlListener;
    private static volatile boolean running = false;

    private PowerManager.WakeLock wakeLock;
    private MediaSession mediaSession;
    private String currentTitle = "GlassTube";
    private String currentArtist = "Audio-only background mode";
    private boolean isPlaying = true;

    static void setControlListener(ControlListener listener) {
        controlListener = listener;
    }

    static boolean isRunning() {
        return running;
    }

    static void start(Context ctx, String title, String artist, boolean playing) {
        Intent i = new Intent(ctx, PlaybackService.class);
        i.setAction(ACTION_START);
        i.putExtra(EXTRA_TITLE, title != null && !title.isEmpty() ? title : "GlassTube");
        i.putExtra(EXTRA_ARTIST, artist != null && !artist.isEmpty() ? artist : "Audio-only background mode");
        i.putExtra(EXTRA_PLAYING, playing);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (Exception ignored) {
        }
    }

    static void update(Context ctx, String title, String artist, boolean playing) {
        if (!running) {
            return;
        }
        Intent i = new Intent(ctx, PlaybackService.class);
        i.setAction(ACTION_UPDATE);
        i.putExtra(EXTRA_TITLE, title);
        i.putExtra(EXTRA_ARTIST, artist);
        i.putExtra(EXTRA_PLAYING, playing);
        try {
            ctx.startService(i);
        } catch (Exception ignored) {
        }
    }

    static void stop(Context ctx) {
        try {
            ctx.stopService(new Intent(ctx, PlaybackService.class));
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        ensureChannel();
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GlassTube::BgAudio");
            wakeLock.setReferenceCounted(false);
        }
        mediaSession = new MediaSession(this, "GlassTubeSession");
        mediaSession.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                if (!isPlaying) {
                    isPlaying = true;
                    if (controlListener != null) controlListener.onTogglePlay();
                    pushState();
                }
            }

            @Override
            public void onPause() {
                if (isPlaying) {
                    isPlaying = false;
                    if (controlListener != null) controlListener.onTogglePlay();
                    pushState();
                }
            }

            @Override
            public void onSkipToPrevious() {
                if (controlListener != null) controlListener.onPrev();
            }

            @Override
            public void onSkipToNext() {
                if (controlListener != null) controlListener.onNext();
            }

            @Override
            public void onStop() {
                if (controlListener != null) controlListener.onStopPlayback();
                stopSelfClean();
            }
        });
        mediaSession.setActive(true);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            if (controlListener != null) controlListener.onStopPlayback();
            stopSelfClean();
            return START_NOT_STICKY;
        }
        if (ACTION_PREV.equals(action)) {
            if (controlListener != null) controlListener.onPrev();
            pushState();
            return START_STICKY;
        }
        if (ACTION_NEXT.equals(action)) {
            if (controlListener != null) controlListener.onNext();
            pushState();
            return START_STICKY;
        }
        if (ACTION_TOGGLE.equals(action)) {
            isPlaying = !isPlaying;
            if (controlListener != null) controlListener.onTogglePlay();
            pushState();
            return START_STICKY;
        }

        if (intent != null) {
            String t = intent.getStringExtra(EXTRA_TITLE);
            String a = intent.getStringExtra(EXTRA_ARTIST);
            if (t != null && !t.isEmpty()) currentTitle = t;
            if (a != null && !a.isEmpty()) currentArtist = a;
            isPlaying = intent.getBooleanExtra(EXTRA_PLAYING, isPlaying);
        }

        acquireWakeLock();
        updateMediaSession();
        Notification n = buildNotification();
        if (ACTION_UPDATE.equals(action)) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, n);
        } else if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIF_ID, n);
        }
        return START_STICKY;
    }

    private void pushState() {
        updateMediaSession();
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIF_ID, buildNotification());
        }
    }

    private void updateMediaSession() {
        if (mediaSession == null) return;
        MediaMetadata meta = new MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, currentTitle)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, currentArtist)
            .build();
        mediaSession.setMetadata(meta);

        long actions = PlaybackState.ACTION_PLAY_PAUSE
            | PlaybackState.ACTION_PLAY
            | PlaybackState.ACTION_PAUSE
            | PlaybackState.ACTION_SKIP_TO_PREVIOUS
            | PlaybackState.ACTION_SKIP_TO_NEXT
            | PlaybackState.ACTION_STOP;
        int state = isPlaying ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        mediaSession.setPlaybackState(new PlaybackState.Builder()
            .setActions(actions)
            .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, isPlaying ? 1.0f : 0.0f)
            .build());
    }

    private Notification buildNotification() {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int pFlags = Build.VERSION.SDK_INT >= 23
            ? (PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)
            : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent contentPi = PendingIntent.getActivity(this, 0, openIntent, pFlags);

        PendingIntent prevPi = PendingIntent.getService(
            this, 1, new Intent(this, PlaybackService.class).setAction(ACTION_PREV), pFlags);
        PendingIntent togglePi = PendingIntent.getService(
            this, 2, new Intent(this, PlaybackService.class).setAction(ACTION_TOGGLE), pFlags);
        PendingIntent nextPi = PendingIntent.getService(
            this, 3, new Intent(this, PlaybackService.class).setAction(ACTION_NEXT), pFlags);
        PendingIntent stopPi = PendingIntent.getService(
            this, 4, new Intent(this, PlaybackService.class).setAction(ACTION_STOP), pFlags);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(this, CHANNEL_ID)
            : new Notification.Builder(this);

        Notification.MediaStyle style = new Notification.MediaStyle()
            .setMediaSession(mediaSession.getSessionToken())
            .setShowActionsInCompactView(0, 1, 2);

        b.setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(currentTitle)
            .setContentText(currentArtist)
            .setContentIntent(contentPi)
            .setOngoing(isPlaying)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setStyle(style)
            .addAction(new Notification.Action.Builder(R.drawable.ic_prev, "Previous", prevPi).build())
            .addAction(new Notification.Action.Builder(
                isPlaying ? R.drawable.ic_pause : R.drawable.ic_play,
                isPlaying ? "Pause" : "Play", togglePi).build())
            .addAction(new Notification.Action.Builder(R.drawable.ic_next, "Next", nextPi).build())
            .addAction(new Notification.Action.Builder(R.drawable.ic_stop, "Stop", stopPi).build());

        return b.build();
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "Background Audio", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Lock screen and background media controls");
            ch.setShowBadge(false);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.createNotificationChannel(ch);
            }
        }
    }

    private void acquireWakeLock() {
        if (wakeLock != null && !wakeLock.isHeld()) {
            wakeLock.acquire(4 * 60 * 60 * 1000L);
        }
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
    }

    private void stopSelfClean() {
        releaseWakeLock();
        running = false;
        stopForeground(true);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        running = false;
        releaseWakeLock();
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.release();
            mediaSession = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
