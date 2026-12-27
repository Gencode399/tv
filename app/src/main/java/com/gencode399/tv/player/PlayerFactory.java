package com.gencode399.tv.player;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.MediaItem;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;

import com.gencode399.tv.data.Channel;

import java.io.InputStream;

/**
 * ExoPlayer kurulumu (dusuk gecikme ayarlariyla).
 *
 * <p>AOSP TV uygulamasi (packages/apps/TV) da ExoPlayer + TsExtractor kullanir;
 * burada LoadControl bilerek kucuk tutulur: buffer buyuk olursa kanal gecisi
 * yavas hisseder, kucuk olursa kesilme olur. {@code lowLatencyMs} Prefs'ten gelir.
 * Canli yayinlarda ilk kare hizi, buffer boyutundan daha onemlidir.
 */
public final class PlayerFactory {

    private PlayerFactory() {
    }

    @NonNull
    public static ExoPlayer create(@NonNull Context context, int lowLatencyMs) {
        int minBufferMs = Math.max(300, lowLatencyMs);
        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(minBufferMs, 15_000, minBufferMs / 2, minBufferMs)
                .setTargetBufferBytes(16 * 1024 * 1024)
                .build();
        DefaultTrackSelector trackSelector = new DefaultTrackSelector(context);
        return new ExoPlayer.Builder(context.getApplicationContext())
                .setLoadControl(loadControl)
                .setTrackSelector(trackSelector)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(
                        new DefaultDataSource.Factory(context)))
                .setHandleAudioBecomingNoisy(true)
                .build();
    }

    /**
     * Kanal icin MediaSource kurar.
     * DVB: pipe akisi (manuel TsExtractor secimi icin ProgressiveMediaSource + .ts URI'si).
     * IPTV: DefaultMediaSourceFactory (HLS/RTSP/progressive otomatik).
     */
    @NonNull
    public static MediaSource buildMediaSource(@NonNull Context context,
                                               @NonNull Channel channel,
                                               @Nullable InputStream dvbStream) {
        if (channel.isDvb() && dvbStream != null) {
            // Varsayilan extractor fabrikasi URI uzantisina (.ts) gore TsExtractor secer.
            ProgressiveMediaSource.Factory factory = new ProgressiveMediaSource.Factory(
                    new PipeDataSource.Factory(dvbStream));
            String uri = "dvbts://live/" + channel.serviceId + ".ts";
            return factory.createMediaSource(MediaItem.fromUri(uri));
        }
        String url = channel.url;
        if (url == null || url.isEmpty()) {
            url = "about:blank";
        }
        return new DefaultMediaSourceFactory(new DefaultDataSource.Factory(context))
                .createMediaSource(MediaItem.fromUri(url));
    }
}
