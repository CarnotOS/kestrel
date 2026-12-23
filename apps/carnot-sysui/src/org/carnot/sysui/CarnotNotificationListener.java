package org.carnot.sysui;

import android.app.Notification;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * CarnotNotificationListener (CarnotOS Kestrel):
 * Zero-bitmap, zero-allocation-cache NotificationListenerService backing
 * CarnotPanelActivity. Holds no persistent Notification/Icon/PendingIntent refs.
 */
public final class CarnotNotificationListener extends NotificationListenerService {

    static final class Entry {
        final String key;
        final String pkg;
        final String title;
        final String text;
        final long postTime;
        final boolean clearable;

        Entry(String key, String pkg, String title, String text, long postTime, boolean clearable) {
            this.key = key;
            this.pkg = pkg;
            this.title = title;
            this.text = text;
            this.postTime = postTime;
            this.clearable = clearable;
        }
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile CarnotNotificationListener instance;
    private static volatile boolean connected = false;
    private static volatile Runnable uiObserver;

    static void setObserver(Runnable r) {
        uiObserver = r;
    }

    static boolean isConnected() {
        return connected && instance != null;
    }

    static List<Entry> snapshot() {
        List<Entry> out = new ArrayList<>();
        CarnotNotificationListener svc = instance;
        if (!connected || svc == null) return out;
        try {
            StatusBarNotification[] active = svc.getActiveNotifications();
            if (active == null) return out;
            for (StatusBarNotification sbn : active) {
                if (sbn == null) continue;
                Notification n = sbn.getNotification();
                if (n == null) continue;
                Bundle ex = n.extras;
                String title = readExtra(ex, Notification.EXTRA_TITLE);
                String text = readExtra(ex, Notification.EXTRA_TEXT);
                if (title.isEmpty() && text.isEmpty()) {
                    title = shortPkg(sbn.getPackageName());
                }
                out.add(new Entry(
                        sbn.getKey(),
                        sbn.getPackageName(),
                        title,
                        text,
                        sbn.getPostTime(),
                        sbn.isClearable()));
            }
            Collections.sort(out, (a, b) -> Long.compare(b.postTime, a.postTime));
        } catch (Throwable ignored) {}
        return out;
    }

    static void dismiss(String key) {
        CarnotNotificationListener svc = instance;
        if (!connected || svc == null || key == null) return;
        try {
            svc.cancelNotification(key);
        } catch (Throwable ignored) {}
    }

    static void dismissAll() {
        CarnotNotificationListener svc = instance;
        if (!connected || svc == null) return;
        try {
            svc.cancelAllNotifications();
        } catch (Throwable ignored) {}
    }

    private static String readExtra(Bundle ex, String key) {
        if (ex == null) return "";
        CharSequence cs = ex.getCharSequence(key);
        return cs != null ? cs.toString().trim() : "";
    }

    static String shortPkg(String pkg) {
        if (pkg == null) return "app";
        int dot = pkg.lastIndexOf('.');
        return (dot >= 0 && dot + 1 < pkg.length()) ? pkg.substring(dot + 1) : pkg;
    }

    private static void notifyUi() {
        Runnable r = uiObserver;
        if (r != null) {
            MAIN.removeCallbacks(r);
            MAIN.post(r);
        }
    }

    @Override
    public void onListenerConnected() {
        instance = this;
        connected = true;
        notifyUi();
    }

    @Override
    public void onListenerDisconnected() {
        connected = false;
        if (instance == this) instance = null;
        notifyUi();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        notifyUi();
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        notifyUi();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_BACKGROUND && uiObserver == null) {
            MAIN.removeCallbacksAndMessages(null);
        }
    }

    @Override
    public void onDestroy() {
        connected = false;
        if (instance == this) instance = null;
        MAIN.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
