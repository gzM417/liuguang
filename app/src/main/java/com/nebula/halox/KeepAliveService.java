package com.nebula.halox;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;

/**
 * 独立的普通前台保活服务。
 * 注意：不要把 startForeground 挂在无障碍服务自己身上——无障碍一旦被系统解绑销毁，
 * 前台服务也会跟着被杀。拆成独立服务后，进程保持高优先级常驻，减少鸿蒙后台杀进程导致的无障碍掉线。
 */
public class KeepAliveService extends Service {

    private static final String CHANNEL_KEEPALIVE = "halox_keepalive";
    private static final String CHANNEL_ALERT = "halox_a11y_alert";
    private static final int NOTIF_KEEPALIVE_ID = 1001;
    private static final int NOTIF_ALERT_ID = 1002;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean lastKnownEnabled = true;
    private long lastAlertMs = 0L;

    private final Runnable heartbeatRunnable = new Runnable() {
        @Override
        public void run() {
            checkAccessibilityHealth();
            handler.postDelayed(this, 30L * 1000L);
        }
    };

    public static void start(Context context) {
        try {
            Intent i = new Intent(context, KeepAliveService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(i);
            } else {
                context.startService(i);
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        startForegroundInternal();
        lastKnownEnabled = isA11yEnabledInSettings();
        handler.postDelayed(heartbeatRunnable, 30L * 1000L);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForegroundInternal();
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void startForegroundInternal() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_KEEPALIVE,
                        getString(R.string.notif_channel_name),
                        NotificationManager.IMPORTANCE_MIN);
                ch.setDescription(getString(R.string.notif_channel_desc));
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);

                NotificationChannel alertCh = new NotificationChannel(
                        CHANNEL_ALERT, "无障碍掉线提醒", NotificationManager.IMPORTANCE_HIGH);
                nm.createNotificationChannel(alertCh);
            }

            Intent openIntent = new Intent(this, MainActivity.class);
            PendingIntent pi = PendingIntent.getActivity(this, 0, openIntent,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CHANNEL_KEEPALIVE)
                    : new Notification.Builder(this);
            b.setContentTitle(getString(R.string.app_name) + " 后台保活中")
                    .setContentText("点此打开流光 · 如需关闭请在系统设置中停止")
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentIntent(pi)
                    .setOngoing(true)
                    .setCategory(Notification.CATEGORY_SERVICE);

            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_KEEPALIVE_ID, b.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIF_KEEPALIVE_ID, b.build());
            }
        } catch (Exception ignored) {
        }
    }

    private boolean isA11yEnabledInSettings() {
        try {
            String enabled = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled == null) return false;
            return enabled.contains(getPackageName() + "/" + EdgeAccessibilityService.class.getName())
                    || enabled.contains(getPackageName() + "/.EdgeAccessibilityService");
        } catch (Exception e) {
            return false;
        }
    }

    private void checkAccessibilityHealth() {
        boolean nowEnabled = isA11yEnabledInSettings();
        long now = SystemClock.uptimeMillis();
        // 如果之前是开启的、现在被系统关掉了，立即发一条可点击直达设置的高优先级提醒
        if (lastKnownEnabled && !nowEnabled && now - lastAlertMs > 60000L) {
            lastAlertMs = now;
            sendOfflineAlert();
        } else if (nowEnabled) {
            try {
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nm != null) nm.cancel(NOTIF_ALERT_ID);
            } catch (Exception ignored) {
            }
        }
        lastKnownEnabled = nowEnabled;
    }

    private void sendOfflineAlert() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null) return;
            Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent pi = PendingIntent.getActivity(this, 3, intent,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CHANNEL_ALERT)
                    : new Notification.Builder(this);
            b.setContentTitle("流光 无障碍服务已被系统关闭")
                    .setContentText("点此直达无障碍设置重新开启，并建议完成电池白名单与后台保护")
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setPriority(Notification.PRIORITY_HIGH);
            nm.notify(NOTIF_ALERT_ID, b.build());
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(heartbeatRunnable);
        super.onDestroy();
    }
}
