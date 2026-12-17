package com.salman.goldbot;
import android.content.*;
import android.os.Build;

/** Update 28: starts the bot service again when the phone turns on (or after the app was updated), if any strategy is switched on. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        String a = i == null ? "" : String.valueOf(i.getAction());
        boolean ok = Intent.ACTION_BOOT_COMPLETED.equals(a) || "android.intent.action.QUICKBOOT_POWERON".equals(a) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(a);
        if (!ok) return;
        SharedPreferences sp = c.getSharedPreferences("bot", 0);
        if (!sp.getBoolean("autoboot", true)) return;
        if (BotService.liveList(sp).isEmpty()) return;
        try {
            Intent s = new Intent(c, BotService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(s); else c.startService(s);
        } catch (Exception e) {
            sp.edit().putString("err", "Auto start failed: " + e).apply();
        }
    }
}
