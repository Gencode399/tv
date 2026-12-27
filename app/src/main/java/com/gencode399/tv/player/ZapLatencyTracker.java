package com.gencode399.tv.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;

import java.util.Locale;

/**
 * Kanal gecis (zap) suresini olcer: onTune() cagrildigi andan ilk karenin
 * ekrana basildigi (ExoPlayer.onRenderedFirstFrame) ana kadar.
 *
 * <p>PreTunePool'un ise yaradigini kanitlamak icin her gecis loglanir ve
 * son/ortalama degerler Setup ekraninda gosterilir. Hedef: on-isitilmis
 * kanalda &lt;100ms, soguk IPTV kanalinda ag baglantisina bagli.
 */
public final class ZapLatencyTracker {

    private static final String TAG = "ZapLatency";
    private static final String PREFS = "zap_stats";

    private long mStartUptimeMs;
    private long mChannelTvId;
    private boolean mPrewarmed;

    private final SharedPreferences mPrefs;

    public ZapLatencyTracker(@NonNull Context context) {
        mPrefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public void onTuneStart(long channelTvId, boolean prewarmed) {
        mChannelTvId = channelTvId;
        mPrewarmed = prewarmed;
        mStartUptimeMs = SystemClock.uptimeMillis();
    }

    /** Ilk kare geldiginde cagrilir. Gecisi kalici istatistige yazar. */
    public void onFirstFrame() {
        if (mStartUptimeMs == 0) return;
        long elapsed = SystemClock.uptimeMillis() - mStartUptimeMs;
        mStartUptimeMs = 0;

        int count = mPrefs.getInt("count", 0) + 1;
        long total = mPrefs.getLong("total_ms", 0) + elapsed;
        int prewarmCount = mPrefs.getInt("prewarm_count", 0) + (mPrewarmed ? 1 : 0);
        mPrefs.edit()
                .putInt("count", count)
                .putLong("total_ms", total)
                .putInt("prewarm_count", prewarmCount)
                .putLong("last_ms", elapsed)
                .putLong("last_channel", mChannelTvId)
                .apply();
        Log.i(TAG, "zap ch=" + mChannelTvId + " " + elapsed + "ms prewarmed=" + mPrewarmed);
    }

    public long getLastMs() {
        return mPrefs.getLong("last_ms", 0);
    }

    public long getAverageMs() {
        int count = mPrefs.getInt("count", 0);
        return count == 0 ? 0 : mPrefs.getLong("total_ms", 0) / count;
    }

    public int getPrewarmedCount() {
        return mPrefs.getInt("prewarm_count", 0);
    }

    public int getCount() {
        return mPrefs.getInt("count", 0);
    }

    /** Setup/Main ekranlarinda gosterilecek tek satir ozet. */
    @NonNull
    public String summary() {
        return String.format(Locale.getDefault(),
                "Son gecis: %d ms · Ortalama: %d ms · On-isitilmis: %d/%d",
                getLastMs(), getAverageMs(), getPrewarmedCount(), getCount());
    }
}
