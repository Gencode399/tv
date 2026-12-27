package com.gencode399.tv.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.gencode399.tv.data.Channel;
import com.gencode399.tv.data.ChannelLoader;
import com.gencode399.tv.data.ChannelStore;
import com.gencode399.tv.data.EpgSyncJobService;
import com.gencode399.tv.data.M3uParser;
import com.gencode399.tv.data.Prefs;
import com.gencode399.tv.player.ZapLatencyTracker;
import com.gencode399.tv.tuner.DvbScanner;
import com.gencode399.tv.tuner.DvbTransponder;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Uydu kurulum + kanal yonetim ekrani (internetsiz calisir):
 * <ul>
 *   <li><b>Uydu Tara:</b> secili uydu transponder'larini DVB tuner ile tarar (DvbScanner),</li>
 *   <li><b>Sirala/Tasi:</b> isim/numara kiriterlerine gore siralar; secili kanali yukari/asagi tasir
 *       ve TvProvider'daki gorunum numarasini gunceller,</li>
 *   <li><b>M3U:</b> yerel dosyadan (SAF) playlist aktarir - internet gerektirmez,</li>
 *   <li><b>Demo:</b> test kanallarini kurar.</li>
 * </ul>
 * Arayuz programatik kurulur (OwnTV'nin kendi layout/resources'ina dokunmaz).
 */
public class SatelliteSetupActivity extends Activity {

    private static final int REQUEST_M3U = 42;

    private static final String[] SATELLITE_KEYS = {"turksat42", "hotbird13", "astra19", "eutelsat7"};
    private static final String[] SATELLITE_LABELS = {
            "Turksat 42E", "Hotbird 13E", "Astra 19.2E", "Eutelsat 7E"};

    private final Handler mUi = new Handler(Looper.getMainLooper());
    private final ExecutorService mWorker = Executors.newSingleThreadExecutor();

