package com.gencode399.tv.data;

import android.content.ContentValues;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Tek kanal kaydi. Alanlar TvProvider (TvContract.Channels) ile bire bir eslenir;
 * tuner/stream'e ozgu parametreler AOSP deseninde oldugu gibi
 * {@code COLUMN_INTERNAL_PROVIDER_DATA} BLOB'u icinde JSON olarak saklanir.
 *
 * <p>kind:
 * <ul>
 *   <li>{@code iptv} - url alanli HLS/TS/RTSP akis (her cihazda calisir)</li>
 *   <li>{@code dvb}  - uydu/karasal DVB: freq(Hz), sr(symbol rate), pol, modulation,
 *        standard(S/S2/T/T2/C), vPid/aPid/pmtPid, tsId, svcId</li>
 * </ul>
 *
 * <p>Kaynak: AOSP androidtv-sample-inputs companionlibrary Channel/InternalProviderData
 * modeli (Apache-2.0), bkz. docs/SOURCES.md.
 */
public final class Channel {

    public static final String KIND_IPTV = "iptv";
    public static final String KIND_DVB = "dvb";

    // TvContract.Channels.COLUMN_TYPE degerleri
    public static final String TYPE_STREAM = "STREAM";
    public static final String TYPE_DVB_S = "DVB-S";
    public static final String TYPE_DVB_S2 = "DVB-S2";
    public static final String TYPE_DVB_T = "DVB-T";
    public static final String TYPE_DVB_T2 = "DVB-T2";
    public static final String TYPE_DVB_C = "DVB-C";

    /** TvProvider'daki satir id'si (0 = henuz yazilmadi). */
    public long tvId;
    @NonNull public String name = "";
    @NonNull public String displayNumber = "";
    @NonNull public String displayName = "";
    @Nullable public String description;
    @Nullable public String logoUri;
    @NonNull public String kind = KIND_IPTV;
    @NonNull public String type = TYPE_STREAM;

    // IPTV
    @Nullable public String url;

    // DVB (frekans Hz, symbolRate sembol/saniye)
    public long frequencyHz;
    public int symbolRate;
    @NonNull public String polarization = "V";   // H / V
    @NonNull public String modulation = "AUTO";   // QPSK / 8PSK / AUTO ...
    @NonNull public String standard = "S2";       // S / S2 / T / T2 / C
    @NonNull public String pilot = "AUTO";
    @NonNull public String rolloff = "AUTO";

    public int transportStreamId;
    public int originalNetworkId;
    public int serviceId;
    public int pmtPid = -1;
    public int pcrPid = -1;
    public int videoPid = -1;
    public int audioPid = -1;

    public Channel() {
    }

    /** Bu kanal icin TvProvider'a yazilacak ContentValues. */
    @RequiresApi(api = Build.VERSION_CODES.N)
    public ContentValues toContentValues(String inputId) {
        ContentValues v = new ContentValues();
        v.put(TvContract.Channels.COLUMN_NAME, name);
        v.put(TvContract.Channels.COLUMN_DISPLAY_NUMBER, displayNumber);
        v.put(TvContract.Channels.COLUMN_DISPLAY_NAME,
                displayName.isEmpty() ? name : displayName);
        if (description != null) {
            v.put(TvContract.Channels.COLUMN_DESCRIPTION, description);
        }
        v.put(TvContract.Channels.COLUMN_TYPE, type);
        v.put(TvContract.Channels.COLUMN_INPUT_ID, inputId);
        // Canli akis (video tipi stream) - LiveChannels banner/zaman bilgisi icin sart.
        v.put(TvContract.Channels.COLUMN_VIDEO_TYPE, TvContract.Channels.VIDEO_TYPE_STREAM);
        if (isDvb()) {
            v.put(TvContract.Channels.COLUMN_ORIGINAL_NETWORK_ID, originalNetworkId);
            v.put(TvContract.Channels.COLUMN_TRANSPORT_STREAM_ID, transportStreamId);
            v.put(TvContract.Channels.COLUMN_SERVICE_ID, serviceId);
        }
        v.put(TvContract.Channels.COLUMN_INTERNAL_PROVIDER_DATA, toInternalDataBytes());
        v.put(TvContract.Channels.COLUMN_SEARCHABLE, 1);
        v.put(TvContract.Channels.COLUMN_LOCKED, 0);
        return v;
    }

