package com.gencode399.tv.tuner;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.gencode399.tv.player.TunerPipeInputStream;

import java.io.Closeable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * Tam TS akisini (bir transponder'in tum paketleri) abonelere fan-out eder.
 *
 * <p>Her abone (aktif kanal + ayni transponder'daki on-isitilmis komsular)
 * kendi PID filtresiyle yalniz kendi servisinin paketlerini alir:
 * PAT(0) + PMT + video + audio PID'leri. Boylece ayni transponder'daki
 * kanallara zap, frontend yeniden kilitlenmeden, demux filtresine dokunmadan
 * <i>salise mertebesinde</i> olur - asil hiz kazanci buradadir.
 *
 * <p>Girdi: Tuner TS filter callback'inden gelen ham byte bloklari (sinirlar
 * paketle hizali olmayabilir). 188 baytlik paketler yeniden hizalanir.
 */
public final class TsBroadcaster {

    private static final int TS_PACKET_SIZE = 188;
    private static final int SYNC_BYTE = 0x47;

    private final List<Subscriber> mSubscribers = new ArrayList<>();
    private byte[] mLeftover = new byte[0];

    /** Tuner callback blogu. Paket sinirlari korunarak abonelere dagitilir. */
    public synchronized void write(@NonNull byte[] data, int offset, int length) {
        if (length <= 0) return;
        byte[] joined = new byte[mLeftover.length + length];
        System.arraycopy(mLeftover, 0, joined, 0, mLeftover.length);
        System.arraycopy(data, offset, joined, mLeftover.length, length);

        int pos = resync(joined);
        int remaining = joined.length - pos;
        int fullPacketsEnd = pos + (remaining / TS_PACKET_SIZE) * TS_PACKET_SIZE;

        for (int p = pos; p < fullPacketsEnd; p += TS_PACKET_SIZE) {
            int pid = ((joined[p + 1] & 0x1F) << 8) | (joined[p + 2] & 0xFF);
            for (Subscriber s : mSubscribers) {
                if (s.accepts(pid)) {
                    s.pipe.write(joined, p, TS_PACKET_SIZE);
                }
            }
        }
        int leftoverLen = joined.length - fullPacketsEnd;
        mLeftover = new byte[leftoverLen];
        if (leftoverLen > 0) {
            System.arraycopy(joined, fullPacketsEnd, mLeftover, 0, leftoverLen);
        }
    }

    /**
     * 0x47 senkron baytini bulur. Yanlis hizada baslayan blokta onceki paketin
     * devami olabilir; senkronu dogrulamak icin sonraki paket basini da kontrol eder.
     */
    private static int resync(@NonNull byte[] data) {
        if (data.length < TS_PACKET_SIZE * 2) {
            return (data.length > 0 && (data[0] & 0xFF) == SYNC_BYTE) ? 0 : 0;
        }
        if ((data[0] & 0xFF) == SYNC_BYTE
                && (data[TS_PACKET_SIZE] & 0xFF) == SYNC_BYTE) {
            return 0;
        }
        for (int i = 0; i + TS_PACKET_SIZE < data.length; i++) {
            if ((data[i] & 0xFF) == SYNC_BYTE
                    && (data[i + TS_PACKET_SIZE] & 0xFF) == SYNC_BYTE) {
                return i;
            }
        }
        return 0;
    }

    /**
     * Yeni abone. {@code pids == null} ise tum paketleri alir (tarama/aci modu).
     * PAT(0) her aboneye her zaman gonderilir (ExoPlayer TsExtractor PMT bulmali).
     */
    @NonNull
    public synchronized Subscriber subscribe(@Nullable Set<Integer> pids) {
        Subscriber s = new Subscriber(pids);
        mSubscribers.add(s);
        return s;
    }

    public synchronized void unsubscribe(@NonNull Subscriber s) {
        mSubscribers.remove(s);
        s.pipe.close();
    }

    public synchronized int subscriberCount() {
        return mSubscribers.size();
    }

    /** Transponder degisince cagrilir: tum aboneler kapatilir (yeni abonelik acilir). */
    public synchronized void closeAll() {
        Iterator<Subscriber> it = mSubscribers.iterator();
        while (it.hasNext()) {
            Subscriber s = it.next();
            s.pipe.close();
            it.remove();
        }
        mLeftover = new byte[0];
    }

    /** Tek abone: PID filtreli okuma hatti. */
    public static final class Subscriber implements Closeable {
        public final TunerPipeInputStream pipe = new TunerPipeInputStream();
        private final Set<Integer> mPids;

        Subscriber(@Nullable Set<Integer> pids) {
            if (pids == null) {
                mPids = null;
            } else {
                mPids = new HashSet<>(pids);
                mPids.add(0);      // PAT
                mPids.add(0x11);   // SDT (bilgi amacli, extractor ignore eder)
                mPids.add(0x10);   // NIT
            }
        }

        boolean accepts(int pid) {
            return mPids == null || mPids.contains(pid);
        }

        @Override
        public void close() {
            pipe.close();
        }
    }
}
