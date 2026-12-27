package com.gencode399.tv.tuner;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.gencode399.tv.data.Channel;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Uydu tarama motoru.
 *
 * <p>Her transponder icin: frontend'i kilitle -> tam TS akisini dinle ->
 * PAT/PMT/SDT bolumlerini ayristir -> video/audio PID'li servisleri kanal yap.
 * Transponder basina bekleme: PAT+PMT+SDT dongusu genelde 1-2 sn icinde
 * tamamlanir; kilit gelmezse 7 sn'de sonraki transponder'a gecilir.
 *
 * <p>ADIMLAR AOSP TV uygulamasindaki (packages/apps/TV TunerTvInputService)
 * tarama akisinin aynisidir: Tuner.tune -> SECTION/TS filter -> tablo ayristirma.
 * Burada bolumler TS filterinden (broacaster raw abone) alinir.
 *
 * <p>Bu sinif arka plan thread'inde calistirilir (SetupActivity executor'i).
 */
public final class DvbScanner {

    private static final String TAG = "DvbScanner";
    private static final long PER_TRANSPONDER_TIMEOUT_MS = 7000;
    private static final long MIN_LISTEN_MS = 2500;

    public interface Listener {
        void onProgress(@NonNull String message, int done, int total);
        void onDone(@NonNull List<Channel> channels);
        void onError(@NonNull String message);
    }

    private volatile boolean mCancelled;

    public void cancel() {
        mCancelled = true;
    }

    public void scan(@NonNull Context context, @Nullable String sessionId,
                     @NonNull List<DvbTransponder> transponders,
                     @NonNull Listener listener) {
        List<Channel> found = new ArrayList<>();
        TunerBridge bridge = null;
        try {
            bridge = new TunerBridge(context, sessionId);
            if (bridge.getFrontendIds().isEmpty()) {
                listener.onError("Cihazda DVB frontend (tuner) bulunamadi. "
                        + "Uydu tarama icin DVB-S/S2 tuner'li cihaz + platform imzasi gerekir; "
                        + "IPTV kanallari kullanabilirsiniz.");
                return;
            }
            int total = transponders.size();
            for (int i = 0; i < total && !mCancelled; i++) {
                DvbTransponder tp = transponders.get(i);
                listener.onProgress("Taraniyor: " + tp
                        + " (" + (i + 1) + "/" + total + ")", i, total);
                List<Channel> fromTp = scanTransponder(bridge, tp);
                found.addAll(fromTp);
                Log.i(TAG, "tp " + tp + " -> " + fromTp.size() + " kanal");
            }
            listener.onDone(found);
        } catch (IllegalStateException e) {
            listener.onError("Tuner baslatilamadi: " + e.getMessage()
                    + " (platform imzasi / priv-app kurulumu gerekli olabilir)");
        } catch (Exception e) {
            listener.onError("Tarama hatasi: " + e.getMessage());
        } finally {
            if (bridge != null) {
                try { bridge.close(); } catch (Exception ignored) {}
            }
        }
    }

    @NonNull
    private List<Channel> scanTransponder(@NonNull TunerBridge bridge,
                                          @NonNull DvbTransponder tp) {
        List<Channel> out = new ArrayList<>();
        TsSectionParser parser = new TsSectionParser();
        TunerBridge.Subscription sub = null;
        try {
            sub = bridge.openRawStream(tp);
            InputStream in = sub.stream;
            byte[] buffer = new byte[64 * 1024];
            long start = System.currentTimeMillis();
            while (!mCancelled && System.currentTimeMillis() - start < PER_TRANSPONDER_TIMEOUT_MS) {
                if (in.available() > 0) {
                    int n = in.read(buffer);
                    if (n < 0) break;
                    if (n > 0) parser.feed(buffer, 0, n);
                } else {
                    // Kilit yoksa TS akmaz; CPU yakmamak icin kisa uyku
                    Thread.sleep(10);
                }
                long elapsed = System.currentTimeMillis() - start;
                if (elapsed >= MIN_LISTEN_MS && hasEnoughServices(parser)) {
                    break;
                }
            }
        } catch (IOException e) {
            Log.w(TAG, "transponder taranamadi " + tp + ": " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (sub != null) {
                try { sub.close(); } catch (Exception ignored) {}
            }
        }

        for (TsSectionParser.DiscoveredService svc : parser.getServices()) {
            if (!svc.hasVideoOrAudio()) continue;
            Channel ch = new Channel();
            ch.kind = Channel.KIND_DVB;
            ch.type = "S2".equals(tp.standard) ? Channel.TYPE_DVB_S2 : Channel.TYPE_DVB_S;
            ch.name = svc.name != null && !svc.name.isEmpty()
                    ? svc.name : ("Servis " + svc.serviceId);
            ch.displayName = ch.name;
            ch.frequencyHz = tp.frequencyHz;
            ch.symbolRate = tp.symbolRate;
            ch.polarization = tp.polarization;
            ch.modulation = tp.modulation;
            ch.standard = tp.standard;
            ch.transportStreamId = svc.transportStreamId != 0
                    ? svc.transportStreamId : parser.getTransportStreamId();
            ch.originalNetworkId = svc.originalNetworkId != 0
                    ? svc.originalNetworkId : parser.getOriginalNetworkId();
            ch.serviceId = svc.serviceId;
            ch.pmtPid = svc.pmtPid;
            ch.pcrPid = svc.pcrPid;
            ch.videoPid = svc.videoPid;
            ch.audioPid = svc.audioPid;
            out.add(ch);
        }
        return out;
    }

    private static boolean hasEnoughServices(@NonNull TsSectionParser parser) {
        int withPids = 0;
        int withNames = 0;
        for (TsSectionParser.DiscoveredService s : parser.getServices()) {
            if (s.hasVideoOrAudio()) withPids++;
            if (!s.name.isEmpty()) withNames++;
        }
        return withPids > 0 && withNames > 0;
    }
}