    private ChannelStore mStore;
    private TextView mStatus;
    private TextView mZapStat;
    private ListView mChannelList;
    private Spinner mSatelliteSpinner;
    private ArrayAdapter<String> mAdapter;
    private final List<Channel> mChannels = new ArrayList<>();
    private int mSelectedIndex = -1;
    private DvbScanner mScanner;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mStore = new ChannelStore(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#FF10151B"));
        root.setPadding(48, 32, 48, 32);
        setContentView(root);

        TextView title = text("Uydu Kurulum ve Kanal Sirala", 30, Color.WHITE);
        root.addView(title);
        mStatus = text("Hazir - internetsiz calisir (uydu tarama + yerel M3U).", 16, Color.parseColor("#B0BEC5"));
        root.addView(mStatus);

        // Uydu secici
        LinearLayout satRow = horizontalRow();
        satRow.addView(text("Uydu:  ", 18, Color.WHITE));
        mSatelliteSpinner = new Spinner(this);
        ArrayAdapter<String> satAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_dropdown_item,
                java.util.Arrays.asList(SATELLITE_LABELS));
        mSatelliteSpinner.setAdapter(satAdapter);
        String current = Prefs.satellite(this);
        for (int i = 0; i < SATELLITE_KEYS.length; i++) {
            if (SATELLITE_KEYS[i].equals(current)) mSatelliteSpinner.setSelection(i);
        }
        mSatelliteSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                Prefs.setSatellite(SatelliteSetupActivity.this, SATELLITE_KEYS[pos]);
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) {}
        });
        satRow.addView(mSatelliteSpinner);
        root.addView(satRow);

        // Islem dugmeleri
        LinearLayout actions = horizontalRow();
        actions.addView(button("Uyduyu Tara (DVB-S/S2)", v -> startScan()));
        actions.addView(button("Demo Kanallar", v -> installDemo()));
        actions.addView(button("M3U Dosyasi (yerel)", v -> pickM3u()));
        actions.addView(button("EPG Zamanla", v -> {
            EpgSyncJobService.schedulePeriodic(this);
            setStatus("EPG periyodik senkron zamanlandi (URL tanimliysa calisir).");
        }));
        root.addView(actions);

        // Siralama dugmeleri
        LinearLayout sortRow = horizontalRow();
        sortRow.addView(button("Isime Gore Sirala", v -> sortAndPersist(new Comparator<Channel>() {
            @Override public int compare(Channel a, Channel b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        })));
        sortRow.addView(button("Numaraya Gore Sirala", v -> sortAndPersist(new Comparator<Channel>() {
            @Override public int compare(Channel a, Channel b) {
                return ChannelStoreSort.compareByNumber(a, b);
            }
        })));
        sortRow.addView(button("Seciliyi Yukari Tasi", v -> moveSelected(-1)));
        sortRow.addView(button("Seciliyi Asagi Tasi", v -> moveSelected(1)));
        root.addView(sortRow);

        mChannelList = new ListView(this);
        mChannelList.setChoiceMode(ListView.CHOICE_MODE_SINGLE);
        mChannelList.setBackgroundColor(Color.parseColor("#FF1A2230"));
        mAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_list_item_single_choice, new ArrayList<String>());
        mChannelList.setAdapter(mAdapter);
        mChannelList.setOnItemClickListener((parent, view, position, id) -> {
            mSelectedIndex = position;
            toast("Secili: " + mChannels.get(position).name);
        });
        LinearLayout.LayoutParams listParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        listParams.topMargin = 16;
        mChannelList.setLayoutParams(listParams);
        root.addView(mChannelList);

        mZapStat = text("", 13, Color.parseColor("#78909C"));
        root.addView(mZapStat);

        refreshChannels();
        updateZapStat();
    }

    // ---------- Uydu tarama ----------

    private void startScan() {
        final String satelliteKey = SATELLITE_KEYS[mSatelliteSpinner.getSelectedItemPosition()];
        setStatus("Tarama hazirlaniyor...");
        mWorker.execute(() -> {
            List<DvbTransponder> transponders =
                    DvbTransponder.loadFromAssets(this, satelliteKey);
            if (transponders.isEmpty()) {
                postStatus("Transponder listesi bos (assets/transponders.json).");
                return;
            }
            mScanner = new DvbScanner();
            mScanner.scan(this, "setup-scan", transponders, new DvbScanner.Listener() {
                @Override
                public void onProgress(@NonNull String message, int done, int total) {
                    postStatus(message);
                }

                @Override
                public void onDone(@NonNull List<Channel> channels) {
                    if (channels.isEmpty()) {
                        postStatus("Tarama bitti: kilitlenen transponder/kanal bulunamadi. "
                                + "Canagin/LNB'nin dogru uyduda oldugunu ve tuner erisiminin "
                                + "oldugunu kontrol edin.");
                        return;
                    }
                    int start = nextDisplayNumber();
                    for (int i = 0; i < channels.size(); i++) {
                        channels.get(i).displayNumber = String.valueOf(start + i);
                    }
                    int written = mStore.syncChannels(channels);
                    postStatus("Tarama tamam: " + written + " kanal TvProvider'a yazildi.");
                    refreshChannels();
                }

                @Override
                public void onError(@NonNull String message) {
                    postStatus(message);
                }
            });
        });
    }

    // ---------- Demo / M3U ----------

    private void installDemo() {
        mWorker.execute(() -> {
            int n = ChannelLoader.installDemoChannels(this);
            postStatus("Demo kanallar kuruldu: " + n + " (internet gerekir; uydu kanallari internetsizdir).");
            refreshChannels();
        });
    }

    private void pickM3u() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQUEST_M3U);
        } catch (Exception e) {
            toast("Dosya secici acilamadi: " + e.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_M3U || resultCode != RESULT_OK || data == null
                || data.getData() == null) {
            return;
        }
        final Uri uri = data.getData();
        setStatus("M3U okunuyor...");
        mWorker.execute(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IllegalStateException("Dosya acilamadi");
                List<Channel> channels = M3uParser.parse(in, nextDisplayNumber());
                int written = mStore.syncChannels(channels);
                postStatus("M3U aktarildi: " + written + " kanal.");
                refreshChannels();
            } catch (Exception e) {
                postStatus("M3U bulunamadi/okunamadi: " + e.getMessage());
            }
        });
    }

    // ---------- Siralama / tasima ----------

    private void sortAndPersist(@NonNull Comparator<Channel> comparator) {
        if (mChannels.isEmpty()) {
            toast("Once kanal ekleyin (uydu tarama veya M3U).");
            return;
        }
        Collections.sort(mChannels, comparator);
        persistOrder("Siralandi.");
    }

    private void moveSelected(int delta) {
        int sel = mChannelList.getCheckedItemPosition();
        if (sel < 0) sel = mSelectedIndex;
        if (sel < 0 || sel >= mChannels.size()) {
            toast("Once listeden bir kanal secin.");
            return;
        }
        int target = sel + delta;
        if (target < 0 || target >= mChannels.size()) return;
        Channel ch = mChannels.remove(sel);
        mChannels.add(target, ch);
        persistOrder(null);
        mChannelList.setItemChecked(target, true);
        mSelectedIndex = target;
    }

    /** Guncel liste sirasi = yeni kanal numaralari (1..N); TvProvider'a yazar. */
    private void persistOrder(@Nullable String message) {
        for (int i = 0; i < mChannels.size(); i++) {
            mChannels.get(i).displayNumber = String.valueOf(i + 1);
        }
        final List<Channel> copy = new ArrayList<>(mChannels);
        mWorker.execute(() -> {
            // sadece guncelleme: her kanal ayni (tsId/svcId|url) ile matchlenir
            mStore.syncChannels(copy);
            refreshChannels();
            if (message != null) postStatus(message + " Yeni numaralar kanallara islendi.");
        });
    }

    // ---------- Liste / durum ----------

    private void refreshChannels() {
        mWorker.execute(() -> {
            final List<Channel> channels = mStore.queryAllChannels();
            mUi.post(() -> {
                mChannels.clear();
                mChannels.addAll(channels);
                List<String> labels = new ArrayList<>();
                for (Channel ch : channels) {
                    labels.add(ch.displayNumber + " - " + ch.name
                            + (ch.isDvb() ? "  [DVB " + (ch.frequencyHz / 1000000) + " MHz]"
                                          : "  [IPTV]"));
                }
                mAdapter.clear();
                mAdapter.addAll(labels);
                mAdapter.notifyDataSetChanged();
            });
        });
    }

    private int nextDisplayNumber() {
        int max = 0;
        for (Channel ch : mStore.queryAllChannels()) {
            try {
                max = Math.max(max, Integer.parseInt(ch.displayNumber.trim()));
            } catch (Exception ignored) {}
        }
        return max + 1;
    }

    private void updateZapStat() {
        mZapStat.setText(new ZapLatencyTracker(this).summary());
    }

    private void setStatus(@NonNull String message) {
        mStatus.setText(message);
    }

    private void postStatus(@NonNull String message) {
        mUi.post(() -> setStatus(message));
    }

    private void toast(@NonNull String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    // ---------- UI yardimcilari ----------

    @NonNull
    private TextView text(@NonNull String value, int sp, int color) {
        TextView tv = new TextView(this);
        tv.setText(value);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        tv.setPadding(0, 12, 24, 12);
        return tv;
    }

    @NonNull
    private Button button(@NonNull String label, @NonNull View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(15);
        b.setAllCaps(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 16, 0);
        b.setLayoutParams(lp);
        b.setOnClickListener(listener);
        return b;
    }

    @NonNull
    private LinearLayout horizontalRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, 8, 0, 8);
        return row;
    }

    @Override
    protected void onDestroy() {
        if (mScanner != null) mScanner.cancel();
        mWorker.shutdownNow();
        super.onDestroy();
    }

    /** ChannelStore siralamasini yeniden kullanan kucuk yardimci (ayni kural). */
    static final class ChannelStoreSort {
        static int compareByNumber(@NonNull Channel a, @NonNull Channel b) {
            long na = parse(a.displayNumber);
            long nb = parse(b.displayNumber);
            if (na != nb) return Long.compare(na, nb);
            return a.name.compareToIgnoreCase(b.name);
        }

        private static long parse(@Nullable String s) {
            if (s == null) return Long.MAX_VALUE;
            try {
                return Long.parseLong(s.trim().split("\\.")[0]);
            } catch (Exception e) {
                return Long.MAX_VALUE;
            }
        }
    }
}
