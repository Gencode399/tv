package com.gencode399.tv.tuner;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.gencode399.tv.data.Channel;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Android Tuner Framework koprusu (reflection).
 *
 * <p>Neden reflection? {@code android.media.tv.tuner.Tuner/Filter/Frontend} siniflari
 * AOSP'da {@code @SystemApi} (@hide) isaretlidir; public SDK (android.jar) ile
 * derlenemezler. Bu uygulama iki modda calisir:
 * <ul>
 *   <li><b>Normal APK:</b> Bu kopru runtime'da Tuner sinifini bulmaya calisir;
 *       basarisiz olursa uydu ozelligi kapali kalir, IPTV calismaya devam eder.</li>
 *   <li><b>AOSP platform build (priv-app, platform imzali):</b> aosp/direct altindaki
 *       dogrudan (direct) implementasyon bu sinifin yerine gecer: bkz. aosp/README-AOSP.md.
 *       /system/priv-app'a platform imzasiyla kurulan uygulama hidden-API muafiyetine
 *       sahiptir ve reflection dogrudan cagrilara donusturulebilir.</li>
 * </ul>
 *
 * <p>API referansi (Android 14 AOSP kaynaklarindan dogrulandi):
 * Tuner(Context, String, int), Tuner.tune(FrontendSettings),
 * Tuner.openFilter(TYPE_TS, SUBTYPE_TS, bufferSize, Executor, FilterCallback),
 * TsFilterConfiguration.builder().setTpid(...).build(),
 * Filter.configure/start/stop/read(byte[], offset, size)/flush(),
 * FilterCallback.onFilterStatusChanged(Filter, status) - STATUS_DATA_READY'de read dongusu,
 * STATUS_OVERFLOW'da flush + offset reset.
 */
public final class TunerBridge implements Closeable {

    private static final String TAG = "TunerBridge";

    // Filter.TYPE_TS / SUBTYPE_TS (AOSP Filter.java)
    private static final int FILTER_TYPE_TS = 1;
    private static final int FILTER_SUBTYPE_TS = 7;
    private static final long FILTER_BUFFER_SIZE = 1024 * 1024; // 1 MiB demux tamponu

    private final Context mContext;
    private final Object mTuner;
    private final Class<?> mTunerClass;
    private final Class<?> mFilterClass;
    private final ExecutorService mCallbackExecutor;
    private final TsBroadcaster mBroadcaster = new TsBroadcaster();

    private Object mFilter;
    private long mFilterReadOffset;
    private String mCurrentTransponderKey;
    private boolean mTuned;

