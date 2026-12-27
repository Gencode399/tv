package com.gencode399.tv;

import android.content.ComponentName;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.media.tv.TvContract;
import android.media.tv.TvInputManager;
import android.media.tv.TvInputService;
import android.media.tv.TvTrackInfo;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.exoplayer.ExoPlayer;

import com.gencode399.tv.data.Channel;
import com.gencode399.tv.data.ChannelStore;
import com.gencode399.tv.data.Prefs;
import com.gencode399.tv.player.PlayerFactory;
import com.gencode399.tv.player.PreTunePool;
import com.gencode399.tv.player.ZapLatencyTracker;
import com.gencode399.tv.tuner.DvbCoordinator;
import com.gencode399.tv.tuner.TunerBridge;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Uydu/IPTV TvInputService (TIF).
 *
 * <p>Sistem TvInputManagerService'i bu servise baglanir; Google LiveChannels /
 * Android TV Home ve kendi SatelliteWatchActivity'miz TvView ile buradan kanallari acar.
 * Session'in tum player isleri ayri {@code HandlerThread} ("satellite-player") uzerinde
 * calisir: arayuz/zap karari binder thread'inden gelir, decode/render arka planda olur.
 *
 * <p>Hizli zap stratejisi:
 * <ol>
 *   <li>onTune aninda havuzda hazir slot var mi bakilir (tracker loglar).</li>
 *   <li>Warm: hazir player dogrudan Surface'e baglanir.</li>
 *   <li>Cold: tek aktif player yeniden kullanilir (codec yeniden kurulumu yok).</li>
 *   <li>Tune sonrasi komsular arka planda on-isitilir (PreTunePool).</li>
 * </ol>
 */
public class SatelliteTvInputService extends TvInputService {

    private static final String TAG = "SatelliteTvInput";

    private HandlerThread mPlayerThread;
    private Handler mPlayerHandler;

    @Override
    public void onCreate() {
        super.onCreate();
        mPlayerThread = new HandlerThread("satellite-player");
        mPlayerThread.start();
        mPlayerHandler = new Handler(mPlayerThread.getLooper());
        Log.i(TAG, "service olustu");
    }

    @Override
    public void onDestroy() {
        if (mPlayerThread != null) {
            mPlayerThread.quitSafely();
        }
        super.onDestroy();
    }

    @NonNull
    public static ComponentName componentName(@NonNull Context context) {
        return new ComponentName(context, SatelliteTvInputService.class);
    }

    @Override
    public Session onCreateSession(String inputId) {
        return new SatelliteSession(this, inputId, mPlayerHandler);
    }

