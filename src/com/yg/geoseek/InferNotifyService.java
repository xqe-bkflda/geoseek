package com.yg.geoseek;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;

/** 后台推理进度通知：常驻显示当前轮数，点击回到 App。
 *  用普通通知（非前台服务），规避 Android 14 对 foregroundServiceType 的强制要求，
 *  同时兼容只有 android-23 编译 jar 的环境。 */
public class InferNotifyService extends Service {
    private static final String CH = "geoseek_infer";
    private static final int NID = 8301;

    private static volatile boolean running = false;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        refresh();
        if (running) return START_STICKY;
        running = true;
        new Thread(new Runnable() {
            public void run() {
                while (!Thread.currentThread().isInterrupted()) {
                    try { Thread.sleep(1500); refresh(); }
                    catch (Throwable t) { break; }
                }
                running = false;
            }
        }, "notify-refresh").start();
        return START_STICKY;
    }

    private void refresh() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NID, build());
        } catch (Throwable ignored) {}
    }

    private Notification build() {
        String title = MainActivity.sNotifyTitle != null ? MainActivity.sNotifyTitle : "寻地 GeoSeek";
        String text = MainActivity.sNotifyText != null ? MainActivity.sNotifyText : "推理中";
        int round = MainActivity.sNotifyRound;

        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlag = PendingIntent.FLAG_UPDATE_CURRENT
                | (android.os.Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, piFlag);

        Notification.Builder b = null;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                Class<?> chCls = Class.forName("android.app.NotificationChannel");
                Object ch = chCls.getConstructor(String.class, CharSequence.class, int.class)
                        .newInstance(CH, "推理进度", 2); // IMPORTANCE_LOW
                if (nm != null) {
                    nm.getClass().getMethod("createNotificationChannel", new Class<?>[]{ chCls })
                            .invoke(nm, ch);
                }
                b = (Notification.Builder) Notification.Builder.class
                        .getConstructor(Context.class, String.class).newInstance(this, CH);
            }
        } catch (Throwable ignored) { b = null; }
        if (b == null) b = new Notification.Builder(this);

        b.setContentTitle(title)
         .setContentText("第 " + round + " 轮 · " + text)
         .setSmallIcon(android.R.drawable.ic_menu_compass)
         .setContentIntent(pi)
         .setOngoing(true)
         .setOnlyAlertOnce(true);
        return b.build();
    }

    @Override
    public void onDestroy() {
        running = false;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NID);
        } catch (Throwable ignored) {}
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
