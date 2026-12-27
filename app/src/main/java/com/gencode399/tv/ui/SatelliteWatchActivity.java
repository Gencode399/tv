package com.gencode399.tv.ui;

import android.app.Activity;
import android.content.ContentUris;
import android.graphics.Color;
import android.media.tv.TvContract;
import android.media.tv.TvView;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.gencode399.tv.data.Channel;
import com.gencode399.tv.data.ChannelStore;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Uydu izleme ekrani: TvView (sistem TIF oturumu) + kanal listesi.
 *
 * <p>Zap gecikmesi burada degil, {@code SatelliteTvInputService} + PreTunePool'da
 * cozulur: TvView.tune() cagrisi ayni TIF session'a gider, servis hazir
 * player'i aninda baglar. Kanal yukari/asagi ve liste secimi ayni yolu kullanir.
 *
 * <p>Bu ekran OwnTV'nin kendi player'indan bagimsizdir; OwnTV arayuzunden
 * "Uydu" girisinden acilir (bkz. MoreScreen SATELLITE).
 */
public class SatelliteWatchActivity extends Activity {

    private final Handler mUi = new Handler(Looper.getMainLooper());
    private final ExecutorService mWorker = Executors.newSingleThreadExecutor();
    private final Runnable mHideBanner = this::hideBanner;

    private void hideBanner() {
        mBanner.setVisibility(View.GONE);
    }

    private ChannelStore mStore;
    private TvView mTvView;
    private ListView mChannelList;
    private TextView mBanner;
    private TextView mEmptyHint;
    private final List<Channel> mChannels = new ArrayList<>();
    private int mCurrentIndex = -1;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mStore = new ChannelStore(this);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        setContentView(root);

        mTvView = new TvView(this);
        mTvView.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        mTvView.setCallback(mTvCallback);
        root.addView(mTvView);

        mBanner = new TextView(this);
        mBanner.setTextColor(Color.WHITE);
        mBanner.setTextSize(22);
        mBanner.setPadding(28, 16, 28, 16);
        mBanner.setBackgroundColor(Color.parseColor("#CC000000"));
        FrameLayout.LayoutParams bannerParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        bannerParams.setMargins(32, 32, 0, 0);
        mBanner.setLayoutParams(bannerParams);
        mBanner.setVisibility(View.GONE);
        root.addView(mBanner);

        mEmptyHint = new TextView(this);
        mEmptyHint.setText("Kanal bulunamadi. Once kurulumdan uyduyu tarayin veya M3U aktarinn.");
        mEmptyHint.setTextColor(Color.WHITE);
        mEmptyHint.setTextSize(20);
        mEmptyHint.setPadding(48, 48, 48, 48);
        mEmptyHint.setVisibility(View.GONE);
        root.addView(mEmptyHint);

        // Sag panel: kanal listesi
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.parseColor("#B3000000"));
        FrameLayout.LayoutParams panelParams = new FrameLayout.LayoutParams(360, -1);
        panelParams.gravity = android.view.Gravity.END;
        panel.setLayoutParams(panelParams);
        TextView panelTitle = new TextView(this);
        panelTitle.setText("Kanallar (OK: ac · CH: gecis)");
        panelTitle.setTextColor(Color.parseColor("#B0BEC5"));
        panelTitle.setTextSize(15);
        panelTitle.setPadding(24, 20, 24, 12);
        panel.addView(panelTitle);
        mChannelList = new ListView(this);
        mChannelList.setDividerHeight(0);
        mChannelList.setOnItemClickListener((parent, view, position, id) -> tuneToIndex(position, true));
        panel.addView(mChannelList);
        root.addView(panel);

        loadChannels();
    }

    private final TvView.TvInputCallback mTvCallback = new TvView.TvInputCallback() {
        @Override
        public void onConnectionFailed(String inputId) {
            showBanner("Tuner baglantisi basarisiz: " + inputId);
        }

        @Override
        public void onDisconnected(String inputId) {
            showBanner("Uydu girdi baglantisi koptu.");
        }

        @Override
        public void onTuned(String inputId, Uri channelUri) {
            onChannelRetuned(inputId, channelUri);
        }

        @Override
        public void onChannelRetuned(String inputId, Uri channelUri) {
            long id = ContentUris.parseId(channelUri);
            for (int i = 0; i < mChannels.size(); i++) {
                if (mChannels.get(i).tvId == id) {
                    mCurrentIndex = i;
                    mChannelList.setItemChecked(i, true);
                    Channel ch = mChannels.get(i);
                    showBanner(ch.displayNumber + " · " + ch.name);
                    break;
                }
            }
        }

        @Override
        public void onVideoAvailable(String inputId) {
            mUi.removeCallbacks(mHideBanner);
            mUi.postDelayed(mHideBanner, 2500);
        }

        @Override
        public void onVideoUnavailable(String inputId, int reason) {
            // reason: 1 tuning, 2 zayif sinyal, 3 buffering... spinner sistem tarafindan gosterilir
        }
    };

    private void loadChannels() {
        mWorker.execute(() -> {
            final List<Channel> channels = mStore.queryAllChannels();
            mUi.post(() -> {
                mChannels.clear();
                mChannels.addAll(channels);
                List<String> labels = new ArrayList<>();
                for (Channel ch : channels) {
                    labels.add(ch.displayNumber + "  " + ch.name);
                }
                mChannelList.setAdapter(new ArrayAdapter<>(this,
                        android.R.layout.simple_list_item_single_choice, labels));
                if (channels.isEmpty()) {
                    mEmptyHint.setVisibility(View.VISIBLE);
                } else {
                    tuneToIndex(0, true);
                }
            });
        });
    }

    private void tuneToIndex(int index, boolean updateListFocus) {
        if (index < 0 || index >= mChannels.size()) return;
        Channel ch = mChannels.get(index);
        mCurrentIndex = index;
        Uri uri = TvContract.Channels.CONTENT_URI;
        Uri channelUri = ContentUris.withAppendedId(uri, ch.tvId);
        mTvView.tune(mStore.getInputId(), channelUri);
        mChannelList.setItemChecked(index, true);
        if (updateListFocus) {
            mChannelList.setSelection(index);
        }
        showBanner(ch.displayNumber + " · " + ch.name);
    }

    private void zap(int delta) {
        if (mChannels.isEmpty()) return;
        int next = mCurrentIndex + delta;
        if (next < 0) next = mChannels.size() - 1;
        if (next >= mChannels.size()) next = 0;
        tuneToIndex(next, true);
    }

    private void showBanner(@NonNull String text) {
        mBanner.setText(text);
        mBanner.setVisibility(View.VISIBLE);
        mUi.removeCallbacks(mHideBanner);
        mUi.postDelayed(mHideBanner, 3000);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            switch (event.getKeyCode()) {
                case KeyEvent.KEYCODE_CHANNEL_UP:
                    zap(-1);
                    return true;
                case KeyEvent.KEYCODE_CHANNEL_DOWN:
                    zap(1);
                    return true;
                default:
                    break;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onDestroy() {
        mUi.removeCallbacks(mHideBanner);
        mWorker.shutdownNow();
        mTvView.reset();
        super.onDestroy();
    }
}
