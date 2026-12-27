package com.gencode399.tv.data;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Boot sonrasi: TvProvider'da kanal yoksa demo kanallari kur (ilk acilis deneyimi),
 * EPG periyodik isini zamanla. TvInputService'in kendisi sistem tarafindan
 * baglandigi icin burada baslatmaya gerek yoktur (TIF deseni).
 */
public final class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "BootReceiver";

    @Override
    public void onReceive(final Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        Log.i(TAG, "boot otlandi: " + action);
        Thread worker = new Thread(() -> {
            try {
                ChannelStore store = new ChannelStore(context);
                if (store.channelCount() == 0) {
                    int n = ChannelLoader.installDemoChannels(context);
                    Log.i(TAG, "demo kanallar kuruldu: " + n);
                }
            } catch (Exception e) {
                Log.e(TAG, "boot kanal kurulumu basarisiz", e);
            }
        }, "boot-channel-setup");
        worker.start();
        EpgSyncJobService.schedulePeriodic(context);
    }
}
