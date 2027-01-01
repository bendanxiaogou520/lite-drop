package com.litedrop.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Silent boot & ADB wake receiver for LiteDrop 2.5 seamless background mode.
 * Never launches any Activity or persistent foreground notification.
 */
public class LiteDropBootReceiver extends BroadcastReceiver {

    private static final String TAG = "LiteDropBootReceiver";
    public static final String ACTION_WAKE_SILENT = "com.litedrop.app.ACTION_WAKE_SILENT";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String action = intent.getAction();
        if (action == null) return;

        boolean isBootOrUpgrade = Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action);
        boolean isSilentWake = ACTION_WAKE_SILENT.equals(action);

        if (!isBootOrUpgrade && !isSilentWake) return;

        if (!LiteDropEngine.isSeamlessBgEnabled(context)) {
            Log.i(TAG, "Seamless background disabled by user, ignoring action=" + action);
            return;
        }

        Log.i(TAG, "Silent wake triggered by action=" + action);
        if (LiteDropNotifService.isNotificationAccessEnabled(context)) {
            LiteDropNotifService.ensureListenerBound(context, false);
        }
        LiteDropEngine engine = LiteDropEngine.getInstance(context);
        engine.ensureRunning();
        engine.scanNow();
    }
}
