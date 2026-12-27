package com.gencode399.tv.player;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;

import com.gencode399.tv.data.Channel;
import com.gencode399.tv.data.Prefs;
import com.gencode399.tv.tuner.DvbCoordinator;
import com.gencode399.tv.tuner.TunerBridge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * On-isitma (pre-tune) havuzu - hizli kanal gecisinin kalbi.
 *
 * <p>Model:
 * <ul>
 *   <li>Aktif kanal {@code SatelliteSession}'da oynarken, komsu kanallar
 *       (±1, ayara gore ±2) burada <b>duraklatilmis ama hazir</b> player'lar
 *       olarak tutulur: IPTV'de ilk segmentler tamponlanmis, DVB'de demux
 *       aboneligi acilmis ve TS akisi halka tamponda birikiyor olur.</li>
 *   <li>Zap aninda Session havuzdan hazir player'i alip {@code Surface}'e baglar:
 *       yeni MediaCodec/format kurulumu yok, ilk kare genelde &lt;100 ms.</li>
 *   <li>Eski aktif player atilmaz; ayni transponder/IPTV ise havuza geri konur
 *       (geri zap da hizli olur), kapasite asinca en eski slot birakilir.</li>
 * </ul>
 *
 * <p>Thread sozlesmesi: tum metotlar player thread'inden cagrilir
 * (ExoPlayer yaratimi/isletimi tek thread kuralina uygun). {@link #hasStandby} ve
 * {@link #size} haricinde harita disaridan okunmaz; onlar da synchronized'dir.
 */
public final class PreTunePool {

    private static final String TAG = "PreTunePool";

    /** Session'a ilk-kare / hata bildirimi. */
    public interface Listener {
        void onFirstFrame(@NonNull ExoPlayer player);
        void onPlayerError(@NonNull ExoPlayer player, @NonNull PlaybackException error);
    }

    /** Havuzdaki hazir oyuncu. */
    public static final class Slot {
        @NonNull public final Channel channel;
        @NonNull public final ExoPlayer player;
        @Nullable public final TunerBridge.Subscription dvbSubscription;
        public final long preparedAtUptimeMs;

        Slot(@NonNull Channel channel, @NonNull ExoPlayer player,
             @Nullable TunerBridge.Subscription sub, long preparedAt) {
            this.channel = channel;
            this.player = player;
            this.dvbSubscription = sub;
            this.preparedAtUptimeMs = preparedAt;
        }

        public void release() {
            try { player.setPlayWhenReady(false); } catch (Exception ignored) {}
            try { player.setVideoSurface(null); } catch (Exception ignored) {}
            try { player.release(); } catch (Exception ignored) {}
            if (dvbSubscription != null) {
                try { dvbSubscription.close(); } catch (Exception ignored) {}
            }
        }
    }

    private final Context mContext;
    private final Listener mListener;
    private final Map<Long, Slot> mSlots = new LinkedHashMap<>();
    private final Object mLock = new Object();

    /** DVB kaynagi saglayici (Session'in DvbCoordinator'i; yoksa null). */
    private volatile DvbCoordinator mCoordinator;

    public PreTunePool(@NonNull Context context, @NonNull Listener listener) {
        mContext = context.getApplicationContext();
        mListener = listener;
    }

    public void setCoordinator(@Nullable DvbCoordinator coordinator) {
        mCoordinator = coordinator;
    }

    private int capacity() {
        int window = Prefs.pretuneWindow(mContext);
        return Math.max(2, window * 2 + 2);
    }

    public boolean hasStandby(long channelTvId) {
        synchronized (mLock) {
            return mSlots.containsKey(channelTvId);
        }
    }

    public int size() {
        synchronized (mLock) {
            return mSlots.size();
        }
    }

    /**
     * Komus kanallari arka planda hazirlar. Cagrildigi thread player thread'i
     * olmalidir (player yaratimi orada yapilir); agir ag/tuner isleri burada,
     * player thread'ini bloklamadan (prepare asenkron) yapilir.
     */
    public void preTuneNeighbors(@NonNull List<Channel> neighbors) {
        for (Channel ch : neighbors) {
            if (ch.tvId != 0 && hasStandby(ch.tvId)) continue;
            Slot slot = prepareStandby(ch);
            if (slot != null) {
                putSlot(slot);
            }
        }
        evictOverflow();
    }

    @Nullable
    public Slot prepareStandby(@NonNull Channel channel) {
        TunerBridge.Subscription sub = null;
        try {
            if (channel.isDvb()) {
                DvbCoordinator coordinator = mCoordinator;
                if (channel.tvId == 0 || coordinator == null) return null;
                sub = coordinator.acquireStandby(channel);
                if (sub == null) {
                    // Farkli transponder ve ikinci frontend yok: on-isitilamaz (dokumante sinir).
                    Log.d(TAG, "standby yok (tek tuner/farkli tp) ch=" + channel.displayNumber);
                    return null;
                }
            }
            ExoPlayer player = PlayerFactory.create(mContext, Prefs.lowLatencyMs(mContext));
            attachListener(player);
            player.setMediaSource(PlayerFactory.buildMediaSource(
                    mContext, channel, sub != null ? sub.stream : null));
            player.setPlayWhenReady(false); // hazir ama sessiz: ilk kare zap'ta
            player.prepare();
            Log.i(TAG, "prewarmed ch=" + channel.displayNumber + " (" + channel.name + ")");
            return new Slot(channel, player, sub, android.os.SystemClock.uptimeMillis());
        } catch (Exception e) {
            Log.w(TAG, "standby hazirlanamadi ch=" + channel.displayNumber, e);
            if (sub != null) {
                try { sub.close(); } catch (Exception ignored) {}
            }
            return null;
        }
    }

    /** Havuzdan hazir slotu alir (zap yolu). Yoksa null. */
    @Nullable
    public Slot take(@NonNull Channel channel) {
        synchronized (mLock) {
            Slot slot = mSlots.remove(channel.tvId);
            if (slot != null && !slot.channel.equals(channel)) {
                slot.release();
                return null;
            }
            return slot;
        }
    }

    /**
     * Eski aktif player'i havuza geri koyar (geri zap hizi icin).
     * Player duraklatilir, yuzeyi ayrilir; hazir hali (tamponu, DVB aboneligi) korunur.
     */
    public void recycle(@NonNull ExoPlayer player, @NonNull Channel channel,
                        @Nullable TunerBridge.Subscription sub) {
        try {
            player.setPlayWhenReady(false);
            player.setVideoSurface(null);
        } catch (Exception ignored) {}
        Slot slot = new Slot(channel, player, sub, android.os.SystemClock.uptimeMillis());
        putSlot(slot);
        evictOverflow();
    }

    /** Verilen player'i/modaliteyi tamamen birak (havuz-slotu da olabilir). */
    public void releasePlayer(@Nullable ExoPlayer player,
                              @Nullable TunerBridge.Subscription sub) {
        if (player != null) {
            try { player.setPlayWhenReady(false); } catch (Exception ignored) {}
            try { player.setVideoSurface(null); } catch (Exception ignored) {}
            try { player.release(); } catch (Exception ignored) {}
        }
        if (sub != null) {
            try { sub.close(); } catch (Exception ignored) {}
        }
    }

    public void releaseChannel(long channelTvId) {
        Slot slot;
        synchronized (mLock) {
            slot = mSlots.remove(channelTvId);
        }
        if (slot != null) slot.release();
    }

    /** Tum standby'leri birak (transponder degisiminden sonra abonelikler gecersiz). */
    public void releaseAll() {
        shutdown();
    }

    public void shutdown() {
        List<Slot> copy;
        synchronized (mLock) {
            copy = new ArrayList<>(mSlots.values());
            mSlots.clear();
        }
        for (Slot s : copy) s.release();
    }

    private void putSlot(@NonNull Slot slot) {
        Slot replaced;
        synchronized (mLock) {
            replaced = mSlots.put(slot.channel.tvId, slot);
        }
        if (replaced != null) replaced.release();
    }

    private void evictOverflow() {
        List<Slot> evicted = new ArrayList<>();
        synchronized (mLock) {
            int cap = capacity();
            while (mSlots.size() > cap) {
                // LinkedHashMap ilk giren = en eski hazirlik
                Map.Entry<Long, Slot> eldest = mSlots.entrySet().iterator().next();
                evicted.add(eldest.getValue());
                mSlots.remove(eldest.getKey());
            }
        }
        for (Slot s : evicted) s.release();
    }

    private void attachListener(@NonNull ExoPlayer player) {
        player.addListener(new Player.Listener() {
            @Override
            public void onRenderedFirstFrame() {
                mListener.onFirstFrame(player);
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                mListener.onPlayerError(player, error);
            }
        });
    }

    /** Yeni soguk player (havuz disi) - ayni dinleyici baglanarak yaratilir. */
    @NonNull
    public ExoPlayer createPlayer() {
        ExoPlayer player = PlayerFactory.create(mContext, Prefs.lowLatencyMs(mContext));
        attachListener(player);
        return player;
    }

    static Map<Long, Slot> copyOfSlots(@NonNull Map<Long, Slot> src) {
        return new HashMap<>(src);
    }
}
