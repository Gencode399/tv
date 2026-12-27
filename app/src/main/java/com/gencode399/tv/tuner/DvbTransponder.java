package com.gencode399.tv.tuner;

import androidx.annotation.NonNull;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Bir transponder tanimi (uydu tarama listesi girisi).
 * Frekans Hz, symbolRate sembol/sn. Degerler assets/transponders.json'dan gelir;
 * liste guncellenebilir (kullanici kendi bolgesinin transponder'larini ekleyebilir).
 */
public final class DvbTransponder {

    public long frequencyHz;
    public int symbolRate;
    @NonNull public String polarization = "V";
    @NonNull public String modulation = "AUTO";
    @NonNull public String standard = "S2";
    @NonNull public String satellite = "";

    public DvbTransponder() {
    }

    public DvbTransponder(long frequencyHz, int symbolRate, @NonNull String polarization,
                          @NonNull String modulation, @NonNull String standard) {
        this.frequencyHz = frequencyHz;
        this.symbolRate = symbolRate;
        this.polarization = polarization;
        this.modulation = modulation;
        this.standard = standard;
    }

    /** assets/transponders.json -> secili uyduya ait transponder listesi. */
    @NonNull
    public static List<DvbTransponder> loadFromAssets(@NonNull android.content.Context context,
                                                      @NonNull String satelliteKey) {
        List<DvbTransponder> out = new ArrayList<>();
        try (InputStream in = context.getAssets().open("transponders.json");
             BufferedReader reader = new BufferedReader(
                     new InputStreamReader(in, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) sb.append(line);
            JSONObject root = new JSONObject(sb.toString());
            JSONArray arr = root.optJSONArray(satelliteKey);
            if (arr == null) arr = root.optJSONArray("turksat42");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                DvbTransponder t = new DvbTransponder();
                t.frequencyHz = o.optLong("freq", 0);
                t.symbolRate = o.optInt("sr", 0);
                t.polarization = o.optString("pol", "V");
                t.modulation = o.optString("mod", "AUTO");
                t.standard = o.optString("std", "S2");
                t.satellite = o.optString("sat", satelliteKey);
                if (t.frequencyHz > 0 && t.symbolRate > 0) out.add(t);
            }
        } catch (Exception e) {
            // Assets okunamazsa bos liste doner; tarama "transponder yok" der.
        }
        return out;
    }

    @NonNull
    public String key() {
        return frequencyHz + "|" + polarization + "|" + symbolRate;
    }

    @Override
    public String toString() {
        return "TP{freq=" + frequencyHz + ", sr=" + symbolRate + ", pol=" + polarization
                + ", mod=" + modulation + ", std=" + standard + "}";
    }
}
