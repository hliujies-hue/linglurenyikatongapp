package com.lingluren.yikatong.terminal;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.XmlResourceParser;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.widget.Toast;

/** User-initiated system settings. No hidden permission reads or automatic grants. */
final class TerminalPermissionSettings {
    enum Item { CAMERA, NOTIFICATIONS, BACKGROUND, BATTERY, AUTOSTART, INSTALL }
    enum State {
        ALLOWED("已允许"), DENIED("未允许"), BLOCKED("受限制"), CHANNEL_OFF("渠道已关"),
        ENABLED("已开启"), DISABLED("未开启"), OPTIMIZED("系统优化中"),
        EXEMPT("已豁免"), UNRESTRICTED("系统未限制"), REVIEW("去设置");
        final String label;
        State(String label) { this.label = label; }
    }

    private final Activity app;
    private final String name;
    TerminalPermissionSettings(Activity app) {
        this.app = app;
        name = app.getPackageName();
    }
    static boolean isXiaomi() {
        String brand = Build.BRAND;
        return "Xiaomi".equalsIgnoreCase(Build.MANUFACTURER) || "Xiaomi".equalsIgnoreCase(brand)
                || "Redmi".equalsIgnoreCase(brand) || "POCO".equalsIgnoreCase(brand);
    }
    State read(Item item) {
        try {
            switch (item) {
                case CAMERA:
                    return Build.VERSION.SDK_INT < 23 || app.checkSelfPermission(android.Manifest.permission.CAMERA)
                            == PackageManager.PERMISSION_GRANTED ? State.ALLOWED : State.DENIED;
                case NOTIFICATIONS:
                    NotificationManager manager = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
                    if (manager == null || Build.VERSION.SDK_INT < 24) return State.REVIEW;
                    if (Build.VERSION.SDK_INT >= 33 && app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                            != PackageManager.PERMISSION_GRANTED) return State.DISABLED;
                    if (!manager.areNotificationsEnabled()) return State.DISABLED;
                    if (Build.VERSION.SDK_INT >= 26) {
                        NotificationChannel channel = manager.getNotificationChannel(TerminalSyncService.CHANNEL);
                        if (channel != null && channel.getImportance() == NotificationManager.IMPORTANCE_NONE)
                            return State.CHANNEL_OFF;
                    }
                    return State.ENABLED;
                case INSTALL:
                    if (Build.VERSION.SDK_INT >= 26)
                        return app.getPackageManager().canRequestPackageInstalls() ? State.ALLOWED : State.DENIED;
                    return State.REVIEW;
                case BACKGROUND:
                    ActivityManager activity = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
                    if (Build.VERSION.SDK_INT >= 28 && activity != null)
                        return activity.isBackgroundRestricted() ? State.BLOCKED : State.UNRESTRICTED;
                    return State.REVIEW;
                case BATTERY:
                    // MIUI's per-app saver is independent of Android's Doze exemption.
                    if (!isXiaomi() && Build.VERSION.SDK_INT >= 23) {
                        PowerManager power = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
                        if (power != null) return power.isIgnoringBatteryOptimizations(name)
                                ? State.EXEMPT : State.OPTIMIZED;
                    }
                    return State.REVIEW;
                default:
                    return State.REVIEW;
            }
        } catch (RuntimeException unavailable) {
            return State.REVIEW;
        }
    }
    static Intent appDetails(String pkg) {
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package",pkg,null));
    }
    private boolean launch(Intent intent) {
        try {
            app.startActivity(intent);
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
    boolean open(Item item) {
        switch (item) {
            case CAMERA:
                if (isXiaomi() && launch(new Intent("miui.intent.action.APP_PERM_EDITOR")
                        .setPackage("com.miui.securitycenter").putExtra("extra_pkgname",name))) return true;
                break;
            case NOTIFICATIONS:
                if (Build.VERSION.SDK_INT >= 26) {
                    if (read(item) == State.CHANNEL_OFF && launch(new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE,name)
                            .putExtra(Settings.EXTRA_CHANNEL_ID,TerminalSyncService.CHANNEL))) return true;
                    if (launch(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE,name))) return true;
                }
                break;
            case BATTERY:
                if (isXiaomi() && launch(new Intent().setClassName("com.miui.powerkeeper",
                        "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
                        .putExtra("package_name",name)
                        .putExtra("package_label",app.getApplicationInfo().loadLabel(app.getPackageManager()).toString()))) return true;
                if (Build.VERSION.SDK_INT >= 23 && launch(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) return true;
                break;
            case AUTOSTART:
                if (isXiaomi() && launch(new Intent("miui.intent.action.OP_AUTO_START")
                        .setPackage("com.miui.securitycenter").putExtra("package_name",name))) return true;
                break;
            case INSTALL:
                if (Build.VERSION.SDK_INT >= 26 && launch(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.fromParts("package",name,null)))) return true;
                if (Build.VERSION.SDK_INT < 26 && launch(new Intent(Settings.ACTION_SECURITY_SETTINGS))) return true;
                break;
            default:
                break;
        }
        if (launch(appDetails(name))) return true;
        Toast.makeText(app,"请打开系统设置，在应用管理中选择年票核验端",Toast.LENGTH_LONG).show();
        return false;
    }

    // The engine owns its consent flow. Only open a settings screen declared by
    // that engine's TTS service and only inside the selected package.
    Intent engineSettings(String engine) {
        if (engine == null || engine.isEmpty()) return null;
        try {
            PackageManager pm = app.getPackageManager();
            Intent tts = new Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setPackage(engine);
            for (ResolveInfo info : pm.queryIntentServices(tts,PackageManager.GET_META_DATA)) {
                if (info.serviceInfo == null || !engine.equals(info.serviceInfo.packageName)) continue;
                try (XmlResourceParser xml = info.serviceInfo.loadXmlMetaData(pm,TextToSpeech.Engine.SERVICE_META_DATA)) {
                    if (xml == null) continue;
                    int type;
                    do { type = xml.next(); }
                    while (type != XmlResourceParser.START_TAG && type != XmlResourceParser.END_DOCUMENT);
                    if (type != XmlResourceParser.START_TAG || !"tts-engine".equals(xml.getName())) continue;
                    String key = "http://schemas.android.com/apk/res/android";
                    int res = xml.getAttributeResourceValue(key,"settingsActivity",0);
                    String activity = res == 0 ? xml.getAttributeValue(key,"settingsActivity")
                            : pm.getResourcesForApplication(engine).getString(res);
                    if (activity != null && !activity.isEmpty()) {
                        if (activity.startsWith(".")) activity = engine + activity;
                        return new Intent().setClassName(engine,activity);
                    }
                }
            }
        } catch (Exception unavailable) {
            // The system text-to-speech settings remain available as fallback.
        }
        return null;
    }
}
