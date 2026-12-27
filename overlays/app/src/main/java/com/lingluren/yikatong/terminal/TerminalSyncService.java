package com.lingluren.yikatong.terminal;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

/**
 * Protects the existing session actor, never starts another sync loop. All
 * callbacks run on the main thread. No member data or credentials in intents,
 * the public notification or diagnostics. No microphone or camera service.
 */
public final class TerminalSyncService extends Service {
    private static final String TAG = "YktSyncService";
    private static final String CHANNEL = "terminal_sync";
    private static final int NOTIFICATION = 20101;
    private static TerminalSyncService current;
    private static boolean requested;
    private static String problem = "";

    private TerminalRuntime runtime;
    private PowerManager power;
    private PowerManager.WakeLock cpu;
    private boolean registered;
    private boolean waitingForPulse;
    private long lastLeaseAt = -1;
    private static final long LEASE_MS = 90000;
    private static final long RENEW_AFTER_MS = 30000;
    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { refresh(); }
    };

    // Only a resumed Activity can request a new foreground service. An OS
    // denial must not cause a start attempt for every status/heartbeat.
    static void ensureStarted(Activity activity, TerminalRuntime runtime, boolean resumed) {
        if (!runtime.hasSession() || activity.isFinishing() || activity.isDestroyed()) return;
        if (current != null) {
            if (resumed) current.refresh();
            return;
        }
        if (requested || (!resumed && !problem.isEmpty())) return;
        problem = "";
        requested = true;
        Intent intent = new Intent(activity, TerminalSyncService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) activity.startForegroundService(intent);
            else activity.startService(intent);
        } catch (RuntimeException denied) {
            requested = false;
            problem = "系统未允许启动，请返回核验端后重试";
            Log.w(TAG, "Foreground start unavailable");
        }
    }

    static void runtimeChanged() {
        if (current != null) current.refresh();
    }

    static String diagnostics() {
        if (!problem.isEmpty()) return problem;
        if (current == null) return requested ? "正在启动" : "未启动";
        if (!current.runtime.syncConnected()) return "等待网络恢复";
        if (!current.runtime.appBlockedReason().isEmpty()) return "平台限制中，暂停息屏保活";
        return "服务运行中";
    }

    private Notification notification() {
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = (NotificationManager)getSystemService(NOTIFICATION_SERVICE);
            NotificationChannel channel = new NotificationChannel(CHANNEL, "核验端数据同步",
                    NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false);
            manager.createNotificationChannel(channel);
            builder = new Notification.Builder(this, CHANNEL);
        } else {
            builder = new Notification.Builder(this).setPriority(Notification.PRIORITY_LOW);
        }
        Intent open = new Intent(this, TerminalEntryActivity.class)
                .setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        return builder.setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
                .setContentTitle("核验端数据同步")
                .setContentText("联网时自动同步人员和回执，息屏暂停刷脸")
                .setContentIntent(PendingIntent.getActivity(this, 0, open, flags))
                .setCategory(Notification.CATEGORY_SERVICE).setOnlyAlertOnce(true)
                .setShowWhen(false).setOngoing(true).build();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        requested = false;
        if (current != this) {
            try {
                startForeground(NOTIFICATION, notification());
                power = (PowerManager)getSystemService(POWER_SERVICE);
                cpu = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Yikatong:PersonnelSync");
                cpu.setReferenceCounted(false);
                IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
                filter.addAction(Intent.ACTION_SCREEN_ON);
                registerReceiver(screen, filter);
                registered = true;
            } catch (RuntimeException denied) {
                problem = "息屏同步服务不可用，请检查系统后台运行权限";
                Log.w(TAG, "Foreground setup unavailable");
                stopSelf();
                return START_NOT_STICKY;
            }
            runtime = TerminalRuntime.get(this);
            current = this;
            problem = "";
        }
        refresh();
        // If Android reclaims the process, let it restore only the persisted
        // session. Explicit task removal and sign-out stop this service.
        return current == this ? START_STICKY : START_NOT_STICKY;
    }

    private void refresh() {
        if (current != this) return;
        if (!runtime.hasSession() && runtime.initialSessionRead()) {
            finishSync();
            return;
        }
        if (power.isInteractive() || !runtime.syncConnected() || !runtime.appBlockedReason().isEmpty()) {
            releaseCpu();
            return;
        }
        // Give a cold restore, a screen-off transition or reconnection one
        // bounded lease. Only actual server progress can renew it. A timer,
        // cached readiness or a failing request cannot keep the CPU awake.
        long now = SystemClock.elapsedRealtime();
        long pulse = Math.max(runtime.syncHeartbeatAt(), runtime.syncPeopleAckAt());
        boolean first = lastLeaseAt < 0;
        if (!first) {
            if (pulse <= lastLeaseAt || now-pulse > RENEW_AFTER_MS) return;
            if (waitingForPulse) {
                waitingForPulse = false;
                Log.i(TAG, "Screen-off sync confirmed");
            }
            if (now-lastLeaseAt < RENEW_AFTER_MS) return;
        }
        try {
            cpu.acquire(LEASE_MS);
            problem = "";
            lastLeaseAt = now;
            if (first) {
                waitingForPulse = true;
                Log.i(TAG, "Screen-off sync lease started");
            }
        } catch (RuntimeException denied) {
            problem = "系统未允许息屏唤醒";
        }
    }

    private void releaseCpu() {
        if (lastLeaseAt < 0) return;
        lastLeaseAt = -1;
        try {
            if (cpu.isHeld()) cpu.release();
        } catch (RuntimeException expired) {
            Log.w(TAG, "Sync wake lock already released");
        }
        Log.i(TAG, "Screen-off sync lease ended");
    }

    private void finishSync() {
        if (current == this) current = null;
        releaseCpu();
        stopForeground(true);
        stopSelf();
    }

    // Called by Android 15+ if a system data-sync time limit applies.
    public void onTimeout(int startId, int type) {
        problem = "系统已暂停息屏同步，请返回核验端";
        finishSync();
    }

    @Override public void onDestroy() {
        if (current == this) current = null;
        if (registered) unregisterReceiver(screen);
        releaseCpu();
        super.onDestroy();
    }

    // Monotonic timestamps only. Distinguish a live process from a confirmed
    // platform response without exposing an account, a person or a token.
    @Override protected void dump(java.io.FileDescriptor fd, java.io.PrintWriter out, String[] args) {
        if (current != this) return;
        out.println("Sync elapsedMs=" + SystemClock.elapsedRealtime()
                + " heartbeatMs=" + runtime.syncHeartbeatAt()
                + " peopleAckMs=" + runtime.syncPeopleAckAt()
                + " leaseMs=" + lastLeaseAt + " held=" + cpu.isHeld());
        out.println(runtime.startupTiming());
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
