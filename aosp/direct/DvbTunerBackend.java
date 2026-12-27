package com.gencode399.tv.tuner.direct;

/*
 * DOGRUDAN (direct) Tuner Framework implementasyonu - YALNIZ AOSP PLATFORM BUILD ICIN.
 *
 * Bu dosya Gradle (public SDK) ile DERLENMEZ: android.media.tv.tuner.* siniflari
 * @SystemApi'dir. AOSP agacinda platform_apis:true ile derlerken
 * com.gencode399.tv.tuner.TunerBridge (reflection) yerine bunu kullanin.
 *
 * API imzalar Android 14 AOSP kaynaklarindan dogrulandi:
 *  - Tuner(Context, String tvInputSessionId, int useCase)
 *    useCase = TvInputService.PRIORITY_HINT_USE_CASE_TYPE_LIVE (400)
 *  - Tuner.tune(FrontendSettings) / Tuner.openFilter(TYPE_TS, SUBTYPE_TS, size, Executor, cb)
 *  - TsFilterConfiguration.builder().setTpid(Tuner.INVALID_TS_PID).build()
 *  - Filter.configure/start/stop/read(byte[], offset, size)/flush()
 *  - FilterCallback.onFilterStatusChanged: STATUS_DATA_READY -> read dongusu,
 *    STATUS_OVERFLOW -> flush() + offset sifirla
 *  - DvbsFrontendSettings.builder().setFrequencyLong/setSymbolRate/setModulation/
 *    setPilot/setRolloff/setStandard/setScanType(SCAN_TYPE_DIRECT).build()
 *
 * Kullanim: com.gencode399.tv.tuner.TunerBridge ile ayni sozlesme
 * (subscribe kanal -> filtrenmis TS InputStream). Buradaki iskelet, bridge'in
 * reflection cagrilarinin dogrudan karsiligidir; TsBroadcaster fan-out mantigi
 * aynen gecerlidir (bkz. TunerBridge.FilterCallbackHandler).
 */

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import android.media.tv.TvInputService;
import android.media.tv.tuner.Tuner;
import android.media.tv.tuner.filter.Filter;
import android.media.tv.tuner.filter.FilterCallback;
import android.media.tv.tuner.filter.FilterEvent;
import android.media.tv.tuner.filter.TsFilterConfiguration;
import android.media.tv.tuner.frontend.DvbsFrontendSettings;

import com.gencode399.tv.data.Channel;
import com.gencode399.tv.tuner.DvbTransponder;
import com.gencode399.tv.tuner.TsBroadcaster;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** AOSP platform build'inde TunerBridge yerine kullanilacak dogrudan backend (iskelet). */
public final class DvbTunerBackend {

    private final Tuner mTuner;
    private final ExecutorService mExecutor =
            Executors.newSingleThreadExecutor(r -> new Thread(r, "tuner-filter-cb"));
    private final TsBroadcaster mBroadcaster = new TsBroadcaster();

    private Filter mFilter;
    private long mReadOffset;
    private String mTransponderKey;

    public DvbTunerBackend(@NonNull Context context, @Nullable String tvInputSessionId) {
        mTuner = new Tuner(context, tvInputSessionId,
                TvInputService.PRIORITY_HINT_USE_CASE_TYPE_LIVE);
    }

    // Android 14'teki Tuner kurucusu (Context, String, int) imzasini kullanir;
    // PRIORITY_HINT_USE_CASE_TYPE_LIVE bir @IntDef sabitidir, dogrudan gecer.