    public TunerBridge(@NonNull Context context, @Nullable String tvInputSessionId) {
        mContext = context.getApplicationContext();
        mCallbackExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "tuner-filter-cb");
            t.setDaemon(true);
            return t;
        });
        try {
            mTunerClass = Class.forName("android.media.tv.tuner.Tuner");
            mFilterClass = Class.forName("android.media.tv.tuner.filter.Filter");
            int useCase = getStaticInt("android.media.tv.TvInputService",
                    "PRIORITY_HINT_USE_CASE_TYPE_LIVE", 400);
            mTuner = mTunerClass
                    .getConstructor(Context.class, String.class, int.class)
                    .newInstance(mContext, tvInputSessionId, useCase);
        } catch (Throwable e) {
            throw new IllegalStateException("Tuner Framework kullanilamiyor: " + e, e);
        }
    }

    /** Cihazda kullanilabilir DVB frontend'i var mi? (pahali degil, bir kez cagrilir) */
    public static boolean isAvailable(@NonNull Context context) {
        TunerBridge bridge = null;
        try {
            bridge = new TunerBridge(context, null);
            return !bridge.getFrontendIds().isEmpty();
        } catch (Throwable e) {
            Log.i(TAG, "Tuner yok / kullanilamiyor: " + e.getMessage());
            return false;
        } finally {
            if (bridge != null) {
                try { bridge.close(); } catch (Exception ignored) {}
            }
        }
    }

    @SuppressWarnings("unchecked")
    @NonNull
    public List<Integer> getFrontendIds() {
        try {
            Object result = invoke(mTuner, "getFrontendIds");
            if (result instanceof List) {
                return (List<Integer>) result;
            }
        } catch (Exception e) {
            Log.w(TAG, "getFrontendIds failed", e);
        }
        return Collections.emptyList();
    }

    public boolean isTunedTo(@NonNull Channel channel) {
        return mTuned && channel.isDvb()
                && transponderKey(channel.frequencyHz, channel.polarization, channel.symbolRate)
                        .equals(mCurrentTransponderKey);
    }

    /**
     * Transponder'a kilitlenir ve tam-TS filterini acar.
     * Zaten ayni transponder'da ise hicbir sey yapmaz (zap hizi buradan gelir).
     */
    public void tuneToTransponder(@NonNull DvbTransponder tp) throws IOException {
        String key = transponderKey(tp.frequencyHz, tp.polarization, tp.symbolRate);
        if (mTuned && key.equals(mCurrentTransponderKey) && mFilter != null) {
            return;
        }
        stopFilterLocked();
        mBroadcaster.closeAll();

        final Object settings;
        try {
            settings = buildDvbsSettings(tp);
        } catch (Exception e) {
            throw new IOException("DvbsFrontendSettings kurulamadi: " + e, e);
        }
        Object result = invokeOrThrow(mTuner, "tune", new Class<?>[]{settings.getClass()}, settings);
        int res = result instanceof Integer ? (Integer) result : -1;
        int success = getStaticInt(mTunerClass, "RESULT_SUCCESS", 0);
        if (res != success) {
            throw new IOException("Tuner.tune basarisiz, result=" + res + " tp=" + tp);
        }
        configureLnb(tp);
        openTsFilter();
        mCurrentTransponderKey = key;
        mTuned = true;
        Log.i(TAG, "tuned " + tp);
    }

    /**
     * Kanal icin PID-filtreli TS aboneligi acar. Transponder farkliysa
     * {@code allowRetune} true ise yeniden kilitlenir, false ise null doner
     * (on-isitma senaryosu: aktif izlemeyi bozma).
     */
    @Nullable
    public Subscription subscribe(@NonNull Channel channel, boolean allowRetune) throws IOException {
        if (!channel.isDvb()) return null;
        if (!isTunedTo(channel)) {
            if (!allowRetune) return null;
            DvbTransponder tp = new DvbTransponder(channel.frequencyHz, channel.symbolRate,
                    channel.polarization, channel.modulation, channel.standard);
            tuneToTransponder(tp);
        }
        Set<Integer> pids = null;
        if (channel.pmtPid >= 0 || channel.videoPid >= 0 || channel.audioPid >= 0) {
            pids = new HashSet<>();
            if (channel.pmtPid >= 0) pids.add(channel.pmtPid);
            if (channel.videoPid >= 0) pids.add(channel.videoPid);
            if (channel.audioPid >= 0) pids.add(channel.audioPid);
            if (channel.pcrPid >= 0) pids.add(channel.pcrPid);
        }
        return new Subscription(mBroadcaster.subscribe(pids), channel, this);
    }

    /** Tarama modu: tum TS paketi (filtresiz). */
    @NonNull
    public Subscription openRawStream(@NonNull DvbTransponder tp) throws IOException {
        tuneToTransponder(tp);
        return new Subscription(mBroadcaster.subscribe(null), null, this);
    }

    private void openTsFilter() throws IOException {
        try {
            Class<?> callbackClass = Class.forName(
                    "android.media.tv.tuner.filter.FilterCallback");
            Object callback = Proxy.newProxyInstance(
                    callbackClass.getClassLoader(),
                    new Class<?>[]{callbackClass},
                    new FilterCallbackHandler());

            Method openFilter = mTunerClass.getMethod("openFilter",
                    int.class, int.class, long.class,
                    java.util.concurrent.Executor.class, callbackClass);
            mFilter = openFilter.invoke(mTuner, FILTER_TYPE_TS, FILTER_SUBTYPE_TS,
                    FILTER_BUFFER_SIZE, mCallbackExecutor, callback);
            if (mFilter == null) {
                throw new IOException("Tuner.openFilter null dondu (demux kaynagi yok?)");
            }

            Object config = buildTsFilterConfiguration();
            invoke(mFilter, "configure", config.getClass(), config);
            invoke(mFilter, "start");
            mFilterReadOffset = 0;
        } catch (InvocationTargetException e) {
            throw new IOException("TS filter acilamadi", e.getCause());
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("TS filter acilamadi: " + e, e);
        }
    }

    private Object buildTsFilterConfiguration() throws Exception {
        Class<?> cfgClass = Class.forName(
                "android.media.tv.tuner.filter.TsFilterConfiguration");
        Object builder = cfgClass.getMethod("builder").invoke(null);
        int invalidPid = getStaticInt(mTunerClass, "INVALID_TS_PID", 0x1FFF);
        invoke(builder, "setTpid", int.class, invalidPid);
        return invoke(builder, "build");
    }

    private Object buildDvbsSettings(@NonNull DvbTransponder tp) throws Exception {
        Class<?> settingsClass = Class.forName(
                "android.media.tv.tuner.frontend.DvbsFrontendSettings");
        Object builder = settingsClass.getMethod("builder").invoke(null);
        invoke(builder, "setFrequencyLong", long.class, tp.frequencyHz);
        invoke(builder, "setSymbolRate", int.class, tp.symbolRate);
        invoke(builder, "setModulation", int.class,
                modulationConstant(settingsClass, tp.modulation));
        invoke(builder, "setPilot", int.class,
                getStaticInt(settingsClass, "PILOT_AUTO", 1));
        invoke(builder, "setRolloff", int.class,
                getStaticInt(settingsClass, "ROLLOFF_UNDEFINED", 0));
        invoke(builder, "setStandard", int.class,
                getStaticInt(settingsClass, "STANDARD_" + tp.standard.toUpperCase(), 1));
        invoke(builder, "setScanType", int.class,
                getStaticInt(settingsClass, "SCAN_TYPE_DIRECT", 1));
        return invoke(builder, "build");
    }

    private static int modulationConstant(@NonNull Class<?> settingsClass,
                                          @NonNull String modulation) {
        String m = modulation.toUpperCase().replace(" ", "");
        if ("AUTO".equals(m)) return getStaticInt(settingsClass, "MODULATION_AUTO", 0);
        return getStaticInt(settingsClass, "MODULATION_MOD_" + m, 0);
    }

    /** LNB voltajini polarizasyona gore ayarla (V=13V, H=18V). Basarisizlik fatal degil. */
    private void configureLnb(@NonNull DvbTransponder tp) {
        try {
            Class<?> lnbClass = Class.forName("android.media.tv.tuner.Lnb");
            Class<?> lnbCallbackClass = Class.forName(
                    "android.media.tv.tuner.LnbCallback");
            Object callback = Proxy.newProxyInstance(
                    lnbCallbackClass.getClassLoader(),
                    new Class<?>[]{lnbCallbackClass},
                    (proxy, method, args) -> null);
            Object lnb = invokeOrThrow(mTuner, "openLnb",
                    new Class<?>[]{java.util.concurrent.Executor.class, lnbCallbackClass},
                    mCallbackExecutor, callback);
            if (lnb == null) return;
            int voltage = "H".equalsIgnoreCase(tp.polarization)
                    ? getStaticInt(lnbClass, "VOLTAGE_18V", 8)
                    : getStaticInt(lnbClass, "VOLTAGE_13V", 5);
            invoke(lnb, "setVoltage", int.class, voltage);
            invoke(lnb, "setTone", int.class, getStaticInt(lnbClass, "TONE_NONE", 0));
        } catch (Throwable e) {
            Log.w(TAG, "LNB ayari atlandi (HAL varsayilani kullaniliyor): " + e.getMessage());
        }
    }

    private void stopFilterLocked() {
        if (mFilter != null) {
            try { invoke(mFilter, "stop"); } catch (Exception ignored) {}
            try { invoke(mFilter, "close"); } catch (Exception ignored) {}
            mFilter = null;
        }
        mFilterReadOffset = 0;
        mTuned = false;
    }

    /** FilterCallback proxy handler: DATA_READY'de buffer'i bosalt, OVERFLOW'da flush et. */
    private final class FilterCallbackHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            try {
                if ("onFilterStatusChanged".equals(method.getName()) && args != null
                        && args.length >= 2 && args[1] instanceof Integer) {
                    int status = (Integer) args[1];
                    int dataReady = getStaticInt(mFilterClass, "STATUS_DATA_READY", 0);
                    int overflow = getStaticInt(mFilterClass, "STATUS_OVERFLOW", 3);
                    if (status == dataReady) {
                        drainFilter();
                    } else if (status == overflow) {
                        TunerBridge.invoke(mFilter, "flush");
                        mFilterReadOffset = 0;
                    }
                }
            } catch (Throwable e) {
                Log.w(TAG, "filter callback error", e);
            }
            return null;
        }

        private void drainFilter() throws Exception {
            byte[] chunk = new byte[16 * 1024];
            Method read = mFilterClass.getMethod("read",
                    byte[].class, long.class, long.class);
            while (true) {
                int n = (Integer) read.invoke(mFilter, chunk, mFilterReadOffset,
                        (long) chunk.length);
                if (n <= 0) break;
                mFilterReadOffset += n;
                mBroadcaster.write(chunk, 0, n);
            }
        }
    }

    @Override
    public void close() {
        stopFilterLocked();
        mBroadcaster.closeAll();
        try { invoke(mTuner, "close"); } catch (Exception ignored) {}
        mCallbackExecutor.shutdownNow();
    }

    // ---------- reflection yardimcilari ----------

    private static Object invoke(Object target, String method) throws Exception {
        return target.getClass().getMethod(method).invoke(target);
    }

    private static Object invoke(Object target, String method, Object arg) throws Exception {
        return invoke(target, method, arg.getClass(), arg);
    }

    private static Object invoke(Object target, String method, Class<?> paramType, Object arg)
            throws Exception {
        return findMethod(target.getClass(), method, new Class<?>[]{paramType})
                .invoke(target, arg);
    }

    private static Object invokeOrThrow(Object target, String method, Class<?>[] paramTypes,
                                        Object... args) throws IOException {
        try {
            Method m = findMethod(target.getClass(), method, paramTypes);
            return m.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw new IOException(method + " cagrisi basarisiz", e.getCause());
        } catch (Exception e) {
            throw new IOException(method + " bulunamadi/cagrilamadi: " + e, e);
        }
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>[] paramTypes)
            throws NoSuchMethodException {
        try {
            return cls.getMethod(name, paramTypes);
        } catch (NoSuchMethodException e) {
            // parametre tipleri arayuzler olabilir (FrontendSettings gibi) - isimle ara
            for (Method m : cls.getMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == paramTypes.length) {
                    return m;
                }
            }
            throw e;
        }
    }

    private static int getStaticInt(String className, String field, int fallback) {
        try {
            return getStaticInt(Class.forName(className), field, fallback);
        } catch (Throwable e) {
            return fallback;
        }
    }

    private static int getStaticInt(Class<?> cls, String field, int fallback) {
        try {
            return cls.getField(field).getInt(null);
        } catch (Throwable e) {
            return fallback;
        }
    }

    @NonNull
    static String transponderKey(long freqHz, @NonNull String pol, int sr) {
        return freqHz + "|" + pol.toUpperCase() + "|" + sr;
    }

    /** Bir kanal aboneligi: kapatinca broadcaster'dan duser, pipe EOF olur. */
    public static final class Subscription implements Closeable {
        public final TsBroadcaster.Subscriber subscriber;
        public final InputStream stream;
        @Nullable public final Channel channel;
        private final TunerBridge mBridge;
        private boolean mClosed;

        Subscription(TsBroadcaster.Subscriber subscriber, @Nullable Channel channel) {
            this(subscriber, channel, null);
        }

        Subscription(TsBroadcaster.Subscriber subscriber, @Nullable Channel channel,
                     TunerBridge bridge) {
            this.subscriber = subscriber;
            this.stream = subscriber.pipe;
            this.channel = channel;
            mBridge = bridge;
        }

        @Override
        public synchronized void close() {
            if (mClosed) return;
            mClosed = true;
            if (mBridge != null) {
                mBridge.mBroadcaster.unsubscribe(subscriber);
            } else {
                subscriber.close();
            }
        }
    }
}
