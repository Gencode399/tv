package com.gencode399.tv.tuner;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.gencode399.tv.data.Channel;

import java.io.IOException;

/**
 * Aktif + bekleyen (standby) tuner koordinasyonu - hizli zap'in donanim tarafi.
 *
 * <p>Gercekler:
 * <ul>
 *   <li><b>Tek frontend:</b> ayni transponder'daki komsu kanallar, aktif bridge'in
 *       TS broadcaster'ina abone olarak on-isitilir (frontend'e dokunmadan).
 *       Farkli transponder'daki kanal on-isitilamaz; zap aninda frontend
 *       yeniden kilitlenir (fizik siniri, vendor HAL'a gore ~0.3-1 sn).</li>
 *   <li><b>Ciift frontend:</b> standby bridge komsu transponder'a onceden
 *       kilitlenir; zap, bridge takasiyla aninda olur.</li>
 * </ul>
 *
 * <p>PreTunePool bu koordinatordan abonelik ister; Session, zap sirasinda
 * standby bridge'i aktif yapar ({@link #promoteStandbyIfTunedTo}).
 */
public final class DvbCoordinator {

    private static final String TAG = "DvbCoordinator";

    private TunerBridge mActiveBridge;
    private TunerBridge mStandbyBridge; // lazy: ikinci frontend varsa acilir
    private final Context mContext;
    private final String mSessionId;

    public DvbCoordinator(@NonNull Context context, @Nullable String sessionId) {
        mContext = context.getApplicationContext();
        mSessionId = sessionId;
        mActiveBridge = new TunerBridge(context, sessionId);
    }

    public static boolean isHardwareAvailable(@NonNull Context context) {
        return TunerBridge.isAvailable(context);
    }

    public int frontendCount() {
        return mActiveBridge.getFrontendIds().size();
    }

    /** Aktif kanal aboneligi (gerekirse yeniden kilitleyerek). */
    @NonNull
    public TunerBridge.Subscription acquireActive(@NonNull Channel channel) throws IOException {
        // Once standby bridge bu kanala hazirsa onu aktif yap (aninda zap yolu)
        promoteStandbyIfTunedTo(channel);
        TunerBridge.Subscription sub = mActiveBridge.subscribe(channel, true);
        if (sub == null) {
            throw new IOException("DVB aboneligi acilamadi: " + channel);
        }
        return sub;
    }

    /**
     * On-isitma aboneligi: aktif izlemeyi ASLA bozmaz.
     * Ayni transponder -> aktif bridge'den filtreli abone.
     * Farkli transponder + 2. frontend -> standby bridge kilitlenir/abone olur.
     * Aksi halde null (soguk zap kabul edilir).
     */
    @Nullable
    public TunerBridge.Subscription acquireStandby(@NonNull Channel channel) {
        try {
            if (mActiveBridge.isTunedTo(channel)) {
                return mActiveBridge.subscribe(channel, false);
            }
            if (frontendCount() > 1) {
                TunerBridge standby = ensureStandbyBridge();
                if (standby != null) {
                    return standby.subscribe(channel, true);
                }
            }
        } catch (IOException e) {
            Log.w(TAG, "standby hazirlanamadi ch=" + channel.displayNumber, e);
        }
        return null;
    }

    /** Standby bridge hedef kanala kilitliyse aktif ile takas eder. */
    public boolean promoteStandbyIfTunedTo(@NonNull Channel channel) {
        if (mStandbyBridge != null && mStandbyBridge.isTunedTo(channel)) {
            TunerBridge oldActive = mActiveBridge;
            mActiveBridge = mStandbyBridge;
            mStandbyBridge = oldActive; // eski aktif, yeni standby (geri zap icin sicak kalir)
            Log.i(TAG, "standby tuner aktif oldu ch=" + channel.displayNumber);
            return true;
        }
        return false;
    }

    @Nullable
    private TunerBridge ensureStandbyBridge() {
        if (mStandbyBridge != null) return mStandbyBridge;
        try {
            mStandbyBridge = new TunerBridge(mContext, mSessionId + "-standby");
        } catch (IllegalStateException e) {
            Log.w(TAG, "standby tuner acilamadi: " + e.getMessage());
            mStandbyBridge = null;
        }
        return mStandbyBridge;
    }

    public void close() {
        try { mActiveBridge.close(); } catch (Exception ignored) {}
        if (mStandbyBridge != null) {
            try { mStandbyBridge.close(); } catch (Exception ignored) {}
        }
    }
}
