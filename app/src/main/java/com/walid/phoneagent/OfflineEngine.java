package com.walid.phoneagent;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.provider.Settings;
import java.util.Locale;

/** v3.8 offline basic commands — rule engine, no internet/API key needed:
 *  flashlight, settings panels (Wi-Fi/Bluetooth/display/sound), screenshot,
 *  app open by name, volume, home/back. Returns null if not an offline
 *  command (then normal chat/task flow runs). */
public final class OfflineEngine {
    private OfflineEngine() {}
    private static boolean torchOn = false;

    public static String tryHandle(Context ctx, String text) {
        if (text == null) return null;
        String t = text.trim().toLowerCase(Locale.US);
        if (t.isEmpty() || t.length() > 80) return null;
        try {
            // flashlight / torch
            if (has(t, "flashlight", "torch", "flash light")) {
                boolean on = !has(t, "off", "bondho", "nibhao", "nivao");
                return torch(ctx, on);
            }
            // screenshot (v3.34: negation — "screenshot nio na, accessibility
            // diye YouTube kholo" used to TAKE a screenshot)
            if (has(t, "screenshot", "screen shot", "ss nao", "ss dao")
                    && !has(t, "nio na", "niba na", "nao na", "don't", "do not",
                        "no screenshot", "without screenshot", "chara")) {
                PhoneAccessService a = PhoneAccessService.instance;
                if (a == null) return "Accessibility must be on to take a screenshot — "
                    + "connect Shizuku and try again.";
                boolean ok = a.global(9); // GLOBAL_ACTION_TAKE_SCREENSHOT
                return ok ? "📸 Screenshot taken."
                          : "Could not take a screenshot right now.";
            }
            // settings panels
            if (has(t, "wifi", "wi-fi") && has(t, "on", "off", "bondho",
                    "chalu", "kholo", "open", "settings", "setting")) {
                return openPanel(ctx, Settings.Panel.ACTION_WIFI,
                    "Opened the Wi-Fi panel — turn it on/off from here "
                    + "(Android does not allow toggling it directly).");
            }
            if (has(t, "bluetooth") && has(t, "on", "off", "bondho",
                    "chalu", "kholo", "open", "settings")) {
                return open(ctx, new Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
                    "Opened Bluetooth settings.");
            }
            if (has(t, "brightness", "alo baro", "alo komao", "display settings"))
                return open(ctx, new Intent(Settings.ACTION_DISPLAY_SETTINGS),
                    "Opened display settings — change the brightness from here.");
            if (has(t, "sound settings", "volume settings"))
                return open(ctx, new Intent(Settings.ACTION_SOUND_SETTINGS),
                    "Opened sound settings.");
            if (t.equals("settings kholo") || t.equals("settings open")
                    || t.equals("setting kholo") || t.equals("open settings"))
                return open(ctx, new Intent(Settings.ACTION_SETTINGS),
                    "Opened Settings.");
            // volume
            if (has(t, "volume baro", "volume up", "sound baro", "awaj baro"))
                return volume(ctx, true);
            if (has(t, "volume komao", "volume down", "sound komao", "awaj komao"))
                return volume(ctx, false);
            // home / back
            if (t.equals("home e jao") || t.equals("home jao") || t.equals("go home")) {
                PhoneAccessService a = PhoneAccessService.instance;
                return a != null && a.global(2) ? "🏠 Went Home."
                    : "Accessibility must be on to go Home.";
            }
            if (t.equals("back jao") || t.equals("back dao") || t.equals("go back")
                    || t.equals("undo") || t.equals("undo koro")) {
                PhoneAccessService a = PhoneAccessService.instance;
                return a != null && a.global(1) ? "↩️ Went back / undid it."
                    : "Accessibility must be on to go back.";
            }
            // open app by name: "X kholo / X open koro / open X"
            String appName = null;
            if (t.endsWith(" kholo")) appName = t.substring(0, t.length() - 6);
            else if (t.endsWith(" open koro"))
                appName = t.substring(0, t.length() - 10);
            else if (t.startsWith("open ")) appName = t.substring(5);
            if (appName != null && !appName.trim().isEmpty()
                    && appName.trim().length() <= 30) {
                String r = openApp(ctx, appName.trim());
                if (r != null) return r;
            }
        } catch (Exception e) {
            return "That offline command failed: " + e.getMessage();
        }
        return null;
    }

    private static String torch(Context ctx, boolean on) {
        try {
            CameraManager cm = (CameraManager)
                ctx.getSystemService(Context.CAMERA_SERVICE);
            for (String id : cm.getCameraIdList()) {
                try {
                    cm.setTorchMode(id, on);
                    torchOn = on;
                    return on ? "🔦 Turned the flashlight on."
                              : "🔦 Turned the flashlight off.";
                } catch (Exception ignored) {}
            }
            return "No flashlight was found on this phone.";
        } catch (Exception e) {
            return "Flashlight failed: " + e.getMessage();
        }
    }

    private static String volume(Context ctx, boolean up) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
            up ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
            AudioManager.FLAG_SHOW_UI);
        return up ? "🔊 Turned the volume up." : "🔉 Turned the volume down.";
    }

    private static String openPanel(Context ctx, String action, String msg) {
        try {
            Intent i = new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return msg;
        } catch (Exception e) {
            return open(ctx, new Intent(Settings.ACTION_WIFI_SETTINGS), msg);
        }
    }
    private static String open(Context ctx, Intent i, String msg) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(i);
        return msg;
    }

    private static String openApp(Context ctx, String name) {
        PackageManager pm = ctx.getPackageManager();
        String bestPkg = null, bestLabel = null;
        for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
            if (pm.getLaunchIntentForPackage(ai.packageName) == null) continue;
            String label = String.valueOf(pm.getApplicationLabel(ai));
            String ll = label.toLowerCase(Locale.US);
            if (ll.equals(name)) { bestPkg = ai.packageName; bestLabel = label; break; }
            if (bestPkg == null && ll.startsWith(name)) {
                bestPkg = ai.packageName; bestLabel = label;
            }
        }
        if (bestPkg == null) return null; // not an app -> normal flow
        Intent i = pm.getLaunchIntentForPackage(bestPkg);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(i);
        return "📱 Opened " + bestLabel + ".";
    }

    private static boolean has(String t, String... keys) {
        for (String k : keys) if (t.contains(k)) return true;
        return false;
    }
}
