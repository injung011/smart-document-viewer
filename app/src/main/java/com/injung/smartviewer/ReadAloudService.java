package com.injung.smartviewer;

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

/**
 * Keeps read-aloud going while the screen is off or another app is open, and shows
 * play/pause/next controls on the lock screen and in the notification shade.
 * The actual speaking is still done by MainActivity's TextToSpeech; this service keeps
 * the process in the foreground and relays button presses back to the reader.
 */
public class ReadAloudService extends Service {
    interface Commands { void onReaderCommand(String cmd); }

    static volatile Commands target;
    static final String CHANNEL = "read_aloud";
    static final int NOTIFICATION_ID = 7;
    static final String ACTION_UPDATE = "update", ACTION_CMD = "cmd";

    MediaSession session;
    String title = "", text = "";
    boolean playing = false;

    // ---------------------------------------------------------------- API used by MainActivity
    static void update(Context c, String title, String text, boolean playing) {
        Intent i = new Intent(c, ReadAloudService.class).setAction(ACTION_UPDATE)
                .putExtra("title", title).putExtra("text", text).putExtra("playing", playing);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        } catch (Exception ignored) {
            // starting a foreground service can be refused in rare states; reading still works on screen
        }
    }

    static void stop(Context c) {
        c.stopService(new Intent(c, ReadAloudService.class));
    }

    // ---------------------------------------------------------------- service
    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "소리 내어 읽기", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("문서를 읽는 동안 재생 버튼을 보여줘요");
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        session = new MediaSession(this, "SmartViewerReader");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { send("play"); }
            @Override public void onPause() { send("pause"); }
            @Override public void onSkipToNext() { send("next"); }
            @Override public void onSkipToPrevious() { send("prev"); }
            @Override public void onStop() { send("stop"); }
        });
        session.setActive(true);
    }

    void send(String cmd) {
        Commands t = target;
        if (t != null) t.onReaderCommand(cmd);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_CMD.equals(intent.getAction())) {
            send(intent.getStringExtra("cmd"));
        } else if (intent != null) {
            title = nz(intent.getStringExtra("title"));
            text = nz(intent.getStringExtra("text"));
            playing = intent.getBooleanExtra("playing", false);
        }
        show();
        return START_NOT_STICKY;
    }

    static String nz(String s) { return s == null ? "" : s; }

    PendingIntent cmd(String c, int code) {
        Intent i = new Intent(this, ReadAloudService.class).setAction(ACTION_CMD).putExtra("cmd", c);
        return PendingIntent.getService(this, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    @SuppressWarnings("deprecation")
    void show() {
        session.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, text)
                .build());
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_STOP)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build());

        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent content = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_stat_read)
                .setContentTitle(title.isEmpty() ? "소리 내어 읽기" : title)
                .setContentText(text)
                .setContentIntent(content)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(playing)
                .setOnlyAlertOnce(true)
                .setDeleteIntent(cmd("stop", 9))
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2));
        // icons for the action buttons
        Notification.Action[] acts = {
                new Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_previous), "이전", cmd("prev", 1)).build(),
                new Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play), playing ? "일시정지" : "읽기", cmd(playing ? "pause" : "play", 2)).build(),
                new Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_next), "다음", cmd("next", 3)).build(),
                new Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "끄기", cmd("stop", 4)).build(),
        };
        b.setActions(acts);
        Notification n = b.build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(NOTIFICATION_ID, n);
    }

    @Override
    public void onDestroy() {
        session.setActive(false);
        session.release();
        stopForeground(true);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