    private final class SatelliteSession extends TvInputService.Session
            implements PreTunePool.Listener {

        private final Context mContext;
        private final String mInputId;
        private final Handler mHandler;
        private final ChannelStore mStore;
        private final ZapLatencyTracker mZapTracker;
        private final PreTunePool mPool;
        private final ExecutorService mPretuneExecutor =
                Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "pretune-query");
                    t.setDaemon(true);
                    return t;
                });

        private DvbCoordinator mCoordinator; // player thread'inde lazy acilir
        private ExoPlayer mActivePlayer;
        private TunerBridge.Subscription mActiveSubscription;
        private Channel mCurrentChannel;
        private volatile Surface mSurface;
        private boolean mReleased;

        SatelliteSession(@NonNull Context context, @NonNull String inputId,
                         @NonNull Handler playerHandler) {
            super(context, inputId);
            mContext = context.getApplicationContext();
            mInputId = inputId;
            mHandler = playerHandler;
            mStore = new ChannelStore(context);
            mZapTracker = new ZapLatencyTracker(context);
            mPool = new PreTunePool(context, this);
        }

        // ---------- Binder thread'i (hizli, sadece karar + post) ----------

        @Override
        public boolean onTune(final Uri channelUri) {
            long channelId = ContentUris.parseId(channelUri);
            final Channel channel = mStore.getChannelByTvId(channelId);
            if (channel == null) {
                Log.w(TAG, "onTune: kanal bulunamadi id=" + channelId);
                return false;
            }
            boolean prewarmed = mPool.hasStandby(channelId);
            mZapTracker.onTuneStart(channelId, prewarmed);
            mHandler.post(() -> tuneOnPlayerThread(channel));
            return true;
        }

        @Override
        public boolean onSetSurface(final Surface surface) {
            mSurface = surface;
            mHandler.post(() -> {
                if (mActivePlayer != null && surface != null) {
                    try {
                        mActivePlayer.setVideoSurface(surface);
                    } catch (Exception e) {
                        Log.w(TAG, "setVideoSurface basarisiz", e);
                    }
                }
            });
            return true;
        }

        @Override
        public void onSetStreamVolume(final float volume) {
            mHandler.post(() -> {
                if (mActivePlayer != null) {
                    mActivePlayer.setVolume(volume);
                }
            });
        }

        @Override
        public void onSetCaptionEnabled(boolean enabled) {
            // Altyazi tercihi track seciminde (onSelectTrack) uygulanir; burada saklanir.
            Log.d(TAG, "caption enabled=" + enabled);
        }

        @Override
        public boolean onSelectTrack(final int type, final String trackId) {
            mHandler.post(() -> selectTrack(type, trackId));
            return true;
        }

        @Override
        public boolean onUnselectTrack(final int type, final String trackId) {
            mHandler.post(() -> {
                if (mActivePlayer == null) return;
                int media3Type = tvTypeToMedia3(type);
                if (media3Type < 0) return;
                TrackSelectionParameters params = mActivePlayer.getTrackSelectionParameters()
                        .buildUpon()
                        .clearOverridesOfType(media3Type)
                        .build();
                mActivePlayer.setTrackSelectionParameters(params);
            });
            return true;
        }

        @Override
        public void onRelease() {
            mReleased = true;
            mHandler.post(() -> {
                mPool.shutdown();
                releaseActivePlayer();
                if (mCoordinator != null) {
                    mCoordinator.close();
                    mCoordinator = null;
                }
                mPretuneExecutor.shutdownNow();
            });
        }

        // ---------- Player thread'i ----------

        private void tuneOnPlayerThread(@NonNull Channel channel) {
            if (mReleased) return;
            notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING);
            long zapStart = SystemClock.uptimeMillis();

            ExoPlayer previousPlayer = mActivePlayer;
            TunerBridge.Subscription previousSub = mActiveSubscription;
            Channel previousChannel = mCurrentChannel;

            // --- SICAK YOL: havuzda hazir oyuncu ---
            PreTunePool.Slot warm = mPool.take(channel);
            if (warm != null) {
                if (channel.isDvb() && mCoordinator != null) {
                    mCoordinator.promoteStandbyIfTunedTo(channel);
                }
                mActivePlayer = warm.player;
                mActiveSubscription = warm.dvbSubscription;
                applySurfaceAndPlay(mActivePlayer, channel, warm.preparedAtUptimeMs);
                retirePrevious(previousPlayer, previousSub, previousChannel, channel);
                mCurrentChannel = channel;
                Log.i(TAG, "warm zap " + (SystemClock.uptimeMillis() - zapStart)
                        + "ms ch=" + channel.displayNumber);
                schedulePretune(channel);
                return;
            }

            // --- SOGUK YOL: aktif player'i yeniden kullan (yeni codec kurulumu yok) ---
            try {
                TunerBridge.Subscription newSub = null;
                if (channel.isDvb()) {
                    DvbCoordinator coordinator = ensureCoordinator();
                    if (coordinator == null) {
                        notifyVideoUnavailable(
                                TvInputManager.VIDEO_UNAVAILABLE_REASON_NOT_CONNECTED);
                        return;
                    }
                    newSub = coordinator.acquireActive(channel);
                    // Transponder degistiyse eski standby abonelikleri kapandi: havuzu bosalt
                    mPool.releaseAll();
                }
                if (mActivePlayer == null) {
                    mActivePlayer = mPool.createPlayer();
                }
                if (previousSub != null && !channel.isDvb()) {
                    try { previousSub.close(); } catch (Exception ignored) {}
                    previousSub = null;
                }
                if (previousSub != null && channel.isDvb()) {
                    // ayni bridge: eski aboneligi birak (yeni abone altinda)
                    try { previousSub.close(); } catch (Exception ignored) {}
                }
                mActiveSubscription = newSub;
                mActivePlayer.setMediaSource(PlayerFactory.buildMediaSource(
                        mContext, channel, newSub != null ? newSub.stream : null));
                mActivePlayer.prepare();
                if (mSurface != null) {
                    mActivePlayer.setVideoSurface(mSurface);
                }
                mActivePlayer.setPlayWhenReady(true);
                mCurrentChannel = channel;
                Log.i(TAG, "cold zap baslatildi ch=" + channel.displayNumber);
                schedulePretune(channel);
            } catch (Exception e) {
                Log.e(TAG, "tune basarisiz ch=" + channel.displayNumber, e);
                notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_UNKNOWN);
            }
        }

        private void applySurfaceAndPlay(@NonNull ExoPlayer player, @NonNull Channel channel,
                                         long preparedAtUptimeMs) {
            if (mSurface != null) {
                player.setVideoSurface(mSurface);
            }
            // Uzun beklemis standby: canli kenara hizla (IPTV'de gecikmeyi onler)
            long ageMs = SystemClock.uptimeMillis() - preparedAtUptimeMs;
            if (!channel.isDvb() && ageMs > 3000) {
                try {
                    player.seekToDefaultPosition();
                } catch (Exception ignored) {}
            }
            player.setPlayWhenReady(true);
        }

        /** Onceki aktif player: havuza geri konabilirse koy, degilse birak. */
        private void retirePrevious(@Nullable ExoPlayer previousPlayer,
                                    @Nullable TunerBridge.Subscription previousSub,
                                    @Nullable Channel previousChannel,
                                    @NonNull Channel newChannel) {
            if (previousPlayer == null || previousChannel == null) {
                if (previousSub != null) {
                    try { previousSub.close(); } catch (Exception ignored) {}
                }
                return;
            }
            boolean reusable = !previousChannel.isDvb() && !newChannel.isDvb();
            if (previousChannel.isDvb() && newChannel.isDvb()
                    && previousChannel.sameTransponder(newChannel)) {
                reusable = true;
            }
            if (previousChannel.isDvb() && newChannel.isDvb() && !reusable
                    && mCoordinator != null) {
                // Standby bridge'den sicak gecis olduysa eski bridge standby'da kalir:
                // eski player'in aboneligi hala canli olabilir.
                reusable = true;
            }
            if (reusable) {
                mPool.recycle(previousPlayer, previousChannel, previousSub);
            } else {
                mPool.releasePlayer(previousPlayer, previousSub);
            }
        }

        @Nullable
        private DvbCoordinator ensureCoordinator() {
            if (mCoordinator == null) {
                try {
                    mCoordinator = new DvbCoordinator(mContext, mInputId);
                    mPool.setCoordinator(mCoordinator);
                } catch (IllegalStateException e) {
                    Log.w(TAG, "DvbCoordinator acilamadi: " + e.getMessage());
                    return null;
                }
            }
            return mCoordinator;
        }

        private void schedulePretune(@NonNull final Channel current) {
            final int window = Prefs.pretuneWindow(mContext);
            if (window <= 0) return;
            mPretuneExecutor.execute(() -> {
                final List<Channel> neighbors = mStore.neighborsOf(current, window);
                if (neighbors.isEmpty()) return;
                // Ilk kare render olduktan sonra basla (decode ile yarisma)
                mHandler.postDelayed(() -> {
                    if (!mReleased) {
                        mPool.preTuneNeighbors(neighbors);
                    }
                }, 250);
            });
        }

        private void releaseActivePlayer() {
            if (mActivePlayer != null) {
                mPool.releasePlayer(mActivePlayer, mActiveSubscription);
                mActivePlayer = null;
                mActiveSubscription = null;
            }
        }

        // ---------- Track secimi ----------

        private void selectTrack(int type, @Nullable String trackId) {
            if (mActivePlayer == null || trackId == null) return;
            int dash = trackId.lastIndexOf('-');
            int index = -1;
            try {
                index = Integer.parseInt(dash > 0 ? trackId.substring(dash + 1) : trackId);
            } catch (NumberFormatException ignored) {}
            if (index < 0) return;

            Tracks tracks = mActivePlayer.getCurrentTracks();
            int seen = -1;
            for (int g = 0; g < tracks.getGroups().size(); g++) {
                Tracks.Group group = tracks.getGroups().get(g);
                if (group.length == 0) continue;
                int mediaType = group.getType();
                if (mediaType != tvTypeToMedia3(type)) continue;
                seen++;
                if (seen == index && group.length > 0) {
                    TrackSelectionOverride override = new TrackSelectionOverride(
                            group.mediaTrackGroup, 0);
                    TrackSelectionParameters params = mActivePlayer
                            .getTrackSelectionParameters().buildUpon()
                            .clearOverridesOfType(mediaType)
                            .addOverride(override)
                            .build();
                    mActivePlayer.setTrackSelectionParameters(params);
                    notifyTrackSelected(type, trackId);
                    return;
                }
            }
        }

        private static int tvTypeToMedia3(int tvType) {
            switch (tvType) {
                case TvTrackInfo.TYPE_VIDEO: return C.TRACK_TYPE_VIDEO;
                case TvTrackInfo.TYPE_AUDIO: return C.TRACK_TYPE_AUDIO;
                case TvTrackInfo.TYPE_SUBTITLE:
                case TvTrackInfo.TYPE_TEXT: return C.TRACK_TYPE_TEXT;
                default: return -1;
            }
        }

        // ---------- PreTunePool.Listener ----------

        @Override
        public void onFirstFrame(@NonNull ExoPlayer player) {
            if (mReleased) return;
            if (player == mActivePlayer) {
                mZapTracker.onFirstFrame();
                notifyVideoAvailable();
            }
        }

        @Override
        public void onPlayerError(@NonNull ExoPlayer player,
                                  @NonNull PlaybackException error) {
            Log.w(TAG, "player error: " + error.getMessage());
            if (player == mActivePlayer && !mReleased) {
                notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_UNKNOWN);
            }
        }
    }

    /** REF derleme icin import351: Intent kullanimi (SetupActivity kisayolu). */
    static Intent setupIntent(@NonNull Context context) {
        Intent i = new Intent();
        i.setComponent(new ComponentName(context,
                "com.gencode399.tv.ui.SatelliteSetupActivity"));
        return i;
    }
}
