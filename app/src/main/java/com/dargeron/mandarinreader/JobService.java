package com.dargeron.mandarinreader;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import com.dargeron.mandarinreader.job.Item;
import com.dargeron.mandarinreader.job.Runner;
import com.dargeron.mandarinreader.job.Runner.Phase;

import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Keeps the process alive and awake while the queue runs, and shows its progress. The queue itself lives in
 * {@link Core}; if the system ends this service, the queue is resumed from the store the next time round.
 */
public final class JobService extends Service implements Core.Listener {
    private static final String PAUSE = "pause";
    private static final String PROGRESS_CHANNEL = "progress";
    private static final String RESULT_CHANNEL = "results";
    private static final int PROGRESS_ID = 1;
    private static final int RESULT_ID = 2;
    private static final long WAKE_FOR = 10 * 60_000L;
    /** True while a screen of the app is visible; then the result needs no notification. */
    static volatile boolean onScreen;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Core core;
    private PowerManager.WakeLock wakeLock;
    private long shownAt;
    private boolean ending;

    @Override public void onCreate() {
        super.onCreate();
        core = Core.get(this);
        channels(this);
        wakeLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MandarinReader:queue");
        wakeLock.setReferenceCounted(false);
        core.listen(this);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        ending = false;
        Notification notification = progress("Preparing", "", 0, 0);
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(PROGRESS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(PROGRESS_ID, notification);
        } catch (RuntimeException e) {
            // Android 12 and later may refuse this after a restart in the background. Opening the app resumes the run.
            Log.w("MandarinReader", "Cannot run in the foreground now", e);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && PAUSE.equals(intent.getAction())) {
            worker.execute(core::pause);
            return START_STICKY;
        }
        worker.execute(() -> {
            core.resumeIfInterrupted();
            changed();
        });
        return START_STICKY;
    }

    @Override public void changed() {
        long now = System.currentTimeMillis();
        boolean active = core.busy();
        // Android drops notifications that change more than a few times a second.
        if (active && now - shownAt < 1_000) return;
        shownAt = now;
        worker.execute(this::show);
    }

    private void show() {
        if (core.busy()) {
            ending = false;
            wakeLock.acquire(WAKE_FOR);
            Runner.Status status = core.runner.status();
            Map<Long, Integer> progress = core.runner.progress();
            int done = 0;
            int lines = 0;
            int files = 0;
            String current = "";
            for (Map.Entry<Long, Integer> entry : progress.entrySet()) {
                Item item = core.store.item(entry.getKey());
                if (item == null) continue;
                lines += item.lines;
                done += entry.getValue();
                if (entry.getValue() < item.lines) {
                    files++;
                    if (current.isEmpty()) current = item.title;
                }
            }
            String text = status.phase() == Phase.WAITING ? status.message() : status.engine();
            String title = current.isEmpty() ? "Finishing" : files > 1 ? current + " and " + (files - 1) + " more" : current;
            getSystemService(NotificationManager.class).notify(PROGRESS_ID, progress(title, text, done, lines));
            return;
        }
        if (ending) return;
        ending = true;
        core.ended();
        Runner.Status status = core.runner.status();
        if (!onScreen) report(status);
        if (status.phase() == Phase.PAUSED && status.until() > System.currentTimeMillis()) remindAt(status.until());
        if (wakeLock.isHeld()) wakeLock.release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    /** Android 15 ends this kind of service after six hours a day without the app on screen. */
    @Override public void onTimeout(int startId, int type) {
        // There are only seconds to stop in. The run stays marked as wanted, so opening the app resumes it.
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
        worker.execute(core.runner::pause);
        notifyResult(this, "The queue is paused", "Android limits background work to six hours a day. Open the app to go on.");
    }

    private void report(Runner.Status status) {
        if (status.phase() == Phase.PAUSED) {
            if (!status.message().isEmpty()) notifyResult(this, "The queue is paused", status.message());
            return;
        }
        int done = 0;
        int missing = 0;
        for (Item item : core.store.items()) {
            if (item.state.equals(Item.DONE)) done++;
            missing += item.missing;
        }
        if (done > 0) {
            notifyResult(this, "Translation finished", missing == 0 ? (done == 1 ? "1 file is ready." : done + " files are ready.")
                    : missing + (missing == 1 ? " line" : " lines") + " could not be translated.");
        }
    }

    private void remindAt(long time) {
        PendingIntent reminder = PendingIntent.getBroadcast(this, 0, new Intent(this, QuotaReminder.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        getSystemService(AlarmManager.class).set(AlarmManager.RTC, time, reminder);
    }

    /** Says that a used-up quota is back. Work itself may only start once the app is open. */
    public static final class QuotaReminder extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            channels(context);
            notifyResult(context, "The quota is back", "Open Mandarin Reader to go on with the queue.");
        }
    }

    private static void channels(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(PROGRESS_CHANNEL, "Progress", NotificationManager.IMPORTANCE_LOW));
        manager.createNotificationChannel(new NotificationChannel(RESULT_CHANNEL, "Finished and paused", NotificationManager.IMPORTANCE_DEFAULT));
    }

    private static PendingIntent open(Context context) {
        return PendingIntent.getActivity(context, 0, new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification progress(String title, String text, int done, int total) {
        PendingIntent pause = PendingIntent.getService(this, 1, new Intent(this, JobService.class).setAction(PAUSE), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = new Notification.Builder(this, PROGRESS_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification).setContentTitle(title).setContentText(text)
                .setContentIntent(open(this)).setOngoing(true).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_PROGRESS)
                .setProgress(total, done, total == 0)
                .addAction(new Notification.Action.Builder(null, "Pause", pause).build());
        if (total > 0) builder.setSubText(done + " of " + total + " lines");
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return builder.build();
    }

    private static void notifyResult(Context context, String title, String text) {
        context.getSystemService(NotificationManager.class).notify(RESULT_ID, new Notification.Builder(context, RESULT_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification).setContentTitle(title).setContentText(text)
                .setContentIntent(open(context)).setAutoCancel(true).build());
    }

    @Override public void onDestroy() {
        core.unlisten(this);
        if (wakeLock.isHeld()) wakeLock.release();
        worker.shutdown();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }
}
