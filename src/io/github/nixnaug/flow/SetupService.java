package io.github.nixnaug.flow;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import io.github.nixnaug.flow.adb.AdbPairing;

/**
 * 第一次设置：用户在系统的「无线调试」里打开配对码窗口，在通知里把码填进来。
 * 一离开那个窗口配对码就作废，所以只能用通知来填，不能回到 App 里填。
 */
public final class SetupService extends Service {
    private static final String TAG = "Flow";
    private static final String CODE = "code";
    private static final String CHANNEL = "setup";
    private static final int WORKING = 2, RESULT = 3;
    private static final long LIMIT = 10 * 60000;

    static volatile boolean active;

    private final Handler main = new Handler(Looper.getMainLooper());
    private Finder finder;
    private volatile int port;
    private boolean busy;
    /** 第几次填码：等太久放弃以后，迟到的旧结果不算数。 */
    private int round;

    static void begin(Context c) {
        c.startForegroundService(new Intent(c, SetupService.class));
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, Lang.t("热点设置", "Hotspot setup"), NotificationManager.IMPORTANCE_HIGH));
        Bundle reply = intent == null ? null : RemoteInput.getResultsFromIntent(intent);
        if (reply != null) {
            CharSequence text = reply.getCharSequence(CODE);
            pair(text == null ? "" : text.toString().replaceAll("[^0-9]", ""));
            return START_NOT_STICKY;
        }
        nm.cancel(RESULT);
        Notification note = waiting();
        if (Build.VERSION.SDK_INT >= 34) startForeground(WORKING, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(WORKING, note);
        active = true;
        if (finder == null) {
            finder = new Finder(this, Finder.PAIRING, new Finder.Found() {
                @Override public void found(final int at) {
                    if (!Finder.listening(at)) return;
                    main.post(new Runnable() {
                        @Override public void run() {
                            // 同一个窗口会报好几次；重复更新通知会把正在填的数字冲掉。
                            if (port == at) return;
                            port = at;
                            if (!busy) show(asking(
                                    Lang.t("看到配对码了，点「填配对码」", "Pairing dialog found. Tap \"Enter code\""),
                                    Lang.t("把窗口里的 6 位数字填进来，窗口先别关", "Enter the 6-digit code here while keeping the dialog open")));
                        }
                    });
                }
            });
        }
        main.removeCallbacks(giveUp);
        main.postDelayed(giveUp, LIMIT);
        return START_NOT_STICKY;
    }

    private final Runnable giveUp = new Runnable() {
        @Override public void run() {
            finish(Lang.t("设置没有完成", "Setup incomplete"), Lang.t("等太久了。回到 Flow，再点一次配对按钮重来", "Timed out. Return to Flow and tap Pair again"));
        }
    };

    private void pair(final String code) {
        if (busy) return;
        if (code.length() != 6) {
            show(asking(Lang.t("配对码是 6 位数字", "Code must be 6 digits"), Lang.t("看「无线调试」里的配对码窗口，再填一次", "Check the Wireless debugging pairing dialog and try again")));
            return;
        }
        busy = true;
        final int mine = ++round;
        show(plain(Lang.t("正在配对…", "Pairing…"), Lang.t("一般几秒钟就好", "Usually takes a few seconds")));
        main.postDelayed(new Runnable() {
            @Override public void run() {
                if (!busy || round != mine) return;
                busy = false;
                round++;
                show(asking(Lang.t("等太久了，再填一次", "Timed out. Try again"),
                        Lang.t("重新点「输入配对码配对设备」，填新的 6 位数字", "Tap \"Pair device with pairing code\" again and enter the new 6-digit code")));
            }
        }, 45000);
        new Thread("pair") {
            @Override public void run() {
                String title, text;
                boolean again = false;
                try {
                    Helper.pair(SetupService.this, port, code);
                    main.post(new Runnable() {
                        @Override public void run() {
                            show(plain(Lang.t("配对成功，正在启动热点助手…", "Paired. Starting hotspot helper…"), ""));
                        }
                    });
                    Helper.bring(SetupService.this);
                    title = Lang.t("设置好了", "All set");
                    text = Lang.t("回到 Flow，点开关就能打开热点", "Return to Flow and toggle the hotspot switch");
                } catch (AdbPairing.WrongCode e) {
                    Log.w(TAG, "pair", e);
                    again = true;
                    title = Lang.t("配对码不对，或者窗口关了", "Wrong code or dialog closed");
                    text = Lang.t("重新点「使用配对码配对设备」，填新的配对码", "Tap \"Pair device with pairing code\" again and enter the new code");
                } catch (Exception e) {
                    Log.w(TAG, "setup", e);
                    again = !Helper.paired(SetupService.this);
                    title = again ? Lang.t("没配对上", "Pairing failed") : Lang.t("配对好了，但助手没启动起来", "Paired, but helper failed to start");
                    text = e.getMessage() == null ? e.toString() : e.getMessage();
                }
                final String t = title, m = text;
                final boolean retry = again;
                main.post(new Runnable() {
                    @Override public void run() {
                        if (round != mine) return;
                        busy = false;
                        if (retry) show(asking(t, m));
                        else finish(t, m);
                    }
                });
            }
        }.start();
    }

    // ---------- 通知 ----------

    private void show(Notification note) {
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(WORKING, note);
    }

    private void finish(String title, String text) {
        stopForeground(STOP_FOREGROUND_REMOVE);
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(RESULT,
                builder(title, text).setAutoCancel(true).build());
        stopSelf();
    }

    /** 一开始就能填：有的手机收不到配对窗口的广播，等它就永远没有填的地方。 */
    private Notification waiting() {
        return asking(
                Lang.t("看到 6 位配对码后，点这条通知里的「填配对码」", "When you see the 6-digit code, tap \"Enter code\" below"),
                Lang.t("配对码在哪：点「无线调试」这几个字（不是开关）进去，点「输入配对码配对设备」（有的手机叫「使用配对码配对设备」）。窗口别关，填在这里。没看到按钮就把这条通知往下拉开",
                        "Open \"Wireless debugging\" (tap the text, not the switch) and choose \"Pair device with pairing code\". Keep the dialog open and enter the code here. Expand this notification if the button is hidden."));
    }

    private Notification plain(String title, String text) {
        return builder(title, text).setOngoing(true).setOnlyAlertOnce(true).build();
    }

    private Notification asking(String title, String text) {
        PendingIntent send = PendingIntent.getForegroundService(this, 1, new Intent(this, SetupService.class),
                PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Action fill = new Notification.Action.Builder(null, Lang.t("填配对码", "Enter code"), send)
                .addRemoteInput(new RemoteInput.Builder(CODE).setLabel(Lang.t("6 位配对码", "6-digit pairing code")).build()).build();
        return builder(title, text).setOngoing(true).addAction(fill).build();
    }

    private Notification.Builder builder(String title, String text) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.status_ring).setContentTitle(title)
                .setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text)).setContentIntent(open);
    }

    @Override public void onDestroy() {
        active = false;
        main.removeCallbacksAndMessages(null);
        if (finder != null) finder.close();
        super.onDestroy();
    }
}