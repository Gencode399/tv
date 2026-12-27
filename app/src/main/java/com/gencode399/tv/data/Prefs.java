package com.gencode399.tv.data;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;

/**
 * Uygulama ayarlari. En onemlisi: PreTunePool'un kac komsu kanali
 * arka planda on-isitacagi (zap gecikmesini dogrudan belirler).
 */
public final class Prefs {

    private static final String NAME = "satellite_tv_prefs";

    public static final String KEY_PRETUNE_WINDOW = "pretune_window"; // her yonde kac kanal
    public static final String KEY_SATELLITE = "satellite";           // "turksat42" | "hotbird13" ...
    public static final String KEY_EPG_URL = "epg_url";
    public static final String KEY_M3U_URL = "m3u_url";
    public static final String KEY_LOW_LATENCY_MS = "low_latency_ms";

    private Prefs() {
    }

    @NonNull
    public static SharedPreferences get(@NonNull Context context) {
        return context.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    /** 0 = on-isitma yok, 1 = +-1 kanal (varsayilan), 2 = +-2 kanal. */
    public static int pretuneWindow(@NonNull Context context) {
        return get(context).getInt(KEY_PRETUNE_WINDOW, 1);
    }

    public static void setPretuneWindow(@NonNull Context context, int window) {
        get(context).edit().putInt(KEY_PRETUNE_WINDOW, window).apply();
    }

    @NonNull
    public static String satellite(@NonNull Context context) {
        return get(context).getString(KEY_SATELLITE, "turksat42");
    }

    public static void setSatellite(@NonNull Context context, @NonNull String satellite) {
        get(context).edit().putString(KEY_SATELLITE, satellite).apply();
    }

    @NonNull
    public static String epgUrl(@NonNull Context context) {
        return get(context).getString(KEY_EPG_URL, "");
    }

    @NonNull
    public static String m3uUrl(@NonNull Context context) {
        return get(context).getString(KEY_M3U_URL, "");
    }

    /** Dusuk gecikme modu: ExoPlayer buffer hedefi (ms). Varsayilan 800ms. */
    public static int lowLatencyMs(@NonNull Context context) {
        return get(context).getInt(KEY_LOW_LATENCY_MS, 800);
    }
}