    public void tuneToTransponder(@NonNull DvbTransponder tp) throws IOException {
        String key = tp.frequencyHz + "|" + tp.polarization + "|" + tp.symbolRate;
        if (key.equals(mTransponderKey) && mFilter != null) return;
        stopFilter();
        mBroadcaster.closeAll();

        DvbsFrontendSettings settings = new DvbsFrontendSettings.Builder()
                .setFrequencyLong(tp.frequencyHz)
                .setSymbolRate(tp.symbolRate)
                .setModulation(modulation(tp.modulation))
                .setPilot(DvbsFrontendSettings.PILOT_AUTO)
                .setRolloff(DvbsFrontendSettings.ROLLOFF_UNDEFINED)
                .setStandard("S".equalsIgnoreCase(tp.standard)
                        ? DvbsFrontendSettings.STANDARD_S
                        : DvbsFrontendSettings.STANDARD_S2)
                .setScanType(DvbsFrontendSettings.SCAN_TYPE_DIRECT)
                .build();

        int result = mTuner.tune(settings);
        if (result != Tuner.RESULT_SUCCESS) {
            throw new IOException("Tuner.tune failed result=" + result);
        }
        openTsFilter();
        mTransponderKey = key;
    }

    private void openTsFilter() throws IOException {
        FilterCallback callback = new FilterCallback() {
            @Override
            public void onFilterEvent(@NonNull Filter filter,
                                      @NonNull FilterEvent[] events) {
                // ES (audio/video) olaylari bu TS-pipe yolunda kullanilmiyor.
            }

            @Override
            public void onFilterStatusChanged(@NonNull Filter filter,
                                              @Filter.Status int status) {
                if (status == Filter.STATUS_DATA_READY) {
                    drain(filter);
                } else if (status == Filter.STATUS_OVERFLOW) {
                    filter.flush();
                    mReadOffset = 0;
                }
            }
        };

        mFilter = mTuner.openFilter(Filter.TYPE_TS, Filter.SUBTYPE_TS,
                1024 * 1024, mExecutor, callback);
        if (mFilter == null) throw new IOException("openFilter null");

        TsFilterConfiguration config = new TsFilterConfiguration.Builder()
                .setTpid(Tuner.INVALID_TS_PID) // tum TS paketi (broadcaster PID filtreler)
                .build();
        mFilter.configure(config);
        mFilter.start();
        mReadOffset = 0;
    }

    private void drain(@NonNull Filter filter) {
        byte[] chunk = new byte[16 * 1024];
        while (true) {
            int n = filter.read(chunk, mReadOffset, chunk.length);
            if (n <= 0) break;
            mReadOffset += n;
            mBroadcaster.write(chunk, 0, n);
        }
    }

    private void stopFilter() {
        if (mFilter != null) {
            mFilter.stop();
            mFilter.close();
            mFilter = null;
        }
        mReadOffset = 0;
    }

    private static int modulation(@NonNull String modulation) {
        switch (modulation.toUpperCase()) {
            case "QPSK": return DvbsFrontendSettings.MODULATION_MOD_QPSK;
            case "8PSK": return DvbsFrontendSettings.MODULATION_MOD_8PSK;
            case "16APSK": return DvbsFrontendSettings.MODULATION_MOD_16APSK;
            case "32APSK": return DvbsFrontendSettings.MODULATION_MOD_32APSK;
            default: return DvbsFrontendSettings.MODULATION_AUTO;
        }
    }

    public TsBroadcaster getBroadcaster() {
        return mBroadcaster;
    }

    public void close() {
        stopFilter();
        mBroadcaster.closeAll();
        mTuner.close();
        mExecutor.shutdownNow();
    }

    /** Kanal aboneligi TunerBridge.subscribe ile ayni: broadcaster.subscribe(pids). */
    @NonNull
    public TsBroadcaster.Subscriber subscribe(@NonNull Channel channel) throws IOException {
        DvbTransponder tp = new DvbTransponder(channel.frequencyHz, channel.symbolRate,
                channel.polarization, channel.modulation, channel.standard);
        tuneToTransponder(tp);
        java.util.Set<Integer> pids = new java.util.HashSet<>();
        if (channel.pmtPid >= 0) pids.add(channel.pmtPid);
        if (channel.videoPid >= 0) pids.add(channel.videoPid);
        if (channel.audioPid >= 0) pids.add(channel.audioPid);
        if (channel.pcrPid >= 0) pids.add(channel.pcrPid);
        if (pids.isEmpty()) return mBroadcaster.subscribe(null);
        return mBroadcaster.subscribe(pids);
    }
}