    @NonNull
    public byte[] toInternalDataBytes() {
        JSONObject o = new JSONObject();
        try {
            o.put("v", 1);
            o.put("kind", kind);
            if (url != null) o.put("url", url);
            o.put("freq", frequencyHz);
            o.put("sr", symbolRate);
            o.put("pol", polarization);
            o.put("mod", modulation);
            o.put("std", standard);
            o.put("pilot", pilot);
            o.put("rolloff", rolloff);
            o.put("tsId", transportStreamId);
            o.put("onId", originalNetworkId);
            o.put("svcId", serviceId);
            o.put("pmtPid", pmtPid);
            o.put("pcrPid", pcrPid);
            o.put("vPid", videoPid);
            o.put("aPid", audioPid);
            if (logoUri != null) o.put("logo", logoUri);
        } catch (JSONException ignored) {
            // JSONObject put yukaridaki tipplerle hata vermez.
        }
        return o.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** TvContract satirindan kanal kur (Session.onTune yolu). */
    @NonNull
    public static Channel fromCursor(@NonNull Cursor c) {
        Channel ch = new Channel();
        int idIdx = c.getColumnIndex(TvContract.Channels._ID);
        if (idIdx >= 0) ch.tvId = c.getLong(idIdx);
        ch.name = getString(c, TvContract.Channels.COLUMN_NAME);
        ch.displayNumber = getString(c, TvContract.Channels.COLUMN_DISPLAY_NUMBER);
        ch.displayName = getString(c, TvContract.Channels.COLUMN_DISPLAY_NAME);
        ch.description = getStringOrNull(c, TvContract.Channels.COLUMN_DESCRIPTION);
        ch.type = getStringOrNull(c, TvContract.Channels.COLUMN_TYPE);
        if (ch.type == null) ch.type = TYPE_STREAM;
        ch.transportStreamId = getInt(c, TvContract.Channels.COLUMN_TRANSPORT_STREAM_ID);
        ch.originalNetworkId = getInt(c, TvContract.Channels.COLUMN_ORIGINAL_NETWORK_ID);
        ch.serviceId = getInt(c, TvContract.Channels.COLUMN_SERVICE_ID);

        byte[] blob = c.getBlob(c.getColumnIndexOrThrow(
                TvContract.Channels.COLUMN_INTERNAL_PROVIDER_DATA));
        if (blob != null && blob.length > 0) {
            ch.applyInternalData(new String(blob, StandardCharsets.UTF_8));
        }
        if (KIND_DVB.equals(ch.kind)) {
            switch (standard) {
                case "S":  ch.type = TYPE_DVB_S; break;
                case "T":  ch.type = TYPE_DVB_T; break;
                case "T2": ch.type = TYPE_DVB_T2; break;
                case "C":  ch.type = TYPE_DVB_C; break;
                default:   ch.type = TYPE_DVB_S2; break;
            }
        }
        return ch;
    }

    public void applyInternalData(@Nullable String json) {
        if (json == null || json.isEmpty()) return;
        try {
            JSONObject o = new JSONObject(json);
            kind = o.optString("kind", kind);
            url = o.optString("url", null);
            frequencyHz = o.optLong("freq", 0);
            symbolRate = o.optInt("sr", 0);
            polarization = o.optString("pol", "V");
            modulation = o.optString("mod", "AUTO");
            standard = o.optString("std", "S2");
            pilot = o.optString("pilot", "AUTO");
            rolloff = o.optString("rolloff", "AUTO");
            // tsId/svcId TvContract kolonlarindan da gelir; blob varsa onu esas al
            transportStreamId = o.optInt("tsId", transportStreamId);
            originalNetworkId = o.optInt("onId", originalNetworkId);
            serviceId = o.optInt("svcId", serviceId);
            pmtPid = o.optInt("pmtPid", -1);
            pcrPid = o.optInt("pcrPid", -1);
            videoPid = o.optInt("vPid", -1);
            audioPid = o.optInt("aPid", -1);
            logoUri = o.optString("logo", null);
        } catch (JSONException ignored) {
            // Bozuk blob: kanal iptv varsayimi ile devam eder.
        }
    }

    public boolean isDvb() {
        return KIND_DVB.equals(kind);
    }

    /**
     * Ayni transponder mi? (ayni freq+pol+SR). Tek tuner'li cihazda on-isitma
     * (pre-tune) yalniz ayni transponder kanallarinda kesintisiz mumkundur;
     * farkli transponder icin frontend'in yeniden kilitlenmesi gerekir.
     */
    public boolean sameTransponder(@Nullable Channel other) {
        if (other == null) return false;
        if (isDvb() && other.isDvb()) {
            return frequencyHz == other.frequencyHz
                    && symbolRate == other.symbolRate
                    && polarization.equals(other.polarization);
        }
        return false;
    }

    @NonNull
    static String getString(@NonNull Cursor c, @NonNull String col) {
        String s = getStringOrNull(c, col);
        return s == null ? "" : s;
    }

    @Nullable
    static String getStringOrNull(@NonNull Cursor c, @NonNull String col) {
        int i = c.getColumnIndex(col);
        return i < 0 || c.isNull(i) ? null : c.getString(i);
    }

    static int getInt(@NonNull Cursor c, @NonNull String col) {
        int i = c.getColumnIndex(col);
        return i < 0 || c.isNull(i) ? 0 : c.getInt(i);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Channel)) return false;
        Channel c = (Channel) o;
        return tvId == c.tvId && tvId != 0
                && Objects.equals(name, c.name)
                && frequencyHz == c.frequencyHz
                && serviceId == c.serviceId
                && Objects.equals(url, c.url);
    }

    @Override
    public int hashCode() {
        return Objects.hash(tvId, name, frequencyHz, serviceId, url);
    }

    @NonNull
    @Override
    public String toString() {
        return "Channel{tvId=" + tvId + ", no=" + displayNumber + ", name=" + name
                + ", kind=" + kind + ", freq=" + frequencyHz + ", svc=" + serviceId + "}";
    }
}
